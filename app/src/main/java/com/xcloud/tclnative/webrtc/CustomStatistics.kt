package com.xcloud.tclnative.webrtc

import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.*
import java.util.Locale

/** Actual receive/decoder counters; no resolution request or quality score is substituted. */
object CustomStatistics {
    data class Readout(val field: StatisticField, val value: String)

    private fun number(value: Double?, decimals: Int = 1) = value?.takeIf { it.isFinite() && it >= 0 }
        ?.let { String.format(Locale.US, "%.${decimals}f", it) } ?: "n/d"

    fun readouts(metrics: StreamMetrics, input: InputMetrics, fields: Set<StatisticField>): List<Readout> =
        StatisticField.entries.filter { it in fields && it != StatisticField.PLAYTIME }.map { field ->
            val value=when(field) {
                StatisticField.FPS -> number(metrics.fps,0)
                StatisticField.RTT -> number(metrics.rttMs)+" ms"
                StatisticField.BITRATE -> number(metrics.bitrateMbps,2)+" Mbps"
                StatisticField.RESOLUTION -> if((metrics.width ?: 0)>0 && (metrics.height ?: 0)>0) "${metrics.width}×${metrics.height}" else "n/d"
                StatisticField.CODEC -> metrics.codec?.takeIf { it.isNotBlank() } ?: "n/d"
                StatisticField.DECODE -> metrics.decodeMs?.let { number(it,2) + " " + UiText.text("ms/quadro") } ?: "—"
                StatisticField.JITTER -> number(metrics.jitterMs)+" ms"
                StatisticField.LOSS -> number(metrics.packetLossPercent,2)+"%"
                StatisticField.BUFFER -> number(metrics.jitterBufferMs)+" ms"
                StatisticField.DROPPED -> metrics.droppedFrames?.takeIf { it>=0 }?.toString() ?: "n/d"
                StatisticField.INPUT -> number(input.maxSchedulerDelayMs)+" ms"
                StatisticField.PLAYTIME -> error("Playtime has its own line")
            }
            Readout(field, value)
        }

    fun localPresentation(metrics: StreamMetrics) = metrics.localPresentationFps?.let {
        UiText.text("Apresentação local: {0} quadros/s", UiText.nested(number(it, 0)))
    }
}
