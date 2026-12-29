package com.xcloud.tclnative.diagnostics

import com.xcloud.tclnative.webrtc.StreamMetrics
import com.xcloud.tclnative.webrtc.VideoRepairStats
import com.xcloud.tclnative.webrtc.VideoBitrateStats
import com.xcloud.tclnative.renderer.FrameGenerationPhase
import com.xcloud.tclnative.settings.FsrMode
import com.xcloud.tclnative.settings.ImageProfile
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.FsrUpscaler

/** Optional per-transport counters. Only typed values are shared, never GL logs or device identifiers. */
data class GenerationSample(val displayHz: Double?, val targetFps: Int, val phase: FrameGenerationPhase,
                            val generated: Long, val preserved: Long, val missed: Long,
                            val timingSkips: Long = 0, val replaced: Long = 0,
                            val workloadReductions: Int = 0, val workP95Ms: Double? = null,
                            val sourceFps: Int? = null, val thermalStatus: Int? = null,
                            val late: Long? = null, val unavailable: Long? = null, val lateDuringPrepare: Long? = null,
                            val gpuQueued: Long? = null, val gpuDrawn: Long? = null,
                            val gpuDiscarded: Long? = null, val syncFailures: Long? = null,
                            val originalSubmitP95Ms: Double? = null, val workloadRecoveries: Int? = null,
                            val originals: Long? = null, val duplicates: Long? = null,
                            val idleSkips: Long? = null, val overloadSkips: Long? = null,
                            val thermalSearch: Boolean? = null, val fastSearch: Boolean? = null,
                            val inputFrames: Long? = null, val queueP95Ms: Double? = null,
                            // Discards are a subset of skips: synthesis had already finished.
                            val backlogSkips: Long? = null, val backlogDiscards: Long? = null) {
    internal fun json() = JSONObject().put("displayHz", displayHz.validMetric()).put("targetFps", targetFps)
        .put("phase", phase.name).put("generated", generated).put("preserved", preserved).put("missed", missed)
        .put("timingSkips", timingSkips).put("replaced", replaced)
        .put("workloadReductions", workloadReductions).put("workP95Ms", workP95Ms.validMetric())
        .put("sourceFps", sourceFps).put("thermalStatus", thermalStatus)
        .put("originalSubmitP95Ms", originalSubmitP95Ms.validMetric()).put("workloadRecoveries", workloadRecoveries)
        .put("gpuQueued", gpuQueued).put("gpuDrawn", gpuDrawn)
        .put("gpuDiscarded", gpuDiscarded).put("syncFailures", syncFailures)
        .put("late", late).put("unavailable", unavailable).put("lateDuringPrepare", lateDuringPrepare)
        .put("originals", originals).put("duplicates", duplicates)
        .put("idleSkips", idleSkips).put("overloadSkips", overloadSkips)
        .put("thermalSearch", thermalSearch).put("fastSearch", fastSearch)
        .put("inputFrames", inputFrames).put("queueP95Ms", queueP95Ms.validMetric())
        .put("backlogSkips", backlogSkips).put("backlogDiscards", backlogDiscards)

    companion object {
        internal fun read(value: JSONObject?): GenerationSample? {
            if (value == null) return null
            val phase = FrameGenerationPhase.entries.firstOrNull { it.name == value.optString("phase") } ?: return null
            val source = value.optInt("sourceFps").takeIf { it == 30 || it == 60 }
            val target = value.optInt("targetFps").takeIf { it in 60..120 || source == 30 && (it == 30 || it == 45) } ?: return null
            fun counter(key: String) = value.optLong(key, -1L).takeIf { it >= 0L }
            return GenerationSample(value.number("displayHz"), target, phase,
                value.optLong("generated").coerceAtLeast(0), value.optLong("preserved").coerceAtLeast(0),
                value.optLong("missed").coerceAtLeast(0),
                value.optLong("timingSkips").coerceAtLeast(0), value.optLong("replaced").coerceAtLeast(0),
                value.optInt("workloadReductions").coerceAtLeast(0), value.number("workP95Ms"),
                source, value.optInt("thermalStatus", -1).takeIf { it in 0..6 },
                counter("late"), counter("unavailable"), counter("lateDuringPrepare"),
                counter("gpuQueued"), counter("gpuDrawn"), counter("gpuDiscarded"), counter("syncFailures"),
                value.number("originalSubmitP95Ms"), value.optInt("workloadRecoveries", -1).takeIf { it >= 0 },
                counter("originals"), counter("duplicates"), counter("idleSkips"), counter("overloadSkips"),
                value.opt("thermalSearch") as? Boolean, value.opt("fastSearch") as? Boolean,
                counter("inputFrames"), value.number("queueP95Ms"), counter("backlogSkips"), counter("backlogDiscards"))
        }
    }
}

/** Intermediate texture actually composited by EGL, distinct from the video Surface. */
data class LabStageSample(val width: Int, val height: Int, val scale: Float, val restoration: Int, val neural: Boolean) {
    internal fun json() = JSONObject().put("width", width).put("height", height).put("scale", scale)
        .put("restoration", restoration).put("neural", neural)

    companion object {
        internal fun read(value: JSONObject?): LabStageSample? {
            if (value == null) return null
            val width = value.optInt("width").takeIf { it in 1..16384 } ?: return null
            val height = value.optInt("height").takeIf { it in 1..16384 } ?: return null
            val scale = value.optDouble("scale").takeIf { it in 1.0..2.0 } ?: return null
            val strength = value.optInt("restoration", -1).takeIf { it in 0..100 } ?: return null
            val neural = value.opt("neural") as? Boolean ?: return null
            return LabStageSample(width, height, scale.toFloat(), strength, neural)
        }
    }
}

/** Effective native renderer settings and the observed video Surface, without device identifiers. */
data class ImageFilterSample(val television: Boolean, val profile: ImageProfile, val intensity: Int,
                             val scaling: FsrMode, val simpleSharpness: Int, val labLevel: Int,
                             val width: Int, val height: Int, val reduced: Boolean, val fixed1080p: Boolean = false,
                             val economy: Boolean = false, val autoStrength: Int? = null,
                             val nativeSharpness: Int? = null, val labStage: LabStageSample? = null,
                             val requested: ImageRequest? = null, val fsrStage: FsrUpscaler.Stage? = null,
                             val sourceWidth: Int? = null, val sourceHeight: Int? = null,
                             val inlineLab: Int = 0) {
    internal fun json() = JSONObject().put("tv", television).put("profile", profile.name)
        .put("intensity", intensity).put("scaling", scaling.name).put("simpleSharpness", simpleSharpness)
        .put("labLevel", labLevel).put("inlineLab", inlineLab).put("surfaceWidth", width).put("surfaceHeight", height).put("reduced", reduced)
        .put("fixed1080p", fixed1080p).put("economy", economy).put("autoStrength", autoStrength)
        .put("nativeSharpness", nativeSharpness).put("labStage", labStage?.json())
        .put("requested",requested?.json()).put("fsrStage",fsrStage?.name)
        .put("sourceWidth",sourceWidth).put("sourceHeight",sourceHeight)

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
                value.optInt("nativeSharpness", -1).takeIf { it in 0..100 },
                LabStageSample.read(value.optJSONObject("labStage")),
                ImageRequest.read(value.optJSONObject("requested")),
                FsrUpscaler.Stage.values().firstOrNull { it.name == value.optString("fsrStage") },
                value.optInt("sourceWidth").takeIf { it in 1..16384 },
                value.optInt("sourceHeight").takeIf { it in 1..16384 },
                value.optInt("inlineLab").coerceIn(0,100))
        }
    }
}

/** Only active routes. Never copy arbitrary decoder diagnostics into the portable report. */
enum class PresentationRoute { EGL, DIRECT, DIRECT_SYNC, DIRECT_ASYNC, DIRECT_SYNC_FALLBACK }

data class HealthPoint(val ms: Long, val rtt: Double?, val loss: Double?, val bitrate: Double?,
                       val fps: Double?, val displayedFps: Double?, val jitter: Double? = null,
                       val buffer: Double? = null, val decode: Double? = null, val droppedPerSecond: Double? = null,
                       val receivedRate: Double? = null, val decodedRate: Double? = null,
                       val generation: GenerationSample? = null, val imageFilter: ImageFilterSample? = null,
                       val renderer: PresentationRoute? = null, val cpuMsPerSecond: Double? = null,
                       val inputSchedulerMaxMs: Double? = null, val thermalStatus: Int? = null,
                       val h264Qp: Double? = null, val segment: Int? = null,
                       val repair: VideoRepairStats? = null, val videoBitrate: VideoBitrateStats? = null) {
    internal fun json() = JSONObject().put("ms", ms).put("rttMs", rtt.validMetric()).put("lossPercent", loss.validMetric())
        .put("bitrateMbps", bitrate.validMetric()).put("decodedFps", fps.validMetric()).put("submittedFps", displayedFps.validMetric())
        .put("jitterMs", jitter.validMetric()).put("bufferMs", buffer.validMetric()).put("decodeMs", decode.validMetric())
        .put("droppedFramesPerSecond", droppedPerSecond.validMetric())
        .put("frameGeneration", generation?.json())
        .put("imageFilter", imageFilter?.json())
        .put("receivedRate", receivedRate.validMetric()).put("decodedRate", decodedRate.validMetric())
        .put("renderer", renderer?.name).put("cpuMsPerSecond", cpuMsPerSecond.validMetric())
        .put("inputSchedulerMaxMs", inputSchedulerMaxMs.validMetric()).put("thermalStatus", thermalStatus)
        .put("h264Qp", h264Qp.validMetric()).put("segment", segment).put("videoRepair", repair?.json())
        .put("videoBitrate", videoBitrate?.json())
}

enum class HealthEventKind { DECODER_STALL, PRESENTATION_SLOW, NETWORK, WITH_VIDEO, WITHOUT_VIDEO, VIDEO_UNKNOWN, IMAGE_BACK, RECONNECT, RECONNECTED, INTERRUPTED, SESSION_ENDED }
data class HealthEvent(val ms: Long, val kind: HealthEventKind)

data class SessionHealth(val points: List<HealthPoint> = emptyList(), val events: List<HealthEvent> = emptyList(),
                         val sampleStride: Int = 1, val profileChanges: List<ImageProfileChange> = emptyList(),
                         val imageMinutes: List<ImageMinute> = emptyList(),
                         val directMinutes: List<DirectMinute> = emptyList(),
                         val nativeLatency: NativeLatencyReport? = null) {
    fun json() = JSONObject().put("samples", JSONArray(points.map { it.json() }))
        .put("sampleStride", sampleStride)
        .put("profileChanges", JSONArray(profileChanges.map { it.json() }))
        .apply {
            nativeLatency?.let { put("nativeLatency", it.json()) }
            if (directMinutes.isNotEmpty()) {
                put("directMinutes", JSONArray(directMinutes.map { it.json() }))
                put("directMeasurement", "SURFACE_SUBMISSION_AND_CODEC_RENDER_CALLBACK")
                put("physicalPresentation", "UNAVAILABLE")
            }
            if (imageMinutes.isNotEmpty()) {
                put("imageMinutes", JSONArray(imageMinutes.map { it.json() }))
                put("imageGapUpperBoundsMs", JSONArray(ImageMinute.boundsMs))
                put("imageMeasurement", "EGL_SUBMISSION")
                put("physicalPresentation", "UNAVAILABLE")
            }
        }
        .put("events", JSONArray(events.map { JSONObject().put("ms", it.ms).put("kind", it.kind.name) }))

    companion object {
        internal const val MAX_POINTS = 240
        internal const val MAX_EVENTS = 48
        internal const val MAX_PROFILE_CHANGES = 96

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
                    ImageFilterSample.read(p.optJSONObject("imageFilter")),
                    PresentationRoute.entries.firstOrNull { it.name == p.optString("renderer") },
                    p.number("cpuMsPerSecond"), p.number("inputSchedulerMaxMs"),
                    p.optInt("thermalStatus", -1).takeIf { it in 0..6 }, p.number("h264Qp")?.takeIf { it <= 51 },
                    p.optInt("segment", -1).takeIf { it >= 0 }, VideoRepairStats.read(p.optJSONObject("videoRepair")),
                    VideoBitrateStats.read(p.optJSONObject("videoBitrate")))
            }, readList("events", MAX_EVENTS) { e ->
                val ms = e.optLong("ms", -1)
                HealthEventKind.entries.firstOrNull { it.name == e.optString("kind") }
                    ?.takeIf { ms >= 0 }?.let { HealthEvent(ms, it) }
            }, value?.optInt("sampleStride", 1)?.takeIf { it > 0 && it.countOneBits() == 1 } ?: 1,
                readList("profileChanges", MAX_PROFILE_CHANGES, ImageProfileChange::read),
                readList("imageMinutes", ImageMinute.LIMIT, ImageMinute::read),
                readList("directMinutes", DirectMinute.LIMIT, DirectMinute::read),
                NativeLatencyReport.read(value?.optJSONObject("nativeLatency")))
        }
    }
}

private fun Double?.validMetric() = this?.takeIf { it.isFinite() && it >= 0 }
private fun JSONObject.number(key: String) = optDouble(key).validMetric()

internal class SessionHealthRecorder {
    private val points = ArrayList<HealthPoint>(SessionHealth.MAX_POINTS)
    private var stride = 1
    private var observations = 0L
    private var latest: HealthPoint? = null
    private var segment = 0
    private val events = ArrayDeque<HealthEvent>()
    private val profileChanges = ArrayDeque<ImageProfileChange>()

    // Edits use their own bounded history. Graph thinning must not erase brief selections.
    fun requestImage(ms: Long, request: ImageRequest) {
        if (profileChanges.lastOrNull()?.requested == request) return
        if (profileChanges.size == SessionHealth.MAX_PROFILE_CHANGES) profileChanges.removeFirst()
        profileChanges.addLast(ImageProfileChange(ms, request))
    }

    fun confirmImage(sample: ImageFilterSample) {
        val last = profileChanges.lastOrNull() ?: return
        if (last.applied == null && last.requested == sample.requested) {
            profileChanges[profileChanges.lastIndex] = last.copy(applied = sample)
        }
    }
    private var lastAt: Long? = null
    private var lastToken: Long? = null
    private var networkWarning = false
    private var imageStopped = false
    private var videoIssue: HealthEventKind? = null

    fun resetObservation() {
        segment++
        lastAt = null
        lastToken = null
        imageStopped = false
        videoIssue = null
        networkWarning = false
    }

    fun sample(ms: Long, m: StreamMetrics, submitted: Long?, generation: GenerationSample? = null,
               imageFilter: ImageFilterSample? = null, inputSchedulerMaxMs: Double? = null,
               thermalStatus: Int? = null) {
        if (imageFilter != null) confirmImage(imageFilter)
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
        if (delta != null && delta > 10_000) segment++
        val interval = m.intervalSeconds?.takeIf { it.isFinite() && it in 0.25..10.0 }
        val received = interval?.let { m.receivedFrames?.div(it) }
        val decoded = interval?.let { m.decodedFrames?.div(it) }
        // Keep both ends of long sessions without changing cadence, event detection or full-session aggregates.
        val point = HealthPoint(ms, m.rttMs, m.packetLossPercent, m.bitrateMbps, m.fps, displayed,
            m.jitterMs, m.jitterBufferMs, m.decodeMs, dropped, received, decoded, generation, imageFilter,
            PresentationRoute.entries.firstOrNull { it.name == m.rendererRoute },
            m.processCpuMsPerSecond.validMetric(), inputSchedulerMaxMs.validMetric(),
            thermalStatus?.takeIf { it in 0..6 }, m.h264Qp.validMetric()?.takeIf { it <= 51 }, segment, m.repair, m.videoBitrate)
        latest = point
        if (observations++ % stride == 0L) {
            if (points.size == SessionHealth.MAX_POINTS) {
                for (i in 0 until points.size / 2) points[i] = points[2 * i]
                points.subList(points.size / 2, points.size).clear()
                stride *= 2
            }
            points.add(point)
        }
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

    fun snapshot(): SessionHealth {
        val retained = points.toMutableList()
        latest?.takeIf { it !== retained.lastOrNull() }?.let {
            if (retained.size == SessionHealth.MAX_POINTS) retained.removeAt(retained.lastIndex)
            retained.add(it)
        }
        return SessionHealth(retained, events.toList(), stride, profileChanges.toList())
    }
}
