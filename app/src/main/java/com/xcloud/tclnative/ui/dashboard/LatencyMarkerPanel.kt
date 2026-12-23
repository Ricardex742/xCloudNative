package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import com.xcloud.tclnative.i18n.FeatureStatus
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.MarkerButton
import com.xcloud.tclnative.settings.MarkerShortcut
import com.xcloud.tclnative.settings.StatisticsSettingsStore

internal class LatencyMarkerPanel(
    private val context: Context,
    private val store: StatisticsSettingsStore,
    private val changed: () -> Unit,
    private val back: () -> Unit
) {
    private fun label(name: String, value: String) =
        UiText.text("{0}: {1}", UiText.nested(name), UiText.nested(value))

    fun show() {
        val value = store.readMarker()
        val title = UiText.text("Marcador de atraso")
        val first = UiText.text("Primeiro botão")
        val second = UiText.text("Segundo botão")
        settingsPanel(context, title, ConsoleGlyph.CONTROLLER, ConsolePanelPurpose.SETTINGS_LIST).apply {
            body.addView(text(UiText.text("No Nativo ou na Saída direta, clique nos dois botões juntos no controle principal. O jogo também recebe os dois cliques. Escolha uma combinação que o jogo não use."), 18, color = DashboardTheme.muted))
            body.addView(text(FeatureStatus.REVIEW.label(UiText.text("Na TV com Saída direta, abra o menu da partida e segure Y por 1 segundo. Solte para exportar o diagnóstico.")), 18, color = DashboardTheme.muted))
            val status = if (value.enabled) UiText.text("Ativado") else UiText.text("Desativado")
            addMenuItem(label(title, status)) { save(value.copy(enabled = !value.enabled)) }
            addMenuItem(label(first, value.first.name)) {
                choose(first, value.first, value.second) { save(value.copy(first = it)) }
            }
            addMenuItem(label(second, value.second.name)) {
                choose(second, value.second, value.first) { save(value.copy(second = it)) }
            }
            addMenuItem(UiText.text("Restaurar padrão")) { save(MarkerShortcut()) }
            addAction(UiText.text("Voltar"), back)
            setOnCancelListener { back() }
            show()
        }
    }

    private fun save(value: MarkerShortcut) {
        store.saveMarker(value)
        changed()
        show()
    }

    private fun choose(title: String, current: MarkerButton, other: MarkerButton, select: (MarkerButton) -> Unit) {
        settingsPanel(context, title, ConsoleGlyph.CONTROLLER, ConsolePanelPurpose.SETTINGS_LIST).apply {
            for (button in MarkerButton.entries) {
                if (button == other) continue
                val mark = if (button == current) "✓" else "○"
                val row = addMenuItem(UiText.text("{0}  {1}", UiText.nested(mark), UiText.nested(button.name))) {
                    select(button)
                }
                if (button == current) focusFirst(row)
            }
            addAction(UiText.text("Voltar")) { this@LatencyMarkerPanel.show() }
            setOnCancelListener { this@LatencyMarkerPanel.show() }
            show()
        }
    }
}
