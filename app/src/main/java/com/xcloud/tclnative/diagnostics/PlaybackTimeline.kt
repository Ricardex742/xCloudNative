package com.xcloud.tclnative.diagnostics

import com.xcloud.tclnative.settings.VideoCodecMode
import com.xcloud.tclnative.settings.VideoMode
import com.xcloud.tclnative.webrtc.StreamResolution
import org.json.JSONArray
import org.json.JSONObject

enum class PlaybackOrigin { CATALOG, SHORTCUT, REMOTE_PLAY }
enum class PlaybackStage(internal val completedMilestone: Boolean = true) {
    RENDERER_READY, PLAY_REQUEST(false), ALLOCATION_CREATED, QUEUE_CONFIRMED, CONNECT_CONFIRMED, PROVISIONED,
    OFFER_POSTED, ANSWER_APPLIED, TRANSPORT_READY, FIRST_TRACK_FRAME, FIRST_EGL_SUBMISSION, FIRST_DIRECT_SUBMISSION,
    SESSION_STATE_DNS_RETRY(false), SESSION_STATE_DNS_RECOVERED(false)
}

internal fun Map<PlaybackStage, Long>.lastCompletedStage(atMs: Long = Long.MAX_VALUE): PlaybackStage? = entries
    .filter { it.key.completedMilestone && it.value <= atMs }
    .maxWithOrNull(compareBy({ it.value }, { it.key.ordinal }))?.key

/** One monotonic clock for each local playback attempt. Only the initial and latest transports are retained. */
class PlaybackTimeline internal constructor(
    private val generation: Int,
    private val origin: PlaybackOrigin,
    private val clockMs: () -> Long
) {
    enum class Codec {
        H264, H265, VP8, VP9, AV1;

        companion object {
            fun observed(label: String?): Codec? {
                val family = label?.substringBefore(' ')?.substringBefore('/') ?: return null
                return entries.firstOrNull { it.name.equals(family, ignoreCase = true) }
            }
        }
    }

    enum class IncidentKind { INTERRUPTION, FAILURE }
    enum class CleanupStage { TRACK, RENDERER, RTC, ALLOCATION }

    data class Incident(val kind: IncidentKind, val atMs: Long, val lastStage: PlaybackStage?, val failure: SessionFailure) {
        internal fun json(includeLocalFailureDetails: Boolean) = JSONObject().put("kind", kind.name).put("at", atMs)
            .put("lastStage", lastStage?.name)
            .put("failure", if (includeLocalFailureDetails) failure.json() else failure.shareableJson())
    }

    data class Cleanup(val stage: CleanupStage, val durationMs: Long, val failed: Boolean) {
        fun json() = JSONObject().put("stage", stage.name).put("duration", durationMs).put("failed", failed)
    }

    data class FilterPreparation(val programs: Int, val failures: Int, val durationMicros: Long) {
        internal fun json() = JSONObject().put("programs", programs).put("failures", failures)
            .put("durationMicros", durationMicros)
    }

    /** Capabilities and profile at launch, separate from values observed on each transport. */
    data class StartupConfiguration(
        val androidApi: Int,
        val television: Boolean,
        val directTouch: Boolean,
        val fixedNetworkOnly: Boolean,
        val resolution: StreamResolution,
        val codec: VideoCodecMode,
        val videoMode: VideoMode,
        val presentationTargetFps: Int
    ) {
        internal fun json() = JSONObject().put("androidApi", androidApi).put("television", television)
            .put("directTouch", directTouch).put("fixedNetworkOnly", fixedNetworkOnly)
            .put("requestedResolution", resolution.name).put("requestedCodec", codec.name)
            .put("videoMode", videoMode.name).put("presentationTargetFps", presentationTargetFps)

        internal companion object {
            fun read(json: JSONObject?): StartupConfiguration? {
                if (json == null) return null
                val api = json.optInt("androidApi").takeIf { it > 0 } ?: return null
                val television = json.opt("television") as? Boolean ?: return null
                val directTouch = json.opt("directTouch") as? Boolean ?: return null
                val fixedNetworkOnly = json.opt("fixedNetworkOnly") as? Boolean ?: return null
                val resolution = StreamResolution.entries.firstOrNull { it.name == json.optString("requestedResolution") } ?: return null
                val codec = VideoCodecMode.entries.firstOrNull { it.name == json.optString("requestedCodec") } ?: return null
                val videoMode = VideoMode.entries.firstOrNull { it.name == json.optString("videoMode") } ?: return null
                val fps = json.optInt("presentationTargetFps").takeIf { it in 1..250 } ?: return null
                return StartupConfiguration(api, television, directTouch, fixedNetworkOnly, resolution, codec, videoMode, fps)
            }
        }
    }

    data class Transport(
        val epoch: Int,
        val startedAtMs: Long,
        val stages: Map<PlaybackStage, Long>,
        val codec: Codec?,
        val width: Int?,
        val height: Int?,
        val incidents: List<Incident> = emptyList(),
        val cleanup: List<Cleanup> = emptyList(),
        val filterPreparation: FilterPreparation? = null
    )

    data class Snapshot(
        val generation: Int,
        val origin: PlaybackOrigin,
        val transports: List<Transport>,
        val cleanup: List<Cleanup> = emptyList(),
        val startupConfiguration: StartupConfiguration? = null
    ) {
        fun json(): JSONObject = json(includeLocalFailureDetails = true)

        internal fun shareableJson(): JSONObject = json(includeLocalFailureDetails = false)

        private fun json(includeLocalFailureDetails: Boolean): JSONObject = JSONObject()
            .put("schema", 1).put("clock", "elapsedRealtime").put("unit", "ms")
            .put("generation", generation).put("origin", origin.name)
            .put("startupConfiguration", startupConfiguration?.json())
            .put("cleanup", JSONArray(cleanup.map(Cleanup::json)))
            .put("transports", JSONArray().apply {
                transports.forEach { transport ->
                    put(JSONObject().put("epoch", transport.epoch).put("startedAt", transport.startedAtMs)
                        .put("stages", JSONObject().apply {
                            transport.stages.forEach { (stage, time) -> put(stage.name, time) }
                        }).put("codec", transport.codec?.name).put("width", transport.width).put("height", transport.height)
                        .put("incidents", JSONArray(transport.incidents.map { it.json(includeLocalFailureDetails) }))
                        .put("cleanup", JSONArray(transport.cleanup.map(Cleanup::json)))
                        .put("filterPreparation", transport.filterPreparation?.json()))
                }
            })

        fun text(): String = buildString {
            append("PLAYBACK/").append(origin.name).append(" #").append(generation).append(" • elapsedRealtime (ms)")
            transports.forEach { transport ->
                append("\nTRANSPORT/").append(transport.epoch).append(" +").append(transport.startedAtMs)
                append(" • ").append(transport.codec?.name ?: "n/d")
                if (transport.width != null && transport.height != null)
                    append(' ').append(transport.width).append('×').append(transport.height)
                transport.stages.entries.sortedBy { it.value }.forEach { (stage, time) ->
                    append("\n").append(stage.name).append(" +").append(time)
                }
                transport.filterPreparation?.let {
                    append("\nFILTER_PREPARATION ").append(it.durationMicros).append("us")
                        .append(" programs=").append(it.programs).append(" failures=").append(it.failures)
                }
                transport.incidents.forEach { entry ->
                    append("\n").append(entry.kind.name).append(" +").append(entry.atMs).append(' ')
                        .append(entry.failure.code)
                    entry.lastStage?.let { append(" after ").append(it.name) }
                }
                appendCleanup("TRANSPORT_CLEANUP", transport.cleanup)
            }
            appendCleanup("SESSION_CLEANUP", cleanup)
        }

        private fun StringBuilder.appendCleanup(label: String, steps: List<Cleanup>) {
            if (steps.isEmpty()) return
            append('\n').append(label)
            steps.forEach {
                append(' ').append(it.stage.name).append('=').append(it.durationMs).append("ms")
                if (it.failed) append("/FAILED")
            }
        }
    }

    private class Recording(val epoch: Int, val startedAtMs: Long) {
        val stages = LinkedHashMap<PlaybackStage, Long>()
        var codec: Codec? = null
        var width: Int? = null
        var height: Int? = null
        val incidents = linkedMapOf<IncidentKind, Incident>()
        var cleanup = emptyList<Cleanup>()
        var filterCompiles: MutableList<FilterCompile>? = null
        var firstSubmissionNs: Long? = null

        fun snapshot(): Transport {
            val compiles = filterCompiles?.filter { firstSubmissionNs?.let { cutoff -> it.finishedNs <= cutoff } ?: true }
            val preparation = compiles?.takeIf { it.isNotEmpty() || firstSubmissionNs != null }?.let {
                FilterPreparation(it.size, it.count { compile -> !compile.succeeded },
                    it.sumOf { compile -> compile.durationNs } / 1_000)
            }
            return Transport(epoch, startedAtMs, stages.toMap(), codec, width, height, incidents.values.toList(), cleanup, preparation)
        }
    }

    private data class FilterCompile(val finishedNs: Long, val durationNs: Long, val succeeded: Boolean)

    private val start = clockMs()
    private val initial = Recording(0, 0)
    private val reconnects = ArrayDeque<Recording>(RECENT_TRANSPORTS)
    private var current = initial
    private var sessionCleanup = emptyList<Cleanup>()
    private var startupConfiguration: StartupConfiguration? = null

    @Synchronized
    internal fun configureStartup(value: StartupConfiguration) {
        if (startupConfiguration == null) startupConfiguration = value
    }

    @Synchronized fun beginReconnect(epoch: Int) {
        if (epoch <= current.epoch) return
        val elapsed = (clockMs() - start).coerceAtLeast(current.startedAtMs)
        if (reconnects.size == RECENT_TRANSPORTS) reconnects.removeFirst()
        current = Recording(epoch, elapsed)
        reconnects.addLast(current)
    }

    @Synchronized fun mark(epoch: Int, stage: PlaybackStage, atMs: Long = clockMs()) {
        if (epoch != current.epoch) return
        val elapsed = atMs - start
        if (elapsed >= current.startedAtMs) current.stages.putIfAbsent(stage, elapsed)
    }

    @Synchronized
    internal fun enableFilterTiming() {
        if (current === initial && initial.filterCompiles == null) initial.filterCompiles = mutableListOf()
    }

    @Synchronized
    internal fun recordFilterCompile(startedNs: Long, finishedNs: Long, succeeded: Boolean) {
        val compiles = initial.filterCompiles ?: return
        if (current !== initial || initial.firstSubmissionNs != null || compiles.size >= MAX_FILTER_PROGRAMS ||
            startedNs / 1_000_000 < start || finishedNs < startedNs) return
        compiles.add(FilterCompile(finishedNs, finishedNs - startedNs, succeeded))
    }

    @Synchronized
    internal fun markFirstSubmission(epoch: Int, atNs: Long, direct: Boolean = false) {
        if (current.epoch != epoch || current.firstSubmissionNs != null) return
        val stage = if (direct) PlaybackStage.FIRST_DIRECT_SUBMISSION else PlaybackStage.FIRST_EGL_SUBMISSION
        mark(epoch, stage, atNs / 1_000_000)
        if (stage in current.stages) current.firstSubmissionNs = atNs
    }

    @Synchronized fun observe(epoch: Int, codec: String?, width: Int?, height: Int?) {
        if (epoch != current.epoch) return
        Codec.observed(codec)?.let { current.codec = it }
        if (validDimension(width) != null && validDimension(height) != null) {
            current.width = width
            current.height = height
        }
    }

    @Synchronized
    internal fun recordIssue(epoch: Int?, kind: IncidentKind, failure: SessionFailure): Boolean {
        if (epoch != null && epoch != current.epoch) return false
        if (kind !in current.incidents) {
            val elapsed = (clockMs() - start).coerceAtLeast(current.startedAtMs)
            val lastStage = current.stages.lastCompletedStage(elapsed)
            current.incidents[kind] = Incident(kind, elapsed, lastStage, failure)
        }
        return true
    }

    @Synchronized
    internal fun recordCleanup(epoch: Int?, steps: List<Cleanup>) {
        val bounded = steps.distinctBy { it.stage }.take(CleanupStage.entries.size)
        if (epoch == null) {
            sessionCleanup = bounded
        } else {
            val transport = if (epoch == 0) initial else reconnects.firstOrNull { it.epoch == epoch }
            transport?.cleanup = bounded
        }
    }

    @Synchronized fun snapshot() = Snapshot(
        generation, origin, listOf(initial.snapshot()) + reconnects.map { it.snapshot() }, sessionCleanup, startupConfiguration
    )

    companion object {
        internal const val MAX_JSON_CHARS = 16_384
        private const val RECENT_TRANSPORTS = 3
        private const val MAX_FILTER_PROGRAMS = 64

        private fun readFilterPreparation(item: JSONObject?): FilterPreparation? {
            if (item == null) return null
            val programs = item.optInt("programs", -1).takeIf { it in 0..MAX_FILTER_PROGRAMS } ?: return null
            val failures = item.optInt("failures", -1).takeIf { it in 0..programs } ?: return null
            val duration = item.optLong("durationMicros", -1).takeIf { it >= 0 && (programs != 0 || it == 0L) } ?: return null
            return FilterPreparation(programs, failures, duration)
        }

        private fun readCleanup(array: JSONArray?): List<Cleanup> {
            if (array == null || array.length() > CleanupStage.entries.size) return emptyList()
            return (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val stage = CleanupStage.entries.firstOrNull { it.name == item.optString("stage") } ?: return@mapNotNull null
                val duration = item.optLong("duration", -1).takeIf { it >= 0 } ?: return@mapNotNull null
                if (item.opt("failed") !is Boolean) return@mapNotNull null
                Cleanup(stage, duration, item.optBoolean("failed"))
            }.distinctBy { it.stage }
        }

        private fun readIncidents(array: JSONArray?, started: Long): List<Incident> {
            if (array == null || array.length() > IncidentKind.entries.size) return emptyList()
            return (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val kind = IncidentKind.entries.firstOrNull { it.name == item.optString("kind") } ?: return@mapNotNull null
                val at = item.optLong("at", -1).takeIf { it >= started } ?: return@mapNotNull null
                val stage = PlaybackStage.entries.firstOrNull { it.name == item.optString("lastStage") }
                val failure = SessionFailure.read(item.optJSONObject("failure")) ?: return@mapNotNull null
                Incident(kind, at, stage, failure)
            }.distinctBy { it.kind }
        }
        private fun validDimension(value: Int?) = value?.takeIf { it in 1..16_384 }

        fun read(json: JSONObject?): Snapshot? {
            if (json == null || json.optInt("schema") != 1) return null
            val generation = json.optInt("generation", -1).takeIf { it >= 0 } ?: return null
            val origin = PlaybackOrigin.entries.firstOrNull { it.name == json.optString("origin") } ?: return null
            val data = json.optJSONArray("transports") ?: return null
            if (data.length() !in 1..(RECENT_TRANSPORTS + 1)) return null
            val transports = (0 until data.length()).mapNotNull { index ->
                val item = data.optJSONObject(index) ?: return@mapNotNull null
                val epoch = item.optInt("epoch", -1).takeIf { it >= 0 } ?: return@mapNotNull null
                val started = item.optLong("startedAt", -1).takeIf { it >= 0 } ?: return@mapNotNull null
                val stages = item.optJSONObject("stages")
                val marks = PlaybackStage.entries.mapNotNull { stage ->
                    stages?.optLong(stage.name, -1)?.takeIf { it >= started }?.let { stage to it }
                }.toMap()
                Transport(epoch, started, marks, Codec.entries.firstOrNull { it.name == item.optString("codec") },
                    validDimension(item.optInt("width")), validDimension(item.optInt("height")),
                    readIncidents(item.optJSONArray("incidents"), started), readCleanup(item.optJSONArray("cleanup")),
                    if (epoch == 0) readFilterPreparation(item.optJSONObject("filterPreparation")) else null)
            }
            return Snapshot(generation, origin, transports, readCleanup(json.optJSONArray("cleanup")),
                StartupConfiguration.read(json.optJSONObject("startupConfiguration"))).takeIf { transports.firstOrNull()?.epoch == 0 }
        }
    }
}
