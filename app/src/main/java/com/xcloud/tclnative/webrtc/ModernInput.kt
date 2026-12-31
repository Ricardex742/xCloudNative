package com.xcloud.tclnative.webrtc

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * One logical controller, one writer. Each unreliable snapshot contains the absolute
 * axes and cumulative per-button transitions. A lost release survives in the next
 * snapshot. ACKs only retire work, never gate new input or invoke WebRTC.
 */
internal class ModernInput(val version: Int, val reliableVersion: Int) {
    init { require(version in 9..10 && reliableVersion in 9..10) }

    val size = if (version == 10) 61 else 60
    private val packet = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
    private val counters = ByteArray(16)
    private var previous: GamepadState? = null
    private var physical = 0
    private var token = 1 // metadata
    private var frame = 0
    private var lastSend = 0L
    private var repeats = 0
    private var retryDelay = RETRY_NS
    private var acknowledged = 0
    private val firstSend = LongArray(256)
    private var history = 0
    private var acks = 0L
    private var retries = 0L
    private var rttUs = -1L
    private var maxRttUs = -1L

    // Only the physicality bits settle. Never dead-zone the values sent to the game.
    private fun settled(state: GamepadState): Int {
        var mask = physical
        if (state.leftX * state.leftX + state.leftY * state.leftY <= 0.01f)
            mask = mask and 0xc0000.inv()
        if (state.rightX * state.rightX + state.rightY * state.rightY <= 0.01f)
            mask = mask and 0x300000.inv()
        return mask
    }

    /** Buffer valid until the next call on the input worker. No lock is held during JNI. */
    @Synchronized fun encode(state: GamepadState, now: Long, timestampMs: Double): ByteBuffer? {
        val elapsed = now - lastSend
        val changed = previous != state
        if (!changed && elapsed < retryDelay) return null
        val mask = if (changed) GamepadPacket.virtualPhysicality(state) else settled(state)
        if (changed || mask != physical || elapsed >= KEEPALIVE_NS) {
            // 16 ms falls just before the next sample of a 60 Hz stick. Avoid
            // filling the second SCTP slot with a redundant analog sample.
            // New changes bypass this deadline, including releases and focus loss.
            val motionOnly = changed && previous != null && (mask xor physical) and 0x3ffff == 0 &&
                mask and 0x3c0000 != 0 && (physical and 0x3c0000) and mask.inv() == 0
            retryDelay = if (motionOnly) ANALOG_RETRY_NS else RETRY_NS
            var edges = (mask xor physical) and 0xffff
            while (edges != 0) {
                val bit = Integer.numberOfTrailingZeros(edges)
                counters[bit]++
                edges = edges and (edges - 1)
            }
            previous = state
            physical = mask
            repeats = 0
            frame++
            firstSend[frame and 255] = now
            if (history < firstSend.size) history++
        } else {
            if (acknowledged == frame || repeats >= MAX_REPEATS) return null
            repeats++
            retries++
        }
        lastSend = now
        packet.clear()
        packet.putShort(0x200).putInt(++token).putDouble(timestampMs).putInt(frame)
            .put(1).put(0).put(counters)
            .putShort(GamepadPacket.trigger(state.leftTrigger)).putShort(GamepadPacket.trigger(state.rightTrigger))
            .putShort(GamepadPacket.axis(state.leftX)).putShort(GamepadPacket.axis(-state.leftY))
            .putShort(GamepadPacket.axis(state.rightX)).putShort(GamepadPacket.axis(-state.rightY))
            .putInt(mask).putInt(0)
        // Empty pointer, keyboard, mouse, optional lock keys (v10) and sensors.
        packet.putInt(0)
        if (version == 10) packet.put(0)
        packet.flip()
        return packet
    }

    @Synchronized fun nextInterval(now: Long): Long {
        val state = previous ?: return RETRY_NS
        val due = if ((acknowledged != frame && repeats < MAX_REPEATS) || settled(state) != physical)
            retryDelay else KEEPALIVE_NS
        // Run health probes while holding a stick. Input changes always wake the worker.
        val probe = when {
            physical and 0x3c0000 != 0 -> 32_000_000L
            // An acknowledged neutral state has no held stick to guard.
            // New input unparks immediately, even before the keepalive.
            state == NEUTRAL -> KEEPALIVE_NS
            else -> 100_000_000L
        }
        return (due - (now - lastSend)).coerceIn(1_000_000L, probe)
    }

    /** Bounds the modular comparison to sent IDs, including across 32-bit wrap. */
    @Synchronized fun consumeAck(data: ByteBuffer, now: Long): Boolean {
        if (data.remaining() != 6) return false
        val start = data.position()
        if (data.get(start + 1).toInt() and 4 == 0) return false
        val id = (data.get(start + 2).toInt() and 255) or
            ((data.get(start + 3).toInt() and 255) shl 8) or
            ((data.get(start + 4).toInt() and 255) shl 16) or (data.get(start + 5).toInt() shl 24)
        if (frame - id !in 0 until history || id - acknowledged <= 0) return true
        val elapsed = now - firstSend[id and 255]
        if (elapsed < 0) return true
        acknowledged = id
        acks++
        rttUs = elapsed / 1000
        maxRttUs = maxOf(maxRttUs, rttUs)
        return true
    }

    @Synchronized fun diagnostics() = "INPUT_TRANSPORT/MODERN_V2; reports=v$version; metadata=v$reliableVersion" +
        "; frames=$frame; acks=$acks; retries=$retries; ack_us=$rttUs; max_ack_us=$maxRttUs"

    companion object {
        private val NEUTRAL = GamepadState()
        private const val RETRY_NS = 16_000_000L
        private const val ANALOG_RETRY_NS = 20_000_000L
        private const val KEEPALIVE_NS = 500_000_000L
        private const val MAX_REPEATS = 3
    }
}

/**
 * Reserve the second V2 packet for an action only during a recent queue
 * saturation and a combination of buttons and fast, same-direction motion.
 * A replacement stick sample never extends the original deadline.
 * The input worker owns this state except for the channel's drain hint.
 */
internal class ModernInputPriority {
    private var lastFull = Long.MIN_VALUE
    private var repeated = false
    private var actionUntil = Long.MIN_VALUE
    private var deadline = Long.MIN_VALUE
    @Volatile private var lastDrain = Long.MIN_VALUE
    @Volatile private var reservations = 0L
    @Volatile private var combined = 0L
    private var reservedForAction = false

    fun drained(now: Long) { lastDrain = now }

    fun action(now: Long) {
        actionUntil = now + ACTION_NS
        if (reservedForAction) combined++
        reservedForAction = false
    }

    fun waitNs(now: Long, full: Boolean, replaceable: Boolean): Long {
        if (full) {
            repeated = lastFull != Long.MIN_VALUE && now - lastFull in 0 until REPEAT_NS
            lastFull = now
        }
        reservedForAction = false
        if (full || !replaceable || lastFull == Long.MIN_VALUE ||
            now - lastFull >= PRESSURE_NS || now >= actionUntil) {
            reservedForAction = !full && now < deadline
            deadline = Long.MIN_VALUE
            return 0L
        }
        if (deadline == Long.MIN_VALUE) {
            val drain = lastDrain
            val notified = drain != Long.MIN_VALUE && now - drain in 0..PRESSURE_NS
            // Some transports never signal drains. Repeated saturation warrants
            // the same bounded reservation, still rechecking capacity every 2 ms.
            val busy = repeated && now - lastFull < REPEAT_NS
            deadline = now + if (notified || busy) RESERVATION_NS else POLL_NS
            reservations++
        }
        if (now >= deadline) {
            deadline = Long.MIN_VALUE
            return 0L
        }
        return minOf(deadline - now, POLL_NS)
    }

    fun diagnostics() = "; slot_reservations=$reservations; combined_actions=$combined"

    private companion object {
        const val ACTION_NS = 100_000_000L
        const val PRESSURE_NS = 250_000_000L
        const val POLL_NS = 2_000_000L
        const val REPEAT_NS = 65_000_000L
        const val RESERVATION_NS = 6_000_000L
    }
}
