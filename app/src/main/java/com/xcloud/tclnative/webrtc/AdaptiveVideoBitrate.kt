package com.xcloud.tclnative.webrtc

import com.xcloud.tclnative.settings.StreamNetworkMode
import org.json.JSONObject

/** Offer values in kbps. The actual video rate is measured independently from inbound RTP. */
data class VideoBitrateStats(
    val minKbps: Int, val startKbps: Int, val maxKbps: Int, val nextStartKbps: Int,
    val availableKbps: Int?, val state: State, val feedback: Feedback,
    val liveRequestedKbps: Int? = null, val liveUpdates: Int = 0, val aboveTargetSamples: Int = 0
) {
    enum class State { LEARNING, STABLE, WATCH, CONGESTED, RECOVERING }
    enum class Feedback { UNKNOWN, REMB, TRANSPORT_CC, BOTH }

    internal fun json() = JSONObject().put("minKbps", minKbps).put("startKbps", startKbps)
        .put("maxKbps", maxKbps).put("nextStartKbps", nextStartKbps).put("availableKbps", availableKbps)
        .put("state", state.name).put("answerFeedback", feedback.name)
        .put("liveRequestedKbps", liveRequestedKbps).put("liveUpdates", liveUpdates)
        .put("aboveTargetSamples", aboveTargetSamples)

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
                Feedback.entries.firstOrNull { it.name == j.optString("answerFeedback") } ?: Feedback.UNKNOWN,
                j.optInt("liveRequestedKbps").takeIf { it in min..max },
                j.optInt("liveUpdates").coerceAtLeast(0), j.optInt("aboveTargetSamples").coerceIn(0, 4))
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
    private var pressureWindow = 0
    private var limitedWindow = 0
    private var limitedSample = 0
    private var stressedRate = 0
    private var stressedCapacity: Int? = null
    private var recentSupport = 0
    private val recoveryCapacity = RecentVideoCapacity()
    private var limitingRate = 0
    private var limitedAt = 0L
    private var toleratedAt: Long? = null

    private fun endRun() {
        bad = 0
        good = 0
        toleratedAt = null
        previousRate = 0
        previousCapacity = null
        pressureWindow = 0
        limitedWindow = 0
        limitedSample = 0
        stressedRate = 0
        stressedCapacity = null
        recentSupport = 0
        recoveryCapacity.clear()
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
        limitingRate = 0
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
        // One minor loss in an otherwise healthy run pauses the ramp.
        // It never counts as clean or increases the recommendation itself.
        val margin = minOf(available ?: 0, previousCapacity ?: 0) >= base.startKbps * 1.15
        if (clean) good++
        else if (good >= 2 && margin && !pressure && !tight && !queued && !uneven &&
            loss < 0.5 && toleratedAt?.let { now - it < 3500 } != true) toleratedAt = now
        else good = 0
        val quality = mode == StreamNetworkMode.QUALITY
        // Corroborate intermittent pressure. Isolated loss or a low VBR
        // scene cannot fill the window without delay or capacity evidence.
        val corroborated = pressure && (queued || uneven || tight)
        pressureWindow = ((pressureWindow shl 1) or (if (corroborated) 1 else 0)) and
            (if (quality) 0x7f else 0x1f)
        val recurring = corroborated && pressureWindow.countOneBits() >= (if (quality) 4 else 3)
        val consecutive = bad >= (if (quality) 3 else 2)
        val confirmed = consecutive || recurring
        val ceiling = recoveryCapacity.observe(now, available)?.let {
            minOf(base.startKbps, (it * 95L / 100L).toInt())
        } ?: base.startKbps
        val measured = minOf(kbps, previousRate)
        val supported = maxOf(measured, minOf(available ?: 0, previousCapacity ?: 0))
        // Alternating queues can starve the consecutive detector. Require
        // three independently stressed observations in five intervals at
        // the same throughput. A faster clean sample disproves the bound.
        // ICE includes transport overhead. A congested receiver can
        // deliver less media than this estimate, even on a fixed link.
        val narrow = !quality && queued && uneven && when {
            available == null -> loss >= 2.0
            else -> available in (kbps * 9 / 10)..(kbps * 112 / 100) && (available <= kbps || loss >= 2.0)
        }
        if (limitedSample != 0 && (kbps > limitedSample * 1.1 ||
                (narrow && kbps < limitedSample * 0.9) ||
                (clean && (available ?: 0) > limitedSample * 1.12))) limitedWindow = 0
        limitedWindow = ((limitedWindow shl 1) or (if (narrow) 1 else 0)) and 0x1f
        val repeatedLimit = narrow && limitedWindow.countOneBits() >= 3
        if (narrow) limitedSample = kbps
        if (confirmed) {
            // Compare two affected intervals when a clean interval separates
            // the bursts. One quiet scene cannot establish a lower rate.
            val delivered = maxOf(kbps, if (consecutive) previousRate else stressedRate)
            val prior = if (consecutive) previousCapacity ?: previousRate else stressedCapacity ?: stressedRate
            val capacity = maxOf(available ?: kbps, prior)
            // Never interpret a low VBR scene as a lower capacity. When
            // two independent estimates agree, keep the transport margin.
            val aligned = repeatedLimit && available != null &&
                (if (consecutive) previousCapacity else stressedCapacity) != null &&
                minOf(available, prior) >= delivered * 0.9 && capacity <= delivered * 1.12 &&
                minOf(available, prior) >= capacity * 0.9
            val bound = if (aligned) capacity else minOf(delivered, capacity)
            val target = bound * (if (quality) 95 else 90) / 100
            // Allow a deeper step only after sustained queue growth with
            // consistent delivery and independent confirmation of pressure.
            val constrained = available != null && previousCapacity != null &&
                minOf(available, prior) >= delivered * 0.9 && capacity <= delivered
            val sustained = repeatedLimit || (!quality && bad >= 3 && queued && uneven &&
                measured >= delivered * 0.9 && (constrained || loss >= 2.0))
            if (sustained) {
                limitingRate = bound
                limitedAt = now
            }
            val step = when {
                // Only two matching ICE estimates on separate bursts
                // can remove the half-step floor on a very narrow path.
                aligned && !consecutive -> minOf(next / 2,
                    if (capacity > delivered) maxOf(delivered, capacity * 95 / 100) else capacity)
                sustained -> next / 2
                loss >= 5.0 || (!quality && queued && uneven && loss >= 2.0) -> next * 60 / 100
                else -> next * 75 / 100
            }
            val reduced = maxOf(offer.minKbps, step, target)
            // React on the third corroborated sample if the previous step
            // still leaves the start above the measured path capacity.
            val urgent = sustained && next > limitingRate
            val cooldown = if (urgent) 1000L else 2500L
            if (reduced < next && lastCut?.let { now - it < cooldown } != true) {
                next = reduced
                lastCut = now
            }
        } else if (clean && good >= 4 && next < base.startKbps) {
            // Three clean measurements support a larger step only up to
            // a rate already demonstrated by the path. Never exceed the cap.
            val step = if (supported >= next * 1.25) next / 4 else next / 8
            val proven = minOf(supported, recentSupport)
            val fast = minOf(next + next / 2, (proven * 95L / 100L).toInt())
            // After five clean intervals and repeated capacity above the
            // original start, remove the last artificial ramp step.
            val recovered = good >= 5 && proven >= base.startKbps &&
                (margin || measured >= base.startKbps)
            val candidate = if (recovered) base.startKbps else maxOf(next + maxOf(500, step), fast)
            // After a confirmed bottleneck, losing the ICE estimate alone
            // cannot prove recovery. Let two delivered intervals or two
            // fresh estimates lift this bound. Expire it with the restart hint.
            val guard = if (limitingRate > 0 && now - limitedAt in 0..15000)
                maxOf(limitingRate * 95 / 100, measured * 9 / 8, minOf(available ?: 0, previousCapacity ?: 0))
            else base.startKbps
            next = maxOf(next, minOf(ceiling, candidate, guard))
        }
        if (corroborated) {
            stressedRate = kbps
            stressedCapacity = available
        }
        recentSupport = if (clean) supported else 0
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

// Missing ICE estimates neither erase nor refresh a recent limit. Both
// policies require two newer observations to replace a low estimate.
internal class RecentVideoCapacity {
    private var estimate = 0
    private var estimateAt = 0L
    private var priorEstimate = 0
    private var priorAt = 0L

    fun clear() {
        estimate = 0
        priorEstimate = 0
    }

    fun observe(now: Long, available: Int?): Int? {
        if (available != null) {
            priorEstimate = estimate
            priorAt = estimateAt
            estimate = available
            estimateAt = now
        }
        if (estimate == 0 || now - estimateAt !in 0..3500) return null
        return if (priorEstimate > 0 && now - priorAt in 0..3500)
            minOf(estimate, priorEstimate) else estimate
    }
}
