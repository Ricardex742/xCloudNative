package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import android.content.res.ColorStateList
import android.widget.LinearLayout
import android.widget.ProgressBar
import com.xcloud.tclnative.auth.CloudRegion
import com.xcloud.tclnative.diagnostics.SessionReport
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.net.NetworkAnalysis
import com.xcloud.tclnative.net.NetworkAnalysisStage
import com.xcloud.tclnative.settings.TransmissionPreset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class RegionComparisonPanel(
    private val context: Context, private val scope: CoroutineScope, private val analysis: NetworkAnalysis,
    private val regions: List<CloudRegion>, private val apply: (CloudRegion, TransmissionPreset?) -> Unit,
    private val opened: (ConsoleDialog) -> Unit, private val back: () -> Unit
) {
    fun show(): ConsoleDialog = settingsPanel(context, UiText.text("Comparar regiões"), ConsoleGlyph.LOCATION,
        ConsolePanelPurpose.SETTINGS_LIST).apply {
        val status = text(UiText.text("Medindo a resposta HTTPS do servidor"), 23, true)
        body.addView(status)
        val progress = ProgressBar(this.context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(ConsolePanelSkin().accent)
        }
        body.addView(progress, LinearLayout.LayoutParams(-1, px(14)))
        addAction(UiText.text("Voltar"), back)
        setOnCancelListener { back() }
        show()
        opened(this)
        val job = scope.launch {
            val result = analysis.compare(regions) { stage ->
                status.text = if (stage == NetworkAnalysisStage.DOWNLOAD) UiText.text("Medindo uma amostra de download")
                    else UiText.text("Medindo a resposta HTTPS do servidor")
            }
            if (!isShowing) return@launch
            clearSettingsRows()
            addSection(UiText.text("Resposta do servidor (HTTPS)"))
            body.addView(text(UiText.text("O tempo HTTPS serve de referência. O RTT e a perda da partida são medidos durante a transmissão."),
                18, color = DashboardTheme.muted))
            result.regions.sortedBy { it.httpsMs ?: Double.POSITIVE_INFINITY }.forEach { row ->
                val response = row.httpsMs?.let { SessionReport.number(it) + " ms" } ?: UiText.text("Indisponível")
                if (row.httpsMs == null) body.addView(text("${row.region.name} · $response", 20))
                else addSetting(row.region.name, response, ConsoleGlyph.LOCATION) { confirm(row.region, null) }
            }
            val download = result.downloadMbps?.let { SessionReport.number(it) + " Mbps" } ?: UiText.text("Indisponível")
            body.addView(text(UiText.text("{0}: {1}", UiText.nested(UiText.text("Download de referência (Cloudflare)")),
                UiText.nested(download)), 19))
            val region = result.fastest?.region
            val preset = result.preset
            if (region != null && preset != null) {
                addSetting(UiText.text("Sugestão para a próxima partida"), "${region.name} · ${preset.label}", ConsoleGlyph.VIDEO) {
                    confirm(region, preset)
                }
            }
            addMenuItem(ConsoleGlyph.REFRESH, UiText.text("Testar novamente")) { this@RegionComparisonPanel.show() }
        }
        addCleanup { job.cancel() }
    }

    private fun confirm(region: CloudRegion, preset: TransmissionPreset?) {
        val title = if (preset == null) region.name else "${region.name} · ${preset.label}"
        ConsoleDialogs.message(context, title, UiText.text("A escolha será aplicada na próxima partida."),
            listOf(ConsoleAction(UiText.text("Voltar"), back), ConsoleAction(UiText.text("Aplicar")) { apply(region, preset) }),
            onCancel = back)
    }
}
