package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.diagnostics.SessionReport
import com.xcloud.tclnative.net.NetworkAnalysisResult
import com.xcloud.tclnative.net.NetworkAnalysisStage
import com.xcloud.tclnative.settings.StatisticField
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.text.NumberFormat

internal class NetworkAnalysisPanel(
    private val context: Context,
    private val scope: CoroutineScope,
    private val network: String,
    private val target: String,
    private val live: Boolean,
    private val runTest: suspend ((NetworkAnalysisStage) -> Unit) -> NetworkAnalysisResult,
    private val opened: (ConsoleDialog) -> Unit,
    private val back: () -> Unit
) {
    fun show(): ConsoleDialog = settingsPanel(context, UiText.text("Teste de rede"), ConsoleGlyph.NETWORK,
        ConsolePanelPurpose.SETTINGS_LIST).apply {
        val skin = ConsolePanelSkin()
        val accent = skin.accent
        val loading = LinearLayout(this.context).apply {
            orientation = LinearLayout.VERTICAL
            background = skin.settingsCard(scale, group = true)
            setPadding(px(18), px(15), px(18), px(15))
        }
        body.addView(loading)
        val testing = text(UiText.text("Analisando a rede"), 24, true, DashboardTheme.accent).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        loading.addView(testing)
        val steps = buildList {
            add(ConsoleGlyph.DISPLAY to UiText.text("Aparelho"))
            add(ConsoleGlyph.NETWORK to network.substringBefore(" • enlace"))
            add(ConsoleGlyph.CLOUD to target)
            if (!live) add(ConsoleGlyph.SPEED to UiText.text("Download"))
        }
        val chain = LinearLayout(this.context).apply { gravity = Gravity.CENTER_VERTICAL; isBaselineAligned = false }
        val nodes = steps.mapIndexed { index, (glyph, title) ->
            if (index > 0) chain.addView(text("···", 20, true, DashboardTheme.muted).apply { gravity = Gravity.CENTER })
            text(title, 17).apply {
                gravity = Gravity.CENTER
                setPadding(px(2), px(6), px(2), px(6))
                setIcon(this, glyph, 29, above = true)
                chain.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
            }
        }
        loading.addView(chain, LinearLayout.LayoutParams(-1, -2).apply { topMargin=px(13);bottomMargin=px(9) })
        val progress = ProgressBar(this.context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(accent)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        loading.addView(progress, LinearLayout.LayoutParams(-1, px(12)))
        val status = text("", 18, color = DashboardTheme.muted).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        loading.addView(status)
        val backButton = addAction(UiText.text("Voltar"), back)
        setOnCancelListener { back() }
        show()
        opened(this)
        val job = scope.launch {
            val result = runTest { stage ->
                val active = if (stage == NetworkAnalysisStage.DOWNLOAD) 3 else 2
                nodes.forEachIndexed { index, node ->
                    node.alpha = if (index <= active) 1f else .58f
                    val color = if (index == active) accent else skin.textColor(android.graphics.Color.WHITE)
                    node.setTextColor(color)
                    setIcon(node, steps[index].first, 29, above = true)
                }
                status.text = when (stage) {
                    NetworkAnalysisStage.SERVER -> UiText.text("Medindo a resposta HTTPS do servidor")
                    NetworkAnalysisStage.DOWNLOAD -> UiText.text("Medindo uma amostra de download")
                    NetworkAnalysisStage.SESSION -> UiText.text("Coletando amostras da sessão")
                }
            }
            if (!isShowing) return@launch
            clearSettingsRows()
            body.addView(text(UiText.text("{0}: {1}", UiText.nested(UiText.text("Rede")), UiText.nested(network)), 20))
            body.addView(text(target, 20, true))
            val speedLabel = if (live) UiText.text("Bitrate recebido") else UiText.text("Download de referência (Cloudflare)")
            val latencyLabel = if (live) StatisticField.RTT.label else UiText.text("Resposta do servidor (HTTPS)")
            addResult(speedLabel, result.bitrateMbps, " Mbps")
            addResult(latencyLabel, result.latencyMs, " ms")
            addResult(StatisticField.LOSS.label, result.lossPercent, "%")
            result.durationSeconds?.let { seconds ->
                val summary = if (result.liveSamples != null) UiText.text("{0} leituras em {1} s",
                    UiText.nested(result.liveSamples), UiText.nested(SessionReport.number(seconds)))
                else UiText.text("Amostra de {0} em {1} s", UiText.nested(SessionReport.bytes(result.downloadBytes)),
                    UiText.nested(SessionReport.number(seconds)))
                body.addView(text(summary, 18, color = DashboardTheme.muted))
            }
            if (!live) body.addView(text(UiText.text("A perda de pacotes é medida durante a transmissão."), 18, color = DashboardTheme.muted))
            val retry = addMenuItem(ConsoleGlyph.REFRESH, UiText.text("Testar novamente")) {
                this@NetworkAnalysisPanel.show()
            }
            if (!backButton.isInTouchMode) retry.requestFocus()
        }
        addCleanup { job.cancel() }
    }

    private fun ConsoleDialog.addResult(label: String, number: Double?, unit: String) {
        val formatter = NumberFormat.getNumberInstance(UiText.locale).apply { maximumFractionDigits = 2 }
        val value = number?.takeIf { it.isFinite() && it >= 0.0 }?.let { formatter.format(it) + unit }
            ?: UiText.text("Indisponível")
        body.addView(text(UiText.text("{0}: {1}", UiText.nested(label), UiText.nested(value)), 22).apply {
            setPadding(0, px(6), 0, px(6))
        })
    }
}
