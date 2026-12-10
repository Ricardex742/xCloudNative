package com.xcloud.tclnative.webrtc

internal class LocalVideoPerformanceMeter {
    private data class Sample(val timeMs: Long, val frames: Long, val cpuMs: Long, val route: String)
    private var previous: Sample? = null

    fun enrich(metrics: StreamMetrics, nowMs: Long, frames: Long, cpuMs: Long, route: String): StreamMetrics {
        val before = previous
        previous = Sample(nowMs, frames, cpuMs, route)
        val seconds = before?.let { (nowMs - it.timeMs) / 1000.0 }?.takeIf { it > 0 }
        return metrics.copy(rendererRoute = route,
            localPresentationFps = if (seconds != null && before.route == route)
                (frames - before.frames).takeIf { it >= 0L }?.div(seconds) else null,
            processCpuMsPerSecond = if (seconds != null && before.route == route)
                (cpuMs - before.cpuMs).takeIf { it >= 0L }?.div(seconds) else null)
    }
}
