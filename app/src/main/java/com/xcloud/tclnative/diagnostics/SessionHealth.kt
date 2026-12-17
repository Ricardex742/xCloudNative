package com.xcloud.tclnative.diagnostics

import com.xcloud.tclnative.webrtc.StreamMetrics
import com.xcloud.tclnative.renderer.FrameGenerationPhase
import com.xcloud.tclnative.settings.FsrMode
import com.xcloud.tclnative.settings.ImageProfile
import org.json.JSONArray
import org.json.JSONObject

/** Optional per-transport counters. Only typed values are shared, never GL logs or device identifiers. */
data class GenerationSample(val displayHz: Double?, val targetFps: Int, val phase: FrameGenerationPhase,
                            val generated: Long, val preserved: Long, val missed: Long,
                            val timingSkips: Long = 0, val replaced: Long = 0,
                            val workloadReductions: Int = 0, val workP95Ms: Double? = null,
                            val sourceFps: Int? = null, val thermalStatus: Int? = null,
                            val late: Long? = null, val unavailable: Long? = null, val lateDuringPrepare: Long? = null,
                            val gpuQueued: Long? = null, val gpuDrawn: Long? = null,
                            val gpuDiscarded: Long? = null, val syncFailures: Long? = null,
                            val originalSubmitP95Ms: Double? = null, val workloadRecoveries: Int? = null) {
    internal fun json() = JSONObject().put("displayHz", displayHz.validMetric()).put("targetFps", targetFps)
        .put("phase", phase.name).put("generated", generated).put("preserved", preserved).put("missed", missed)
        .put("timingSkips", timingSkips).put("replaced", replaced)
        .put("workloadReductions", workloadReductions).put("workP95Ms", workP95Ms.validMetric())
        .put("sourceFps", sourceFps).put("thermalStatus", thermalStatus)
        .put("originalSubmitP95Ms", originalSubmitP95Ms.validMetric()).put("workloadRecoveries", workloadRecoveries)
        .put("gpuQueued", gpuQueued).put("gpuDrawn", gpuDrawn)
        .put("gpuDiscarded", gpuDiscarded).put("syncFailures", syncFailures)
        .put("late", late).put("unavailable", unavailable).put("lateDuringPrepare", lateDuringPrepare)

    companion object {
        internal fun read(value: JSONObject?): GenerationSample? {
            if (value == null) return null
            val phase = FrameGenerationPhase.entries.firstOrNull { it.name == value.optString("phase") } ?: return null
            val source = value.optInt("sourceFps").takeIf { it == 30 || it == 60 }
            val target = value.optInt("targetFps").takeIf { it in 60..120 || it == 30 && source == 30 } ?: return null
            fun counter(key: String) = value.optLong(key, -1L).takeIf { it >= 0L }
            return GenerationSample(value.number("displayHz"), target, phase,
                value.optLong("generated").coerceAtLeast(0), value.optLong("preserved").coerceAtLeast(0),
                value.optLong("missed").coerceAtLeast(0),
                value.optLong("timingSkips").coerceAtLeast(0), value.optLong("replaced").coerceAtLeast(0),
                value.optInt("workloadReductions").coerceAtLeast(0), value.number("workP95Ms"),
                source, value.optInt("thermalStatus", -1).takeIf { it in 0..6 },
                counter("late"), counter("unavailable"), counter("lateDuringPrepare"),
                counter("gpuQueued"), counter("gpuDrawn"), counter("gpuDiscarded"), counter("syncFailures"),
                value.number("originalSubmitP95Ms"), value.optInt("workloadRecoveries", -1).takeIf { it >= 0 })
        }
    }
}

/** Effective native renderer settings and the observed video Surface, without device identifiers. */
data class ImageFilterSample(val television: Boolean, val profile: ImageProfile, val intensity: Int,
                             val scaling: FsrMode, val simpleSharpness: Int, val labLevel: Int,
                             val width: Int, val height: Int, val reduced: Boolean, val fixed1080p: Boolean = false,
                             val economy: Boolean = false, val autoStrength: Int? = null,
                             val nativeSharpness: Int? = null) {
    internal fun json() = JSONObject().put("tv", television).put("profile", profile.name)
        .put("intensity", intensity).put("scaling", scaling.name).put("simpleSharpness", simpleSharpness)
        .put("labLevel", labLevel).put("surfaceWidth", width).put("surfaceHeight", height).put("reduced", reduced)
        .put("fixed1080p", fixed1080p).put("economy", economy).put("autoStrength", autoStrength)
        .put("nativeSharpness", nativeSharpness)

    companion object {
        internal fun read(value: JSONObject?): ImageFilterSample? {
            if (value == null) return null
            val profile = ImageProfile.entries.firstOrNull { it.name == value.optString("profile") } ?: return null
            val scaling = FsrMode.entries.firstOrNull { it.name == value.optString("scaling") } ?: return null
            val width = value.optInt("surfaceWidth").takeIf { it in 1..16384 } ?: return null
            val height = value.optInt("surfaceHeight").takeIf { it in 1..16384 } ?: return null
            return ImageFilterSample(value.optBoolean("tv"), profile, value.optInt("intensity").coerceIn(0,100),
                scaling, value.optInt("simpleSharpness").coerceIn(0,100), value.optInt("labLevel").coerceIn(0,3),
                width, height, value.optBoolean("reduced"), value.optBoolean("fixed1080p"),
                value.optBoolean("economy"), value.optInt("autoStrength", -1).takeIf { it in 0..100 },
                value.optInt("nativeSharpness", -1).takeIf { it in 0..100 })
        }
    }
}

data class HealthPoint(val ms: Long, val rtt: Double?, val loss: Double?, val bitrate: Double?,
                       val fps: Double?, val displayedFps: Double?, val jitter: Double? = null,
                       val buffer: Double? = null, val decode: Double? = null, val droppedPerSecond: Double? = null,
                       val receivedRate: Double? = null, val decodedRate: Double? = null,
                       val generation: GenerationSample? = null, val imageFilter: ImageFilterSample? = null) {
    internal fun json() = JSONObject().put("ms", ms).put("rttMs", rtt.validMetric()).put("lossPercent", loss.validMetric())
        .put("bitrateMbps", bitrate.validMetric()).put("decodedFps", fps.validMetric()).put("submittedFps", displayedFps.validMetric())
        .put("jitterMs", jitter.validMetric()).put("bufferMs", buffer.validMetric()).put("decodeMs", decode.validMetric())
        .put("droppedFramesPerSecond", droppedPerSecond.validMetric())
        .put("frameGeneration", generation?.json())
        .put("imageFilter", imageFilter?.json())
        .put("receivedRate", receivedRate.validMetric()).put("decodedRate", decodedRate.validMetric())
}

enum class HealthEventKind { DECODER_STALL, PRESENTATION_SLOW, NETWORK, WITH_VIDEO, WITHOUT_VIDEO, VIDEO_UNKNOWN, IMAGE_BACK, RECONNECT, RECONNECTED, INTERRUPTED, SESSION_ENDED }
data class HealthEvent(val ms: Long, val kind: HealthEventKind)

data class SessionHealth(val points: List<HealthPoint> = emptyList(), val events: List<HealthEvent> = emptyList()) {
    fun json() = JSONObject().put("samples", JSONArray(points.map { it.json() }))
        .put("events", JSONArray(events.map { JSONObject().put("ms", it.ms).put("kind", it.kind.name) }))

    companion object {
        internal const val MAX_POINTS = 240
        internal const val MAX_EVENTS = 48

        internal fun read(value: JSONObject?): SessionHealth {
            fun <T> readList(name: String, max: Int, decode: (JSONObject) -> T?): List<T> {
                val list = value?.optJSONArray(name) ?: return emptyList()
                return (maxOf(0, list.length() - max) until list.length()).mapNotNull {
                    list.optJSONObject(it)?.let(decode)
                }
            }
            return SessionHealth(readList("samples", MAX_POINTS) { p ->
                val ms = p.optLong("ms", -1)
                if (ms < 0) null else HealthPoint(ms, p.number("rttMs"), p.number("lossPercent"),
                    p.number("bitrateMbps"), p.number("decodedFps"), p.number("submittedFps"), p.number("jitterMs"),
                    p.number("bufferMs"), p.number("decodeMs"), p.number("droppedFramesPerSecond"),
                    p.number("receivedRate"), p.number("decodedRate"), GenerationSample.read(p.optJSONObject("frameGeneration")),
                    ImageFilterSample.read(p.optJSONObject("imageFilter")))
            }, readList("events", MAX_EVENTS) { e ->
                val ms = e.optLong("ms", -1)
                HealthEventKind.entries.firstOrNull { it.name == e.optString("kind") }
                    ?.takeIf { ms >= 0 }?.let { HealthEvent(ms, it) }
            })
        }
    }
}

private fun Double?.validMetric() = this?.takeIf { it.isFinite() && it >= 0 }
private fun JSONObject.number(key: String) = optDouble(key).validMetric()

internal class SessionHealthRecorder {
    private val points = ArrayDeque<HealthPoint>()
    private val events = ArrayDeque<HealthEvent>()
    private var lastAt: Long? = null
    private var lastToken: Long? = null
    private var networkWarning = false
    private var imageStopped = false
    private var videoIssue: HealthEventKind? = null

    fun resetObservation() {
        lastAt = null
        lastToken = null
        imageStopped = false
        videoIssue = null
        networkWarning = false
    }

    fun sample(ms: Long, m: StreamMetrics, submitted: Long?, generation: GenerationSample? = null,
               imageFilter: ImageFilterSample? = null) {
        val previous = lastAt
        val token = lastToken
        val delta = previous?.let { ms - it }
        if (delta != null && delta < 1800) return
        val displayed = if (submitted != null && token != null && submitted >= token && delta != null && delta <= 10_000)
            (submitted - token) * 1000.0 / delta else null
        val dropped = m.intervalSeconds?.takeIf { it.isFinite() && it > 0 }?.let { seconds ->
            m.droppedFrames?.div(seconds)
        }
        lastAt = ms
        lastToken = submitted
        if (points.size == SessionHealth.MAX_POINTS) points.removeFirst()
        val interval = m.intervalSeconds?.takeIf { it.isFinite() && it in 0.25..10.0 }
        val received = interval?.let { m.receivedFrames?.div(it) }
        val decoded = interval?.let { m.decodedFrames?.div(it) }
        points.addLast(HealthPoint(ms, m.rttMs, m.packetLossPercent, m.bitrateMbps, m.fps, displayed,
            m.jitterMs, m.jitterBufferMs, m.decodeMs, dropped, received, decoded, generation, imageFilter))
        val issue = when {
            received != null && received >= 10 && decoded == 0.0 -> HealthEventKind.DECODER_STALL
            decoded != null && decoded >= 20 && displayed != null && displayed < decoded * 0.4 ->
                HealthEventKind.PRESENTATION_SLOW
            else -> null
        }
        if (issue != null && issue != videoIssue) event(ms, issue)
        videoIssue = issue

        val impaired = (m.rttMs ?: 0.0) >= 100 || (m.packetLossPercent ?: 0.0) >= 2
        if (impaired && !networkWarning) event(ms, HealthEventKind.NETWORK)
        networkWarning = impaired
    }

    fun observe(ms: Long, stalled: Boolean, receiving: Boolean?) {
        if (stalled && !imageStopped) event(ms, when (receiving) {
            true -> HealthEventKind.WITH_VIDEO
            false -> HealthEventKind.WITHOUT_VIDEO
            null -> HealthEventKind.VIDEO_UNKNOWN
        })
        if (!stalled && imageStopped) event(ms, HealthEventKind.IMAGE_BACK)
        imageStopped = stalled
    }

    fun event(ms: Long, kind: HealthEventKind) {
        if (events.size == SessionHealth.MAX_EVENTS) events.removeFirst()
        events.addLast(HealthEvent(ms, kind))
    }

    fun snapshot() = SessionHealth(points.toList(), events.toList())
}
