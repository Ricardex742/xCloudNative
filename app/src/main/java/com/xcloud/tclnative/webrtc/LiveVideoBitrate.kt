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
    private var previousCapacity: Int? = null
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
        previousCapacity = null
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
        val priorCapacity = previousCapacity
        previousCapacity = capacity
        // Require two corroborated reports, even after the offer policy has
        // reacted. A lone low-bitrate scene or decoder pause cannot trigger a cut.
        val hot = stats.state == VideoBitrateStats.State.CONGESTED &&
            ((media.packetLossPercent ?: 0.0) >= 0.5 || (capacity != null && capacity < kbps * 0.95))
        val healthy = stats.state == VideoBitrateStats.State.STABLE ||
            stats.state == VideoBitrateStats.State.RECOVERING
        pressure = ((pressure shl 1) or if (hot) 1 else 0) and 0x1f
        clean = if (healthy) clean + 1 else 0
        val flow = minOf(previousHot, kbps)
        if (hot) previousHot = kbps
        val ceiling = stats.maxKbps
        val current = if (requested == 0) ceiling else requested
        val elapsed = lastAttempt?.let { now - it } ?: Long.MAX_VALUE
        // Do not keep lowering a request the sender appears to ignore.
        if (requested in 1 until ceiling && elapsed >= 2000) {
            above = if (kbps > requested * 1.15) minOf(above + 1, 4) else 0
        }
        if (elapsed < 4000) return report(stats)
        val desired = when {
            hot && pressure.countOneBits() >= 2 && above < 3 && flow > stats.nextStartKbps * 1.1 -> {
                // A cap below the negotiated maximum is first anchored to
                // actual delivered video. Keep each reduction within 25%.
                val anchor = minOf(flow, current)
                maxOf(stats.nextStartKbps, anchor * 3 / 4, stats.minKbps)
            }
            current < ceiling && clean >= 5 -> {
                // Raise gradually toward the user's ceiling. Do not treat
                // one optimistic capacity estimate as sustained headroom.
                val step = maxOf(current / 4, 1000)
                val limit = if (capacity == null || priorCapacity == null) ceiling
                    else minOf(capacity, priorCapacity, ceiling)
                minOf(current + step, limit)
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
