package com.xcloud.tclnative.webrtc

import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.diagnostics.MicrophoneSnapshot
import com.xcloud.tclnative.diagnostics.MicrophoneExitTrace
import com.xcloud.tclnative.diagnostics.DirectVideoUnavailableException
import com.xcloud.tclnative.net.activeRemotePrefixes

import android.content.Context
import android.util.Log
import com.xcloud.tclnative.settings.VideoCodecMode
import com.xcloud.tclnative.settings.IpPreference
import com.xcloud.tclnative.settings.AudioPlaybackMode
import com.xcloud.tclnative.settings.StreamNetworkMode
import com.xcloud.tclnative.settings.DevicePerformancePolicy
import com.xcloud.tclnative.touch.OfficialTouchNotice
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.webrtc.*
import org.webrtc.audio.JavaAudioDeviceModule
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

// WebRTC M137's network_constants.h defines separate adapter flags for 2G through 5G at bits 6–9.
private const val CELLULAR_GENERATION_MASK = 0x3c0

// A single Android report can carry several changes. Recognize a fresh
// combination without sending a second event or sampling the display clock twice.
internal fun DirectVideoTarget.noteGamepadInput(previous: GamepadState?, state: GamepadState) {
    if (previous == null) return noteInput(true)
    val action = state.buttons != previous.buttons ||
        (state.leftTrigger > 0) != (previous.leftTrigger > 0) ||
        (state.rightTrigger > 0) != (previous.rightTrigger > 0)
    if (!action) return noteInput(false)
    // ABXY, bumpers and stick clicks. Exclude system keys, a release,
    // idle analog noise and held inputs from the single-report shortcut.
    var presses = state.buttons and previous.buttons.inv() and 0xf0f0
    if (previous.leftTrigger <= 0f && state.leftTrigger >= .125f) presses = presses or 0x10000
    if (previous.rightTrigger <= 0f && state.rightTrigger >= .125f) presses = presses or 0x20000
    val combined = presses != 0 && (presses and (presses - 1) != 0 ||
        kotlin.math.abs(state.leftX - previous.leftX) >= .125f ||
        kotlin.math.abs(state.leftY - previous.leftY) >= .125f ||
        kotlin.math.abs(state.rightX - previous.rightX) >= .125f ||
        kotlin.math.abs(state.rightY - previous.rightY) >= .125f)
    noteInput(true, combined)
}

class XCloudWebRtcClient(
    context: Context,
    eglBase: EglBase?,
    private val onVideoTrackReady: (VideoTrack) -> Unit,
    private val onConnectionStateChanged: (String) -> Unit,
    private val onStatistics: (StreamMetrics, InputMetrics) -> Unit = { _, _ -> },
    private val lowLatencyVideo: Boolean = true,
    internal val streamResolution: StreamResolution = StreamResolution.HD_1080_HQ,
    private val nativeTouch: Boolean = false,
    private val onRumble: (RumbleCommand) -> Unit = {},
    private val compatibility: Boolean = false,
    private val videoCodec: VideoCodecMode = VideoCodecMode.H264,
    internal val maxBitrateKbps: Int = 0,private val ipPreference: IpPreference = IpPreference.AUTO,
    private val nativeKeyboardMouse: Boolean = false,private val microphoneAllowed: Boolean = false,outputGain: Int = 100,
    private val audioMode: AudioPlaybackMode = AudioPlaybackMode.STANDARD,
    private val onServerDisconnect: (XboxServerDisconnect) -> Unit = {},
    remotePlay: Boolean = false,
    private val onTitleFocusChanged: (Boolean) -> Unit = {},
    private val onGameTimeChanged: (XboxGameTime) -> Unit = {},
    private val onTouchLayoutChanged: (OfficialTouchNotice) -> Unit = {},
    private val avcTrial: AvcDecoderTrial? = null,
    tryIdleGamepadCadence: Boolean = false,
    trySkipAudioSamples: Boolean = false,
    private val directVideoTarget: DirectVideoTarget? = null,
    networkMode: StreamNetworkMode = StreamNetworkMode.DEFAULT,
    internal val fixedNetworkOnly: Boolean = false,
    responsiveTvPad: Boolean = false,
    private val latency: com.xcloud.tclnative.diagnostics.NativeLatencyTrace? = null,
    private val preferLan: Boolean = false,
    localCoOp: Boolean = false,
    restartVideoKbps: Int? = null,
    adaptiveBitrate: Boolean = true
) : StreamingPeer {
    private val network = if (compatibility) StreamNetworkMode.DEFAULT else networkMode
    private val playoutLimit = VideoLatencyPolicy.playoutLimit(network, lowLatencyVideo,
        DevicePerformancePolicy.read(context), cloudTv = responsiveTvPad && !compatibility && !remotePlay)
    private val appContext=context.applicationContext
    private val factory: PeerConnectionFactory
    private var peerConnection: PeerConnection? = null
    private val peerGeneration=java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var iceGathering: LocalIceGathering?=null
    private val iceReports=CopyOnWriteArrayList<String>()
    @Volatile private var tryingLan = false
    private val connected = CompletableDeferred<Unit>()
    private val preferredProbeFailed=CompletableDeferred<Unit>()
    @Volatile private var probingPreferredFamily: Int?=null
    private val channelsReady = CompletableDeferred<Unit>()
    private val handshake = ChannelHandshake(nativeTouch,streamResolution,synchronizeGamepad=!nativeKeyboardMouse,
        activateCloudTitle = !remotePlay)
    private val channels = java.util.concurrent.ConcurrentHashMap<String, DataChannel>()
    private val closed = AtomicBoolean(false)
    private val transportRelease = Mutex()
    private val serverEnded=java.util.concurrent.atomic.AtomicReference<XboxServerDisconnect?>(null)
    private val inputStarted = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val gamepads = mutableMapOf<Int,GamepadState>().apply { if(!nativeTouch && !nativeKeyboardMouse) put(0,GamepadState()) }
    private val gamepadConnections = GamepadConnections { handshake.gamepadSync.registered }
    @Volatile private var inputDimensions: TouchInputDimensions? = null
    private val remoteInputTrace=RemoteInputTrace()
    private val channelTrace=ChannelLifecycleTrace()
    fun nativeTouchMetadataReady()=inputDimensions!=null
    fun canUseNativeTouch()=nativeTouch && inputReady && !closed.get()
    private val pumpLock = Any()
    private var officialTouchSlots = 0
    @Volatile private var inputRegistrationFailed = false
    private val inputReady get() = channelsReady.isCompleted && !channelsReady.isCancelled && !inputRegistrationFailed
    private val pendingTouch = NativeTouchBuffer()
    private val desktopInput=DesktopInputBuffer()
    override val supportsModernInput = InputNegotiation.eligible(localCoOp, nativeTouch, nativeKeyboardMouse)
    private var offeredInputVersion = 0
    @Volatile private var modernInput: ModernInput? = null
    internal val usesModernInput get() = modernInput != null
    private val inputClock: () -> Long = if (latency != null) android.os.SystemClock::elapsedRealtimeNanos else System::nanoTime
    private var negotiatedInputVersion=0
    @Volatile private var touchEnabled = nativeTouch
    @Volatile private var inputPump: RealtimeInputPump? = null
    private val audioStatsCollector = AudioStreamStatsCollector()
    @Volatile private var audioMetrics = AudioStreamMetrics()
    private val statisticsLock = Any()
    private val statisticsSampler = RtcStatisticsSampler<RTCStatsReport>()
    private val videoRepair = VideoPacketRecovery()
    // The observer only posts a hint. JNI checks and video recovery belong to the stats worker.
    private val controlDrain = Channel<Long>(Channel.CONFLATED)
    private val visibilityEpoch = java.util.concurrent.atomic.AtomicInteger()
    internal fun statisticsDiagnostics() = statisticsSampler.diagnostics() + "\n" + videoRepair.diagnostics()
    private val decoderRecovery = DecoderRecoveryController()
    private val decoderMeasurements = DecoderMeasurements(latency?.let { trace ->
        DecoderMeasurements.OutputListener { now, duration -> trace.codec(now, duration) }
    })
    private var lastDecoderMeasurement: DecoderMeasurements.Snapshot? = null
    private val controllerEventTiming=ControllerEventTiming()
    fun recordControllerEvent(eventUptimeMs: Long,arrivalUptimeMs: Long,historySize: Int,name: String?) =
        controllerEventTiming.record(eventUptimeMs,arrivalUptimeMs,historySize,name)
    private val decoderLatency = java.util.concurrent.atomic.AtomicReference(UiText.text("Codec LL: aguardando vídeo"))
    private val responsivePad = responsiveTvPad && !compatibility && !nativeTouch && !nativeKeyboardMouse && !remotePlay
    private val idleGamepadTrial = tryIdleGamepadCadence && !compatibility && !remotePlay &&
        !nativeTouch && !nativeKeyboardMouse
    private val effectiveCodec=if(compatibility) VideoCodecMode.H264_BASELINE else videoCodec
    private val codecTrace=CodecNegotiationTrace(effectiveCodec)
    private val liveVideoBitrate = if (remotePlay) null else LiveVideoBitrate(network)
    internal val videoBitrate = AdaptiveVideoBitrate(streamResolution,
        compatibility || effectiveCodec == VideoCodecMode.H264_BASELINE, maxBitrateKbps, network,
        restartVideoKbps, adaptiveBitrate)
    private val decoderFactory: ExperimentalVideoDecoderFactory
    fun codecDiagnostics(): String = codecTrace.diagnostics()+"\n"+UiText.text("Capacidade local do teste: {0}",UiText.nested(decoderFactory.diagnostics()))+UiText.text("\nBitrate máximo solicitado: ")+(if(maxBitrateKbps==0) UiText.text("Automático") else "${maxBitrateKbps/1000.0} Mbps") + "\n" + decoderRecovery.diagnostics() + (avcTrial?.let { "\n${it.diagnostics()}" } ?: "") +
        decoderMeasurements.inputDiagnostics() +
        (directVideoTarget?.let { "\n${it.diagnostics()}" } ?: "")
    private val networkRoutes = NetworkRouteMonitor(ipPreference, if (remotePlay) ({ activeRemotePrefixes(appContext) }) else null)
    private val statsCollector = StreamStatsCollector(networkRoutes)
    internal fun remoteRouteObservation() = networkRoutes.remoteObservation()
    fun iceDiagnostics(): String = iceReports.joinToString("\n").ifBlank { UiText.text("ICE local: aguardando coleta") }+"\n"+networkRoutes.diagnostics()
    private val mainHandler=android.os.Handler(android.os.Looper.getMainLooper())
    internal val sound = SessionAudioControls(appContext)
    private val audioDevice: JavaAudioDeviceModule
    private val microphoneCapture = MicrophoneCapture.read(appContext)
    private val softwareCapture = microphoneCapture.usesSoftware()
    private val playbackSamples = AudioSamplePolicy.keepPeakCallback(trySkipAudioSamples && !compatibility, outputGain)
    internal val canRecordPlayout get() = playbackSamples && !closed.get()
    @Volatile internal var onRecordPlayout: ((JavaAudioDeviceModule.AudioSamples) -> Unit)? = null
    private val peakGuard=AudioPeakGuard().apply { set(outputGain) }
    private var micSource: AudioSource?=null
    private var micTrack: AudioTrack?=null
    private var micSender: RtpSender?=null
    @Volatile private var chatSupported=false
    @Volatile private var microphoneForeground=true
    private val capture: MicrophoneGate
    private val captureClock = CaptureClock(android.os.SystemClock::sleep)
    private val exitTrace = if (microphoneAllowed) MicrophoneExitTrace(appContext) else null
    val microphoneActive get() = capture.requested
    @Volatile private var micPackets = 0L
    internal fun microphoneSnapshot() = if (!microphoneAllowed) null else MicrophoneSnapshot(
        chatNegotiated, capture.requested, capture.recording, micBytes, micPackets, captureClock.emptyBlocks)
    @Volatile private var microphoneStatus=UiText.text("Microfone: mudo")
    @Volatile private var micBytes=0L
    @Volatile private var chatNegotiated=false
    private val audioLock=Any()
    private val audioTracks=mutableSetOf<AudioTrack>()
    @Volatile private var playbackSuppressed = false
    private val audioSession=GameAudioSession(context) { gain -> synchronized(audioLock) {
        if(!closed.get()) audioTracks.forEach { it.setVolume(playbackVolume(gain)) }
    } }
    fun currentInputMetrics(): InputMetrics = inputPump?.metrics ?: InputMetrics()
    fun audioDiagnostics()=audioSession.diagnostics()+"\nSaída: ${sound.output() ?: "n/d"} · ${sound.effectStatus}"+"\n"+AudioPlaybackPolicy.diagnostics(audioMode)+"\n"+audioMetrics.diagnostics()+
        "\nAUDIO_PCM/${if (playbackSamples) "CALLBACK" else "BYPASSED"}" +
        "\nAUDIO_CAPTURE/${if (softwareCapture) "SOFTWARE_EFFECTS" else "SYSTEM"}\n"+
        UiText.text("\n{0}\n{1} • chatStream anunciado: {2} • áudio enviado: {3} B",UiText.nested(peakGuard.diagnostics()),UiText.nested(microphoneStatus),UiText.nested(chatSupported),UiText.nested(micBytes))
    /** Returns false when the selected gain can only be applied by the next audio module. */
    fun setOutputGain(percent: Int): Boolean {
        val effective = AudioSamplePolicy.liveGain(playbackSamples, percent)
        if (peakGuard.requested != effective) {
            peakGuard.set(effective)
            applyAudioGain()
        }
        return effective == percent
    }
    private fun playbackVolume(gain: Double = audioSession.gain) =
        if (playbackSuppressed) 0.0 else gain * peakGuard.effective

    private val gainUpdates = AudioGainUpdates({ mainHandler.post(it) }, ::applyAudioGain)

    private fun applyAudioGain() { synchronized(audioLock) { if(!closed.get()) audioTracks.forEach { it.setVolume(playbackVolume()) } } }

    internal fun suppressGameAudio(suppress: Boolean) = synchronized(audioLock) {
        playbackSuppressed = suppress
        applyAudioGain()
    }
    fun microphoneLabel()=if(microphoneActive) "Silenciar microfone" else "Ativar microfone"
    override fun configureChat(supported: Boolean) { chatSupported=supported && microphoneAllowed }
    override fun prepareInput(maxVersion: Int) {
        offeredInputVersion = if (supportsModernInput) maxVersion else 0
    }

    override fun configureInput(version: Int, reliableVersion: Int) {
        val modern = reliableVersion in 9..offeredInputVersion && version in 9..offeredInputVersion
        modernInput = if (modern) ModernInput(version, reliableVersion) else null
        handshake.selectInput(modern)
        if (modern) channelTrace.modernInput()
        negotiatedInputVersion=version
        if(nativeKeyboardMouse && version!=8) throw IOException("INPUT_NATIVE: o serviço não confirmou input v8 para mouse/teclado. Selecione emulação ou controle.")
    }
    fun microphoneUnavailableReason()=when {
        closed.get() -> UiText.text("A sessão foi encerrada.")
        !microphoneAllowed -> UiText.text("O microfone está desativado nesta sessão. Ative Áudio e microfone antes da próxima partida.")
        !chatSupported -> UiText.text("O serviço não anunciou chatStream nesta sessão. A captura continua desligada.")
        else -> UiText.text("Microfone indisponível.")
    }
    fun canUseMicrophone()=microphoneAllowed && chatSupported && !closed.get()
    fun microphoneNegotiated()=chatNegotiated
    fun setAudioForeground(visible: Boolean) {
        if (visible != microphoneForeground) visibilityEpoch.incrementAndGet()
        microphoneForeground = visible
        if (!visible) setMicrophoneMuted(true)
    }
    internal fun silenceMicrophoneForTeardown() = setAudioForeground(false)

    private fun captureAllowed() = !closed.get() && MicrophonePolicy.canCapture(
        microphoneAllowed, chatSupported, chatNegotiated, microphoneForeground,
        androidx.core.content.ContextCompat.checkSelfPermission(appContext, android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED)

    fun setMicrophoneMuted(muted: Boolean) {
        if (closed.get()) return
        val enable = !muted && captureAllowed()
        if (!capture.request(enable)) return
        microphoneStatus = if (enable) "Microfone: captura solicitada" else UiText.text("Microfone: mudo")
        scope.launch(Dispatchers.IO) {
            transportRelease.withLock {
                if (closed.get()) return@withLock
                val pc = peerConnection
                try {
                    capture.reconcile({ pc != null && captureAllowed() }) { pc?.setAudioRecording(it) }
                } catch (failure: RuntimeException) {
                    capture.request(false)
                    runCatching { capture.reconcile({ false }) { pc?.setAudioRecording(it) } }
                    microphoneStatus = UiText.text("Microfone: captura recusada pelo Android; mudo")
                }
            }
        }
    }
    suspend fun createChatOffer(): String = withContext(Dispatchers.IO) {
        transportRelease.withLock { createChatOfferLocked() }
    }

    private suspend fun createChatOfferLocked(): String {
        check(canUseMicrophone()) { "CHAT: microfone não habilitado ou chatStream não anunciado pelo serviço" }
        val pc=peerConnection ?: throw IOException("CHAT: sessão encerrada")
        check(androidx.core.content.ContextCompat.checkSelfPermission(appContext,android.Manifest.permission.RECORD_AUDIO)==android.content.pm.PackageManager.PERMISSION_GRANTED) {
            "CHAT: permissão de microfone não concedida"
        }
        if(micTrack==null) {
            val constraints=MediaConstraints().apply {
                optional.add(MediaConstraints.KeyValuePair("googEchoCancellation","true"))
                optional.add(MediaConstraints.KeyValuePair("googNoiseSuppression","true"))
            }
            micSource=factory.createAudioSource(constraints)
            // Capture stays blocked until the Xbox answers and the user still wants to speak.
            micTrack=factory.createAudioTrack("xcloud-microphone",micSource)
            micSender=pc.addTrack(micTrack,listOf("xcloud-chat")) ?: throw IOException("CHAT: sender indisponível")
        }
        val offer=CompletableDeferred<SessionDescription>()
        pc.createOffer(object: DescriptionObserver() {
            override fun onCreateSuccess(description: SessionDescription?) {
                if(description==null) offer.completeExceptionally(IOException("CHAT: oferta vazia")) else offer.complete(description)
            }
            override fun onCreateFailure(error: String?) { offer.completeExceptionally(IOException("CHAT: oferta recusada")) }
        },MediaConstraints())
        val raw=withTimeout(10000) { offer.await() }
        val local=SessionDescription(raw.type,StreamProfile.receiveSdp(raw.description,videoBitrate.offer))
        withTimeout(10000) { setDescription("CHAT_LOCAL") { pc.setLocalDescription(it,local) } }
        return local.description
    }
    suspend fun applyChatAnswer(sdp: String) = withContext(Dispatchers.IO) {
        transportRelease.withLock {
            check(!closed.get()) { "CHAT: sessão encerrada" }
            setRemoteAnswer(sdp)
            chatNegotiated=true
        }
    }

    suspend fun rejectChat() = withContext(Dispatchers.IO) {
        transportRelease.withLock { rejectChatLocked() }
    }

    private suspend fun rejectChatLocked() {
        if(closed.get()) return
        setMicrophoneMuted(true)
        val pc=peerConnection ?: return
        capture.reconcile({ false }, pc::setAudioRecording)
        if(pc.signalingState()==PeerConnection.SignalingState.HAVE_LOCAL_OFFER)
            runCatching { withTimeout(5000) { setDescription("CHAT_ROLLBACK") { pc.setLocalDescription(it,SessionDescription(SessionDescription.Type.ROLLBACK,"")) } } }
        if(closed.get() || peerConnection!==pc) return
        micSender?.let { pc.removeTrack(it) };micSender=null
        micTrack?.dispose();micTrack=null;micSource?.dispose();micSource=null;chatNegotiated=false
        microphoneStatus=UiText.text("Microfone: negociação não concluída; mudo")
    }
    private fun attachAudioControls() {
        runCatching { sound.started(audioDevice) }
        if (closed.get() || !audioSession.playing) sound.close()
    }

    fun resumeAudio() { if(synchronized(audioLock) { audioTracks.isNotEmpty() }) audioSession.requestFocus() }
    fun inputDiagnostics(): String = currentInputMetrics().let { "XBOX/CHANNEL_DOWN=${it.xboxPresses} CHANNEL_UP=${it.xboxReleases}\n" } + (if(nativeTouch)
        UiText.text("Toque nativo: {0}; espaço de input: {1}; slot virtual 0: {2}",UiText.nested(if(touchEnabled) UiText.text("sinalizado ativo") else UiText.text("desativado")),UiText.nested(inputDimensions?.let { "${it.width}×${it.height}" } ?: UiText.text("aguardando metadata")),UiText.nested(if(handshake.gamepadSync.registered) "registro enviado" else UiText.text("aguardando canal")))
        else if(nativeKeyboardMouse) UiText.text("Input Xbox: mouse/teclado nativos, versão negociada {0}",UiText.nested(negotiatedInputVersion)) else UiText.text("Input Xbox: controle/HUD"))+"\n"+
        handshake.sessionMessages.diagnostics()+"\n"+handshake.gamepadSync.diagnostics()+"\n"+channelTrace.diagnostics()+"\n"+controllerEventTiming.diagnostics()+
        (if(nativeTouch) "\n${pendingTouch.diagnostics()}" else "")+"\n"+remoteInputTrace.diagnostics(negotiatedInputVersion)+"\n"+
        UiText.text("Input sem interação: {0} pacotes de manutenção enviados; sem comandos de jogo",UiText.nested(inputPump?.metrics?.idleReportsSent ?: 0)) +
        "\n" + (modernInput?.let { it.diagnostics() + inputPump?.priorityDiagnostics().orEmpty() } ?: "INPUT_TRANSPORT/LEGACY; input=v$negotiatedInputVersion; offered=$offeredInputVersion") +
        "\n" + currentInputMetrics().queueDiagnostics() +
        "\nINPUT_EDGE/EXPIRED=${inputPump?.metrics?.expiredGamepadEdges ?: 0}" +
        "\nINPUT_CADENCE/${if (modernInput != null) "V2_ACK" else if (idleGamepadTrial) "NEUTRAL_60" else "STANDARD"}; polls=${inputPump?.metrics?.polls ?: 0}; neutral=${inputPump?.metrics?.neutralGamepadReports ?: 0}" +
        (if (nativeTouch) "\nTOUCH_SLOT_INIT/${inputPump?.metrics?.initialStateReportsSent ?: 0}\n" +
            (inputPump?.officialTouchDiagnostics() ?: "TOUCH_HUD_CHANNEL/NONE") else "")
    fun latencyDiagnostics(): String = (if (playoutLimit != null) "Playout solicitado: 0–$playoutLimit ms" else "Playout: adaptativo") +
        " | " + (if (lowLatencyVideo) decoderLatency.get() else UiText.text("codec padrão")) +
        " | CODEC_MEASUREMENT_STALE=${decoderMeasurements.snapshot().staleFrames}" +
        if(nativeTouch) UiText.text(" | Toque: {0}, {1}, {2} eventos enviados",UiText.nested(if(touchEnabled) UiText.text("ativo") else UiText.text("desativado")),UiText.nested(inputDimensions?.let { "${it.width}×${it.height}" } ?: UiText.text("aguardando metadata")),UiText.nested(inputPump?.metrics?.pointerEventsSent ?: 0)) else ""

    init {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
            .setFieldTrials(VideoLatencyPolicy.receiverTrials(playoutLimit, compatibility) +
                videoBitrate.receiverTrial(microphoneAllowed))
            .setEnableInternalTracer(false).createInitializationOptions())
        // Receive-only Surface decoding does not need a shared GL context. Keep the
        // encoder factory for SDP negotiation, including when its context is null.
        val sharedContext = if (directVideoTarget == null) requireNotNull(eglBase).eglBaseContext else null
        decoderFactory=ExperimentalVideoDecoderFactory(sharedContext,lowLatencyVideo,decoderRecovery,
            { decoderLatency.set(it) },effectiveCodec.name,streamResolution.width,streamResolution.height,avcTrial,directVideoTarget,decoderMeasurements)
        if (directVideoTarget != null && decoderFactory.supportedCodecs.isEmpty()) {
            directVideoTarget.fail("NO_HARDWARE_AVC")
            throw DirectVideoUnavailableException("NO_HARDWARE_AVC")
        }
        val audio=AudioPlaybackPolicy.configure(JavaAudioDeviceModule.builder(context.applicationContext), audioMode)
            .let { microphoneCapture.configure(it, softwareCapture) }
            .apply {
                if (playbackSamples) setPlaybackSamplesReadyCallback { samples ->
                    if (!closed.get() && !playbackSuppressed) onRecordPlayout?.invoke(samples)
                    if(!closed.get() && peakGuard.requested > 100 && !playbackSuppressed && audioSession.gain > 0 &&
                        peakGuard.observe(samples.data,samples.audioFormat,android.os.SystemClock.elapsedRealtime()))
                        gainUpdates.schedule()
                }
            }
            .setAudioBufferCallback { _, _, _, _, bytes, timestamp -> captureClock.onBlock(bytes, timestamp) }
            .setAudioRecordStateCallback(object: JavaAudioDeviceModule.AudioRecordStateCallback {
                override fun onWebRtcAudioRecordStart() { if(microphoneActive) microphoneStatus=UiText.text("Microfone: captura iniciada") }
                override fun onWebRtcAudioRecordStop() { if(microphoneActive) microphoneStatus="Microfone: captura parada pelo Android" }
            })
            .setAudioRecordErrorCallback(object: JavaAudioDeviceModule.AudioRecordErrorCallback {
                private fun rejected() { mainHandler.post {
                    if(!closed.get()) { setMicrophoneMuted(true);microphoneStatus=UiText.text("Microfone: captura recusada pelo Android; mudo") }
                } }
                override fun onWebRtcAudioRecordInitError(message: String) { rejected() }
                override fun onWebRtcAudioRecordStartError(code: JavaAudioDeviceModule.AudioRecordStartErrorCode,message: String) { rejected() }
                override fun onWebRtcAudioRecordError(message: String) { rejected() }
            })
            .setAudioTrackStateCallback(object: JavaAudioDeviceModule.AudioTrackStateCallback {
                override fun onWebRtcAudioTrackStart() {
                    audioSession.playing = true
                    mainHandler.post { if (!closed.get() && audioSession.playing) attachAudioControls() }
                }
                override fun onWebRtcAudioTrackStop() { audioSession.playing=false; sound.close() }
            })
            .setAudioTrackErrorCallback(object: JavaAudioDeviceModule.AudioTrackErrorCallback {
                override fun onWebRtcAudioTrackInitError(message: String) { audioSession.error=UiText.text("inicialização: {0}",UiText.nested(message.take(180))) }
                override fun onWebRtcAudioTrackStartError(code: JavaAudioDeviceModule.AudioTrackStartErrorCode,message: String) { audioSession.error=UiText.text("início: {0}",UiText.nested(code)) }
                override fun onWebRtcAudioTrackError(message: String) { audioSession.error=UiText.text("reprodução: {0}",UiText.nested(message.take(180))) }
            }).createAudioDeviceModule()
        audioDevice=audio
        capture = MicrophoneGate(audio::setMicrophoneMute, audio::setAudioRecordEnabled)
        try {
            audio.setMicrophoneMute(true)
            audio.setAudioRecordEnabled(false)
            factory = PeerConnectionFactory.builder().setAudioDeviceModule(audio)
                .apply {
                    if (fixedNetworkOnly) setOptions(PeerConnectionFactory.Options().apply {
                        networkIgnoreMask = PeerConnectionFactory.Options.ADAPTER_TYPE_CELLULAR or CELLULAR_GENERATION_MASK or
                            PeerConnectionFactory.Options.ADAPTER_TYPE_VPN or PeerConnectionFactory.Options.ADAPTER_TYPE_LOOPBACK or
                            PeerConnectionFactory.Options.ADAPTER_TYPE_ANY
                    })
                }
                .setVideoDecoderFactory(decoderFactory)
                .setVideoEncoderFactory(DefaultVideoEncoderFactory(sharedContext, true, true))
                .createPeerConnectionFactory()
        } catch (error: Throwable) {
            runCatching { audio.release() }.exceptionOrNull()?.takeIf { it !== error }?.let(error::addSuppressed)
            throw error
        }
    }

    private fun fail(message: String) {
        if(serverEnded.get()!=null) return
        connected.completeExceptionally(IOException(message))
        channelsReady.completeExceptionally(IOException(message))
        if (!closed.get()) onConnectionStateChanged(message)
    }

    override suspend fun createOfferSdp(): Pair<String, List<IceCandidate>> = withTimeout(30_000) {
        check(!closed.get() && peerConnection == null)
        LocalIceOfferRetry.prepare(::createOfferAttempt, {
            withContext(NonCancellable + Dispatchers.IO) {
                transportRelease.withLock { if (!closed.get()) closePeerTransport() }
            }
        }) {
            onConnectionStateChanged("ICE: sem candidatos locais; refazendo a conexão uma vez (2/2), mantendo a sessão Xbox…")
        }
    }

    private suspend fun createOfferAttempt(attempt: Int): Pair<String,List<IceCandidate>> {
        currentCoroutineContext().ensureActive()
        check(!closed.get() && peerConnection==null)
        val generation=peerGeneration.incrementAndGet()
        fun current()=!closed.get() && generation==peerGeneration.get()
        val gathering=LocalIceGathering().also { iceGathering=it }
        val config = PeerConnection.RTCConfiguration(listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
        )).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            // NetEq can remove accumulated delay after a burst without recreating AudioTrack.
            audioJitterBufferFastAccelerate = !compatibility && audioMode == AudioPlaybackMode.LOW_LATENCY
            AutomaticNetworkPolicy.configure(this,ipPreference)
        }
        val pc = factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {
                if(current() && candidates!=null) gathering.removed(candidates)
            }
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onRenegotiationNeeded() {}
            override fun onDataChannel(channel: DataChannel?) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                if (!current()) return
                val preferring=probingPreferredFamily
                if (tryingLan && state == PeerConnection.IceConnectionState.FAILED) {
                    preferredProbeFailed.complete(Unit)
                    return
                }
                onConnectionStateChanged(IceFamilyPolicy.connectionMessage(state?.name,preferring))
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED, PeerConnection.IceConnectionState.COMPLETED -> connected.complete(Unit)
                    PeerConnection.IceConnectionState.FAILED -> if(preferring!=null) preferredProbeFailed.complete(Unit) else fail("TRANSPORT: ICE $state")
                    PeerConnection.IceConnectionState.CLOSED -> fail("TRANSPORT: ICE $state")
                    else -> Unit
                }
            }
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                if(current() && state!=null) gathering.state(state)
            }
            override fun onIceCandidate(candidate: IceCandidate?) {
                // The ':' in candidate:<foundation> is mandatory; IPv6 is valid too.
                if (candidate != null && current()) gathering.candidate(candidate)
            }
            override fun onIceCandidateError(event: IceCandidateErrorEvent?) {
                if(current() && event!=null) gathering.error(event.errorCode)
            }
            private fun receive(track: MediaStreamTrack?) {
                if (!current()) return
                track?.setEnabled(true)
                if (track is VideoTrack) onVideoTrackReady(track)
                if (track is AudioTrack) {
                    synchronized(audioLock) {
                        if(!current()) return
                        audioTracks.add(track); track.setVolume(playbackVolume())
                    }
                    audioSession.requestFocus()
                }
            }
            override fun onAddStream(stream: MediaStream?) {
                receive(stream?.videoTracks?.firstOrNull()); stream?.audioTracks?.forEach(::receive)
            }
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) { receive(receiver?.track()) }
            override fun onTrack(transceiver: RtpTransceiver?) { receive(transceiver?.receiver?.track()) }
        }) ?: throw IOException("TRANSPORT: falha ao criar PeerConnection")
        peerConnection = pc
        val receive = RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
        // Keep chatStream capability in signaling. addTrack upgrades this transceiver
        // only on explicit activation. Block recording even during renegotiation.
        pc.setAudioRecording(false)
        pc.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO, receive)
        val video = pc.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO, receive)
        val capabilities = factory.getRtpReceiverCapabilities(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO).codecs
        // Select supported codecs before creating/setLocalDescription. Never forge profile-level-id.
        val selection=CodecPreference.select(capabilities,effectiveCodec,compatibility || streamResolution==StreamResolution.HD_720,compatibility)
        codecTrace.selected(selection)
        var result=video.setCodecPreferences(selection.codecs)
        if (result.isError && effectiveCodec == VideoCodecMode.H265 &&
            selection.codecs.any { it.name.equals("H265", true) }) {
            // Some SDKs list HEVC in capabilities but reject it on the transceiver.
            // Retry before the offer is created, keeping the user's saved preference.
            val fallback = CodecPreference.select(capabilities, VideoCodecMode.H264_MAIN, false, false)
            result = video.setCodecPreferences(fallback.codecs)
            codecTrace.hevcRejected()
        }
        if(result.isError) {
            codecTrace.preferencesRejected()
            throw IOException("SDP: preferências de codec rejeitadas pelo WebRTC")
        }
        InputNegotiation.channels(offeredInputVersion > 0).forEach { (name, protocol) ->
            val channel = pc.createDataChannel(name, DataChannel.Init().apply {
                ordered = name != InputNegotiation.REPORTS
                if (!ordered) maxRetransmits = 0
                this.protocol = protocol
            })
                ?: throw IOException("CHANNELS: não foi possível criar $name")
            channels[name] = channel
            channel.registerObserver(object : DataChannel.Observer {
                override fun onBufferedAmountChange(amount: Long) {
                    if (name == "control" && amount > 0 && current()) controlDrain.trySend(monotonicMs())
                    val reports = if (modernInput == null) "input" else InputNegotiation.REPORTS
                    if (name == reports && current()) inputPump?.onBufferedAmountChange()
                }
                override fun onStateChange() {
                    if (!current() || !InputNegotiation.active(name, modernInput != null)) return
                    channelTrace.state(name,channel.state().name)
                    if (channel.state() == DataChannel.State.OPEN) dispatch(handshake.onOpen(name))
                    else if (channel.state() == DataChannel.State.CLOSED && name != "chat") {
                        handshake.gamepadSync.close()
                        fail("CHANNELS: $name fechado")
                    }
                }
                override fun onMessage(buffer: DataChannel.Buffer?) {
                    if (!current() || buffer == null) return
                    val modern = modernInput
                    if (!InputNegotiation.active(name, modern != null)) return
                    if (buffer.binary && (name == "input" || name == InputNegotiation.RELIABLE || name == InputNegotiation.REPORTS)) {
                        if (modern != null && modern.consumeAck(buffer.data, inputClock())) return
                        val report=RemoteInputReport.parse(buffer.data)
                        remoteInputTrace.observe(buffer.data,report)
                        report?.let { parsed ->
                            if (parsed.width != null && parsed.height != null) synchronized(pumpLock) {
                                val first=inputDimensions==null
                                val dimensions = TouchInputDimensions(parsed.width,parsed.height)
                                inputDimensions = dimensions
                                inputPump?.setTouchDimensions(dimensions)
                                if(first && nativeTouch && touchEnabled) setNativeTouchEnabled(true)
                            }
                            parsed.rumble?.let(onRumble)
                        }
                        return
                    }
                    channelTrace.received(name,buffer.binary,buffer.data)
                    if(name!="message" || buffer.binary || buffer.data.remaining()>8192) return
                    val bytes = ByteArray(buffer.data.remaining()).also { buffer.data.duplicate().get(it) }
                    val json=runCatching { JSONObject(String(bytes,Charsets.UTF_8).trimEnd('\u0000')) }.getOrNull() ?: return
                    if (json.optString("type") == "HandshakeAck") dispatch(handshake.onHandshakeAck())
                    else {
                        val result=handshake.sessionMessages.receive(json)
                        val notice=result.disconnect?.takeIf { it.reason.terminal }
                        val first=notice!=null && serverEnded.compareAndSet(null,notice)
                        dispatch(result.replies)
                        result.titleFocused?.let(onTitleFocusChanged)
                        result.gameTime?.let(onGameTimeChanged)
                        result.touchLayout?.let(onTouchLayoutChanged)
                        if(first && notice!=null) {
                            handshake.gamepadSync.close()
                            val error=XboxServerDisconnectException(notice)
                            connected.completeExceptionally(error);channelsReady.completeExceptionally(error)
                            if(!closed.get()) onServerDisconnect(notice)
                        }
                    }
                }
            })
        }
        val offer = CompletableDeferred<SessionDescription>()
        pc.createOffer(object : DescriptionObserver() {
            override fun onCreateSuccess(description: SessionDescription?) {
                if (description == null) offer.completeExceptionally(IOException("SDP: oferta vazia")) else offer.complete(description)
            }
            override fun onCreateFailure(error: String?) { offer.completeExceptionally(IOException("SDP: createOffer falhou")) }
        }, MediaConstraints())
        val original = offer.await()
        val description = SessionDescription(original.type, StreamProfile.receiveSdp(original.description, videoBitrate.offer))
        codecTrace.localOffer(description.description)
        setDescription("SDP_LOCAL") { observer -> pc.setLocalDescription(observer, description) }
        val candidates=gathering.awaitCandidates()
        iceReports.add(gathering.diagnostics(attempt))
        if (candidates.isEmpty()) throw LocalIceUnavailableException(attempt,iceDiagnostics())
        return description.description to candidates
    }

    private fun dispatch(messages: List<ChannelMessage>) {
        if (closed.get()) return
        messages.forEach { message ->
            val channel = channels[message.channel]
            if (channel == null || !channel.send(DataChannel.Buffer(ByteBuffer.wrap(message.bytes), message.binary))) {
                fail("CHANNELS: falha ao enviar configuração ${message.channel}")
                return
            }
            channelTrace.sent(message)
            handshake.sessionMessages.sent(message)
            handshake.gamepadSync.sent(message)
        }
        // V2 metadata can precede the message handshake. Only start from the actual registration batch.
        if (messages.any(handshake.gamepadSync::startsDelivery) && inputStarted.compareAndSet(false, true)) {
            synchronized(pumpLock) {
                if (closed.get()) return
                // A late handshake callback can race with retirement of the data channels.
                val modern = modernInput
                val input = channels[if (modern != null) InputNegotiation.REPORTS else "input"] ?: return
                val pump = RealtimeInputPump(
                bufferedAmount = { if (closed.get()) Long.MAX_VALUE else input.bufferedAmount() },
                // DataChannel.send in the pinned WebRTC SDK copies the readable range before calling JNI.
                send = { packet -> !closed.get() && input.send(DataChannel.Buffer(packet, true)) },
                onFailure = { fail("CHANNELS: falha no envio de input") },
                prioritize = { runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY) }; Unit },
                initialGamepads = gamepads.keys.toSet(), touch = pendingTouch, inputHz = if(compatibility) 60 else 250,
                initialTouchDimensions = inputDimensions,desktop=desktopInput,idleReports=nativeTouch && negotiatedInputVersion==8,
                tryIdleGamepadCadence=idleGamepadTrial && modern == null, latency=latency,
                clockNs=inputClock, modern=modern,
                responsivePad=responsivePad,
                dispatchGuard = if (latency != null && !nativeTouch && !nativeKeyboardMouse) {
                    val main = android.os.Handler(android.os.Looper.getMainLooper())
                    PadDispatchGuard(main::post, android.os.SystemClock::elapsedRealtimeNanos)
                } else null,
                initializeTouchSlot=nativeTouch && negotiatedInputVersion==8
            )
                inputPump = pump
                gamepads.forEach { (index,state) -> pump.update(state,index,officialTouchSlots and (1 shl index) != 0) }
            }
            scope.launch {
                // A fresh RTC instance owns this task; close() cancels it before another session starts.
                while(isActive && !closed.get() && serverEnded.get()==null) {
                    val remaining=handshake.gamepadSync.remainingMs() ?: return@launch
                    if(remaining>0) { delay(remaining);continue }
                    if(channels["control"]?.state()!=DataChannel.State.OPEN) {
                        handshake.gamepadSync.close();return@launch
                    }
                    dispatch(handshake.onGamepadSyncDue())
                    return@launch
                }
            }
            scope.launch {
                var lastBackgroundSampleMs: Long? = null
                while (isActive) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    val last = lastBackgroundSampleMs
                    val foreground = microphoneForeground
                    if (!foreground && last != null && now - last < 4_000L) {
                        delay(1000)
                        continue
                    }
                    lastBackgroundSampleMs = if (foreground) null else now
                    val epoch = peerGeneration.get()
                    val visibility = visibilityEpoch.get()
                    val started = monotonicMs()
                    val report = sampleRtc(epoch)
                    if (report != null && !closed.get() && epoch == peerGeneration.get()) {
                        val samples = report.statsMap.values.map { RtcSample(it.id, it.type, it.timestampUs, it.members) }
                        if (exitTrace != null) {
                            var bytes = 0L
                            var packets = 0L
                            for (sample in samples) {
                                val values = sample.values
                                if (sample.type != "outbound-rtp" || (values["kind"] ?: values["mediaType"]) != "audio") continue
                                bytes += (values["bytesSent"] as? Number)?.toLong() ?: 0L
                                packets += (values["packetsSent"] as? Number)?.toLong() ?: 0L
                            }
                            micBytes = bytes
                            micPackets = packets
                            microphoneSnapshot()?.let(exitTrace::sample)
                        }
                        val measured = decoderMeasurements.snapshot()
                        val before = lastDecoderMeasurement
                        lastDecoderMeasurement = measured
                        val measuredFrames = measured.frames - (before?.frames ?: measured.frames)
                        val mediaCodecMs = if (measuredFrames > 0 && before != null)
                            (measured.totalNs - before.totalNs) / 1e6 / measuredFrames else null
                        val rtc = statsCollector.collect(samples)
                        observePackets(epoch, visibility, started, samples.firstOrNull { it.id == rtc.videoStreamId }, rtc)
                        val rate = if (canProbe(epoch, visibility) && monotonicMs() - started in 0..350) {
                            val at = android.os.SystemClock.elapsedRealtime()
                            val decision = videoBitrate.observe(at, rtc)
                            if (liveVideoBitrate == null) decision else liveVideoBitrate.observe(at, rtc, decision) { bytes ->
                                sendVideoRate(epoch, visibility, bytes)
                            }
                        } else null
                        val metrics = rtc.copy(mediaCodecDecodeMs = mediaCodecMs, decodeMs = mediaCodecMs ?: rtc.decodeMs,
                            repair = videoRepair.describe(rtc),
                            videoBitrate = rate)
                        audioMetrics = audioStatsCollector.collect(samples)
                        if (!closed.get() && epoch == peerGeneration.get()) {
                            latency?.sample(android.os.SystemClock.elapsedRealtimeNanos(), metrics, audioMetrics.bufferMs)
                            onStatistics(metrics, inputPump?.metrics ?: InputMetrics())
                        }
                    }
                    if (report == null) videoRepair.reset()
                    waitForNextReport(epoch, visibility)
                }
            }
        }
        startInputDelivery()
    }

    private fun monotonicMs() = System.nanoTime() / 1_000_000L

    private suspend fun sampleRtc(epoch: Int) = statisticsSampler.sample { complete ->
        synchronized(statisticsLock) {
            val peer = peerConnection
            if (closed.get() || peer == null || epoch != peerGeneration.get()) false
            else { peer.getStats { complete(it) }; true }
        }
    }

    private fun canProbe(epoch: Int, visibility: Int) = !compatibility && inputReady &&
        !closed.get() && serverEnded.get() == null && microphoneForeground &&
        !playbackSuppressed && visibilityEpoch.get() == visibility && epoch == peerGeneration.get()

    private fun observePackets(epoch: Int, visibility: Int, started: Long, sample: RtcSample?, metrics: StreamMetrics?) {
        if (!canProbe(epoch, visibility)) return videoRepair.reset()
        val progress = decoderRecovery.lastVideoMs()
        videoRepair.observe(monotonicMs(), started, progress, sample, metrics) {
            tryEarlyKeyframe(epoch, visibility, progress)
        }
    }

    // Best effort only. A busy channel or an unsupported request must never
    // disrupt controller traffic, keyframe recovery or the session itself.
    private fun sendVideoRate(epoch: Int, visibility: Int, bytes: ByteArray): Boolean {
        if (!canProbe(epoch, visibility) || !controlQueueEmpty() ||
            monotonicMs() - decoderRecovery.lastVideoMs() !in 0..200) return false
        return try {
            val channel = channels["control"] ?: return false
            canProbe(epoch, visibility) && channel.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
        } catch (_: IllegalStateException) { false }
    }

    private fun controlQueueEmpty() = try {
        channels["control"]?.let { it.state() == DataChannel.State.OPEN && it.bufferedAmount() == 0L } == true
    } catch (_: IllegalStateException) {
        false
    }

    private fun tryEarlyKeyframe(epoch: Int, visibility: Int, progress: Long): Boolean {
        if (!canProbe(epoch, visibility)) return false
        return try {
            controlQueueEmpty() && canProbe(epoch, visibility) &&
                progress == decoderRecovery.lastVideoMs() && requestVideoKeyframe()
        } catch (_: IllegalStateException) {
            // The channel can retire between the generation check and the JNI call.
            false
        }
    }

    // Single owner: regular stats have priority. A delayed probe does not add
    // another full interval to the next report or enter the input/audio workers.
    private suspend fun waitForNextReport(epoch: Int, visibility: Int) {
        val deadline = monotonicMs() + 1000
        while (true) {
            val now = monotonicMs()
            if (now >= deadline) return
            if (!canProbe(epoch, visibility)) {
                videoRepair.reset()
                delay(deadline - now)
                return
            }
            val due = videoRepair.nextProbeMs(now, decoderRecovery.lastVideoMs())
            val wake = if (due >= deadline - 100 || deadline - now <= 100) deadline else due
            if (wake > now) {
                if (!videoRepair.waitingForControl) {
                    delay(wake - now)
                } else {
                    val check = videoRepair.nextControlCheckMs
                    val signal = withTimeoutOrNull(minOf(wake, check) - now) { controlDrain.receive() }
                    val resumed = monotonicMs()
                    if ((signal != null || resumed >= check) && canProbe(epoch, visibility)) {
                        val progress = decoderRecovery.lastVideoMs()
                        videoRepair.controlReady(resumed, progress, signal ?: resumed, controlQueueEmpty()) {
                            tryEarlyKeyframe(epoch, visibility, progress)
                        }
                    }
                }
                continue
            }
            val id = videoRepair.beginProbe()
            val sample = sampleRtc(epoch)?.statsMap?.get(id)?.let { RtcSample(it.id, it.type, it.timestampUs, it.members) }
            observePackets(epoch, visibility, now, sample, null)
        }
    }

    private fun startInputDelivery() = synchronized(pumpLock) {
        if(closed.get() || serverEnded.get()!=null || channelsReady.isCompleted || !handshake.gamepadSync.registered) return@synchronized
        val pump=inputPump ?: return@synchronized
        // Main-game startup may already know several Android/USB devices. Reconnect discovers them
        // later. Both paths must announce slot zero first, then secondary slots, then input states.
        if(!gamepadConnections.registerPending(gamepads.keys) { sendGamepadChanged(it,true) }) return@synchronized
        // The pump buffers genuine events before start; registration must precede the first state report.
        pump.start()
        channelsReady.complete(Unit)
        if(nativeTouch) sendTouchDimensions()
    }

    internal fun requestResolution(resolution: StreamResolution): Boolean {
        if (closed.get() || !inputReady) return false
        val control = channels["control"] ?: return false
        if (control.state() != DataChannel.State.OPEN) return false
        val request = ChannelHandshake.resolutionRequest(resolution)
        val accepted = control.send(DataChannel.Buffer(ByteBuffer.wrap(request.bytes), request.binary))
        if (accepted) {
            channelTrace.sent(request)
            requestVideoKeyframe()
        }
        return accepted
    }

    /** Ask the running Xbox encoder for an IDR without allocating a new cloud session. */
    fun requestVideoKeyframe(): Boolean {
        if (closed.get()) return false
        val control = channels["control"] ?: return false
        if (control.state() != DataChannel.State.OPEN) return false
        val message = "{\"message\":\"videoKeyframeRequested\",\"ifrRequested\":true}"
        val accepted = control.send(DataChannel.Buffer(ByteBuffer.wrap(message.toByteArray(Charsets.UTF_8)), false))
        if (accepted) videoRepair.keyframeSent(monotonicMs())
        return accepted
    }

    fun recoverVideoDecoder(): Boolean {
        if (closed.get()) return false
        val scheduled = decoderRecovery.requestReset()
        requestVideoKeyframe()
        return scheduled
    }

    private fun sendGamepadChanged(index: Int, added: Boolean): Boolean {
        val bytes=JSONObject().put("message","gamepadChanged").put("gamepadIndex",index).put("wasAdded",added).toString().toByteArray(Charsets.UTF_8)
        val accepted=!closed.get() && channels["control"]?.send(DataChannel.Buffer(ByteBuffer.wrap(bytes),false))==true
        if(accepted) channelTrace.sent(ChannelMessage("control",bytes))
        else if (!closed.get()) {
            inputRegistrationFailed = true
            inputPump?.requestStop()
            fail("CHANNELS: falha ao atualizar controle")
        }
        return accepted
    }
    fun updateGamepad(state: GamepadState, index: Int = 0, auxiliary: Boolean = false,
                      preserveButtonEdges: Boolean = false, officialTouch: Boolean = false, eventNs: Long = -1, androidPrimary: Boolean = false) {
        require(index in 0..3)
        synchronized(pumpLock) {
            if(closed.get() || inputRegistrationFailed) return
            if(auxiliary && touchEnabled && index==0 && state==GamepadState()) {
                if (gamepads.remove(index) != null) {
                    inputPump?.releaseAfterNeutral(index, preserveButtonEdges)
                    directVideoTarget?.noteInput()
                }
                return
            }
            val added=index !in gamepads
            // Reserved menu chords and idle dongles must not start physical reports in a touch-only game.
            if ((touchEnabled || nativeKeyboardMouse) && added && state == GamepadState()) return
            if (added && index != 0 && inputReady && !gamepadConnections.add(index) { sendGamepadChanged(index, true) }) return
            val previous = gamepads.put(index, state)
            val bit = 1 shl index
            officialTouchSlots = if (officialTouch) officialTouchSlots or bit else officialTouchSlots and bit.inv()
            inputPump?.update(state,index,officialTouch,eventNs,androidPrimary)
            if (previous != state) directVideoTarget?.noteGamepadInput(previous, state)
        }
    }
    fun removeGamepad(index: Int) {
        synchronized(pumpLock) {
            if (closed.get() || inputRegistrationFailed) return
            if (index == 0 && !touchEnabled) {
                gamepads[0] = GamepadState()
                inputPump?.resetPrimary()
                return
            }
            if (index != 0 && index in gamepads && inputReady && !gamepadConnections.remove(index) { sendGamepadChanged(index, false) }) return
            gamepads.remove(index)
            // Native touch owns logical slot zero even when its physical source disconnects.
            if(index==0 && touchEnabled) inputPump?.releaseAfterNeutral(index) else inputPump?.remove(index)
        }
    }
    fun sendPointers(events: List<NativePointer>) { synchronized(pumpLock) {
        if(touchEnabled && !closed.get()) {
            val pump = inputPump
            if(pump != null) pump.pointers(events) else pendingTouch.add(events)
            if (events.isNotEmpty()) directVideoTarget?.noteInput()
        }
    } }
    private fun sendTouchDimensions() {
        if(closed.get() || !handshake.ready || channels["message"]?.state()!=DataChannel.State.OPEN) return
        val message=ChannelHandshake.dimensions(handshake.displayDimensions ?: return)
        channels["message"]?.send(DataChannel.Buffer(ByteBuffer.wrap(message.bytes),false))
    }
    fun updateDisplayDimensions(dimensions: ClientDisplayDimensions) {
        if (handshake.displayDimensions == dimensions) return
        handshake.displayDimensions = dimensions
        sendTouchDimensions()
    }
    /** Reassert after the stream is ready and allow the native session to fall back to virtual controls. */
    fun setNativeTouchEnabled(enabled: Boolean): Boolean {
        if (!nativeTouch || closed.get() || !channelsReady.isCompleted) return false
        val message = JSONObject().put("type","Message").put("target","/streaming/characteristics/touchinputenabledchanged")
            .put("id",java.util.UUID.randomUUID().toString()).put("cv","")
            .put("content",JSONObject().put("touchInputEnabled",enabled).toString()).toString().toByteArray(Charsets.UTF_8)
        val sent = channels["message"]?.send(DataChannel.Buffer(ByteBuffer.wrap(message),false)) == true
        if (sent) synchronized(pumpLock) {
            if (touchEnabled != enabled) inputPump?.releaseTouch() ?: pendingTouch.release()
            touchEnabled = enabled
        }
        return sent
    }
    fun desktopKey(key: NativeKey) { synchronized(pumpLock) {
        if (nativeKeyboardMouse && !closed.get()) {
            inputPump?.desktopKey(key)
            directVideoTarget?.noteInput()
        }
    } }
    fun desktopMouse(mouse: NativeMouse) { synchronized(pumpLock) {
        if (nativeKeyboardMouse && !closed.get()) {
            inputPump?.desktopMouse(mouse)
            directVideoTarget?.noteInput()
        }
    } }
    fun releaseDesktop() { synchronized(pumpLock) { if(nativeKeyboardMouse && !closed.get()) inputPump?.releaseDesktop() } }
    fun resetInput() { synchronized(pumpLock) {
        gamepads.replaceAll { _, _ -> GamepadState() }
        inputPump?.resetInput(nativeKeyboardMouse) ?: pendingTouch.release()
    } }

    override suspend fun setRemoteAnswer(answerSdp: String) {
        val pc = peerConnection ?: throw IOException("TRANSPORT: PeerConnection ausente")
        codecTrace.remoteAnswer(answerSdp)
        withTimeout(10_000) { setDescription("SDP_REMOTE") { pc.setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, answerSdp)) } }
        codecTrace.answerApplied()
        videoBitrate.answer(answerSdp)
    }

    override fun onOfferPosted() { codecTrace.offerPosted() }

    override suspend fun addRemoteCandidates(candidates: List<IceCandidate>) {
        val pc = peerConnection ?: throw IOException("TRANSPORT: PeerConnection ausente")
        val context = currentCoroutineContext()
        fun add(candidate: IceCandidate): Boolean {
            context.ensureActive()
            if (closed.get() || peerConnection !== pc) throw IOException("TRANSPORT: sessão encerrada")
            return pc.addIceCandidate(candidate)
        }
        if (preferLan) {
            val prefixes = activeRemotePrefixes(appContext)
            val (local, others) = candidates.partition { com.xcloud.tclnative.net.onLocalNetwork(it.sdp, prefixes) }
            if (local.isNotEmpty() && others.isNotEmpty()) {
                tryingLan = true
                val accepted = try {
                    val count = local.count(::add)
                    if (count > 0) {
                        withTimeoutOrNull(450) {
                            kotlinx.coroutines.selects.select<Unit> {
                                connected.onAwait { }
                                preferredProbeFailed.onAwait { }
                            }
                        }
                    }
                    count
                } finally {
                    tryingLan = false
                }
                if (closed.get() || peerConnection !== pc) {
                    throw IOException("TRANSPORT: sessão encerrada")
                }
                val alternatives = others.count(::add)
                if (accepted + alternatives == 0) throw IOException("ICE_REMOTE: nenhum candidato aceito pelo WebRTC")
                iceReports.add("ICE/LAN_FIRST local=$accepted alternatives=$alternatives")
                return
            }
        }
        val attempt = IceFamilyPolicy.add(candidates, ipPreference, add = ::add,
            singleLocalFamily = if (ipPreference == IpPreference.AUTO) null else iceGathering?.singleFamily(),
            onProbe = { probingPreferredFamily = it },
            awaitPreferred = {
                kotlinx.coroutines.selects.select<Unit> {
                    connected.onAwait { }
                    preferredProbeFailed.onAwait { }
                }
            })
        if (attempt.skippedForLocalFamily != null) {
            iceReports.add("ICE/HEAD_START_MS=0 preferred=IPv${attempt.preferredFamily} " +
                "local_only=IPv${attempt.skippedForLocalFamily} rejected=${attempt.rejected}")
        } else if (attempt.preferredFamily != null) {
            iceReports.add("ICE: IPv${attempt.preferredFamily} primeiro; outra família preservada após até ${IceFamilyPolicy.HEAD_START_MS} ms; recusados: ${attempt.rejected}")
        } else if (attempt.rejected > 0) {
            iceReports.add("ICE/REMOTE accepted=${candidates.size - attempt.rejected} rejected=${attempt.rejected}")
        }
    }

    override suspend fun awaitReady() {
        withTimeout(30_000) { connected.await(); channelsReady.await() }
    }

    private suspend fun setDescription(stage: String, set: (SdpObserver) -> Unit) {
        val done = CompletableDeferred<Unit>()
        set(object : DescriptionObserver() {
            override fun onSetSuccess() { done.complete(Unit) }
            override fun onSetFailure(error: String?) { done.completeExceptionally(IOException("$stage: setDescription falhou")) }
        })
        done.await()
    }

    suspend fun close() = withContext(NonCancellable + Dispatchers.IO) {
        transportRelease.withLock {
            if (!closed.compareAndSet(false, true)) return@withLock
            val cleanup = MediaCleanup()
            handshake.gamepadSync.close()
            mainHandler.removeCallbacksAndMessages(null)
            val pump = synchronized(pumpLock) { inputPump.also { inputPump = null } }
            pump?.requestStop()
            connected.cancel(); channelsReady.cancel()
            // The sender and any stats/sync work must leave JNI before disposing their channel.
            cleanup.step("scope") { scope.coroutineContext.job.cancelAndJoin() }
            cleanup.step("input") { pump?.close() }
            cleanup.step("mute") { capture.request(false) }
            cleanup.step("recording") { capture.reconcile({ false }) { peerConnection?.setAudioRecording(it) } }
            chatNegotiated = false
            synchronized(audioLock) { audioTracks.clear() }
            cleanup.step("session-effects") { sound.close() }
            cleanup.step("audio-focus") { audioSession.close() }
            cleanup.step("transport") { closePeerTransport() }
            cleanup.step("mic-track") { micTrack?.dispose() }
            cleanup.step("mic-source") { micSource?.dispose() }
            micTrack = null; micSource = null; micSender = null
            cleanup.step("factory") { factory.dispose() }
            cleanup.step("audio-device") { audioDevice.release() }
            Log.i("xCloudMedia", "RTC_RELEASE/ ${cleanup.diagnostics()}")
            cleanup.throwIfFailed()
        }
    }

    /** Invalidate callbacks before closing; old CLOSED/channel events cannot poison a retry. */
    private fun closePeerTransport() {
        val peer = synchronized(statisticsLock) {
            peerGeneration.incrementAndGet()
            peerConnection.also { peerConnection = null }
        }
        val cleanup = MediaCleanup()
        val gathering = iceGathering
        iceGathering = null
        cleanup.step("ice") { gathering?.close() }
        val retired = channels.toMap()
        channels.clear()
        retired.forEach { (name, channel) ->
            cleanup.step("$name-observer") { channel.unregisterObserver() }
            cleanup.step("$name-close") { channel.close() }
            cleanup.step("$name-dispose") { channel.dispose() }
        }
        cleanup.step("peer-close") { peer?.close() }
        cleanup.step("peer-dispose") { peer?.dispose() }
        Log.i("xCloudMedia", "PEER_RELEASE/ ${cleanup.diagnostics()}")
        cleanup.throwIfFailed()
    }

    private open class DescriptionObserver : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) {}
    }
}
