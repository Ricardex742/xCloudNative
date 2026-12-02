package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import com.xcloud.tclnative.diagnostics.SessionReport
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.SessionDataSettings
import com.xcloud.tclnative.settings.SessionDataStore

internal class SessionDataPanel(private val context: Context, private val store: SessionDataStore,
                                private val total: () -> Long?, private val changed: () -> Unit,
                                private val back: () -> Unit) {
    fun show(): ConsoleDialog = settingsPanel(context, UiText.text("Uso de dados"), ConsoleGlyph.NETWORK,
        ConsolePanelPurpose.SETTINGS_LIST).apply {
        val settings = store.read()
        body.addView(text(UiText.text("{0}: {1}", UiText.nested(UiText.text("Consumo na sessão")),
            UiText.nested(SessionReport.bytes(total()))), 23, true))
        body.addView(text(UiText.text("Conta o tráfego WebRTC de envio e recebimento desta partida."), 18, color = DashboardTheme.muted))
        val state = if (settings.wifiOnly) UiText.text("Ativado") else UiText.text("Desativado")
        addSetting(UiText.text("{0}: {1}", UiText.nested(UiText.text("Só Wi-Fi ou cabo")), UiText.nested(state)),
            UiText.text("Interrompe a transmissão se a conexão mudar para dados móveis."), ConsoleGlyph.NETWORK) {
            store.save(settings.copy(wifiOnly = !settings.wifiOnly)); changed(); this@SessionDataPanel.show()
        }
        addSection(UiText.text("Aviso de consumo"))
        for (amount in SessionDataSettings.warningOptions) {
            val label = if (amount == 0L) UiText.text("Desativado") else if (amount == 500_000_000L) "500 MB" else "${amount / 1_000_000_000L} GB"
            addMenuItem(UiText.join(if (amount == settings.warningBytes) "✓  " else "○  ", label)) {
                store.save(settings.copy(warningBytes = amount)); changed(); this@SessionDataPanel.show()
            }
        }
        addAction(UiText.text("Voltar"), back)
        setOnCancelListener { back() }
        show()
    }
}
