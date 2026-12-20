package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.widget.LinearLayout
import com.xcloud.tclnative.diagnostics.HealthEventKind
import com.xcloud.tclnative.diagnostics.HealthPoint
import com.xcloud.tclnative.diagnostics.ReportMetric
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

    fun details(report: SessionReport, returnTo: () -> Unit): ConsoleDialog = details(report, null, returnTo)

    private fun details(report: SessionReport, selected: Trend?, returnTo: () -> Unit): ConsoleDialog =
        settingsPanel(context, UiText.text("Linha do tempo da sessão"), ConsoleGlyph.DIAGNOSTICS,
            ConsolePanelPurpose.SETTINGS_LIST).apply {
            body.addView(text(report.game, 25, true))
            report.failure?.let { failure ->
                val at = java.text.DateFormat.getTimeInstance().format(java.util.Date(report.endedAtMs))
                val cause = if (failure.rejectedByService) failure.rejectionLabel else failure.stage.label
                body.addView(text("$at · $cause\n${failure.description}", 18))
            }
            val points = report.health.points.sortedBy(HealthPoint::ms)
            val available = Trend.entries.filter { trend -> points.any { trend.read(it) != null } }
            val trend = selected?.takeIf { it in available } ?: available.firstOrNull()
            val reopen = { details(report, trend, returnTo); Unit }
            if (trend != null) {
                val selector = addSetting(UiText.text("Estatística do gráfico"), trend.label, ConsoleGlyph.DIAGNOSTICS) {
                    chooseTrend(available, trend, { details(report, it, returnTo) }, reopen)
                }
                focusFirst(selector)
                val values = points.mapNotNull(trend::read)
                val peak = values.max()
                val skin = ConsolePanelSkin()
                val chart = TimelineChart(this.context, points, report.health.sampleStride, trend, peak,
                    skin.accent, skin.textColor(DashboardTheme.muted))
                chart.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                val range = "${SessionReport.duration(points.first().ms)} – ${SessionReport.duration(points.last().ms)}"
                val summary = UiText.text("Mín. {0} · Média {1} · Máx. {2}", trend.format(values.min()),
                    trend.format(values.average()), trend.format(peak))
                body.addView(chart, LinearLayout.LayoutParams(-1, px(104)).apply { topMargin = px(8) })
                body.addView(text(UiText.join(summary, "\n", range), 17, color = DashboardTheme.muted),
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6); bottomMargin = px(8) })
            } else {
                body.addView(text(UiText.text("Sem amostras para o gráfico nesta sessão."), 18, color = DashboardTheme.muted))
            }
            if (report.health.profileChanges.isNotEmpty()) {
                addMenuItem(ConsoleGlyph.VIDEO, UiText.text("Mudanças de perfil")) { showProfileChanges(report, reopen) }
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
                        listOfNotNull(it.receivedRate?.let { rate -> "RX ${SessionReport.number(rate)} FPS" },
                            it.decodedRate?.let { rate -> "Decode ${SessionReport.number(rate)} FPS" }).joinToString(" · ", postfix = "\n") +
                            "${StatisticField.RTT.label}  ${SessionReport.number(it.rtt)} ms\n" +
                            "${StatisticField.LOSS.label}  ${SessionReport.number(it.loss)}%\n" +
                            "${UiText.text("Bitrate recebido")}  ${SessionReport.number(it.bitrate)} Mbps\n" +
                            "${UiText.text("Quadros enviados à tela")}  ${SessionReport.number(it.displayedFps)} FPS"
                    }
                    ConsoleDialogs.message(context, name, listOfNotNull(description.second, metrics).joinToString("\n\n"),
                        listOf(ConsoleAction(UiText.text("Voltar"), reopen)), onCancel = reopen)
                }
            }
            report.timeline?.let { timeline ->
                addMenuItem(ConsoleGlyph.DIAGNOSTICS, UiText.text("Início da partida")) {
                    StartupTimingPanel.show(context, report.game, timeline, export = { export(report) }, back = reopen)
                }
            }
            addMenuItem(ConsoleGlyph.DIAGNOSTICS, UiText.text("Exportar diagnóstico")) { export(report); reopen() }
            addAction(UiText.text("Voltar"), returnTo)
            setOnCancelListener { returnTo() }
            show()
        }

    private fun showProfileChanges(report: SessionReport, back: () -> Unit): ConsoleDialog =
        settingsPanel(context, UiText.text("Mudanças de perfil"), ConsoleGlyph.VIDEO,
            ConsolePanelPurpose.SETTINGS_LIST).apply {
            report.health.profileChanges.asReversed().forEach { change ->
                val requested = change.requested.label()
                val observed = change.applied
                val applied = observed?.let {
                    val stage = when (it.fsrStage) {
                        org.webrtc.FsrUpscaler.Stage.RCAS -> "RCAS"
                        org.webrtc.FsrUpscaler.Stage.EASU -> "EASU"
                        org.webrtc.FsrUpscaler.Stage.EASU_RCAS -> "EASU + RCAS"
                        else -> null
                    }
                    listOfNotNull(it.profile.label, if (it.profile.adjustable) "${it.intensity}%" else null,
                        stage, UiText.text("Nitidez simples: {0}%", it.simpleSharpness)).joinToString(" · ")
                } ?: UiText.text("não confirmado")
                val time = SessionReport.duration(change.ms)
                val title = "$time · " + UiText.text("Perfil solicitado: {0}", UiText.nested(requested))
                val description = UiText.text("Tratamento aplicado: {0}", UiText.nested(applied))
                addSetting(title, description, ConsoleGlyph.VIDEO) {
                    val size = observed?.let {
                        val source = if (it.sourceWidth != null && it.sourceHeight != null)
                            "${it.sourceWidth}×${it.sourceHeight} → " else ""
                        "\n$source${it.width}×${it.height}"
                    }.orEmpty()
                    val sharpness = UiText.text("Nitidez simples: {0}%", change.requested.simpleSharpness)
                    val reopen = { showProfileChanges(report, back); Unit }
                    ConsoleDialogs.message(context, title, "$sharpness\n$description$size",
                        listOf(ConsoleAction(UiText.text("Voltar"), reopen)), onCancel = reopen)
                }
            }
            addAction(UiText.text("Voltar"), back)
            setOnCancelListener { back() }
            show()
        }

    private fun chooseTrend(available: List<Trend>, selected: Trend, choose: (Trend) -> Unit, back: () -> Unit) =
        settingsPanel(context, UiText.text("Estatística do gráfico"), ConsoleGlyph.DIAGNOSTICS,
            ConsolePanelPurpose.SETTINGS_LIST).apply {
            for (trend in available) {
                val label = if (trend == selected) UiText.join("✓ ", trend.label) else trend.label
                val row = addMenuItem(ConsoleGlyph.DIAGNOSTICS, label) { choose(trend) }
                if (trend == selected) focusFirst(row)
            }
            addAction(UiText.text("Voltar"), back)
            setOnCancelListener { back() }
            show()
        }

    private enum class Trend(private val title: () -> String, private val unit: String,
                             private val value: (HealthPoint) -> Double?) {
        RTT({ StatisticField.RTT.label }, " ms", HealthPoint::rtt),
        LOSS({ StatisticField.LOSS.label }, "%", HealthPoint::loss),
        BITRATE({ UiText.text("Bitrate recebido") }, " Mbps", HealthPoint::bitrate),
        FPS({ ReportMetric.FPS.label }, " FPS", HealthPoint::fps),
        SUBMITTED({ UiText.text("Quadros enviados à tela") }, " FPS", HealthPoint::displayedFps),
        JITTER({ StatisticField.JITTER.label }, " ms", HealthPoint::jitter),
        BUFFER({ StatisticField.BUFFER.label }, " ms", HealthPoint::buffer),
        DECODE({ StatisticField.DECODE.label }, " ms", HealthPoint::decode),
        DROPPED({ StatisticField.DROPPED.label }, "/s", HealthPoint::droppedPerSecond);

        val label get() = title()
        fun read(point: HealthPoint) = value(point)?.takeIf { it.isFinite() && it >= 0.0 }
        fun format(value: Double) = SessionReport.number(value) + unit
    }

    private fun describe(kind: HealthEventKind): Pair<String, String?> = when (kind) {
        HealthEventKind.DECODER_STALL -> UiText.text("Decodificador de vídeo") to
            UiText.text("Provável · Quadros chegaram sem avanço na decodificação.")
        HealthEventKind.PRESENTATION_SLOW -> UiText.text("Apresentação do vídeo") to
            UiText.text("Provável · A apresentação ficou abaixo da cadência decodificada.")
        HealthEventKind.NETWORK -> UiText.text("Oscilação de rede") to
            UiText.join(UiText.text("Confirmado"), " · ", UiText.text("Foram observados RTT ou perda elevados."))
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

    private class TimelineChart(context: Context, private val points: List<HealthPoint>, private val stride: Int,
                                private val trend: Trend,
                                peak: Double, private val accent: Int, private val axes: Int) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val scale = peak.takeIf { it > 0 } ?: 1.0

        override fun onDraw(canvas: Canvas) {
            val inset = 3f
            val bottom = (height - inset).coerceAtLeast(inset)
            val right = (width - inset).coerceAtLeast(inset)
            paint.color = axes
            paint.alpha = 75
            paint.strokeWidth = 1f
            repeat(4) { i -> val y = inset + (bottom - inset) * i / 3; canvas.drawLine(inset, y, right, y, paint) }
            val start = points.first().ms
            val span = (points.last().ms - start).coerceAtLeast(1)
            paint.color = accent
            paint.strokeWidth = 3f
            var previous: HealthPoint? = null
            var previousX = 0f
            var previousY = 0f
            for (point in points) {
                val value = trend.read(point)
                if (value == null) { previous = null; continue }
                val x = (inset + (point.ms - start).toDouble() / span * (right - inset)).toFloat()
                val y = (bottom - value / scale * (bottom - inset)).toFloat()
                if (previous?.let { it.segment == point.segment && point.ms - it.ms <= 5_000L * stride } == true)
                    canvas.drawLine(previousX, previousY, x, y, paint)
                else canvas.drawCircle(x, y, 2f, paint)
                previous = point
                previousX = x
                previousY = y
            }
        }
    }
}
