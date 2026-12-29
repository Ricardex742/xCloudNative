package com.xcloud.tclnative.webrtc

import com.xcloud.tclnative.settings.StreamNetworkMode
import org.json.JSONObject

/** Offer values in kbps. The actual video rate is measured independently from inbound RTP. */
data class VideoBitrateStats(
    val minKbps: Int, val startKbps: Int, val maxKbps: Int, val nextStartKbps: Int,
    val availableKbps: Int?, val state: State, val feedback: Feedback
) {
    enum class State { LEARNING, STABLE, WATCH, CONGESTED, RECOVERING }
    enum class Feedback { UNKNOWN, REMB, TRANSPORT_CC, BOTH }

    internal fun json() = JSONObject().put("minKbps", minKbps).put("startKbps", startKbps)
        .put("maxKbps", maxKbps).put("nextStartKbps", nextStartKbps).put("availableKbps", availableKbps)
        .put("state", state.name).put("answerFeedback", feedback.name)

    internal companion object {
        fun read(j: JSONObject?): VideoBitrateStats? {
            if (j == null) return null
            val min = j.optInt("minKbps")
            val max = j.optInt("maxKbps")
            val start = j.optInt("startKbps")
            val next = j.optInt("nextStartKbps")
            if (min !in 1000..50000 || max !in min..50000 || start !in min..max || next !in min..max) return null
            return VideoBitrateStats(min, start, max, next, j.optInt("availableKbps").takeIf { it > 0 },
                State.entries.firstOrNull { it.name == j.optString("state") } ?: return null,
                Feedback.entries.firstOrNull { it.name == j.optString("answerFeedback") } ?: Feedback.UNKNOWN)
        }
    }
}

/**
 * One transport. Native congestion control owns live feedback. This policy adjusts
 * the offer envelope and learns a safe start for an already necessary reconnect.
 * It never renegotiates, changes resolution or sets the local sender's bitrate.
 */
internal class AdaptiveVideoBitrate(
    private val profile: StreamResolution, compatibility: Boolean, private val cap: Int,
    private val mode: StreamNetworkMode, restartKbps: Int? = null, enabled: Boolean = true
) {
    private val active = enabled && !compatibility && mode != StreamNetworkMode.NONE
    private val base = StreamProfile.budget(profile, compatibility, cap, mode)
    val offer: StreamProfile.Budget = if (!active) base else {
        // A user cap below the normal starting rate used to pin min == max.
        val floor = when (profile) {
            StreamResolution.HD_720 -> 2000
            StreamResolution.HD_1080 -> 4000
            StreamResolution.HD_1080_HQ -> 5000
            StreamResolution.QHD_1440 -> 8000
        }
        val min = minOf(base.minKbps, floor, maxOf(1000, base.maxKbps / 3))
        base.copy(minKbps = min, startKbps = (restartKbps ?: base.startKbps).coerceIn(min, base.startKbps))
    }

    // M137 AimdRateControl::ChangeBitrate uses this fraction of the measured
    // throughput on overuse. TWCC leaves the decision with the remote sender.
    // The trial is factory-wide, so leave it alone when voice can be sent.
    fun receiverTrial(microphoneAllowed: Boolean) = when {
        !active || microphoneAllowed || mode == StreamNetworkMode.QUALITY -> ""
        mode == StreamNetworkMode.LATENCY -> "WebRTC-BweBackOffFactor/Enabled-0.78/"
        else -> "WebRTC-BweBackOffFactor/Enabled-0.80/"
    }

    private var next = offer.startKbps
    private var lastValid: Long? = null
    private var baseRtt = 0.0
    private var baseJitter = 0.0
    private var bad = 0
    private var good = 0
    private var route: String? = null
    private var stream: String? = null
    private var lastCut: Long? = null
    private var previousRate = 0
    private var previousCapacity: Int? = null

    private fun endRun() {
        bad = 0
        good = 0
        previousRate = 0
        previousCapacity = null
    }
    @Volatile private var feedback = VideoBitrateStats.Feedback.UNKNOWN

    /** Capabilities in the applied video answer, not evidence that feedback was sent. */
    fun answer(sdp: String) {
        val lines = sdp.replace("\r\n", "\n").split(Regex("(?m)(?=^m=)"))
            .firstOrNull { it.startsWith("m=video ") && it.substringAfter(' ').substringBefore(' ').substringBefore('/') != "0" &&
                it.lineSequence().none { l -> l.trim() == "a=inactive" } }
            ?.lines().orEmpty()
        val payloads = lines.firstOrNull()?.split(Regex("\\s+"))?.drop(3).orEmpty()
        val video = lines.filter { it.startsWith("a=rtpmap:") &&
            it.substringAfter(' ').substringBefore('/').lowercase() in setOf("h264", "h265", "av1", "vp9", "vp8") }
            .map { it.substringAfter(':').substringBefore(' ') }.filter { it in payloads }
        val fb = lines.filter { it.startsWith("a=rtcp-fb:") &&
            it.substringAfter(':').substringBefore(' ').let { pt -> pt == "*" || pt in video } }
            .map { it.substringAfter(' ').trim() }
        val twcc = "transport-cc" in fb && lines.any { it.startsWith("a=extmap:") && "transport-wide-cc" in it }
        feedback = when {
            twcc && "goog-remb" in fb -> VideoBitrateStats.Feedback.BOTH
            twcc -> VideoBitrateStats.Feedback.TRANSPORT_CC
            "goog-remb" in fb -> VideoBitrateStats.Feedback.REMB
            else -> VideoBitrateStats.Feedback.UNKNOWN
        }
    }

    @Synchronized fun restart(now: Long, resolution: StreamResolution, newCap: Int): Int? =
        next.takeIf { active && profile == resolution && newCap == cap && it < base.startKbps &&
            lastValid?.let { at -> now - at in 0..15000 } == true }

    private fun reset() {
        baseRtt = 0.0
        baseJitter = 0.0
        endRun()
        next = base.startKbps
        lastCut = null
        lastValid = null
    }

    /** Full foreground intervals only. Never infer congestion from low VBR or local FPS. */
    @Synchronized fun observe(now: Long, m: StreamMetrics): VideoBitrateStats? {
        if (!active) return null
        val available = m.incomingKbps?.takeIf { it > 0 }
        fun snapshot(state: VideoBitrateStats.State) = VideoBitrateStats(offer.minKbps, offer.startKbps,
            offer.maxKbps, next, available, state, feedback)
        // A disconnected peer can briefly report no inbound stream at all.
        // Keep the previous hint age-limited, never refresh it from a blackout.
        if (m.videoStreamId == null && m.receivedPackets == null) {
            endRun()
            return snapshot(VideoBitrateStats.State.LEARNING)
        }
        val at = lastValid
        if ((at != null && now - at !in 1..3500) || (route != null && route != m.selectedPairId) ||
            (stream != null && stream != m.videoStreamId) || (at != null && m.intervalSeconds == null)) reset()
        route = m.selectedPairId
        stream = m.videoStreamId
        val rtt = m.rttMs?.takeIf { it in 1.0..2000.0 }
        val jitter = m.jitterMs?.takeIf { it in 0.0..1000.0 }
        val loss = m.packetLossPercent?.takeIf { it in 0.0..100.0 }
        val kbps = m.bitrateMbps?.takeIf { it in 0.1..500.0 }?.times(1000)?.toInt()
        if ((m.intervalSeconds ?: 0.0) !in 0.5..2.5 || (m.receivedPackets ?: 0) < 64 ||
            rtt == null || jitter == null || loss == null || kbps == null) {
            endRun()
            return snapshot(VideoBitrateStats.State.LEARNING)
        }
        lastValid = now
        if (baseRtt == 0.0) {
            baseRtt = rtt
            baseJitter = jitter
        }
        val queued = rtt - baseRtt >= maxOf(18.0, baseRtt * 0.35)
        val uneven = jitter - baseJitter >= maxOf(6.0, baseJitter * 0.75)
        val tight = available != null && available < kbps * 0.95
        // Signed RTP corrections, isolated NACKs and decoder drops are not fresh losses.
        val pressure = loss >= 2.0 || (loss >= 0.5 && (queued || uneven || tight)) ||
            (queued && (uneven || tight))
        val clean = loss < 0.35 && !queued && !uneven && !tight
        val alpha = if (pressure) 0.005 else 0.04
        baseRtt += (rtt - baseRtt) * if (rtt < baseRtt) 0.5 else alpha
        baseJitter += (jitter - baseJitter) * if (jitter < baseJitter) 0.5 else alpha
        bad = if (pressure) bad + 1 else 0
        good = if (clean) good + 1 else 0
        val quality = mode == StreamNetworkMode.QUALITY
        val confirmed = bad >= (if (quality) 3 else 2)
        if (confirmed && lastCut?.let { now - it < 2500 } != true) {
            // A single quiet VBR frame interval cannot establish a new bottleneck.
            // Once the recommendation fits the sustained rate, stop cutting.
            val delivered = maxOf(kbps, previousRate)
            val capacity = maxOf(available ?: kbps, previousCapacity ?: previousRate)
            val target = minOf(delivered, capacity) * (if (quality) 95 else 90) / 100
            val severe = loss >= 5.0 || (!quality && queued && uneven && loss >= 2.0)
            val step = next * (if (severe) 60 else 75) / 100
            val reduced = maxOf(offer.minKbps, step, target)
            if (reduced < next) {
                next = reduced
                lastCut = now
            }
        } else if (good >= 4 && next < base.startKbps) {
            // Only accelerate on repeated evidence of headroom. Low scene
            // complexity alone is not a capacity estimate. A fresh receiver
            // estimate can hold the ramp, but never forces a cut on clean RTP.
            val measured = minOf(kbps, previousRate)
            val prior = previousCapacity
            val ceiling = if (available != null && prior != null)
                minOf(base.startKbps, (minOf(available, prior) * 95L / 100L).toInt())
            else base.startKbps
            val supported = maxOf(measured, minOf(available ?: 0, prior ?: 0))
            val step = if (supported >= next * 1.25) next / 4 else next / 8
            next = maxOf(next, minOf(ceiling, next + maxOf(500, step)))
        }
        previousRate = kbps
        previousCapacity = available
        return snapshot(when {
            confirmed -> VideoBitrateStats.State.CONGESTED
            !clean -> VideoBitrateStats.State.WATCH
            next < base.startKbps -> VideoBitrateStats.State.RECOVERING
            else -> VideoBitrateStats.State.STABLE
        })
    }
}
