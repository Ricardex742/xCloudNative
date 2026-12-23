package com.xcloud.tclnative.diagnostics

import com.xcloud.tclnative.i18n.UiText

import com.xcloud.tclnative.webrtc.*
import java.util.Locale
import org.json.JSONObject
import kotlin.math.roundToInt

enum class ReportMetric(private val sourceLabel: String,private val sourceUnit: String) {
    RTT("Latência RTT","ms"),LOSS("Perda de pacotes","%"),JITTER("Jitter da rede","ms"),
    FPS("FPS decodificados","FPS"),BITRATE("Bitrate de vídeo","Mbps"),DECODE("Decodificação","ms/quadro"),
    BUFFER("Buffer de vídeo observado","ms"),INPUT_DELAY("Agendador de input","ms"),
    BUFFER_TARGET("Alvo do buffer WebRTC","ms"),BUFFER_MINIMUM("Mínimo de rede do buffer WebRTC","ms");
    val label: String get()=UiText.text(sourceLabel)
    val unit: String get()=UiText.text(sourceUnit)
}
data class MetricSummary(
    val average: Double, val minimum: Double, val peak: Double, val samples: Long,
    val percentiles: SamplePercentiles? = null
)

data class SamplePercentiles(val p50: Double, val p95: Double, val p99: Double, val samples: Int) {
    internal fun json() = JSONObject().put("p50", p50).put("p95", p95).put("p99", p99).put("samples", samples)

    internal companion object {
        const val WINDOW = 120

        fun read(json: JSONObject?): SamplePercentiles? {
            if (json == null) return null
            val count = json.optInt("samples")
            val p50 = json.optDouble("p50")
            val p95 = json.optDouble("p95")
            val p99 = json.optDouble("p99")
            if (count !in 1..WINDOW || !p50.isFinite() || !p95.isFinite() || !p99.isFinite() ||
                p50 < 0 || p95 < p50 || p99 < p95) return null
            return SamplePercentiles(p50, p95, p99, count)
        }
    }
}
data class VideoDelivery(val received: Long?, val decoded: Long?, val eglSubmissions: Long?,
                         val directSubmissions: Long? = null) {
    internal fun json() = JSONObject().put("rtpReceivedObserved", received).put("decodedObserved", decoded)
        .put("eglSubmissionsTotal", eglSubmissions).put("directSubmissionsTotal", directSubmissions)

    fun text(): String = "VIDEO_FLOW RTP_RX_OBSERVED=${received ?: "n/d"} | DECODED_OBSERVED=${decoded ?: "n/d"} | " +
        "EGL_SUBMISSIONS_TOTAL=${eglSubmissions ?: "n/d"} | DIRECT_SUBMISSIONS_TOTAL=${directSubmissions ?: "n/d"}"

    companion object {
        internal fun read(json: JSONObject?): VideoDelivery? {
            if (json == null) return null
            fun count(key: String) = json.optLong(key, -1L).takeIf { it >= 0 }
            return VideoDelivery(count("rtpReceivedObserved"), count("decodedObserved"),
                count("eglSubmissionsTotal"), count("directSubmissionsTotal"))
                .takeIf { it.received != null || it.decoded != null || it.eglSubmissions != null || it.directSubmissions != null }
        }
    }
}

enum class SessionEnd(private val sourceLabel: String) { USER("Encerrada pelo usuário"),FAILURE("Falha na transmissão"),REPLACED("Outra partida iniciada"),APP_CLOSED("Aplicativo fechado") ;
    val label: String get()=UiText.text(sourceLabel)
}
data class SessionReport(
    val game: String,val device: String,val network: String,val requestedProfile: String,val presentationFps: Int,
    val durationMs: Long,val observedMs: Long,val samples: Long,val endedAtMs: Long,val end: SessionEnd,
    val metrics: Map<ReportMetric,MetricSummary>,val resolution: String?,val codec: String?,val decoder: String?,
    val efficient: Boolean?,val videoBytes: Long?,val receivedBytes: Long?,val uploadedBytes: Long?,val inputBytes: Long,
    val droppedFrames: Long?,val pointerEvents: Long,val inputWaits: Long,val inputCoalesced: Long,
    val stalledMs: Long,val stalledEvents: Long,val stalledWithoutDataMs: Long,val stalledWithDataMs: Long,
    val recovery: Map<VideoRecoveryAction,Int>,val score: Int?,val inputDetails: String? = null,val failure: SessionFailure? = null,
    val interruption: SessionFailure? = null,val interruptionDetails: String?=null,
    val timeline: PlaybackTimeline.Snapshot? = null,
    val mediaDetails: String? = null,
    val videoDelivery: VideoDelivery? = null,
    val health: SessionHealth = SessionHealth(),
    val cloudRegion: String? = null,
    val sessionVersion: String? = null,
    val microphone: MicrophoneSnapshot? = null
) {
    val quality: String get()=when { interruption!=null || end==SessionEnd.FAILURE -> UiText.text("Atenção"); score==null -> UiText.text("Dados parciais"); score>=90 -> UiText.text("Excelente"); score>=75 -> UiText.text("Boa"); score>=60 -> UiText.text("Regular"); else -> UiText.text("Atenção") }
    fun findings(): List<String> = buildList {
        if(end==SessionEnd.FAILURE) add(UiText.text("A sessão terminou com falha. O índice resume as amostras observadas e não exclui uma interrupção no fim da partida."))
        if(interruption!=null && end!=SessionEnd.FAILURE) add(UiText.text("Houve uma interrupção na transmissão. O índice resume as amostras disponíveis e não confirma que a partida funcionou normalmente."))
        fun avg(k: ReportMetric)=metrics[k]?.average
        if((avg(ReportMetric.LOSS) ?: 0.0)>2 || (avg(ReportMetric.JITTER) ?: 0.0)>15)
            add(UiText.text("Perdas ou jitter elevados. Compare Ethernet e Wi-Fi próximo ao roteador; o serviço também pode variar."))
        if((avg(ReportMetric.RTT) ?: 0.0)>85) add(UiText.text("RTT elevado. Compare a conexão e a região do serviço. RTT não mede a latência completa do comando até a imagem."))
        val frameBudget=1000.0/presentationFps.coerceAtLeast(1)
        if((avg(ReportMetric.BUFFER) ?: 0.0)>2*frameBudget)
            add(UiText.text("O buffer observado supera dois intervalos da apresentação solicitada. Ele pode contribuir para a sensação de atraso mesmo com RTT e decode baixos. Compare Menor atraso e Adaptativo; o alvo solicitado não é um teto garantido."))
        if((avg(ReportMetric.DECODE) ?: 0.0)>frameBudget)
            add(UiText.text("Tempo de decodificação acima do intervalo de {0} ms a {1} FPS. O pipeline pode sobrepor quadros; isso sozinho não prova sobrecarga. Compare 720p e filtros desativados no aparelho.",UiText.nested(number(frameBudget)),UiText.nested(presentationFps)))
        if(stalledWithDataMs>0) add(UiText.text("Houve vídeo recebido sem progresso da imagem. Compare decoder, resolução, filtros e perdas de pacotes."))
        if(stalledWithoutDataMs>0) add(UiText.text("Houve pausas sem recebimento de vídeo. Investigue a rede e a continuidade do envio pelo serviço."))
        if(inputWaits>0) add(UiText.text("O canal de input apresentou espera por congestionamento. Compare a estabilidade da conexão."))
        if(score==null) add(UiText.text("Amostras insuficientes para calcular o índice completo. Campos não medidos aparecem como n/d."))
        if(isEmpty()) add(UiText.text("Os indicadores disponíveis não apresentaram um alerta importante nesta coleta."))
    }
    fun shareableJson(version: String) = JSONObject().put("schema", 1).put("version", sessionVersion ?: version)
        .put("microphone", microphone?.json()).put("sessionVersion", sessionVersion).put("exporterVersion", version)
        .put("observedMs", observedMs).put("sampleCount", samples)
        .put("durationMs", durationMs).put("end", end.name).put("health", health.json())
        .put("receivedBytes", receivedBytes).put("sentBytes", uploadedBytes)
        .put("presentationTargetFps", presentationFps)
        .put("timeline", timeline?.shareableJson())
        .put("failure", failure?.shareableJson()).put("interruption", interruption?.shareableJson())
        .put("videoFrames", videoDelivery?.json()?.put("droppedObserved", droppedFrames))
        .put("metrics", JSONObject().apply {
            metrics.forEach { (key, value) ->
                put(key.name, JSONObject().put("average", value.average).put("minimum", value.minimum)
                    .put("peak", value.peak).put("samples", value.samples).put("percentiles", value.percentiles?.json()))
            }
        })

    fun text(): String = buildString {
        append(UiText.text("xCLOUD • Diagnóstico pós-partida\n{0}\n{1}\n{2}\n",UiText.nested(game),UiText.nested(device),UiText.nested(network)))
        append(UiText.text("Tempo conectado: {0} | Observado: {1} | {2} amostras\n",UiText.nested(duration(durationMs)),UiText.nested(duration(observedMs)),UiText.nested(samples)))
        append(UiText.text("{0} | Pedido: {1} | Apresentação solicitada: {2} FPS\n",UiText.nested(end.label),UiText.nested(requestedProfile),UiText.nested(presentationFps)))
        if(end==SessionEnd.FAILURE) append(UiText.text("Motivo do encerramento: {0}\n",UiText.nested(failure?.description ?: UiText.text("não registrado nesta versão do relatório"))))
        interruption?.let { append(UiText.text("Primeira interrupção observada: {0}\n",UiText.nested(it.description))) }
        interruptionDetails?.let { append(UiText.text("Estado anterior da transmissão: {0}\n",UiText.nested(it))) }
        timeline?.let { append(it.text()).append('\n') }
        videoDelivery?.let { append(it.text()).append('\n') }
        health.directMinutes.takeIf { it.isNotEmpty() }?.let { rows ->
            val rendered = rows.sumOf { it.rendered.count }
            append("DIRECT_SURFACE/windows=").append(rows.size)
                .append(" input_over33ms=").append(rows.sumOf { it.input.over33Ms })
                .append(" submitted=").append(rows.sumOf { it.submitted.count })
                .append(" over33ms=").append(rows.sumOf { it.submitted.over33Ms })
                .append(" superseded=").append(rows.sumOf { it.superseded })
                .append(" codec_callbacks=").append(rendered.takeIf { it > 0 } ?: "n/d")
                .append(" callback_over33ms=").append(if (rendered > 0) rows.sumOf { it.rendered.over33Ms } else "n/d")
                .append(" menu_open=").append(rows.sumOf { it.menuOpened })
                .append(" menu_draw=").append(rows.sumOf { it.menuDrawn })
                .append(" menu_timeout=").append(rows.sumOf { it.menuTimeouts })
                .append(" physical=n/d\n")
        }
        health.nativeLatency?.let {
            append("NATIVE_LATENCY/marks_ms=").append(it.marksMs.joinToString(",").ifEmpty { "n/d" })
                .append(" channel=LOCAL_ACCEPTANCE physical=n/d\n")
        }
        health.imageMinutes.filter { it.submissions > 0 }.maxByOrNull { it.metrics["over33Ms"] ?: 0 }?.let { worst ->
            append("IMAGE_EGL/minutes=").append(health.imageMinutes.size).append(" worst_minute_start_ms=").append(worst.ms)
                .append(" over33ms=").append(worst.metrics["over33Ms"] ?: 0)
                .append(" gpu=").append(worst.gpuState).append(" physical=n/d\n")
        }
        inputDetails?.let { append("$it\n") }
        mediaDetails?.let { append("$it\n") }
        append(UiText.text("Recebido: {0} | {1} | {2}\n",UiText.nested(resolution ?: "n/d"),UiText.nested(codec ?: "n/d"),UiText.nested(decoder ?: "n/d")))
        append(UiText.text("Índice estimado: {0}/100 • {1}\n\n",UiText.nested(score?.toString() ?: "n/d"),UiText.nested(quality)))
        ReportMetric.entries.forEach { key ->
            val m=metrics[key]
            append(UiText.text("{0}: média {1} | mín. {2} | pico {3} {4}\n",UiText.nested(key.label),UiText.nested(number(m?.average)),UiText.nested(number(m?.minimum)),UiText.nested(number(m?.peak)),UiText.nested(key.unit)))
            m?.percentiles?.let {
                append("  p50 ").append(number(it.p50)).append(" | p95 ").append(number(it.p95))
                append(" | p99 ").append(number(it.p99)).append(" ").append(key.unit).append(" (n=").append(it.samples).append(")\n")
            }
        }
        append(UiText.text("\nRecebido WebRTC: {0} | Enviado WebRTC: {1}\n",UiText.nested(bytes(receivedBytes)),UiText.nested(bytes(uploadedBytes))))
        append(UiText.text("Vídeo RTP: {0} | Input aceito pelo canal: {1}\n",UiText.nested(bytes(videoBytes)),UiText.nested(bytes(inputBytes))))
        append("Quadros descartados: ${droppedFrames ?: "n/d"} | Toques enviados: $pointerEvents\n")
        append(UiText.text("Sem progresso de imagem: {0} em {1} episódio(s) observados\n",UiText.nested(duration(stalledMs)),UiText.nested(stalledEvents)))
        append(UiText.text("Sem dados: {0} | Com dados: {1}\n",UiText.nested(duration(stalledWithoutDataMs)),UiText.nested(duration(stalledWithDataMs))))
        append(UiText.text("Input: {0} esperas | {1} transições consolidadas\n",UiText.nested(inputWaits),UiText.nested(inputCoalesced)))
        append(UiText.text("Recuperações tentadas: {0}\n\n",UiText.nested(recovery.entries.joinToString { "${it.key}: ${it.value}" }.ifBlank { "nenhuma" })))
        append(findings().joinToString("\n"))
        append(UiText.text("\n\nO agendador de input mede somente a thread de envio. A idade do evento Android é medida na Activity para joystick e no View para toque; não inclui todo o trajeto Bluetooth/USB, a detecção física do toque, a resposta do jogo ou a tela. Ping e decode baixos não demonstram baixa latência total dos comandos."))
        append(UiText.text("\n\nValores das amostras disponíveis. FPS do decoder não é FPS do jogo nem da tela. Buffer observado, alvo WebRTC e mínimo de rede são medidas distintas; o pedido de playout não garante o valor observado. Decode inclui o pipeline do codec, não só processamento. Não some essas medidas para estimar input-to-photon. Contadores WebRTC podem não incluir todo o tráfego da conexão. O índice é uma estimativa local, não um teste de velocidade. Pausas são observadas pelo watchdog, não por captura de cada quadro."))
    }
    companion object {
        const val MAX_INPUT_DETAILS=4096
        const val MAX_MEDIA_DETAILS=8192
        internal fun boundMediaDetails(value: String): String {
            if (value.length <= MAX_MEDIA_DETAILS) return value
            val endOfLine = value.lastIndexOf('\n', MAX_MEDIA_DETAILS - 2)
            return if (endOfLine > 0) value.take(endOfLine) + "\n…" else value.take(MAX_MEDIA_DETAILS - 1) + "…"
        }
        fun number(n: Double?)=n?.takeIf { it.isFinite() }?.let { String.format(Locale.US,"%.2f",it) } ?: "n/d"
        fun duration(ms: Long): String { val s=ms.coerceAtLeast(0)/1000; return "%d:%02d:%02d".format(Locale.US,s/3600,(s/60)%60,s%60) }
        fun bytes(value: Long?): String {
            if(value==null) return "n/d"
            val v=value.coerceAtLeast(0).toDouble()
            return when { v>=1073741824 -> "%.2f GB".format(Locale.US,v/1073741824); v>=1048576 -> "%.2f MB".format(Locale.US,v/1048576); v>=1024 -> "%.1f KB".format(Locale.US,v/1024); else -> "${value.coerceAtLeast(0)} B" }
        }
    }
}

/** Constant memory per session: aggregates, counters and watchdog observations, not per-second lists. */
class SessionReportTracker(private val game: String,private val device: String,private val profile: String,
                           private val fpsTarget: Int,private val wallClock: () -> Long = System::currentTimeMillis) {
    private var cloudRegion: String? = null
    var timeline: PlaybackTimeline? = null
    @Volatile var inputDetails: (() -> String)? = null
    @Volatile var microphoneSnapshot: (() -> MicrophoneSnapshot?)? = null
    @Volatile var mediaDetails: (() -> String)? = null
    var submittedFrames: (() -> Long)? = null
    var directOutput = false
    var sessionVersion: String? = null
    private var failure: SessionFailure?=null
    private var interruption: SessionFailure?=null
    private var interruptionDetails: String?=null
    private val health = SessionHealthRecorder()
    internal val imagePerformance = ImagePerformance()
    internal val directPerformance = DirectPerformance()
    @Synchronized fun noteHealth(now: Long, kind: HealthEventKind) {
        val began = start ?: return
        if (!frozen) health.event((now - began).coerceAtLeast(0), kind)
    }
    @Synchronized fun noteImageRequest(now: Long, request: ImageRequest) {
        val began = start ?: return
        if (!frozen) health.requestImage((now - began).coerceAtLeast(0), request)
    }
    @Synchronized fun confirmImage(sample: ImageFilterSample) {
        if (!frozen) health.confirmImage(sample)
    }
    @Synchronized fun beginTransport() {
        video.resetSource(); down.resetSource(); up.resetSource()
        health.resetObservation()
        imagePerformance.reset()
        directPerformance.reset()
    }
    @Synchronized fun transportBytes(): Long? {
        val received = down.value()
        val sent = up.value()
        return if (received == null && sent == null) null else (received ?: 0) + (sent ?: 0)
    }
    @Synchronized fun recordInterruption(error: Throwable, details: String? = null, epoch: Int? = null) {
        if (frozen || error is kotlinx.coroutines.CancellationException) return
        val issue = SessionFailure.from(error)
        if (timeline?.recordIssue(epoch, PlaybackTimeline.IncidentKind.INTERRUPTION, issue) == false) return
        if (interruption == null) {
            interruption = issue
            interruptionDetails = details?.take(MAX_INTERRUPTION_DETAILS)
        }
    }

    @Synchronized fun recordFailure(error: Throwable, epoch: Int? = null) {
        if (frozen || error is kotlinx.coroutines.CancellationException) return
        val issue = SessionFailure.from(error)
        if (timeline?.recordIssue(epoch, PlaybackTimeline.IncidentKind.FAILURE, issue) == false) return
        if (failure == null) failure = issue
    }
    private class Aggregate(retainSamples: Boolean) {
        private val recent = if (retainSamples) DoubleArray(SamplePercentiles.WINDOW) else null
        var sum=0.0; var weight=0.0; var low=Double.POSITIVE_INFINITY; var high=0.0; var count=0L
        fun add(v: Double?,w: Double) { if(v==null || !v.isFinite() || v<0 || !w.isFinite() || w<=0) return
            if (recent != null) recent[(count % recent.size).toInt()] = v
            sum+=v*w; weight+=w; low=minOf(low,v); high=maxOf(high,v); count++ }
        fun snapshot(): MetricSummary? {
            if (count == 0L) return null
            val percentiles = recent?.let {
                val n = minOf(count, it.size.toLong()).toInt()
                val sorted = it.copyOf(n).apply { sort() }
                fun at(percent: Int) = sorted[(n * percent + 99) / 100 - 1]
                SamplePercentiles(at(50), at(95), at(99), n)
            }
            return MetricSummary(sum / weight, low, high, count, percentiles)
        }
    }
    private class Counter {
        private var total=0L
        private var known=false
        private val lastBySource = mutableMapOf<String?, Long>()
        fun add(key: String?, v: Long?) {
            if (v == null || v < 0) return
            val last = lastBySource.put(key, v)
            total += if (last == null || v < last) v else v-last
            known = true
        }
        fun resetSource() { lastBySource.clear() }
        fun value()=if(known) total else null
    }
    private val values = ReportMetric.entries.associateWith {
        Aggregate(it == ReportMetric.RTT || it == ReportMetric.DECODE || it == ReportMetric.JITTER ||
            it == ReportMetric.BUFFER || it == ReportMetric.INPUT_DELAY)
    }
    private val video=Counter(); private val down=Counter(); private val up=Counter()
    private var receivedFrames: Long? = null
    private var decodedFrames: Long? = null
    private var start: Long?=null; private var frozen=false; private var delivered=false; private var report: SessionReport?=null
    private var visible=true; private var network=UiText.text("Rede não informada"); private var resumed=false
    private var samples=0L; private var observed=0.0; private var lastSample=Long.MIN_VALUE
    private var resolution: String?=null; private var codec: String?=null; private var decoder: String?=null; private var efficient: Boolean?=null
    private var dropped=0L; private var droppedKnown=false; private var input=InputMetrics()
    private var lost=0L; private var received=0L; private var lossCounters=false
    private var probeAt: Long?=null; private var token: Long?=null; private var stalled=false
    private var stallMs=0L; private var stallEvents=0L; private var noDataMs=0L; private var withDataMs=0L
    private val recovery=mutableMapOf<VideoRecoveryAction,Int>()
    @Synchronized fun begin(now: Long, network: String, cloudRegion: String? = null) {
        if (start == null && !frozen) {
            start = now
            if (directOutput) {
                directPerformance.latency = imagePerformance.latency
                imagePerformance.latency?.begin(now)
                directPerformance.begin(now)
            } else imagePerformance.begin(now)
            this.network = network.take(180)
            this.cloudRegion = cloudRegion?.take(100)
        }
    }
    @Synchronized fun setVisible(value: Boolean) {
        if(value && !visible) resumed=true
        if (value != visible) {
            imagePerformance.reset(value)
            directPerformance.reset(value)
        }
        visible=value
        if(!value) { probeAt=null; token=null; stalled=false; health.resetObservation() }
    }
    @Synchronized fun add(now: Long,m: StreamMetrics,i: InputMetrics,submittedToken: Long? = null,
                          generation: GenerationSample? = null, imageFilter: ImageFilterSample? = null,
                          thermalStatus: Int? = generation?.thermalStatus) {
        if(start==null || frozen || now<=lastSample) return
        val previousTime=lastSample
        lastSample=now; input=i
        video.add(m.videoStreamId,m.totalReceivedVideoBytes)
        down.add(m.transportId,m.transportReceivedBytes); up.add(m.transportId,m.transportSentBytes)
        if(m.width!=null && m.height!=null) resolution="${m.width}x${m.height}"
        m.codec?.let { codec=it.take(80) }; m.decoder?.let { decoder=it.take(160) }; m.powerEfficient?.let { efficient=it }
        if(!visible) return
        // A delta spanning background time is not a foreground quality observation.
        if(resumed) { resumed=false; return }
        val elapsed=(now-maxOf(start!!,previousTime)).toDouble()/1000
        val interval=m.intervalSeconds ?: elapsed
        val seconds=minOf(interval,elapsed).takeIf { it.isFinite() && it>0 && it<=10 } ?: return
        samples++
        observed+=seconds
        val scheduler = i.maxSchedulerDelayMs.takeIf { i.polls > 0 }
        health.sample(now - start!!, m, submittedToken, generation, imageFilter, scheduler, thermalStatus)
        if (!directOutput) imagePerformance.sample(now, m, thermalStatus, i)
        fun add(k: ReportMetric,v: Double?,w: Double=seconds)=values.getValue(k).add(v,w)
        add(ReportMetric.RTT,m.rttMs); add(ReportMetric.LOSS,m.packetLossPercent); add(ReportMetric.JITTER,m.jitterMs)
        add(ReportMetric.FPS,m.fps); add(ReportMetric.BITRATE,m.bitrateMbps)
        val bufferWeight=m.jitterBufferEmittedFrames?.toDouble() ?: seconds
        add(ReportMetric.BUFFER,m.jitterBufferMs,bufferWeight)
        add(ReportMetric.BUFFER_TARGET,m.jitterBufferTargetMs,bufferWeight)
        add(ReportMetric.BUFFER_MINIMUM,m.jitterBufferMinimumMs,bufferWeight)
        add(ReportMetric.DECODE,m.decodeMs,m.decodedFrames?.toDouble() ?: seconds)
        add(ReportMetric.INPUT_DELAY,scheduler)
        m.receivedFrames?.takeIf { it >= 0 }?.let { receivedFrames = (receivedFrames ?: 0) + it }
        m.decodedFrames?.takeIf { it >= 0 }?.let { decodedFrames = (decodedFrames ?: 0) + it }
        m.droppedFrames?.takeIf { it>=0 }?.let { dropped+=it; droppedKnown=true }
        if(m.receivedPackets!=null && m.lostPackets!=null) { received+=m.receivedPackets.coerceAtLeast(0); lost+=m.lostPackets.coerceAtLeast(0); lossCounters=true }
    }
    @Synchronized fun observe(now: Long,presentedToken: Long,receiving: Boolean?,action: VideoRecoveryAction) {
        if(start==null || frozen || !visible) return
        if(action!=VideoRecoveryAction.NONE) recovery[action]=(recovery[action] ?: 0)+1
        val previous=probeAt; val old=token
        probeAt=now; token=presentedToken
        if(previous==null || old==null) return
        val dt=(now-previous).coerceIn(0,2500)
        if(presentedToken==old && dt>0) {
            if(!stalled) { stallEvents++; stalled=true }
            stallMs+=dt
            when(receiving) { true -> withDataMs+=dt; false -> noDataMs+=dt; null -> Unit }
        } else stalled=false
        health.observe(now - start!!, stalled, receiving)
    }
    // A device probe may outlive its decoder or lose an Android permission during teardown.
    private fun <T> optionalDetail(read: (() -> T)?): T? = try {
        read?.invoke()
    } catch (_: Exception) {
        null
    }

    @Synchronized fun finish(now: Long,end: SessionEnd,finalInput: InputMetrics?=null): SessionReport? {
        if(frozen) return report
        frozen=true
        val readFrames = submittedFrames
        val readInput = inputDetails
        val readMic = microphoneSnapshot
        microphoneSnapshot = null
        val readMedia = mediaDetails
        submittedFrames = null
        inputDetails = null
        mediaDetails = null
        val began=start ?: return null
        finalInput?.let { input=it }
        val metrics=values.mapNotNull { (k,v) -> v.snapshot()?.let { k to it } }.toMap().toMutableMap()
        if(lossCounters && received+lost>0) metrics[ReportMetric.LOSS]?.let { metrics[ReportMetric.LOSS]=it.copy(average=100.0*lost/(received+lost)) }
        val complete=listOf(ReportMetric.RTT,ReportMetric.LOSS,ReportMetric.JITTER,ReportMetric.FPS,ReportMetric.DECODE).all { (metrics[it]?.samples ?: 0)>=3 } && observed>=5
        val score=if(!complete) null else {
            fun avg(k: ReportMetric)=metrics.getValue(k).average
            (100-minOf(30.0,(avg(ReportMetric.RTT)-30).coerceAtLeast(0.0)*.4)-minOf(30.0,avg(ReportMetric.LOSS)*15)-
                minOf(15.0,(avg(ReportMetric.JITTER)-2).coerceAtLeast(0.0)*2)-
                minOf(15.0,(fpsTarget-avg(ReportMetric.FPS)-2).coerceAtLeast(0.0)*2.5)-
                minOf(10.0,(avg(ReportMetric.DECODE)-12).coerceAtLeast(0.0)*1.5)-
                minOf(40.0,100.0*stallMs/(observed*1000))).roundToInt().coerceIn(0,100)
        }
        val submissions = optionalDetail(readFrames)?.takeIf { it >= 0 }
        report=SessionReport(game.take(256),device.take(180),network,profile.take(180),fpsTarget,(now-began).coerceAtLeast(0),
            (observed*1000).toLong(),samples,wallClock(),end,metrics,resolution,codec,decoder,efficient,video.value(),down.value(),up.value(),
            input.sentBytes,dropped.takeIf { droppedKnown },input.pointerEventsSent,input.backpressureSkips,input.coalescedEdges,
            stallMs,stallEvents,noDataMs,withDataMs,recovery.toMap(),score,optionalDetail(readInput)?.take(SessionReport.MAX_INPUT_DETAILS),
            failure.takeIf { end==SessionEnd.FAILURE },interruption,interruptionDetails,timeline?.snapshot(),
            optionalDetail(readMedia)?.let(SessionReport::boundMediaDetails),
            VideoDelivery(receivedFrames, decodedFrames, submissions.takeUnless { directOutput }, submissions.takeIf { directOutput })
                .takeIf { receivedFrames != null || decodedFrames != null || submissions != null },
            health.snapshot().copy(imageMinutes = imagePerformance.finish(), directMinutes = directPerformance.finish(),
                nativeLatency = imagePerformance.latency?.snapshot()), cloudRegion, sessionVersion, optionalDetail(readMic))
        return report
    }
    @Synchronized fun takeReport(): SessionReport? {
        val ready = report ?: return null
        if (delivered) return null
        delivered = true
        val latest = timeline?.snapshot() ?: return ready
        return if (latest == ready.timeline) ready else ready.copy(timeline = latest)
    }
    companion object { const val MAX_INTERRUPTION_DETAILS=1536 }
}
