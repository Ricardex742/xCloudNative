package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import android.widget.LinearLayout
import android.widget.TextView
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.StatisticField
import com.xcloud.tclnative.webrtc.NetworkQuality
import com.xcloud.tclnative.webrtc.StreamMetrics
import java.text.NumberFormat

internal class GameNetworkPanel(context: Context, back: () -> Unit, dataUsage: (() -> Unit)? = null, test: (() -> Unit)? = null) {
    val dialog = ConsoleDialog(context, UiText.text("Estatísticas da rede"), ConsolePanelPurpose.NETWORK_STATS)
    private val formatter = NumberFormat.getNumberInstance(UiText.locale).apply {
        maximumFractionDigits = 2
        isGroupingUsed = false
    }
    private val signal = NetworkSignalDrawable(dialog.px(18))
    private val status = dialog.text(NetworkQuality.UNKNOWN.label, 14, true).apply {
        textSize = 14f
        compoundDrawablePadding = dialog.px(7)
        setCompoundDrawablesRelativeWithIntrinsicBounds(signal, null, null, null)
    }
    private val rtt: TextView
    private val jitter: TextView
    private val loss: TextView
    private val bitrate: TextView
    private val data: TextView?

    init {
        dialog.body.addView(status, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dialog.px(6) })
        rtt = addMetric(StatisticField.RTT.label)
        jitter = addMetric(StatisticField.JITTER.label)
        loss = addMetric(StatisticField.LOSS.label)
        bitrate = addMetric(UiText.text("Bitrate recebido"))
        data = dataUsage?.let { show ->
            val consumption = dialog.keyButton(UiText.text("Uso de dados")) {
                dialog.dismiss()
                show()
            }.apply { minimumHeight = dialog.touchSize(); textSize = 14f }
            dialog.body.addView(consumption)
            consumption
        }
        test?.let { runTest ->
            dialog.body.addView(dialog.keyButton(UiText.text("Testar conexão")) {
                dialog.dismiss()
                runTest()
            }.apply { minimumHeight = dialog.touchSize(); textSize = 14f })
        }
        dialog.setOnCancelListener { back() }
    }

    fun update(metrics: StreamMetrics?, quality: NetworkQuality, totalBytes: Long? = null) {
        data?.let { row ->
            val label = UiText.text("{0}: {1}", UiText.nested(UiText.text("Uso de dados")),
                UiText.nested(com.xcloud.tclnative.diagnostics.SessionReport.bytes(totalBytes)))
            if (row.text.toString() != label) row.text = label
        }
        if (signal.quality != quality) {
            signal.quality = quality
            status.text = quality.label
        }
        setValue(rtt, metrics?.rttMs, " ms")
        setValue(jitter, metrics?.jitterMs, " ms")
        setValue(loss, metrics?.packetLossPercent, "%")
        setValue(bitrate, metrics?.bitrateMbps, " Mbps")
    }

    private fun addMetric(label: String): TextView {
        val value = dialog.text("—", 14, true).apply { textSize = 14f }
        val row = LinearLayout(dialog.context).apply {
            orientation = LinearLayout.HORIZONTAL
            val pad = dialog.px(4)
            setPadding(0, pad, 0, pad)
            addView(dialog.text(label, 14).apply { textSize = 14f }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(value, LinearLayout.LayoutParams(-2, -2).apply { marginStart = pad })
        }
        dialog.body.addView(row)
        return value
    }

    private fun setValue(view: TextView, number: Double?, unit: String) {
        val text = number?.takeIf { it.isFinite() && it >= 0 }?.let { formatter.format(it) + unit } ?: "—"
        if (view.text.toString() != text) view.text = text
    }
}
