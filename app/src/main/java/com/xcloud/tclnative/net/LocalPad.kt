package com.xcloud.tclnative.net

import com.xcloud.tclnative.webrtc.GamepadState
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.*

/** Ephemeral keys live only while the user keeps the controller open. Compare the code on both screens. */
internal class PadChannel(socket: Socket, keys: KeyPair, server: Boolean) {
    private val input = DataInputStream(socket.getInputStream())
    private val output = DataOutputStream(socket.getOutputStream())
    private val mac = Mac.getInstance("HmacSHA256")
    private var sequence = 0L
    val code: String
    val peer: ByteArray

    init {
        socket.tcpNoDelay = true
        socket.soTimeout = 3000
        val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val publicKey = keys.public.encoded
        output.writeInt(MAGIC)
        output.writeShort(publicKey.size)
        output.write(publicKey)
        output.write(nonce)
        require(input.readInt() == MAGIC)
        val length = input.readUnsignedShort()
        require(length in 64..160)
        peer = ByteArray(length).also(input::readFully)
        val remoteNonce = ByteArray(16).also(input::readFully)
        val exchange = KeyAgreement.getInstance("ECDH")
        exchange.init(keys.private)
        exchange.doPhase(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(peer)), true)
        val secret = exchange.generateSecret()
        mac.init(SecretKeySpec(secret,"HmacSHA256"))
        val transcript = if (server) publicKey + peer + nonce + remoteNonce else peer + publicKey + remoteNonce + nonce
        val session = mac.doFinal(transcript)
        mac.init(SecretKeySpec(session, "HmacSHA256"))
        val number = ByteBuffer.wrap(mac.doFinal(byteArrayOf(0))).int and Int.MAX_VALUE
        code = (number % 1000000).toString().padStart(6, '0')
    }

    fun approve() = output.write(mac.doFinal(byteArrayOf(1)))
    fun waitForApproval(socket: Socket) {
        socket.soTimeout = 65000
        require(MessageDigest.isEqual(ByteArray(32).also(input::readFully), mac.doFinal(byteArrayOf(1))))
    }

    fun send(state: GamepadState) {
        val data = ByteBuffer.allocate(36).putLong(sequence++).putInt(state.buttons)
            .putFloat(state.leftX).putFloat(state.leftY).putFloat(state.rightX).putFloat(state.rightY)
            .putFloat(state.leftTrigger).putFloat(state.rightTrigger).array()
        output.write(data + mac.doFinal(data))
    }

    fun receive(): GamepadState {
        val data = ByteArray(36).also(input::readFully)
        require(MessageDigest.isEqual(ByteArray(32).also(input::readFully), mac.doFinal(data)))
        val packet = ByteBuffer.wrap(data)
        require(packet.long == sequence++)
        fun axis(min: Float = -1f) = packet.float.also { require(it in min..1f) }
        return GamepadState(packet.int and 0xfffe, axis(), axis(), axis(), axis(), axis(0f), axis(0f))
    }

    companion object {
        const val PORT = 39852
        private const val MAGIC = 0x58435031
        fun keys(): KeyPair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
    }
}

/** Re-arm only after receiving a neutral sample on this connection. */
internal class NeutralPadGate {
    private var ready = false
    fun accept(state: GamepadState): Boolean {
        if (state == GamepadState()) ready = true
        return ready
    }
}

internal class LocalPad : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = ArrayBlockingQueue<GamepadState>(32)
    @Volatile private var listener: ServerSocket? = null
    @Volatile private var connection: Socket? = null
    @Volatile private var ready = false
    private val keys by lazy { PadChannel.keys() }

    fun host(address: InetAddress, prefix: Int, approve: suspend (String) -> Boolean,
             status: (String) -> Unit, input: (GamepadState) -> Unit) = scope.launch {
        var trusted: ByteArray? = null
        try {
            ServerSocket().use { server ->
                listener = server
                server.reuseAddress = true
                server.bind(InetSocketAddress(address, PadChannel.PORT), 1)
                while (isActive) {
                    val waiting = if (trusted == null) "Aguardando celular" else "Aguardando reconexão"
                    withContext(Dispatchers.Main) { status(waiting) }
                    server.accept().use connection@{ socket ->
                        connection = socket
                        if (!sameSubnet(address, socket.inetAddress, prefix)) return@connection
                        try {
                            val channel = PadChannel(socket, keys, true)
                            if (trusted == null) {
                                val accepted = withContext(Dispatchers.Main) { approve(channel.code) }
                                if (!accepted) return@connection
                                trusted = channel.peer
                            }
                            if (!channel.peer.contentEquals(trusted)) return@connection
                            channel.approve()
                            socket.soTimeout = 400
                            withContext(Dispatchers.Main) { status("Conectado · jogador 1") }
                            val gate = NeutralPadGate()
                            while (isActive) {
                                val state = channel.receive()
                                if (gate.accept(state)) withContext(Dispatchers.Main) { input(state) }
                            }
                        } catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { /* A new handshake is required after a lost heartbeat. */ }
                        finally { withContext(Dispatchers.Main) { input(GamepadState()) } }
                    }
                }
            }
        } catch (_: java.io.IOException) {
            if (isActive) withContext(Dispatchers.Main) { status("Falha ao abrir o controle na rede local.") }
        }
    }

    fun send(state: GamepadState) {
        if (!ready) return
        if (!pending.offer(state)) {
            pending.clear()
            pending.offer(GamepadState())
            pending.offer(state)
        }
    }

    fun connect(address: InetAddress, status: (String, Boolean) -> Unit) = scope.launch {
        var trusted: ByteArray? = null
        while (isActive) {
            try {
                Socket().use { socket ->
                    connection = socket
                    socket.connect(InetSocketAddress(address, PadChannel.PORT), 2500)
                    val channel = PadChannel(socket, keys, false)
                    if (trusted == null) withContext(Dispatchers.Main) { status("Confira na TV · ${channel.code}", false) }
                    else require(channel.peer.contentEquals(trusted))
                    channel.waitForApproval(socket)
                    trusted = channel.peer
                    pending.clear()
                    ready = true
                    withContext(Dispatchers.Main) { status("Conectado", true) }
                    var state = GamepadState()
                    while (isActive) {
                        channel.send(state)
                        state = pending.poll(80, TimeUnit.MILLISECONDS) ?: state
                    }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                ready = false
                withContext(Dispatchers.Main) { status("Sem conexão · tentando novamente…", false) }
                delay(1200)
            }
        }
    }

    override fun close() {
        scope.cancel()
        ready = false
        runCatching { listener?.close() }
        runCatching { connection?.close() }
    }
}
