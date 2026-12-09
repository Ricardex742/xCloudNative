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
import java.text.DateFormat
import java.util.Date

internal class RegionComparisonPanel(
    private val context: Context, private val scope: CoroutineScope, private val analysis: NetworkAnalysis,
    private val regions: List<CloudRegion>, private val history: suspend () -> List<SessionReport>,
    private val apply: (CloudRegion, TransmissionPreset?) -> Unit,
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
            val played = result.playedRtt(history(), System.currentTimeMillis())
            if (!isShowing) return@launch
            clearSettingsRows()
            body.addView(text(UiText.text("O HTTPS mede a resposta do serviço. O ping em partida mostra a mediana do RTT da última sessão registrada naquela região nos últimos 7 dias."),
                18, color = DashboardTheme.muted))
            val dates = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, UiText.locale)
            for (row in result.regions) {
                val response = row.httpsMs?.let(::milliseconds) ?: UiText.text("Indisponível")
                val match = played[row.region]
                val ping = match?.let { "${milliseconds(it.milliseconds)} · ${dates.format(Date(it.endedAtMs))}" }
                    ?: UiText.text("Sem registro")
                val summary = UiText.join(UiText.text("Ping em partida · {0}", UiText.nested(ping)), "\n",
                    UiText.text("HTTPS · {0}", UiText.nested(response)))
                addSetting(row.region.name, summary, ConsoleGlyph.LOCATION) { confirm(row.region, null) }
            }
            val download = result.downloadMbps?.let { SessionReport.number(it) + " Mbps" } ?: UiText.text("Indisponível")
            body.addView(text(UiText.text("{0}: {1}", UiText.nested(UiText.text("Download de referência (Cloudflare)")),
                UiText.nested(download)), 19))
            val measured = result.regions.filter { it.httpsMs != null }
            if (played.size >= 2) {
                val (region, rtt) = played.minBy { it.value.milliseconds }
                val preset = result.suggestedPreset(rtt.milliseconds)
                val summary = UiText.join("${region.name} · ${milliseconds(rtt.milliseconds)} · ${dates.format(Date(rtt.endedAtMs))}",
                    preset?.let { UiText.join(" · ", it.label) }.orEmpty())
                addSetting(UiText.text("Menor ping registrado em partida"), summary, ConsoleGlyph.VIDEO) {
                    confirm(region, preset)
                }
            } else if (measured.size >= 2) {
                val best = measured.minBy { requireNotNull(it.httpsMs) }
                addSetting(UiText.text("Menor tempo de resposta HTTPS"),
                    "${best.region.name} · ${milliseconds(requireNotNull(best.httpsMs))} · ${dates.format(Date())}",
                    ConsoleGlyph.LOCATION) { confirm(best.region, null) }
            } else {
                body.addView(text(UiText.text("A sugestão de região aparece após registrar ping em pelo menos duas regiões."),
                    18, color = DashboardTheme.muted))
            }
            addMenuItem(ConsoleGlyph.REFRESH, UiText.text("Testar novamente")) { this@RegionComparisonPanel.show() }
        }
        addCleanup { job.cancel() }
    }

    private fun milliseconds(value: Double) = "${SessionReport.number(value)} ms"

    private fun confirm(region: CloudRegion, preset: TransmissionPreset?) {
        val title = if (preset == null) region.name else "${region.name} · ${preset.label}"
        ConsoleDialogs.message(context, title, UiText.text("A escolha será aplicada na próxima partida."),
            listOf(ConsoleAction(UiText.text("Voltar"), back), ConsoleAction(UiText.text("Aplicar")) { apply(region, preset) }),
            onCancel = back)
    }
}
