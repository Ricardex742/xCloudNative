package com.xcloud.tclnative.webrtc

import com.xcloud.tclnative.i18n.UiText

import java.util.Locale

/** A small, testable view of RTCStats. No IP addresses, credentials or SDP enter the overlay. */
data class RtcSample(val id: String, val type: String, val timestampUs: Double, val values: Map<String, Any>)

data class StreamMetrics(
    val width: Int? = null, val height: Int? = null, val fps: Double? = null,
    val bitrateMbps: Double? = null, val rttMs: Double? = null, val jitterMs: Double? = null,
    val jitterBufferMs: Double? = null, val decodeMs: Double? = null,
    val droppedFrames: Long? = null, val totalDroppedFrames: Long? = null,
    val lostPackets: Long? = null, val totalLostPackets: Long? = null, val packetLossPercent: Double? = null,
    val codec: String? = null, val decoder: String? = null, val powerEfficient: Boolean? = null,
    val intervalSeconds: Double? = null,
    val receivedVideoBytes: Long? = null, val decodedFrames: Long? = null,
    val receivedPackets: Long? = null, val totalReceivedVideoBytes: Long? = null, val videoStreamId: String? = null,
    val transportReceivedBytes: Long? = null, val transportSentBytes: Long? = null, val transportId: String? = null,
    val jitterBufferTargetMs: Double? = null, val jitterBufferMinimumMs: Double? = null,
    val jitterBufferEmittedFrames: Long? = null,
    val receivedFrames: Long? = null,
    val rawRtcDecodeMs: Double? = null, val mediaCodecDecodeMs: Double? = null,
    val localPresentationFps: Double? = null, val processCpuMsPerSecond: Double? = null,
    val rendererRoute: String? = null, val h264Qp: Double? = null,
    val repair: VideoRepairStats? = null,
    val incomingKbps: Int? = null, val selectedPairId: String? = null,
    val videoBitrate: VideoBitrateStats? = null
) {
    fun compactOverlay(input: InputMetrics): String {
        fun n(value: Double?, decimals: Int = 1) = value?.takeIf(Double::isFinite)
            ?.let { String.format(Locale.US, "%.${decimals}f", it) } ?: "n/d"
        val resolution = if (width != null && height != null) "${width}x$height" else "n/d"
        return UiText.join("$resolution | ${n(fps, 0)} FPS | ${codec ?: "n/d"} | RX ${n(bitrateMbps)} Mbps\n","RTT ${n(rttMs)} ms | Jitter ${n(jitterMs)} ms | Buffer ${n(jitterBufferMs)} ms | Decode ${n(decodeMs, 2)} ms\n","${UiText.text("Perda")} ${n(packetLossPercent, 2)}% (${lostPackets ?: "n/d"} pct) | ${UiText.text("Quadros desc.")} ${droppedFrames ?: "n/d"} | Input ${n(input.maxSchedulerDelayMs)} ms / ${input.bufferedBytes} B\n",UiText.text("DZ app: câmera/LT/RT 0% | LT {0}% RT {1}% | Menu+View: Partida\n",UiText.nested(n(input.sentState.leftTrigger * 100.0)),UiText.nested(n(input.sentState.rightTrigger * 100.0))))
    }

    fun overlay(input: InputMetrics, renderer: String, profile: StreamResolution = StreamResolution.HD_1080_HQ, compatibility: Boolean = false, maxBitrateKbps: Int = 0): String {
        fun number(value: Double?, decimals: Int = 1): String = value?.takeIf(Double::isFinite)
            ?.let { String.format(Locale.US, "%.${decimals}f", it) } ?: "n/d"
        val resolution = if (width != null && height != null) "${width}x$height" else "n/d"
        val budget = when {
            maxBitrateKbps > 0 -> "${maxBitrateKbps/1000.0}"
            videoBitrate != null -> "${videoBitrate.minKbps/1000.0}–${videoBitrate.maxKbps/1000.0}"
            compatibility -> "1–6"
            else -> "${profile.minKbps/1000}–${profile.maxKbps/1000}"
        }
        val efficiency = when (powerEfficient) { true -> UiText.text("eficiente: sim"); false -> UiText.text("eficiente: não"); null -> "HW/SW: n/d" }
        return UiText.join("$resolution | ${number(fps, 0)} FPS | ${codec ?: "codec n/d"} | RX ${number(bitrateMbps)} Mbps\n","Ping (RTT ICE): ${number(rttMs)} ms | Jitter RTP: ${number(jitterMs)} ms | Buffer: ${number(jitterBufferMs)} ms\n",UiText.text("Buffer WebRTC: observado {0} ms | alvo {1} ms | mínimo de rede {2} ms\n",UiText.nested(number(jitterBufferMs)),UiText.nested(number(jitterBufferTargetMs)),UiText.nested(number(jitterBufferMinimumMs))),"${UiText.text("Perda")}: ${number(packetLossPercent, 2)}% (${lostPackets ?: "n/d"} ${UiText.text("pacotes")}/${number(intervalSeconds)}s; ${UiText.text("total")} ${totalLostPackets ?: "n/d"})\n","${UiText.text("Quadros descartados WebRTC")}: ${droppedFrames ?: "n/d"}/${UiText.text("intervalo")}; ${UiText.text("total")} ${totalDroppedFrames ?: "n/d"}\n","Decode: ${number(decodeMs, 2)} ${UiText.text("ms/quadro")} | ${decoder ?: "decoder n/d"} | $efficiency\n",UiText.text("Controle: fila {0} B | atraso local máx. {1} ms | coalescidos {2} | espera canal {3}\n",UiText.nested(input.bufferedBytes),UiText.nested(number(input.maxSchedulerDelayMs, 2)),UiText.nested(input.coalescedEdges),UiText.nested(input.backpressureSkips)),UiText.text("Câmera X/Y: {0}/{1} | LT/RT: {2}%/{3}% | DZ app: 0% | Input até 250 Hz\n",UiText.nested(number(input.sentState.rightX.toDouble(), 4)),UiText.nested(number(input.sentState.rightY.toDouble(), 4)),UiText.nested(number(input.sentState.leftTrigger * 100.0, 1)),UiText.nested(number(input.sentState.rightTrigger * 100.0, 1))),UiText.text("Pedido: {0}, {1} Mbps (VBR recebido pode variar) | Menu+View: Partida; INFO/F10: estatísticas\n{2}",UiText.nested(profile.label),UiText.nested(budget),UiText.nested(renderer)))
    }
}

class StreamStatsCollector(private val routes: NetworkRouteMonitor? = null) {
    private data class VideoObservation(val sample: RtcSample, val baseline: RtcSample?, val activity: Int)

    private var previousVideo = emptyMap<String, RtcSample>()
    private var selectedVideoId: String? = null
    private fun RtcSample.number(name: String) = (values[name] as? Number)?.toDouble()?.takeIf(Double::isFinite)
    private fun RtcSample.text(name: String) = (values[name] as? String)?.takeIf { it.isNotBlank() }
    private fun RtcSample.delta(old: RtcSample?, name: String): Double? {
        val before = old?.number(name) ?: return null
        val after = number(name) ?: return null
        return (after - before).takeIf { it >= 0 }
    }

    private fun observe(video: RtcSample): VideoObservation {
        val last = previousVideo[video.id]
        val baseline = last?.takeIf {
            val oldBytes = it.number("bytesReceived")
            val newBytes = video.number("bytesReceived")
            val oldSsrc = it.number("ssrc")
            val newSsrc = video.number("ssrc")
            it.timestampUs.isFinite() && video.timestampUs.isFinite() && it.timestampUs < video.timestampUs &&
                (oldBytes == null || newBytes == null || newBytes >= oldBytes) &&
                (oldSsrc == null || newSsrc == null || newSsrc == oldSsrc)
        }
        val activity = when {
            (video.delta(baseline, "framesDecoded") ?: 0.0) > 0 -> 3
            (video.delta(baseline, "framesReceived") ?: 0.0) > 0 -> 2
            (video.delta(baseline, "bytesReceived") ?: 0.0) > 0 ||
                (video.delta(baseline, "packetsReceived") ?: 0.0) > 0 -> 1
            last == null && (video.number("framesPerSecond") ?: 0.0) > 0 -> 1
            else -> 0
        }
        return VideoObservation(video, baseline, activity)
    }

    @Synchronized fun collect(samples: Collection<RtcSample>): StreamMetrics {
        val byId = samples.associateBy { it.id }
        val candidates = samples.filter { it.type == "inbound-rtp" && it.values["isRemote"] != true &&
            it.values["active"] != false && (it.text("kind") ?: it.text("mediaType")) == "video" &&
            byId[it.text("codecId")]?.text("mimeType")?.lowercase(Locale.ROOT) !in AUXILIARY_VIDEO_CODECS }
        // A retired stream can remain in RTCStats with large totals. Prefer recent media and
        // keep the current stream when candidates offer the same evidence of activity.
        val selected = candidates.map(::observe).maxWithOrNull(compareBy<VideoObservation> { it.activity }
            .thenBy { it.sample.id == selectedVideoId }.thenBy { it.sample.number("bytesReceived") ?: 0.0 })
        previousVideo = candidates.associateBy { it.id }
        selectedVideoId = selected?.sample?.id
        if (selected == null) {
            routes?.observe(byId, null, null, null)
            return StreamMetrics()
        }
        val video = selected.sample
        val old = selected.baseline
        val seconds = old?.let { (video.timestampUs - it.timestampUs) / 1_000_000 }?.takeIf { it > 0 }
        fun delta(key: String) = video.delta(old, key)
        val decoded = delta("framesDecoded")
        val received = delta("packetsReceived")
        val rtcDecodeMs = decoded?.takeIf { it > 0 }?.let { delta("totalDecodeTime")?.times(1000)?.div(it) }
        // Driver/decoder backlog accounting can pair an output with stale input timing.
        // A multi-second interval average cannot represent ongoing decode at this cadence.
        val validDecodeMs = rtcDecodeMs?.takeIf { it.isFinite() && (it < 1000 ||
            seconds == null || decoded < seconds * 10) }
        // packetsLost is signed: late arrival corrections must not become a negative loss percentage.
        val lossDelta = old?.number("packetsLost")?.let { before -> video.number("packetsLost")?.minus(before) }
        val lost = lossDelta?.coerceAtLeast(0.0)
        val repair = if (old == null || old.text("codecId") != video.text("codecId") ||
            old.number("ssrc") != video.number("ssrc") || received == null) null else VideoRepairStats(
            delta("nackCount")?.toLong(), delta("retransmittedPacketsReceived")?.toLong(),
            delta("pliCount")?.toLong(), delta("firCount")?.toLong(), delta("keyFramesDecoded")?.toLong(),
            lossDelta?.let { (-it).coerceAtLeast(0.0).toLong() })
        val codecSample=byId[video.text("codecId")]
        val codec = codecSample?.text("mimeType")?.substringAfter('/')?.let {
            CodecPreference.label(it,CodecPreference.parseParameters(codecSample.text("sdpFmtpLine") ?: ""))
        }
        // The receiver may omit qpSum on hardware decoders. Only compare
        // decoded frames from the same H.264 stream over this interval.
        val qp = if (decoded != null && decoded > 0 && old != null &&
            codecSample?.text("mimeType").equals("video/H264", ignoreCase = true) &&
            old.text("codecId") == video.text("codecId") &&
            old.number("ssrc") == video.number("ssrc") &&
            old.number("qpSum")?.let { it >= 0 } == true) {
            delta("qpSum")?.div(decoded)?.takeIf { it in 0.0..51.0 }
        } else null
        // A retired video, audio transport or nominated backup can still report RTT.
        // Use the same active video and selected pair for the overlay and route history.
        val transportId = video.text("transportId")
        val transport = if (transportId == null) samples.singleOrNull { it.type == "transport" }
            else byId[transportId]?.takeIf { it.type == "transport" }
        val pairId = transport?.text("selectedCandidatePairId")
        val pair = if (pairId != null) byId[pairId] else samples.singleOrNull {
            // Some reports carry an explicit selection flag instead of the pair ID.
            it.type == "candidate-pair" && it.values["selected"] == true &&
                it.text("transportId") == (transportId ?: transport?.id)
        }
        val selectedPair = pair?.takeIf {
            it.type == "candidate-pair" && (it.text("transportId") ?: transport?.id) == (transportId ?: transport?.id) &&
                (it.text("state") ?: "succeeded") == "succeeded"
        }
        val rttMs = selectedPair?.number("currentRoundTripTime")?.times(1000)?.takeIf { it.isFinite() && it >= 0 }
        routes?.observe(byId, transport, selectedPair, rttMs)
        val emitted = delta("jitterBufferEmittedCount")
        fun bufferMs(key: String) = if (emitted != null && emitted > 0)
            delta(key)?.times(1000)?.div(emitted) else null
        return StreamMetrics(
            width = video.number("frameWidth")?.toInt()?.takeIf { it > 0 },
            height = video.number("frameHeight")?.toInt()?.takeIf { it > 0 },
            fps = if (seconds != null && decoded != null) decoded / seconds else video.number("framesPerSecond"),
            bitrateMbps = if (seconds != null) delta("bytesReceived")?.times(8)?.div(seconds * 1_000_000) else null,
            rttMs = rttMs, selectedPairId = selectedPair?.id,
            incomingKbps = selectedPair?.number("availableIncomingBitrate")?.takeIf { it in 1000.0..1.0e11 }
                ?.div(1000)?.toInt(),
            jitterMs = video.number("jitter")?.takeIf { it >= 0 }?.times(1000),
            jitterBufferMs = bufferMs("jitterBufferDelay"),
            jitterBufferTargetMs = bufferMs("jitterBufferTargetDelay"),
            jitterBufferMinimumMs = bufferMs("jitterBufferMinimumDelay"),
            jitterBufferEmittedFrames = emitted?.toLong(),
            decodeMs = validDecodeMs, rawRtcDecodeMs = rtcDecodeMs?.takeIf(Double::isFinite),
            droppedFrames = delta("framesDropped")?.toLong(), totalDroppedFrames = video.number("framesDropped")?.toLong(),
            lostPackets = lost?.toLong(), totalLostPackets = video.number("packetsLost")?.coerceAtLeast(0.0)?.toLong(),
            packetLossPercent = if (received != null && lost != null && received + lost > 0) 100 * lost / (received + lost) else null,
            codec = codec, decoder = video.text("decoderImplementation"), powerEfficient = video.values["powerEfficientDecoder"] as? Boolean,
            intervalSeconds = seconds, receivedVideoBytes = delta("bytesReceived")?.toLong(), decodedFrames = decoded?.toLong(),
            receivedPackets=received?.toLong(),totalReceivedVideoBytes=video.number("bytesReceived")?.takeIf { it>=0 }?.toLong(),
            videoStreamId=video.id,transportReceivedBytes=transport?.number("bytesReceived")?.takeIf { it>=0 }?.toLong(),
            transportSentBytes=transport?.number("bytesSent")?.takeIf { it>=0 }?.toLong(),transportId=transport?.id,
            receivedFrames=delta("framesReceived")?.toLong(), h264Qp=qp, repair=repair
        )
    }

    private companion object {
        val AUXILIARY_VIDEO_CODECS = setOf("video/rtx", "video/ulpfec", "video/flexfec-03")
    }
}
