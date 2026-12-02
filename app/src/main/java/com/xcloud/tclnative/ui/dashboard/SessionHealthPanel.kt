package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.widget.LinearLayout
import com.xcloud.tclnative.diagnostics.HealthEventKind
import com.xcloud.tclnative.diagnostics.HealthPoint
import com.xcloud.tclnative.diagnostics.SessionReport
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.StatisticField
import java.text.DateFormat
import java.util.Date

internal class SessionHealthPanel(private val context: Context, private val back: () -> Unit,
                                  private val export: (SessionReport) -> Unit) {
    fun history(reports: List<SessionReport>): ConsoleDialog =
        settingsPanel(context, UiText.text("Histórico de diagnósticos"), ConsoleGlyph.RECENT,
            ConsolePanelPurpose.SETTINGS_LIST).apply {
            if (reports.isEmpty()) body.addView(text(UiText.text("Ainda não há uma partida com vídeo para mostrar."), 20))
            val dates = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, UiText.locale)
            reports.forEach { report ->
                addSetting(report.game, UiText.join(dates.format(Date(report.endedAtMs)), " · ",
                    SessionReport.duration(report.durationMs)), ConsoleGlyph.VIDEO) { details(report) { history(reports) } }
            }
            addAction(UiText.text("Voltar"), back)
            setOnCancelListener { back() }
            show()
        }

    fun details(report: SessionReport, returnTo: () -> Unit): ConsoleDialog =
        settingsPanel(context, UiText.text("Linha do tempo da sessão"), ConsoleGlyph.DIAGNOSTICS,
            ConsolePanelPurpose.SETTINGS_LIST).apply {
            body.addView(text(report.game, 25, true))
            val points = report.health.points
            if (points.any { it.rtt != null }) {
                addSection(StatisticField.RTT.label)
                val skin = ConsolePanelSkin()
                val chart = TimelineChart(this.context, points, skin.accent, skin.textColor(DashboardTheme.muted))
                val peak = SessionReport.number(points.mapNotNull(HealthPoint::rtt).maxOrNull())
                val range = "${SessionReport.duration(points.first().ms)} – ${SessionReport.duration(points.last().ms)}"
                chart.contentDescription = "${StatisticField.RTT.label} · $peak ms · $range"
                body.addView(chart, LinearLayout.LayoutParams(-1, px(110)))
                body.addView(text(chart.contentDescription.toString(), 17, color = DashboardTheme.muted))
            }
            if (report.health.events.isEmpty()) {
                body.addView(text(UiText.text("Sem eventos registrados nesta sessão."), 18, color = DashboardTheme.muted))
            }
            for (event in report.health.events.asReversed()) {
                val point = points.minByOrNull { kotlin.math.abs(it.ms - event.ms) }
                    ?.takeIf { kotlin.math.abs(it.ms - event.ms) <= 3_000 }
                val description = describe(event.kind)
                val name = "${SessionReport.duration(event.ms)} · ${description.first}"
                addMenuItem(ConsoleGlyph.DIAGNOSTICS, name) {
                    val metrics = point?.let {
                        "${StatisticField.RTT.label}  ${SessionReport.number(it.rtt)} ms\n" +
                            "${StatisticField.LOSS.label}  ${SessionReport.number(it.loss)}%\n" +
                            "${UiText.text("Bitrate recebido")}  ${SessionReport.number(it.bitrate)} Mbps\n" +
                            "${UiText.text("Quadros enviados à tela")}  ${SessionReport.number(it.displayedFps)} FPS"
                    }
                    ConsoleDialogs.message(context, name, listOfNotNull(description.second, metrics).joinToString("\n\n"),
                        listOf(ConsoleAction(UiText.text("Voltar")) { details(report, returnTo) }),
                        onCancel = { details(report, returnTo) })
                }
            }
            addMenuItem(ConsoleGlyph.DIAGNOSTICS, UiText.text("Exportar diagnóstico")) { export(report); details(report, returnTo) }
            addAction(UiText.text("Voltar"), returnTo)
            setOnCancelListener { returnTo() }
            show()
        }

    private fun describe(kind: HealthEventKind): Pair<String, String?> = when (kind) {
        HealthEventKind.NETWORK -> UiText.text("Oscilação de rede") to UiText.text("Foram observados RTT ou perda elevados.")
        HealthEventKind.WITH_VIDEO -> UiText.text("Imagem parada com vídeo recebido") to
            UiText.text("O vídeo continuava chegando enquanto a imagem ficou sem novos quadros.")
        HealthEventKind.WITHOUT_VIDEO -> UiText.text("Imagem parada sem vídeo recebido") to null
        HealthEventKind.VIDEO_UNKNOWN -> UiText.text("Imagem sem atualização") to null
        HealthEventKind.IMAGE_BACK -> UiText.text("Imagem recuperada") to null
        HealthEventKind.RECONNECT -> UiText.text("Tentativa de reconexão") to null
        HealthEventKind.RECONNECTED -> UiText.text("Transmissão recuperada") to null
        HealthEventKind.INTERRUPTED -> UiText.text("Falha na sessão") to null
        HealthEventKind.SESSION_ENDED -> UiText.text("Sessão encerrada") to null
    }

    private class TimelineChart(context: Context, private val points: List<HealthPoint>, accent: Int, axes: Int) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val tint = accent
        private val grid = axes
        override fun onDraw(canvas: Canvas) {
            val bottom = (height - 3).coerceAtLeast(1).toFloat()
            val right = (width - 3).coerceAtLeast(1).toFloat()
            paint.color = grid
            paint.alpha = 75
            paint.strokeWidth = 1f
            repeat(4) { i -> val y = bottom * i / 3; canvas.drawLine(0f, y, right, y, paint) }
            val start = points.first().ms
            val span = (points.last().ms - start).coerceAtLeast(1)
            val max = (points.mapNotNull(HealthPoint::rtt).maxOrNull() ?: 0.0).coerceAtLeast(10.0)
            paint.color = tint
            paint.strokeWidth = 3f
            var previous: HealthPoint? = null
            var previousX = 0f
            var previousY = 0f
            for (point in points) {
                val rtt = point.rtt
                if (rtt == null) { previous = null; continue }
                val x = ((point.ms - start).toDouble() / span * right).toFloat()
                val y = (bottom - rtt / max * (bottom - 3f)).toFloat()
                if (previous?.let { point.ms - it.ms <= 5_000 } == true) canvas.drawLine(previousX, previousY, x, y, paint)
                else canvas.drawCircle(x, y, 2f, paint)
                previous = point
                previousX = x
                previousY = y
            }
        }
    }
}
