package com.xcloud.tclnative.webrtc

import com.xcloud.tclnative.settings.StreamNetworkMode

/**
 * Owned by the regular stats coroutine. A successful send means local SCTP
 * acceptance only. Compare later inbound rates independently of the request.
 */
internal class LiveVideoBitrate(private val mode: StreamNetworkMode) {
    private var route: String? = null
    private var stream: String? = null
    private var previousAt: Long? = null
    private var lastAttempt: Long? = null
    private val recoveryCapacity = RecentVideoCapacity()
    private var heldAt: Long? = null
    private var proven = 0
    private var previousHot = 0
    private var pressure = 0
    private var clean = 0
    private var updates = 0
    private var requested = 0
    private var above = 0

    private fun clearEvidence() {
        clean = 0
        pressure = 0
        previousHot = 0
        heldAt = null
        proven = 0
        recoveryCapacity.clear()
        above = 0
    }

    fun observe(now: Long, media: StreamMetrics, stats: VideoBitrateStats?,
                send: (ByteArray) -> Boolean): VideoBitrateStats? {
        if (stats == null || mode == StreamNetworkMode.NONE || mode == StreamNetworkMode.QUALITY) return stats
        val before = previousAt
        previousAt = now
        if (before == null || now - before !in 1..3500 || media.selectedPairId != route ||
            media.videoStreamId != stream) clearEvidence()
        route = media.selectedPairId
        stream = media.videoStreamId
        val kbps = media.bitrateMbps?.takeIf { it in 0.1..500.0 }?.times(1000)?.toInt()
        if (kbps == null || stats.state == VideoBitrateStats.State.LEARNING ||
            (media.decodedFrames ?: 0) <= 0 || media.videoStreamId == null) {
            clearEvidence()
            return report(stats)
        }

        val capacity = stats.availableKbps
        val limit = recoveryCapacity.observe(now, capacity) ?: stats.maxKbps
        // Require two corroborated reports, even after the offer policy has
        // reacted. A lone low-bitrate scene or decoder pause cannot trigger a cut.
        val hot = stats.state == VideoBitrateStats.State.CONGESTED &&
            ((media.packetLossPercent ?: 0.0) >= 0.5 || (capacity != null && capacity < kbps * 0.95))
        val healthy = stats.state == VideoBitrateStats.State.STABLE ||
            stats.state == VideoBitrateStats.State.RECOVERING
        pressure = ((pressure shl 1) or if (hot) 1 else 0) and 0x1f
        val flow = minOf(previousHot, kbps)
        if (hot) previousHot = kbps
        val ceiling = stats.maxKbps
        val current = if (requested == 0) ceiling else requested
        // A minor isolated loss may pause a qualified ramp only when ICE
        // confirms spare capacity. Never increase during the affected report.
        val room = capacity != null && limit >= current * 1.5
        val loss = media.packetLossPercent
        val pause = clean > 0 && capacity != null && limit >= current * 1.15 &&
            stats.state == VideoBitrateStats.State.WATCH && loss != null && loss >= 0.35 && loss < 0.5 &&
            heldAt?.let { now - it < 3500 } != true
        when {
            healthy -> clean++
            pause -> heldAt = now
            else -> clean = 0
        }
        // A faster recovery needs sustained real traffic near the previous
        // request and independent confirmation from the offer policy.
        proven = when {
            !room || kbps < current * .8 || kbps > current * 1.15 -> 0
            healthy -> minOf(proven + 1, 3)
            pause -> proven
            else -> 0
        }
        val elapsed = lastAttempt?.let { now - it } ?: Long.MAX_VALUE
        // Do not keep lowering a request the sender appears to ignore.
        if (requested in 1 until ceiling && elapsed >= 2000) {
            above = if (kbps > requested * 1.15) minOf(above + 1, 4) else 0
        }
        if (elapsed < 4000) return report(stats)
        val desired = when {
            hot && pressure.countOneBits() >= 2 && above == 0 && flow > stats.nextStartKbps * 1.1 -> {
                // A cap below the negotiated maximum is first anchored to
                // actual delivered video. Keep each reduction within 25%.
                val anchor = minOf(flow, current)
                maxOf(stats.nextStartKbps, anchor * 3 / 4, stats.minKbps)
            }
            current < ceiling && healthy && clean >= 5 -> {
                // Raise gradually toward the user's ceiling. Do not treat
                // one optimistic capacity estimate as sustained headroom.
                val step = maxOf(current / 4, 1000)
                // Above the learned start, require enough spare capacity
                // even for the configured maximum before accelerating.
                val trusted = if (stats.nextStartKbps >= stats.startKbps && limit >= ceiling * 1.1)
                    ceiling else stats.nextStartKbps
                val faster = if (proven >= 3) minOf(current + current / 2, trusted) else current
                minOf(maxOf(current + step, faster), limit, ceiling)
            }
            else -> return report(stats)
        }
        if (desired !in stats.minKbps..ceiling || desired == current ||
            (hot && desired > current * 0.93) || (!hot && desired < current + 500 && desired != ceiling))
            return report(stats)

        lastAttempt = now
        val payload = "{\"message\":\"rateControlBitrateUpdate\",\"bitratebps\":${desired * 1000}}"
        if (send(payload.toByteArray(Charsets.UTF_8))) {
            requested = desired
            updates++
            clearEvidence()
        }
        return report(stats)
    }

    private fun report(stats: VideoBitrateStats) = if (updates == 0) stats else stats.copy(
        liveRequestedKbps = requested, liveUpdates = updates, aboveTargetSamples = above)
}
