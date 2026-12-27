package com.xcloud.tclnative.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import com.xcloud.tclnative.webrtc.InputMetrics
import com.xcloud.tclnative.webrtc.StreamMetrics
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.ImageGpuTimer
import java.util.ArrayDeque
import kotlin.math.roundToLong

/** Measurements from SurfaceView's EGL worker. The callback after swap is not a panel timestamp. */
data class ImageMinute internal constructor(
    val ms: Long, val submissions: Int, val gapBins: List<Int>, val gpuState: String,
    val metrics: Map<String, Long>, val stages: Map<String, ImageStageTime>
) {
    internal fun json() = JSONObject().put("ms", ms).put("submissions", submissions)
        .put("gapBins", JSONArray(gapBins)).put("gpuState", gpuState)
        .put("gpu", JSONObject().also { gpu -> stages.forEach { (k, v) -> gpu.put(k, v.json()) } })
        .apply { metrics.forEach { (k, v) -> put(k, v) } }

    internal companion object {
        // Two hours plus a margin, independent of the progressively downsampled RTC graph.
        const val LIMIT = 150
        val boundsMs = listOf(12, 16, 17, 20, 25, 33, 50, 100)
        private val fields = listOf("gapP95Us", "gapP99Us", "gapMaxUs", "over25Ms", "over33Ms", "over50Ms",
            "gapTotalUs", "drawMeanUs", "drawMaxUs", "drawToSubmitMeanUs", "drawToSubmitMaxUs", "drawSamples",
            "gpuFrameSamples", "gpuFrameMeanUs", "gpuFrameMaxUs", "gpuOverBudget60",
            "gpuUhdSamples", "gpuUhdMeanUs", "gpuUhdMaxUs", "gpuUhdOverBudget60",
            "gpuRejected", "maxThermalStatus", "maxThermalHeadroomMilli", "maxPssKiB", "maxHeapKiB",
            "maxNativeHeapKiB", "minAvailableMiB", "memoryPressure", "peakTargetsKiB", "targetGrowths",
            "targetShrinks", "pacingSamples", "pacingMeanUs", "pacingMaxUs", "pacingReplaced",
            "localFpsLimited", "inputSchedulerMaxUs", "inputEdges", "inputQueueMeanUs", "received", "decoded", "dropped", "cpuMeanMsPerSecond", "decodeMeanUs")

        fun read(row: JSONObject): ImageMinute? {
            val ms = row.optLong("ms", -1)
            val count = row.optInt("submissions", -1)
            val bins = row.optJSONArray("gapBins") ?: return null
            if (ms < 0 || count !in 0..1_000_000 || bins.length() != boundsMs.size + 1) return null
            val gaps = List(bins.length()) { bins.optInt(it, -1) }
            if (gaps.any { it !in 0..count } || gaps.sum() > count) return null
            val state = ImageGpuTimer.State.entries.firstOrNull { it.name == row.optString("gpuState") } ?: return null
            val metrics = buildMap {
                for (key in fields) row.optLong(key, -1).takeIf { it >= 0 }?.let { put(key, it) }
            }
            val gpu = row.optJSONObject("gpu")
            val stages = buildMap {
                for (stage in ImageGpuTimer.Stage.entries) {
                    val time = gpu?.optJSONObject(stage.name) ?: continue
                    val n = time.optInt("samples", 0)
                    val mean = time.optLong("meanUs", -1)
                    val peak = time.optLong("maxUs", -1)
                    if (n > 0 && mean in 0..peak) put(stage.name, ImageStageTime(n, mean, peak))
                }
            }
            return ImageMinute(ms, count, gaps, state.name, metrics, stages)
        }
    }
}

data class ImageStageTime(val samples: Int, val meanUs: Long, val maxUs: Long) {
    internal fun json() = JSONObject().put("samples", samples).put("meanUs", meanUs).put("maxUs", maxUs)
}

internal data class ImageResources(val pssKiB: Long?, val heapKiB: Long, val nativeHeapKiB: Long?,
    val availableMiB: Long?, val low: Boolean, val headroom: Float?) {
    companion object {
        /** Called on an IO worker at most twice a minute. Headroom is a ratio, not degrees. */
        fun read(context: Context): ImageResources {
            val info = runCatching {
                context.getSystemService(ActivityManager::class.java)?.let { ActivityManager.MemoryInfo().also(it::getMemoryInfo) }
            }.getOrNull()
            val headroom = if (Build.VERSION.SDK_INT >= 30) runCatching {
                context.getSystemService(PowerManager::class.java)?.getThermalHeadroom(0)
            }.getOrNull() else null
            val runtime = Runtime.getRuntime()
            return ImageResources(runCatching { Debug.getPss() }.getOrNull()?.takeIf { it > 0 },
                (runtime.totalMemory() - runtime.freeMemory()) / 1024,
                runCatching { Debug.getNativeHeapAllocatedSize() / 1024 }.getOrNull(),
                info?.availMem?.div(1048576), info?.lowMemory == true, headroom)
        }
    }
}

private class Timing {
    var n = 0
    private var total = 0L
    private var peak = 0L
    fun add(ns: Long) {
        n++
        total += ns
        peak = maxOf(peak, ns)
    }
    fun summary() = ImageStageTime(n, total / n / 1000, peak / 1000)
}

private class Window(val ms: Long) {
    var submissions = 0
    private val bins = IntArray(ImageMinute.boundsMs.size + 1)
    // Upper edges in 0.25 ms steps to 128 ms. Overflow uses the observed maximum.
    private val fine = IntArray(514)
    private var gapCount = 0
    private var gapMax = 0L
    private var gapTotal = 0L
    val draw = Timing()
    val toSubmit = Timing()
    val pacing = Timing()
    var replaced = 0L
    var limited = 0L
    var edges = 0L
    var edgeNs = 0L
    var state = ImageGpuTimer.State.PENDING
    val gpu = Array(ImageGpuTimer.Stage.entries.size) { Timing() }
    val gpuFrame = Timing()
    val uhdFrame = Timing()
    var uhdOverBudget60 = 0L
    var uhdAtNs = -1L
    var gpuOverBudget60 = 0L
    var rejected = 0
    var peakBytes = 0L
    var growths = 0
    var shrinks = 0
    val metrics = mutableMapOf<String, Long>()
    private val cpu = Timing()
    private val decode = Timing()

    fun gap(ns: Long) {
        gapCount++
        gapMax = maxOf(gapMax, ns)
        gapTotal += ns
        fine[minOf(fine.lastIndex.toLong(), 1 + (ns - 1) / 250000).toInt()]++
        var i = 0
        while (i < bins.lastIndex && ns > ImageMinute.boundsMs[i] * 1_000_000L) i++
        bins[i]++
    }

    private fun percentileUs(p: Int): Long {
        var left = (gapCount * p + 99) / 100
        for (i in 0 until fine.lastIndex) {
            left -= fine[i]
            if (left <= 0) return minOf(gapMax / 1000, i * 250L)
        }
        return gapMax / 1000
    }

    fun peak(key: String, n: Long?) {
        if (n != null && n >= 0) metrics[key] = maxOf(metrics[key] ?: 0, n)
    }

    fun sample(m: StreamMetrics, thermal: Int?) {
        fun sum(key: String, n: Long?) {
            if (n != null && n >= 0) metrics[key] = (metrics[key] ?: 0) + n
        }
        sum("received", m.receivedFrames)
        sum("decoded", m.decodedFrames)
        sum("dropped", m.droppedFrames)
        m.processCpuMsPerSecond?.takeIf { it.isFinite() && it >= 0 }?.let { cpu.add((it * 1e6).roundToLong()) }
        m.decodeMs?.takeIf { it.isFinite() && it >= 0 }?.let { decode.add((it * 1e6).roundToLong()) }
        if (thermal != null && thermal in 0..6) peak("maxThermalStatus", thermal.toLong())
    }

    fun snapshot(): ImageMinute {
        if (gapCount > 0) {
            metrics["gapP95Us"] = percentileUs(95)
            metrics["gapP99Us"] = percentileUs(99)
            metrics["gapMaxUs"] = gapMax / 1000
            metrics["gapTotalUs"] = gapTotal / 1000
            for (limit in listOf(25, 33, 50)) {
                metrics["over" + limit + "Ms"] = bins.drop(ImageMinute.boundsMs.indexOf(limit) + 1).sum().toLong()
            }
        }
        if (draw.n > 0) {
            metrics["drawSamples"] = draw.n.toLong()
            metrics["drawMeanUs"] = draw.summary().meanUs
            metrics["drawMaxUs"] = draw.summary().maxUs
            metrics["drawToSubmitMeanUs"] = toSubmit.summary().meanUs
            metrics["drawToSubmitMaxUs"] = toSubmit.summary().maxUs
        }
        if (pacing.n > 0) {
            val t = pacing.summary()
            metrics["pacingSamples"] = pacing.n.toLong()
            metrics["pacingMeanUs"] = t.meanUs
            metrics["pacingMaxUs"] = t.maxUs
            metrics["pacingReplaced"] = replaced
        }
        if (limited > 0) metrics["localFpsLimited"] = limited
        if (edges > 0) {
            metrics["inputEdges"] = edges
            metrics["inputQueueMeanUs"] = edgeNs / edges / 1000
        }
        if (cpu.n > 0) metrics["cpuMeanMsPerSecond"] = cpu.summary().meanUs / 1000
        if (decode.n > 0) metrics["decodeMeanUs"] = decode.summary().meanUs
        if (uhdFrame.n > 0) {
            val uhd = uhdFrame.summary()
            metrics["gpuUhdSamples"] = uhd.samples.toLong()
            metrics["gpuUhdMeanUs"] = uhd.meanUs
            metrics["gpuUhdMaxUs"] = uhd.maxUs
            metrics["gpuUhdOverBudget60"] = uhdOverBudget60
        }
        if (gpuFrame.n > 0) {
            val frame = gpuFrame.summary()
            metrics["gpuFrameSamples"] = frame.samples.toLong()
            metrics["gpuFrameMeanUs"] = frame.meanUs
            metrics["gpuFrameMaxUs"] = frame.maxUs
            metrics["gpuOverBudget60"] = gpuOverBudget60
        }
        metrics["gpuRejected"] = rejected.toLong()
        metrics["peakTargetsKiB"] = peakBytes / 1024
        metrics["targetGrowths"] = growths.toLong()
        metrics["targetShrinks"] = shrinks.toLong()
        val stages = buildMap {
            for (stage in ImageGpuTimer.Stage.entries) {
                val t = gpu[stage.ordinal]
                if (t.n > 0) put(stage.name, t.summary())
            }
        }
        return ImageMinute(ms, submissions, bins.toList(), state.name, metrics.toMap(), stages)
    }
}

/** Only primitives on the frame path. No GL calls, IO, JSON or percentile scans under this lock. */
internal class ImagePerformance : ImageGpuTimer.Sink {
    private val minutes = ArrayDeque<Window>()
    private var startMs = -1L
    private var visible = true
    private var lastNs = -1L
    private var bytes = 0L
    private var nextProbe = 0L
    private var lastEdges = -1L
    private var lastEdgeNs = 0L

    @Volatile var latency: NativeLatencyTrace? = null
    private var lightGpuSinceMs = -1L
    private var lastGpuMs = -1L

    @Synchronized fun begin(nowMs: Long) {
        startMs = nowMs
        latency?.begin(nowMs)
    }

    @Synchronized fun reset(foreground: Boolean? = null) {
        latency?.reset(foreground)
        lightGpuSinceMs = -1L
        lastGpuMs = -1L
        if (foreground != null) visible = foreground
        lastNs = -1
        lastEdges = -1
        bytes = 0
    }

    private fun window(nowMs: Long): Window? {
        if (!visible || startMs < 0 || nowMs < startMs) return null
        val ms = (nowMs - startMs) / 60000 * 60000
        val last = minutes.peekLast()
        if (last != null && last.ms == ms) return last
        if (last != null && last.ms > ms) return minutes.lastOrNull { it.ms == ms }
        if (minutes.size == ImageMinute.LIMIT) minutes.removeFirst()
        return Window(ms).also { minutes.addLast(it) }
    }

    @Synchronized fun submitted(nowNs: Long, drawStartNs: Long, drawEndNs: Long, targets: Long, state: ImageGpuTimer.State) {
        val w = window(nowNs / 1_000_000) ?: return
        if (lastNs >= 0 && nowNs <= lastNs) return
        latency?.submitted(nowNs, drawStartNs, drawEndNs)
        if (lastNs >= 0) w.gap(nowNs - lastNs)
        w.submissions++
        lastNs = nowNs
        if (drawStartNs > 0 && drawEndNs in drawStartNs..nowNs) {
            w.draw.add(drawEndNs - drawStartNs)
            w.toSubmit.add(nowNs - drawEndNs)
        }
        w.state = state
        w.peakBytes = maxOf(w.peakBytes, targets)
        if (targets > bytes) w.growths++ else if (targets < bytes) w.shrinks++
        bytes = targets
    }

    @Synchronized override fun result(atNs: Long, stage: ImageGpuTimer.Stage, durationNs: Long) {
        val w = window(atNs / 1_000_000) ?: return
        w.gpu[stage.ordinal].add(durationNs)
        // Label from the sampled frame. The current Surface may already
        // have changed by the time the asynchronous results arrive.
        if (stage == ImageGpuTimer.Stage.TV_SCALE) w.uhdAtNs = atNs
    }

    // Use the existing asynchronous GPU queries. A new sample normally arrives
    // every 31 frames, with one more batch of delay before it becomes available.
    @Synchronized override fun completed(atNs: Long, totalNs: Long) {
        val ms = atNs / 1_000_000
        val w = window(ms)
        if (w != null && totalNs > 0) {
            if (w.uhdAtNs == atNs) {
                w.uhdAtNs = -1L
                w.uhdFrame.add(totalNs)
                if (totalNs > 1_000_000_000L / 60) w.uhdOverBudget60++
            }
            w.gpuFrame.add(totalNs)
            if (totalNs > 1_000_000_000L / 60) w.gpuOverBudget60++
        }
        if (w == null || totalNs !in 1..12_000_000L) {
            lightGpuSinceMs = -1L
        } else if (lightGpuSinceMs < 0 || ms - lastGpuMs !in 1..1_500L) {
            lightGpuSinceMs = ms
        }
        lastGpuMs = ms
    }

    @Synchronized fun hasGpuHeadroom(nowMs: Long) =
        lightGpuSinceMs >= 0 && lastGpuMs - lightGpuSinceMs >= 10_000 && nowMs - lastGpuMs in 0..1_500L

    @Synchronized override fun rejected(atNs: Long) {
        lightGpuSinceMs = -1L
        window(atNs / 1_000_000)?.let { it.rejected++ }
    }

    // Local residence in the optional pacer only. Never subtract an RTP timestamp
    // from the device clock, or add this interval to a controller measurement.
    @Synchronized fun paced(nowMs: Long, waitNs: Long, replaced: Long) {
        val w = window(nowMs) ?: return
        w.pacing.add(waitNs)
        w.replaced += replaced
    }

    @Synchronized fun limited(nowMs: Long) {
        val w = window(nowMs) ?: return
        w.limited++
    }

    @Synchronized fun sample(nowMs: Long, metrics: StreamMetrics, thermal: Int?, input: InputMetrics? = null) {
        val w = window(nowMs) ?: return
        w.sample(metrics, thermal)
        if (input == null || input.polls <= 0) return
        input.maxSchedulerDelayMs.takeIf { it.isFinite() && it >= 0 }?.let {
            w.peak("inputSchedulerMaxUs", (it * 1000).roundToLong())
        }
        // The pump reports cumulative accepted button edges. Rebase after a
        // transport change, a hidden window or a new pump.
        if (lastEdges >= 0 && input.acceptedEdges > lastEdges && input.edgeTotalNs >= lastEdgeNs) {
            w.edges += input.acceptedEdges - lastEdges
            w.edgeNs += input.edgeTotalNs - lastEdgeNs
        }
        lastEdges = input.acceptedEdges
        lastEdgeNs = input.edgeTotalNs
    }

    @Synchronized fun probeDue(nowMs: Long): Boolean {
        if (!visible || startMs < 0 || nowMs < nextProbe) return false
        nextProbe = nowMs + 30000
        return true
    }

    @Synchronized fun pressure(nowMs: Long) {
        window(nowMs)?.peak("memoryPressure", 1)
    }

    @Synchronized fun resources(nowMs: Long, sample: ImageResources) {
        val w = window(nowMs) ?: return
        w.peak("maxPssKiB", sample.pssKiB)
        w.peak("maxHeapKiB", sample.heapKiB)
        w.peak("maxNativeHeapKiB", sample.nativeHeapKiB)
        sample.availableMiB?.let { w.metrics["minAvailableMiB"] = minOf(w.metrics["minAvailableMiB"] ?: it, it) }
        if (sample.low) w.peak("memoryPressure", 1)
        sample.headroom?.takeIf { it.isFinite() && it >= 0 }?.let { w.peak("maxThermalHeadroomMilli", (it * 1000.0).roundToLong()) }
    }

    fun finish(): List<ImageMinute> {
        val completed = synchronized(this) {
            startMs = -1
            minutes.toList().also { minutes.clear() }
        }
        return completed.map { it.snapshot() }
    }
}
