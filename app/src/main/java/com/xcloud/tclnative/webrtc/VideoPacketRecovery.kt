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
        const val MAX_GAP_MS = 2400L
        const val MAX_REPORT_AGE_MS = 350L
        const val MAX_SILENT_PROBES = 6
        const val REFERENCE_TIMEOUT_MS = 650L
        const val RECHECK_MS = 140L
        const val REPORT_INTERVAL_MS = 1000L
        const val REPORT_GUARD_MS = 100L
        // M137 caches getStats for 50 ms. Reserve a further 30 ms for dispatch.
        const val SAMPLE_MS = 80L
        const val CACHE_GUARD_MS = 65L
        const val CONTROL_RECHECK_MS = 32L
        const val WAKE_MARGIN_MS = SAMPLE_MS - CACHE_GUARD_MS
        const val CONFIRM_INTERVAL_MS = 120L
    }

    private var previous: RtcSample? = null
    private var sampledAt = 0L
    // Reserve the previous getStats round trip plus wake-up jitter.
    private var dispatchMargin = REPORT_GUARD_MS
    private var preview: RtcSample? = null
    private var previewAt = 0L
    private var previewUsed = false
    private var alignedPreview = false
    private var previewDue = false
    private var extraDue = false
    private var extraConfirmation: RtcSample? = null
    private var extraAt = 0L
    private var extraProbes = 0
    private var armedUntil = 0L
    private var progress = 0L
    private var damage = false
    private var attempts = 0
    private var retryAt = 0L
    private var quiet = false
    private var silentProbes = 0
    private var waiting = false
    private var confirmedAt = 0L
    private var lastReportFrame = 0L
    private var refusedAt = 0L
    private var reportDue = 0L
    private var sampledReport = 0L
    private var lastControlCheck = 0L
    private var checkAt = 0L
    private var beforeStats = Long.MAX_VALUE
    private var midpoint = Long.MAX_VALUE
    private var checkpoint = Long.MAX_VALUE
    private var advanceMs = 0L
    val waitingForControl get() = waiting
    // Some SCTP stacks coalesce notifications. Check the queue only after
    // confirmation, while the RTP evidence is still fresh.
    val nextControlCheckMs: Long get() {
        val expiry = minOf(confirmedAt + MIN_GAP_MS, progress + MAX_GAP_MS, armedUntil - 1)
        if (!waiting || lastControlCheck >= expiry) return Long.MAX_VALUE
        // Keep the original phase and check once at expiry if the last poll
        // fell short. Only split a full half-interval after sustained blockage.
        val due = minOf(minOf(checkAt, checkpoint, midpoint), expiry)
        val preempt = if (beforeStats > lastControlCheck && beforeStats > refusedAt)
            minOf(beforeStats, due) else due
        val repeated = lastControlCheck - refusedAt >=
            if (attempts == 1) 2 * CONTROL_RECHECK_MS else CONTROL_RECHECK_MS / 2
        return if (repeated && due - lastControlCheck == CONTROL_RECHECK_MS / 2)
            minOf(preempt, due - CONTROL_RECHECK_MS / 4) else preempt
    }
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
    @Volatile private var drainRequests = 0
    @Volatile private var blackoutChecks = 0
    @Volatile private var requests = 0
    @Volatile private var refused = 0
    @Volatile private var lastGapMs = 0L
    @Volatile private var lastRequest: Long? = null

    fun diagnostics() = "VIDEO_REPAIR/probes=$checks early_requests=$requests refused=$refused last_gap_ms=$lastGapMs" +
        " drain_requests=$drainRequests silence_probes=$blackoutChecks"

    fun reset() {
        previous = null
        extraConfirmation = null
        preview = null
        previewDue = false
        waiting = false
        lastReportFrame = 0
        sampledReport = 0
        reportDue = 0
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
        preview = null
        extraAt = 0L
        extraConfirmation = null
        progress = lastFrame
        probes = 0
        attempts = 0
        waiting = false
        retryAt = 0
        advanceMs = 0
        checkpoint = Long.MAX_VALUE
        quiet = false
        damage = false
    }

    private fun armed(now: Long) = progress > 0 && now < armedUntil &&
        now - progress in 0..MAX_GAP_MS && lastRequest?.let { now - it < 5000 } != true

    // Called only by the statistics worker. On healthy streams this schedules
    // a clock check, never an extra JNI call. Never poll behind a stuck request.
    fun nextProbeMs(now: Long, lastFrame: Long): Long {
        beforeStats = Long.MAX_VALUE
        val probe = nextObservation(now, lastFrame)
        if (waiting) {
            // The same worker waits for getStats and for control drains.
            // A tie starts getStats first. Use the preceding millisecond
            // for one last queue check while the RTP proof is fresh.
            val next = if (maxOf(now, probe) >= reportDue - REPORT_GUARD_MS) reportDue else probe
            if (next > now + 1) beforeStats = next - 1
        }
        return probe
    }

    private fun nextObservation(now: Long, lastFrame: Long): Long {
        // A regular report or a decoder callback may have preempted the wake.
        previewDue = false
        extraDue = false
        updateProgress(lastFrame)
        if (now - windowStart >= 5000) {
            windowStart = now
            windowProbes = 0
            previewUsed = false
            extraProbes = 0
            silentProbes = 0
        }
        if (previous == null || !armed(now)) {
            waiting = false
            return Long.MAX_VALUE
        }
        if (attempts > 3) return Long.MAX_VALUE
        val normal = windowProbes + extraProbes + (if (previewUsed) 1 else 0)
        val remaining = MAX_PROBES + MAX_SILENT_PROBES - normal - silentProbes
        if (remaining <= 0) return Long.MAX_VALUE
        // With no timed retry left, a verified drain can still use the
        // pending request. Only refresh expired evidence from spare slots.
        if (attempts == 3 || (!quiet && (windowProbes >= MAX_PROBES || probes >= MAX_PROBES))) {
            val refresh = maxOf(confirmedAt + MIN_GAP_MS + 1, sampledAt + SAMPLE_MS, graceUntil)
            // Preserve the original last-chance check after three refusals.
            // For any additional sample, reserve the full previous callback
            // cost so a slow getStats cannot push back the ordinary report.
            val room = reportDue - maxOf(now, refresh)
            val reserved = attempts == 3 && extraAt < confirmedAt && room >= 2 * REPORT_GUARD_MS
            if (waiting && !quiet && nextControlCheckMs == Long.MAX_VALUE && extraAt <= confirmedAt &&
                (reserved || room > maxOf(REPORT_GUARD_MS, dispatchMargin))) {
                extraDue = true
                return refresh
            }
            return Long.MAX_VALUE
        }
        if (quiet) {
            // Reserve time for delivery of the final sample. If the next
            // report risks arriving after expiry, borrow at most one unused
            // normal slot. Never extend the observation window.
            val lastChance = minOf(armedUntil, progress + MAX_GAP_MS) - MAX_REPORT_AGE_MS
            val next = silentCheck()
            val exhausted = silentProbes >= MAX_SILENT_PROBES
            val finalProbe = silentProbes <= MAX_SILENT_PROBES && reportDue > lastChance &&
                (exhausted || next > lastChance) &&
                lastChance >= maxOf(sampledAt + SAMPLE_MS, graceUntil, retryAt)
            if (finalProbe || exhausted) {
                // Check a long blackout once midway, keeping the last slot
                // and the original baseline even if traffic has not resumed.
                val end = if (finalProbe) lastChance else reportDue
                val middle = sampledAt + (end - sampledAt) / 2
                // After the last reserved observation, no later report can
                // use a spare slot if it would arrive outside the armed gap.
                val unused = sampledAt >= lastChance && reportDue > lastChance + MAX_REPORT_AGE_MS &&
                    maxOf(now, middle) <= lastChance + MAX_REPORT_AGE_MS - dispatchMargin
                if ((remaining > 1 || unused) && middle > extraAt &&
                    middle >= maxOf(progress + budgetMs, graceUntil, retryAt, sampledAt + RECHECK_MS) &&
                    maxOf(now, middle) <= end - RECHECK_MS) {
                    extraDue = true
                    return middle
                }
                return if (finalProbe) lastChance else lastSilentCheck(now, lastChance)
            }
            val due = maxOf(progress + budgetMs, sampledAt + CACHE_GUARD_MS, next, graceUntil, retryAt)
            // Split long blind intervals without shifting the normal schedule.
            // Leave one slot for the last observation before expiry.
            val end = minOf(due, reportDue)
            val counted = if (previewUsed && alignedPreview) normal - 1 else normal
            val spare = counted < MAX_PROBES - 1 ||
                (sampledAt >= lastChance && counted < MAX_PROBES && remaining > 1) ||
                (end >= lastChance && remaining > 3 && dispatchMargin <= RECHECK_MS)
            if (spare && end - sampledAt >= 2 * RECHECK_MS) {
                val middle = sampledAt + (end - sampledAt) / 2
                if (middle > extraAt && middle >= maxOf(progress + budgetMs, graceUntil, retryAt) &&
                    now <= end - SAMPLE_MS && middle < reportDue - REPORT_GUARD_MS) {
                    extraDue = true
                    return middle
                }
            }
            if (due > lastChance + MAX_REPORT_AGE_MS) return lastSilentCheck(now, lastChance)
            return due
        }
        // Once per window, measure the final round trip of a long native
        // recovery. Never move the regular probe or its reference counters.
        val lead = maxOf(roundTripMs, SAMPLE_MS)
        val nominal = progress + budgetMs - lead
        // A nominal preview a few ms too early can be aligned to the
        // first safe sample if there is still room for stats dispatch.
        val earliest = progress + MIN_GAP_MS - SAMPLE_MS
        val early = if (budgetMs >= MIN_GAP_MS + WAKE_MARGIN_MS && dispatchMargin <= SAMPLE_MS &&
            reportDue - REPORT_GUARD_MS >= earliest + SAMPLE_MS) maxOf(earliest, nominal) else nominal
        if (!previewUsed) alignedPreview = early != nominal
        previewDue = !previewUsed && sampledAt <= progress && early - progress >= MIN_GAP_MS - SAMPLE_MS &&
            now <= progress + budgetMs - SAMPLE_MS && early >= graceUntil
        if (previewDue) return maxOf(progress + MIN_GAP_MS - SAMPLE_MS, graceUntil, early - WAKE_MARGIN_MS)
        val confirm = when {
            sampledAt <= progress -> minOf(progress + MIN_GAP_MS - SAMPLE_MS, reportDue - REPORT_GUARD_MS - 1)
            damage -> maxOf(sampledAt + roundTripMs, progress + MIN_GAP_MS)
            sampledAt - progress < budgetMs -> sampledAt + CONFIRM_INTERVAL_MS
            else -> maxOf(progress + REFERENCE_GAP_MS, sampledAt + RECHECK_MS)
        }
        val due = maxOf(progress + budgetMs, sampledAt + SAMPLE_MS, confirm, graceUntil, retryAt)
        // On a blocked channel the next timed retry may be much later than
        // the evidence lifetime. Refresh the evidence, never the retry budget.
        if (waiting && attempts in 1..2 && remaining > 1 && nextControlCheckMs == Long.MAX_VALUE &&
            extraAt <= confirmedAt) {
            val refresh = maxOf(confirmedAt + MIN_GAP_MS + 1, sampledAt + SAMPLE_MS, graceUntil)
            // Borrow from the shared allowance only when the previous
            // callback cost still fits and a timed retry stays available.
            val margin = if (extraAt < confirmedAt && normal < MAX_PROBES)
                minOf(dispatchMargin, REPORT_GUARD_MS) else dispatchMargin
            if (maxOf(now, refresh) <= minOf(due, reportDue - REPORT_GUARD_MS) - margin) {
                extraDue = true
                return refresh
            }
        }
        // A regular loss report can arrive near the end of the native repair
        // budget. Avoid waiting another entire RTT when traffic already proves a
        // stall. Reserve dispatch time before the ordinary confirmation.
        // Without loss, require a run of complete frames as before.
        if (sampledAt > progress && !waiting && attempts == 0 && normal < MAX_PROBES - 1) {
            val check = maxOf(progress + maxOf(budgetMs, MIN_GAP_MS), sampledAt + SAMPLE_MS, graceUntil)
            val margin = if (damage) minOf(dispatchMargin, REPORT_GUARD_MS) else SAMPLE_MS
            if (check > extraAt && maxOf(now, check) <= minOf(due, reportDue) - margin) {
                extraDue = true
                return check
            }
        }
        return due
    }

    // Only use the tail of a blackout when no periodic report can arrive
    // in time. Reserve the measured dispatch latency, never extend expiry.
    private fun lastSilentCheck(now: Long, lastChance: Long): Long {
        val expires = minOf(armedUntil - 1, progress + MAX_GAP_MS)
        val latest = expires - dispatchMargin
        if (reportDue > expires && extraAt < sampledAt && sampledAt >= lastChance &&
            maxOf(now, sampledAt + RECHECK_MS) <= latest && latest >= maxOf(progress + budgetMs, graceUntil, retryAt)) {
            extraDue = true
            return latest
        }
        return Long.MAX_VALUE
    }

    // A full report and decoder progress are independent clocks. Preserve an
    // outstanding confirmation from the last healthy report when a newer frame
    // shifts the deadline. Fold nearby checks together outside the stats cache.
    private fun silentCheck(): Long {
        val timeout = progress + REFERENCE_TIMEOUT_MS
        val followUp = timeout + RECHECK_MS
        val pending = lastReportFrame + REFERENCE_TIMEOUT_MS + RECHECK_MS
        val backoff = (budgetMs + RECHECK_MS).coerceIn(350, 550)
        val recentReport = sampledReport >= timeout + REPORT_GUARD_MS
        return when {
            sampledAt + SAMPLE_MS <= timeout - RECHECK_MS -> timeout - RECHECK_MS
            // Confirm once promptly after a late full report, without moving
            // the next backoff deadline when that check also finds silence.
            recentReport && sampledAt == sampledReport -> sampledReport + RECHECK_MS
            recentReport && sampledAt - sampledReport in RECHECK_MS until RECHECK_MS + CACHE_GUARD_MS -> sampledReport + backoff
            // On slow paths the native repair window already spans the first
            // confirmation. Keep its cadence instead of deferring to the report.
            budgetMs >= MIN_GAP_MS && sampledAt < timeout + REPORT_GUARD_MS ->
                maxOf(timeout, sampledAt + RECHECK_MS)
            budgetMs >= MIN_GAP_MS -> sampledAt + backoff
            pending in timeout + (RECHECK_MS - REPORT_GUARD_MS)..followUp && sampledAt < pending ->
                if (sampledAt <= timeout - RECHECK_MS) minOf(timeout, pending - CACHE_GUARD_MS) else pending
            sampledAt - pending in 0 until CACHE_GUARD_MS && sampledAt in timeout until followUp ->
                if (followUp - sampledAt >= CACHE_GUARD_MS) followUp else followUp + backoff
            sampledAt < timeout + REPORT_GUARD_MS -> maxOf(timeout, sampledAt + RECHECK_MS)
            else -> sampledAt + backoff
        }
    }

    fun beginProbe(): String {
        checks++
        if (extraDue) {
            extraProbes++
            if (quiet) blackoutChecks++
        } else if (previewDue) {
            previewUsed = true
        } else if (quiet) {
            silentProbes++
            blackoutChecks++
        } else {
            probes++
            windowProbes++
        }
        return checkNotNull(previous).id
    }

    // Only the statistics worker may retry. A drain can only wake a
    // confirmed, pending request. Old evidence requires another observation.
    fun controlReady(now: Long, lastFrame: Long, signalAt: Long, available: Boolean,
                     send: () -> Boolean) {
        updateProgress(lastFrame)
        if (!waiting || signalAt !in refusedAt..now) return
        lastControlCheck = now
        if (!available) {
            // A notification or a one-off check cannot postpone the periodic poll.
            if (now >= checkpoint) checkpoint = Long.MAX_VALUE
            // Keep the original deadline when a report preempts the half-way
            // check. A late callback must not move the next opportunity.
            if (now >= midpoint) midpoint = Long.MAX_VALUE
            if (now >= checkAt) scheduleControlCheck(now)
            return
        }
        waiting = false
        if (!armed(now) || now < graceUntil) return
        if (now - confirmedAt !in 0..MIN_GAP_MS) {
            // At the refusal limit there is no timed retry. Retain the
            // pending intent for the next regular report, without polling.
            if (attempts == 3) {
                waiting = true
                checkAt = Long.MAX_VALUE
                midpoint = Long.MAX_VALUE
                checkpoint = Long.MAX_VALUE
            } else retryAt = now
            return
        }
        request(now, send, drained = attempts > 0)
    }

    /** A null metrics object denotes an exceptional, video-only observation. */
    fun observe(now: Long, started: Long, lastFrame: Long, sample: RtcSample?,
                metrics: StreamMetrics?, send: () -> Boolean) {
        beforeStats = Long.MAX_VALUE
        if (sample == null || sample.type != "inbound-rtp" || sample.values["active"] == false ||
            (sample.values["kind"] ?: sample.values["mediaType"]) != "video" ||
            !sample.timestampUs.isFinite() || now - started !in 0..MAX_REPORT_AGE_MS) {
            reset()
            return
        }
        dispatchMargin = (now - started + SAMPLE_MS / 2).coerceAtLeast(SAMPLE_MS)
        val before = previous
        val firstAt = sampledAt
        fun value(row: RtcSample?, key: String) = (row?.values?.get(key) as? Number)?.toLong()
        fun delta(key: String, from: RtcSample? = before): Long? {
            val a = value(from, key) ?: return null
            val b = value(sample, key) ?: return null
            return b - a
        }
        val continuous = before != null && before.id == sample.id && before.timestampUs < sample.timestampUs &&
            value(before, "ssrc") == value(sample, "ssrc") && before.values["codecId"] == sample.values["codecId"] &&
            (delta("packetsReceived") ?: 0) >= 0 && (delta("bytesReceived") ?: 0) >= 0 &&
            (delta("framesDecoded") ?: 0) >= 0
        if (!continuous) reset()
        updateProgress(lastFrame)
        if (continuous && metrics == null && previewDue && previewUsed && firstAt <= progress &&
            started > progress && started - progress < budgetMs) {
            previewAt = started
            preview = sample
            return
        }
        if (continuous && metrics == null && extraDue && firstAt > lastFrame && armed(now)) {
            extraAt = started
            // This observation may advance a confirmed request only. Do not
            // spend a fallback attempt or replace a baseline on weak evidence.
            // A second refresh needs traffic since the last confirmation.
            // Keep the ordinary baseline intact for the scheduled fallback.
            val proof = extraConfirmation ?: before ?: return
            if (sample.timestampUs <= proof.timestampUs) return
            fun extraDelta(key: String) = delta(key, proof)
            if (started - firstAt < SAMPLE_MS || started - lastFrame < maxOf(MIN_GAP_MS, budgetMs) ||
                now < graceUntil || now - started > MIN_GAP_MS || extraDelta("framesDecoded") != 0L ||
                (extraDelta("packetsReceived") ?: 0) < 2 || (extraDelta("bytesReceived") ?: 0) <= 0 ||
                (extraDelta("pliCount") ?: 0) > 0 || (extraDelta("firCount") ?: 0) > 0) return
            // Damage seen before silence cannot by itself prove a broken
            // reference after a blackout. Require fresh damage or four frames.
            val lossEvidence = (damage && !quiet) || (extraDelta("nackCount") ?: 0) > 0 ||
                (extraDelta("packetsLost") ?: 0) > 0
            if (!lossEvidence && (extraDelta("framesReceived") ?: 0) < 4) return
            extraConfirmation = sample
            confirmedAt = started
            waiting = true
            refusedAt = now
            checkAt = now
            return
        }
        val early = preview
        preview = null
        sampledAt = started
        if (metrics != null) {
            reportDue = now + REPORT_INTERVAL_MS
            sampledReport = started
            if (lastFrame > 0 && started - lastFrame in 0..REPORT_GUARD_MS) lastReportFrame = lastFrame
        }
        val pending = waiting
        val refreshed = pending && attempts > 0 && confirmedAt == extraAt
        waiting = false
        previous = sample
        extraConfirmation = null
        if (metrics != null) tune(now, metrics, lastFrame)
        if (!continuous || !armed(now) || lastFrame > started) return
        // The regular report can land between the loss and the first probe.
        // Remember that evidence during the grace period. Any frame clears it.
        if ((delta("pliCount") ?: 0) > 0 || (delta("firCount") ?: 0) > 0) {
            // Allow at least two round trips on short paths. Keep the
            // longer native recovery window under pressure or high RTT.
            graceUntil = now + roundTripMs + if (roundTripMs <= SAMPLE_MS && !pressure) SAMPLE_MS else 120
        }
        damage = damage || (delta("packetsLost") ?: 0) > 0 || (delta("nackCount") ?: 0) > 0 ||
            (delta("retransmittedPacketsReceived") ?: 0) > 0
        val packets = delta("packetsReceived")
        quiet = packets == 0L
        val gap = now - lastFrame
        val usingPreview = firstAt <= lastFrame
        val proof = (if (usingPreview) early else before) ?: return
        val proofAt = if (usingPreview) previewAt else firstAt
        val complete = delta("framesReceived", proof) ?: 0
        // Without explicit loss, require a train of complete frames before
        // shortening the fallback. One late frame alone still gets 650 ms.
        val confirmedStall = complete >= 4 && (delta("bytesReceived", proof) ?: 0) > 0 &&
            started - proofAt >= SAMPLE_MS && started - lastFrame >= maxOf(MIN_GAP_MS, budgetMs) &&
            now - started <= MIN_GAP_MS
        val stalled = confirmedStall || (gap >= REFERENCE_GAP_MS && complete >= 3) || (gap >= REFERENCE_TIMEOUT_MS && complete >= 1)
        // Two samples after the last access unit prove packets are still flowing.
        // Never request on a quiet network, partial statistics or a local display stall.
        if (now - lastFrame < maxOf(budgetMs, MIN_GAP_MS) ||
            started - proofAt < CACHE_GUARD_MS || now < graceUntil ||
            (delta("packetsReceived", proof) ?: 0) < 2 || delta("framesDecoded", proof) != 0L || (!damage && !stalled)) return
        if (usingPreview || (!damage && gap < REFERENCE_GAP_MS && confirmedStall)) {
            // A look-ahead can only advance a request with fresh post-gap
            // traffic. If the queue is busy, leave every retry available.
            if (proof.timestampUs >= sample.timestampUs ||
                (delta("bytesReceived", proof) ?: -1L) < 0) return
            confirmedAt = started
            waiting = true
            refusedAt = now
            checkAt = now
            return
        }
        confirmedAt = started
        if (started < retryAt || attempts >= 3) {
            waiting = pending && attempts <= 3
            if (waiting && metrics != null) {
                // An extra observation operated inside an expired poll window.
                // The next regular sample starts its own checks at delivery.
                if (refreshed) checkAt = now
                // A full report can preempt the conservative check.
                if (checkpoint <= now) advanceMs = now - refusedAt
                checkpoint = now
            }
            return
        }
        // Fast RTP confirmation can precede both the usual confirmation window
        // and a regular report. Keep that opportunity to inspect a blocked
        // channel, without starting another getStats or delaying a drain.
        advanceMs = confirmationLead(firstAt, started, metrics != null)
        request(now, send)
    }

    private fun confirmationLead(firstAt: Long, started: Long, regular: Boolean): Long {
        val anchor = when {
            regular && retryAt + advanceMs > started -> started
            attempts == 0 && firstAt != sampledReport -> minOf(firstAt, progress + budgetMs)
            else -> firstAt
        }
        val due = maxOf(anchor + maxOf(CONFIRM_INTERVAL_MS, roundTripMs), retryAt + advanceMs)
        val aligned = if (due in (reportDue - REPORT_GUARD_MS)..reportDue) reportDue else due
        return (aligned - started).coerceIn(0L, MIN_GAP_MS)
    }

    private fun scheduleControlCheck(now: Long) {
        checkAt = now + CONTROL_RECHECK_MS
        midpoint = now + CONTROL_RECHECK_MS / 2
    }

    private fun request(now: Long, send: () -> Boolean, drained: Boolean = false) {
        attempts++
        if (send()) {
            lastRequest = now
            lastGapMs = now - progress
            requests++
            if (drained) drainRequests++
        } else {
            // Keep the timed fallback if the channel never signals a drain.
            // After three refusals only a verified empty queue can wake
            // the pending request once more, with fresh RTP evidence.
            scheduleControlCheck(now)
            checkpoint = if (advanceMs > 0 && !drained) now + advanceMs else Long.MAX_VALUE
            refusedAt = now
            refused++
            waiting = attempts <= 3
            retryAt = now + if (attempts == 1) (2 * roundTripMs + 230).coerceIn(300, 500)
                else (4 * roundTripMs + 340).coerceIn(450, 800)
        }
    }
}
