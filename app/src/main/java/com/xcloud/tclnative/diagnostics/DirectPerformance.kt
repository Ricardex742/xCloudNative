package com.xcloud.tclnative.diagnostics

import org.json.JSONObject
import org.webrtc.DirectVideoTarget

/** The two clocks describe Surface submissions and MediaCodec notifications, never physical scanout. */
data class DirectIntervals(val count: Int, val over25Ms: Int, val over33Ms: Int, val over50Ms: Int, val maxUs: Long,
                           val under8Ms: Int = 0) {
    internal fun json() = JSONObject().put("count", count).put("over25Ms", over25Ms)
        .put("over33Ms", over33Ms).put("over50Ms", over50Ms).put("maxUs", maxUs).put("under8Ms", under8Ms)

    internal companion object {
        fun read(row: JSONObject): DirectIntervals? {
            val value = DirectIntervals(row.optInt("count", -1), row.optInt("over25Ms", -1),
                row.optInt("over33Ms", -1), row.optInt("over50Ms", -1), row.optLong("maxUs", -1),
                row.optInt("under8Ms", -1))
            return value.takeIf { it.count in 0..1_000_000 && it.over25Ms in 0..it.count &&
                it.over33Ms in 0..it.over25Ms && it.over50Ms in 0..it.over33Ms && it.under8Ms in 0..(it.count - it.over25Ms) && it.maxUs >= 0 }
        }
    }
}

/** Aggregate only. Missing notifications do not establish that the display lost a frame. */
data class DirectFeedback(
    val matched: Int, val unmatched: Int, val betweenMatches: Long, val maxRenderUs: Long,
    val delayedCallbacks: Int, val maxCallbackDelayUs: Long, val adjusted: Int, val maxLeadUs: Long
) {
    internal fun json() = JSONObject().put("matched",matched).put("unmatched",unmatched)
        .put("betweenMatches",betweenMatches).put("maxRenderUs",maxRenderUs)
        .put("delayedCallbacks",delayedCallbacks).put("maxCallbackDelayUs",maxCallbackDelayUs)
        .put("adjusted",adjusted).put("maxLeadUs",maxLeadUs)

    internal companion object {
        fun read(row: JSONObject?): DirectFeedback? {
            if (row == null) return null
            fun count(key: String) = row.optInt(key,-1).takeIf { it in 0..1_000_000 }
            fun duration(key: String) = row.optLong(key,-1L).takeIf { it >= 0 }
            return DirectFeedback(count("matched") ?: return null, count("unmatched") ?: return null,
                duration("betweenMatches") ?: return null, duration("maxRenderUs") ?: return null,
                count("delayedCallbacks") ?: return null, duration("maxCallbackDelayUs") ?: return null,
                count("adjusted") ?: return null, duration("maxLeadUs") ?: return null)
                .takeIf { it.delayedCallbacks <= it.matched + it.unmatched && it.maxLeadUs <= 3000 }
        }
    }
}

data class DirectMinute internal constructor(
    val ms: Long, val route: PresentationRoute, val input: DirectIntervals,
    val submitted: DirectIntervals, val rendered: DirectIntervals,
    val superseded: Int, val inputTimeouts: Int, val lateSubmitted: Int, val maxDecodeUs: Long, val maxReleaseUs: Long,
    val menuOpened: Int, val menuDrawn: Int, val menuRetried: Int, val menuTimeouts: Int,
    val feedback: DirectFeedback? = null, val menuCommitted: Int = 0
) {
    internal fun json() = JSONObject().put("ms", ms).put("route", route.name)
        .put("input", input.json()).put("submitted", submitted.json()).put("rendered", rendered.json())
        .put("superseded", superseded).put("inputTimeouts", inputTimeouts).put("lateSubmitted", lateSubmitted)
        .put("maxDecodeUs", maxDecodeUs).put("maxReleaseUs", maxReleaseUs)
        .put("menuOpened", menuOpened).put("menuDrawn", menuDrawn)
        .put("menuRetried", menuRetried).put("menuTimeouts", menuTimeouts)
        .put("feedback",feedback?.json()).put("menuCommitted",menuCommitted)

    internal companion object {
        const val LIMIT = 150
        fun read(row: JSONObject): DirectMinute? {
            val route = PresentationRoute.entries.firstOrNull { it.name == row.optString("route") && it != PresentationRoute.EGL }
                ?: return null
            val input = DirectIntervals.read(row.optJSONObject("input") ?: return null) ?: return null
            val submitted = DirectIntervals.read(row.optJSONObject("submitted") ?: return null) ?: return null
            val rendered = DirectIntervals.read(row.optJSONObject("rendered") ?: return null) ?: return null
            fun count(key: String) = row.optInt(key, -1).takeIf { it in 0..1_000_000 }
            return DirectMinute(row.optLong("ms", -1).takeIf { it >= 0 } ?: return null, route, input, submitted, rendered,
                count("superseded") ?: return null, count("inputTimeouts") ?: return null,
                count("lateSubmitted")?.takeIf { it <= submitted.count } ?: return null,
                row.optLong("maxDecodeUs", -1).takeIf { it >= 0 } ?: return null,
                row.optLong("maxReleaseUs", -1).takeIf { it >= 0 } ?: return null,
                count("menuOpened") ?: return null, count("menuDrawn") ?: return null,
                count("menuRetried") ?: return null, count("menuTimeouts") ?: return null,
                DirectFeedback.read(row.optJSONObject("feedback")),
                if (row.has("menuCommitted")) count("menuCommitted") ?: return null else 0)
        }
    }
}

internal enum class DirectMenuEvent { OPEN, DRAW, RETRY, TIMEOUT, COMMIT }

/** One small mutable bucket per visible minute. No frame references, identifiers or per-frame allocations. */
internal class DirectPerformance : DirectVideoTarget.Measurements {
    private class Intervals {
        var count = 0
        var under8 = 0
        var over25 = 0
        var over33 = 0
        var over50 = 0
        var maxNs = 0L
        fun add(now: Long, previous: Long) {
            count++
            if (previous < 0) return
            val gap = now - previous
            maxNs = maxOf(maxNs, gap)
            if (gap < 8_000_000) under8++
            if (gap > 25_000_000) over25++
            if (gap > 33_000_000) over33++
            if (gap > 50_000_000) over50++
        }
        fun snapshot() = DirectIntervals(count, over25, over33, over50, maxNs / 1000, under8)
    }

    private class Bucket(val ms: Long, val route: PresentationRoute) {
        val input = Intervals()
        val submitted = Intervals()
        val rendered = Intervals()
        var superseded = 0
        var timeouts = 0
        var late = 0
        var decodeNs = 0L
        var releaseNs = 0L
        var opened = 0
        var drawn = 0
        var retried = 0
        var missed = 0
        var committed = 0
        var matched = 0
        var unmatched = 0
        var between = 0L
        var maxRender = 0L
        var delayed = 0
        var maxDelay = 0L
        var adjusted = 0
        var maxLead = 0L
        fun snapshot() = DirectMinute(ms, route, input.snapshot(), submitted.snapshot(), rendered.snapshot(), superseded,
            timeouts, late, decodeNs / 1000, releaseNs / 1000, opened, drawn, retried, missed,
            if (matched + unmatched + adjusted == 0) null else DirectFeedback(matched, unmatched, between,
                maxRender / 1000, delayed, maxDelay / 1000, adjusted, maxLead / 1000), committed)
    }

    internal var latency: NativeLatencyTrace? = null
    private val rows = ArrayDeque<Bucket>()
    private var route = PresentationRoute.DIRECT
    private var originNs = -1L
    private var visible = true
    private var inputNs = -1L
    private var firstNs = -1L
    private var submittedNs = -1L
    private var renderedNs = -1L
    private var segment = true
    private var finished = false

    @Synchronized fun begin(nowMs: Long) { originNs = nowMs * 1_000_000 }

    @Synchronized override fun started(route: String) {
        this.route = PresentationRoute.entries.firstOrNull { it.name == route && it != PresentationRoute.EGL }
            ?: PresentationRoute.DIRECT
        reset()
    }

    @Synchronized fun reset(foreground: Boolean? = null) {
        if (foreground != null) visible = foreground
        inputNs = -1L
        firstNs = -1L
        submittedNs = -1L
        renderedNs = -1L
        segment = true
    }

    private fun bucket(atNs: Long): Bucket? {
        if (finished || !visible || originNs < 0 || atNs < originNs) return null
        val ms = ((atNs - originNs) / 60_000_000_000L) * 60_000L
        val last = rows.lastOrNull()
        if (!segment && last != null) {
            if (last.ms == ms) return last
            // A batch of codec notifications can straddle a minute boundary.
            if (ms < last.ms) return rows.lastOrNull { it.ms == ms && it.route == route }
        }
        if (rows.size >= DirectMinute.LIMIT) rows.removeFirst()
        segment = false
        return Bucket(ms, route).also(rows::addLast)
    }

    @Synchronized override fun input(atNs: Long) {
        val row = bucket(atNs) ?: return
        row.input.add(atNs, inputNs)
        inputNs = atNs
    }

    @Synchronized override fun output(atNs: Long, ageNs: Long, releaseNs: Long, superseded: Boolean) {
        val row = bucket(atNs) ?: return
        row.decodeNs = maxOf(row.decodeNs, ageNs)
        row.releaseNs = maxOf(row.releaseNs, releaseNs)
        if (superseded) {
            row.superseded++
            return
        }
        if (ageNs >= 50_000_000) row.late++
        if (firstNs < 0) firstNs = atNs - releaseNs
        if (submittedNs >= 0 && atNs > submittedNs) latency?.directGap(atNs, atNs - submittedNs, feedback = false)
        row.submitted.add(atNs, submittedNs)
        submittedNs = atNs
    }

    @Synchronized override fun rendered(atNs: Long) {
        if (firstNs < 0 || atNs < firstNs || atNs <= renderedNs) return
        val row = bucket(atNs) ?: return
        if (renderedNs >= 0 && atNs > renderedNs) latency?.directGap(atNs, atNs - renderedNs, feedback = true)
        row.rendered.add(atNs, renderedNs)
        renderedNs = atNs
    }

    @Synchronized override fun adjusted(atNs: Long, leadNs: Long) {
        val row = bucket(atNs) ?: return
        row.adjusted++
        row.maxLead = maxOf(row.maxLead, leadNs)
    }

    @Synchronized override fun feedback(atNs: Long, deliveryNs: Long, releaseToRenderNs: Long, intervening: Long) {
        if (firstNs < 0 || atNs < firstNs) return
        val row = bucket(atNs) ?: return
        if (releaseToRenderNs < 0) row.unmatched++ else {
            row.matched++
            if (renderedNs >= 0) row.between += intervening
            row.maxRender = maxOf(row.maxRender, releaseToRenderNs)
        }
        if (deliveryNs > 33_000_000L) row.delayed++
        row.maxDelay = maxOf(row.maxDelay, deliveryNs)
        rendered(atNs)
    }

    @Synchronized override fun inputTimeout(atNs: Long) {
        val row = bucket(atNs) ?: return
        row.timeouts++
    }

    @Synchronized fun menu(nowMs: Long, event: DirectMenuEvent) {
        val row = bucket(nowMs * 1_000_000) ?: return
        when (event) {
            DirectMenuEvent.OPEN -> row.opened++
            DirectMenuEvent.DRAW -> row.drawn++
            DirectMenuEvent.COMMIT -> row.committed++
            DirectMenuEvent.RETRY -> row.retried++
            DirectMenuEvent.TIMEOUT -> row.missed++
        }
    }

    @Synchronized fun snapshot(): List<DirectMinute> = rows.map { it.snapshot() }

    @Synchronized fun finish(): List<DirectMinute> {
        finished = true
        return snapshot()
    }
}
