package com.xcloud.tclnative.diagnostics

import com.xcloud.tclnative.settings.MarkerShortcut
import com.xcloud.tclnative.webrtc.StreamMetrics
import org.json.JSONArray
import org.json.JSONObject

private const val BEFORE = 5
private const val AFTER = 3
private const val MARKS = 3
private const val WINDOW = BEFORE + AFTER + 1
private const val SECOND = 1_000_000_000L

private enum class Delay {
    androidKey, androidMotion, buttonQueue, triggerQueue, stickQueue, buttonEventToChannel,
    triggerEventToChannel, stickEventToChannel, scheduler, capacityCheck, send, codec, codecGap,
    trackGap, rendererWait, draw, drawToEgl, eglGap, directSubmitGap, directFeedbackGap
}

private enum class Value {
    segment, bufferedBytesMax, blocked, refreshDeferred, acceptedReports, stickReplaced,
    frameFirst, frameLast, ambiguous, over33Ms, over50Ms, received, decoded, dropped,
    rtcIntervalMs, rttUs, jitterUs, bufferUs, audioBufferUs
}

/** Export only bounded numeric observations. Missing stages never become zero-duration samples. */
class NativeLatencyReport private constructor(
    val marksMs: List<Long>, private val total: Row, private val seconds: List<Row>
) {
    internal class Row(val ms: Long, val counters: Map<String, Long>, val timings: Map<String, List<Long>>) {
        fun json() = JSONObject().put("ms", ms).apply {
            counters.forEach { (key, v) -> put(key, v) }
            timings.forEach { (key, v) -> put(key, JSONArray(v)) }
        }
    }

    internal fun json() = JSONObject().put("clock", "elapsedRealtime").put("marksMs", JSONArray(marksMs))
        .put("timingColumns", "count,p50UpperUs,p95UpperUs,p99UpperUs,maxUs,peakAtMs")
        .put("physicalPresentation", "UNAVAILABLE").put("channel", "LOCAL_ACCEPTANCE")
        .put("total", total.json()).put("seconds", JSONArray(seconds.map { it.json() }))

    companion object {
        internal fun of(marks: List<Long>, total: Row, rows: List<Row>) = NativeLatencyReport(marks, total, rows)
        internal fun read(raw: JSONObject?): NativeLatencyReport? {
            fun row(obj: JSONObject?): Row? {
                val ms = obj?.optLong("ms", -1)?.takeIf { it >= 0 } ?: return null
                val values = Value.entries.mapNotNull { v ->
                    obj.optLong(v.name, -1).takeIf { it >= 0 }?.let { v.name to it }
                }.toMap()
                val times = Delay.entries.mapNotNull { d ->
                    val a = obj.optJSONArray(d.name)?.takeIf { it.length() == 6 } ?: return@mapNotNull null
                    val data = List(6) { a.optLong(it, -1) }
                    if (data.first() > 0 && data.all { it >= 0 }) d.name to data else null
                }.toMap()
                return Row(ms, values, times)
            }
            val total = row(raw?.optJSONObject("total")) ?: return null
            val marks = raw?.optJSONArray("marksMs") ?: return null
            val rows = raw.optJSONArray("seconds") ?: return null
            return of((0 until minOf(marks.length(), MARKS)).mapNotNull { marks.optLong(it, -1).takeIf { ms -> ms >= 0 } },
                total, (0 until minOf(rows.length(), MARKS * WINDOW)).mapNotNull { row(rows.optJSONObject(it)) })
        }
    }
}

// 0.25 ms bins up to 8 ms, 1 ms up to 40, then 4 ms up to 160 and an overflow bin.
// A percentile is an upper bound capped by the exact maximum, never a midpoint estimate.
private class Bucket {
    var second = -1L
    private val values = LongArray(Value.entries.size)
    private val count = IntArray(Delay.entries.size)
    private val peak = LongArray(count.size)
    private val at = LongArray(count.size)
    private val bins = IntArray(count.size * 96)

    fun reset(s: Long) {
        second = s
        values.fill(-1)
        count.fill(0)
        peak.fill(0)
        bins.fill(0)
    }

    fun increment(k: Value) { values[k.ordinal] = maxOf(0, values[k.ordinal]) + 1 }
    fun value(k: Value, n: Long) { if (n >= 0) values[k.ordinal] = n }
    fun max(k: Value, n: Long) { values[k.ordinal] = maxOf(n, values[k.ordinal]) }
    fun first(k: Value, n: Long) { if (values[k.ordinal] < 0) values[k.ordinal] = n }

    fun add(k: Delay, ns: Long, ms: Long) {
        if (ns < 0) return
        val i = k.ordinal
        val us = (ns + 999) / 1000
        val bin = when {
            us <= 8000 -> (us + 249) / 250
            us <= 40000 -> 32 + (us - 7001) / 1000
            us <= 160000 -> 64 + (us - 36001) / 4000
            else -> 95L
        }
        bins[i * 96 + bin.toInt()]++
        if (count[i]++ == 0 || us > peak[i]) { peak[i] = us; at[i] = ms }
    }

    fun snapshot(): NativeLatencyReport.Row {
        val timings = Delay.entries.mapNotNull { d ->
            val i = d.ordinal
            val n = count[i].toLong()
            if (n == 0L) return@mapNotNull null
            fun bound(p: Int): Long {
                var left = (n * p + 99) / 100
                for (j in 0..94) {
                    left -= bins[i * 96 + j]
                    if (left <= 0) return minOf(peak[i], when {
                        j <= 32 -> j * 250L
                        j <= 64 -> 8000L + (j - 32) * 1000L
                        else -> 40000L + (j - 64) * 4000L
                    })
                }
                return peak[i]
            }
            d.name to listOf(n, bound(50), bound(95), bound(99), peak[i], at[i])
        }.toMap()
        return NativeLatencyReport.Row(second * 1000, Value.entries.mapNotNull {
            val n = values[it.ordinal]
            if (n < 0) null else it.name to n
        }.toMap(), timings)
    }
}

/** Session-owned. No frame, key code, stick value, MediaCodec PTS or identity is retained. */
class NativeLatencyTrace internal constructor() {
    private val total = Bucket().apply { reset(0) }
    private val marks = ArrayList<Long>(MARKS)
    private val retained = ArrayList<Bucket>(MARKS * WINDOW + BEFORE + 2)
    private var start = -1L
    private var segment = 0L
    private var lastTrack = -1L
    private var lastCodec = -1L
    private var lastEgl = -1L
    private var pending = -1L
    private var sequence = 0L
    private var visible = true
    private var bothDown = false
    private var markerMask = MarkerShortcut().mask

    // UI thread, like buttons(). Never read preferences in a controller callback.
    internal fun configureMarker(shortcut: MarkerShortcut, held: Int) {
        markerMask = shortcut.mask
        bothDown = markerMask != 0 && held and markerMask == markerMask
    }

    // Primary physical pad only. Observe the chord after forwarding both buttons.
    internal fun buttons(mask: Int, now: () -> Long): Boolean {
        if (markerMask == 0) return false
        val both = mask and markerMask == markerMask
        if (bothDown == both) return false
        bothDown = both
        return both && mark(now())
    }
    private var current: Bucket? = null

    @Synchronized internal fun begin(ms: Long) { start = ms * 1_000_000 }
    @Synchronized internal fun reset(foreground: Boolean? = null) {
        if (foreground != null) visible = foreground
        segment++
        lastTrack = -1; lastCodec = -1; lastEgl = -1; pending = -1
    }

    private fun marked(s: Long) = marks.any { s - it / 1000 in -BEFORE.toLong()..AFTER.toLong() }

    @Synchronized internal fun mark(ns: Long): Boolean {
        if (!visible || start < 0 || ns < start) return false
        val ms = (ns - start) / 1_000_000
        if (ms - (marks.lastOrNull() ?: -10_000) < WINDOW * 1000) return false
        if (marks.size == MARKS) marks.removeAt(0)
        marks.add(ms)
        return true
    }

    // Only the rolling tail and three marked windows survive. Recycle histogram storage.
    private fun bucket(ns: Long): Bucket? {
        if (!visible || start < 0 || ns < start) return null
        val s = (ns - start) / SECOND
        val last = current
        if (last != null && last.second == s) return last
        if (last != null && last.second > s) return retained.lastOrNull { it.second == s }
        val old = retained.indexOfFirst { it.second < s - BEFORE - 1 && !marked(it.second) }
        val b = if (old < 0) Bucket() else retained.removeAt(old)
        b.reset(s)
        retained.add(b)
        current = b
        return b
    }

    private inline fun observe(ns: Long, update: Bucket.(Long) -> Unit) {
        val b = bucket(ns) ?: return
        val ms = (ns - start) / 1_000_000
        b.value(Value.segment, segment)
        b.update(ms)
        total.update(ms)
    }

    @Synchronized internal fun android(ns: Long, ageMs: Long, key: Boolean) = observe(ns) {
        if (ageMs >= 0) add(if (key) Delay.androidKey else Delay.androidMotion, ageMs * 1_000_000, it)
    }

    @Synchronized internal fun poll(ns: Long, schedulerNs: Long, queryNs: Long, bytes: Long, blocked: Boolean, deferred: Boolean) = observe(ns) {
        add(Delay.scheduler, schedulerNs, it)
        add(Delay.capacityCheck, queryNs, it)
        max(Value.bufferedBytesMax, bytes)
        if (blocked) increment(Value.blocked)
        if (deferred) increment(Value.refreshDeferred)
    }

    @Synchronized internal fun sent(ns: Long, duration: Long) = observe(ns) {
        increment(Value.acceptedReports)
        add(Delay.send, duration, it)
    }

    @Synchronized internal fun accepted(ns: Long, queued: Long, event: Long, button: Boolean, trigger: Boolean, stick: Boolean) = observe(ns) {
        if (button) add(Delay.buttonQueue, ns - queued, it)
        if (trigger) add(Delay.triggerQueue, ns - queued, it)
        if (stick) add(Delay.stickQueue, ns - queued, it)
        if (event >= 0 && event <= queued) {
            if (button) add(Delay.buttonEventToChannel, ns - event, it)
            if (trigger) add(Delay.triggerEventToChannel, ns - event, it)
            if (stick) add(Delay.stickEventToChannel, ns - event, it)
        }
    }

    @Synchronized internal fun replaced(ns: Long) = observe(ns) { increment(Value.stickReplaced) }

    @Synchronized internal fun codec(ns: Long, duration: Long) {
        observe(ns) {
            add(Delay.codec, duration, it)
            if (lastCodec >= 0) add(Delay.codecGap, ns - lastCodec, it)
        }
        lastCodec = ns
    }

    @Synchronized internal fun track(ns: Long, immediate: Boolean) {
        sequence++
        observe(ns) {
            first(Value.frameFirst, sequence)
            value(Value.frameLast, sequence)
            if (lastTrack >= 0) add(Delay.trackGap, ns - lastTrack, it)
        }
        lastTrack = ns
        // Only pair an unambiguous single arrival with the next draw.
        pending = if (!immediate) -1 else if (pending == -1L) ns else -2
    }

    @Synchronized internal fun drawing(ns: Long) {
        val queued = pending
        pending = -1
        observe(ns) {
            if (queued >= 0 && ns >= queued) add(Delay.rendererWait, ns - queued, it)
            else if (queued != -1L) increment(Value.ambiguous)
        }
    }

    // Codec notifications can be sparse. Do not label them as physical presentation or EGL.
    @Synchronized internal fun directGap(ns: Long, gap: Long, feedback: Boolean) {
        observe(ns) { add(if (feedback) Delay.directFeedbackGap else Delay.directSubmitGap, gap, it) }
    }

    @Synchronized internal fun submitted(ns: Long, begin: Long, end: Long) {
        observe(ns) {
            if (lastEgl >= 0) {
                val gap = ns - lastEgl
                add(Delay.eglGap, gap, it)
                if (gap > 33_000_000) increment(Value.over33Ms)
                if (gap > 50_000_000) increment(Value.over50Ms)
            }
            if (begin > 0 && end in begin..ns) {
                add(Delay.draw, end - begin, it)
                add(Delay.drawToEgl, ns - end, it)
            }
        }
        lastEgl = ns
    }

    @Synchronized internal fun sample(ns: Long, m: StreamMetrics, audioMs: Double?) {
        val b = bucket(ns) ?: return
        fun measure(v: Value, ms: Double?) {
            if (ms != null && ms.isFinite() && ms >= 0) b.value(v, (ms * 1000).toLong())
        }
        b.value(Value.segment, segment)
        m.receivedFrames?.let { b.value(Value.received, it) }
        m.decodedFrames?.let { b.value(Value.decoded, it) }
        m.droppedFrames?.let { b.value(Value.dropped, it) }
        measure(Value.rtcIntervalMs, m.intervalSeconds)
        measure(Value.rttUs, m.rttMs)
        measure(Value.jitterUs, m.jitterMs)
        measure(Value.bufferUs, m.jitterBufferMs)
        measure(Value.audioBufferUs, audioMs)
    }

    @Synchronized internal fun snapshot(): NativeLatencyReport? {
        if (current == null) return null
        return NativeLatencyReport.of(marks.toList(), total.snapshot(), retained.filter { marked(it.second) }.map { it.snapshot() })
    }
}
