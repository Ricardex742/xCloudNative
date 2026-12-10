package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import android.widget.LinearLayout
import com.xcloud.tclnative.diagnostics.PlaybackStage
import com.xcloud.tclnative.diagnostics.PlaybackTimeline
import com.xcloud.tclnative.i18n.UiText
import java.text.NumberFormat

internal object StartupTimingPanel {
    fun show(context: Context, game: String?, timeline: PlaybackTimeline.Snapshot?,
             export: (() -> Unit)? = null, back: () -> Unit): ConsoleDialog =
        settingsPanel(context, UiText.text("Início da partida"), ConsoleGlyph.DIAGNOSTICS,
            ConsolePanelPurpose.SETTINGS_LIST).apply {
            val initial = timeline?.transports?.firstOrNull()
            game?.let { body.addView(text(it, 24, true)) }
            if (initial == null) {
                body.addView(text(UiText.text("Ainda não há uma medição de início de partida."), 20))
            } else {
                val marks = initial.stages
                val firstFrame = marks[PlaybackStage.FIRST_TRACK_FRAME]
                val submission = marks[PlaybackStage.FIRST_DIRECT_SUBMISSION] ?: marks[PlaybackStage.FIRST_EGL_SUBMISSION]
                val receivedToSubmitted = if (firstFrame != null && submission != null)
                    (submission - firstFrame).takeIf { it >= 0 } else null

                addSection(UiText.text("Tempo até a primeira imagem"))
                body.addView(text(time(submission), 30, true))
                body.addView(text(UiText.text("Tempos desde o início da tentativa. A imagem conta quando o Android recebe o quadro na superfície de vídeo."), 18,
                    color = DashboardTheme.muted))
                metric(UiText.text("Conexão de mídia pronta"), time(marks[PlaybackStage.TRANSPORT_READY]))
                metric(UiText.text("Primeiro quadro recebido pelo app"), time(firstFrame))
                metric(UiText.text("Primeiro quadro enviado à superfície"), time(submission))
                metric(UiText.text("Do quadro recebido ao envio"), time(receivedToSubmitted))
                val filters = initial.filterPreparation
                metric(UiText.text("Preparo dos shaders de imagem"),
                    when {
                        filters == null -> unavailable()
                        filters.programs == 0 -> UiText.text("Nenhum shader de filtro compilado")
                        else -> UiText.text("{0} ms · Programas: {1} · Falhas: {2}",
                            number(filters.durationMicros / 1_000.0), number(filters.programs), number(filters.failures))
                    })
                body.addView(text(UiText.text("Soma do tempo de compilação e link dos filtros de imagem durante a abertura."), 18,
                    color = DashboardTheme.muted))
            }
            if (initial != null && export != null) addPersistentAction(UiText.text("Exportar diagnóstico"), export)
            addAction(UiText.text("Voltar"), back)
            setOnCancelListener { back() }
            show()
        }

    private fun ConsoleDialog.metric(label: String, value: String) {
        body.addView(text(label, 20, true), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(12) })
        body.addView(text(value, 19, color = DashboardTheme.muted))
    }

    private fun time(ms: Long?): String = ms?.let { UiText.text("{0} ms", number(it)) } ?: unavailable()
    private fun unavailable() = UiText.text("Medição indisponível")
    private fun number(value: Number): String = NumberFormat.getNumberInstance(UiText.locale).apply {
        maximumFractionDigits = 1
    }.format(value)
}
