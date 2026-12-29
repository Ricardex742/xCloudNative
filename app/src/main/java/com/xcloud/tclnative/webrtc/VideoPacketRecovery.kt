package com.xcloud.tclnative.webrtc

import org.json.JSONObject

/** Only interval counts are exported. A NACK can cover many sequence numbers.
 * Corrections to signed RTP loss are not proof of a successful retransmission. */
data class VideoRepairStats(
    val nacks: Long?, val retransmitted: Long?, val pli: Long?, val fir: Long?,
    val keyframes: Long?, val lossCorrections: Long?, val requests: Int = 0,
    val state: State = State.UNKNOWN
) {
    enum class State { UNKNOWN, RECEIVING, PRESSURE, REPAIR, NO_PACKETS, NO_FRAME, NO_DECODE, NO_SUBMISSION }
    internal fun json() = JSONObject().put("nacks", nacks).put("rtxPackets", retransmitted)
        .put("pli", pli).put("fir", fir).put("decodedKeys", keyframes)
        .put("lossCorrections", lossCorrections).put("earlyRequestsTotal", requests).put("state", state.name)

    internal companion object {
        fun read(value: JSONObject?): VideoRepairStats? {
            if (value == null) return null
            fun count(k: String) = value.optLong(k, -1L).takeIf { it >= 0 }
            return VideoRepairStats(count("nacks"), count("rtxPackets"), count("pli"), count("fir"),
                count("decodedKeys"), count("lossCorrections"), value.optInt("earlyRequestsTotal", 0).coerceAtLeast(0),
                State.entries.firstOrNull { it.name == value.optString("state") } ?: State.UNKNOWN)
        }
    }
}

/** Full reports and exceptional probes share a single WebRTC getStats sampler.
 * A probe only reads counters for the active inbound video. It must not advance
 * the baseline for bitrate, loss, microphone, session scores or the HUD. */
internal class VideoPacketRecovery {
    // Short bursts usually resolve during native retransmission. A regular
    // report between the two probes must not bypass this minimum.
    private companion object {
        const val MIN_GAP_MS = 320L
        const val REFERENCE_GAP_MS = 420L
        const val MAX_PROBES = 4
    }

    private var previous: RtcSample? = null
    private var sampledAt = 0L
    private var armedUntil = 0L
    private var progress = 0L
    private var damage = false
    private var attempts = 0
    private var retryAt = 0L
    private var quiet = false
    private var graceUntil = 0L
    private var probes = 0
    private var windowStart = 0L
    private var windowProbes = 0
    private var budgetMs = 300L
    private var roundTripMs = 80L
    private var baseRtt = 0.0
    private var queuedMs = 0.0
    private var pressure = false
    @Volatile private var checks = 0
    @Volatile private var requests = 0
    @Volatile private var refused = 0
    @Volatile private var lastGapMs = 0L
    @Volatile private var lastRequest: Long? = null

    fun diagnostics() = "VIDEO_REPAIR/probes=$checks early_requests=$requests refused=$refused last_gap_ms=$lastGapMs"

    fun reset() {
        previous = null
        armedUntil = 0
        progress = 0
        baseRtt = 0.0
        queuedMs = 0.0
        pressure = false
        graceUntil = 0
    }

    // Explicit user/decoder requests keep priority over the early safety net.
    fun keyframeSent(now: Long) { lastRequest = now }

    fun describe(m: StreamMetrics): VideoRepairStats? {
        val stats = m.repair ?: return null
        val state = when {
            m.receivedPackets == 0L -> VideoRepairStats.State.NO_PACKETS
            m.receivedFrames == 0L && m.decodedFrames == 0L -> VideoRepairStats.State.NO_FRAME
            m.decodedFrames == 0L -> VideoRepairStats.State.NO_DECODE
            (stats.nacks ?: 0) > 0 || (stats.retransmitted ?: 0) > 0 ||
                (m.lostPackets ?: 0) > 0 -> VideoRepairStats.State.REPAIR
            pressure -> VideoRepairStats.State.PRESSURE
            (m.receivedPackets ?: 0) > 0 -> VideoRepairStats.State.RECEIVING
            else -> VideoRepairStats.State.UNKNOWN
        }
        return stats.copy(requests = requests, state = state)
    }

    private fun tune(now: Long, m: StreamMetrics, lastFrame: Long) {
        roundTripMs = (m.rttMs ?: 80.0).toLong().coerceIn(10, 500)
        val jitter = (m.jitterMs ?: 8.0).toLong().coerceIn(0, 150)
        val buffer = m.jitterBufferMs ?: 0.0
        val rtt = m.rttMs
        pressure = (rtt != null && baseRtt > 0 && rtt > baseRtt * 1.35 + 12) ||
            (buffer > queuedMs + 18 && queuedMs > 0 && jitter > 8)
        if (rtt != null) baseRtt = if (baseRtt <= 0) rtt else baseRtt * 0.9 + rtt * 0.1
        queuedMs = buffer
        // Give native NACK/RTX at least two round trips before escalating.
        budgetMs = (120 + 2 * roundTripMs + 4 * jitter + if (pressure) 100 else 0).coerceIn(200, 1400)
        if (lastFrame > 0 && (m.fps ?: 0.0) >= 12 && (m.intervalSeconds ?: 0.0) in 0.25..2.5) {
            armedUntil = now + 3500
        }
    }

    private fun updateProgress(lastFrame: Long) {
        if (lastFrame == progress) return
        progress = lastFrame
        probes = 0
        attempts = 0
        retryAt = 0
        quiet = false
        damage = false
    }

    private fun armed(now: Long) = progress > 0 && now < armedUntil && attempts < 3 &&
        now - progress in 0..2400 && lastRequest?.let { now - it < 5000 } != true

    // Called only by the statistics worker. On healthy streams this schedules
    // a clock check, never an extra JNI call. Never poll behind a stuck request.
    fun nextProbeMs(now: Long, lastFrame: Long): Long {
        updateProgress(lastFrame)
        if (now - windowStart >= 5000) { windowStart = now; windowProbes = 0 }
        if (previous == null || !armed(now) || probes >= MAX_PROBES || windowProbes >= MAX_PROBES) return Long.MAX_VALUE
        val confirm = when {
            sampledAt <= progress -> 0L
            // Space out checks across a blackout instead of spending both
            // observations before packets have a chance to return.
            quiet && sampledAt < progress + 750 -> maxOf(progress + 650, sampledAt + 140)
            quiet -> sampledAt + (budgetMs + 140).coerceIn(350, 550)
            damage -> maxOf(sampledAt + roundTripMs, progress + MIN_GAP_MS)
            sampledAt - progress < budgetMs -> sampledAt + 120
            else -> maxOf(sampledAt + 140, progress + REFERENCE_GAP_MS)
        }
        return maxOf(progress + budgetMs, sampledAt + 120, confirm, graceUntil, retryAt)
    }

    fun beginProbe(): String {
        probes++
        checks++
        windowProbes++
        return checkNotNull(previous).id
    }

    /** A null metrics object denotes an exceptional, video-only observation. */
    fun observe(now: Long, started: Long, lastFrame: Long, sample: RtcSample?,
                metrics: StreamMetrics?, send: () -> Boolean) {
        if (sample == null || sample.type != "inbound-rtp" || sample.values["active"] == false ||
            (sample.values["kind"] ?: sample.values["mediaType"]) != "video" ||
            !sample.timestampUs.isFinite() || now - started !in 0..350) {
            reset()
            return
        }
        val before = previous
        val firstAt = sampledAt
        fun value(row: RtcSample?, key: String) = (row?.values?.get(key) as? Number)?.toLong()
        fun delta(key: String): Long? {
            val a = value(before, key) ?: return null
            val b = value(sample, key) ?: return null
            return b - a
        }
        val continuous = before != null && before.id == sample.id && before.timestampUs < sample.timestampUs &&
            value(before, "ssrc") == value(sample, "ssrc") && before.values["codecId"] == sample.values["codecId"] &&
            (delta("packetsReceived") ?: 0) >= 0 && (delta("bytesReceived") ?: 0) >= 0 &&
            (delta("framesDecoded") ?: 0) >= 0
        if (!continuous) reset()
        updateProgress(lastFrame)
        sampledAt = started
        previous = sample
        if (metrics != null) tune(now, metrics, lastFrame)
        if (!continuous || !armed(now) || lastFrame > started) return
        // The regular report can land between the loss and the first probe.
        // Remember that evidence during the grace period. Any frame clears it.
        if ((delta("pliCount") ?: 0) > 0 || (delta("firCount") ?: 0) > 0) {
            graceUntil = now + roundTripMs + 120
        }
        damage = damage || (delta("packetsLost") ?: 0) > 0 || (delta("nackCount") ?: 0) > 0 ||
            (delta("retransmittedPacketsReceived") ?: 0) > 0
        val packets = delta("packetsReceived")
        quiet = packets == 0L
        val gap = now - lastFrame
        val complete = delta("framesReceived") ?: 0
        // Without explicit loss, require a train of complete frames before
        // shortening the fallback. One late frame alone still gets 650 ms.
        val stalled = (gap >= REFERENCE_GAP_MS && complete >= 3) || (gap >= 650 && complete >= 1)
        // Two samples after the last access unit prove packets are still flowing.
        // Never request on a quiet network, partial statistics or a local display stall.
        if (now - lastFrame < maxOf(budgetMs, MIN_GAP_MS) || firstAt <= lastFrame ||
            started - firstAt < 100 || now < graceUntil || started < retryAt ||
            (packets ?: 0) < 2 || delta("framesDecoded") != 0L || (!damage && !stalled)) return
        attempts++
        if (send()) {
            lastRequest = now
            lastGapMs = now - lastFrame
            requests++
        } else {
            // The control channel accepted nothing. Allow two spaced retries on
            // fresh RTP evidence, still subject to the PLI and manual guards.
            refused++
            retryAt = now + if (attempts == 1) (2 * roundTripMs + 230).coerceIn(300, 500)
                else (4 * roundTripMs + 340).coerceIn(450, 800)
        }
    }
}
