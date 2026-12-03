package com.xcloud.tclnative.ui.dashboard

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.annotation.RequiresApi
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.GameplayNotificationRule

@RequiresApi(29)
internal class GameplayNotificationsPanel(
    private val context: Context,
    private val back: () -> Unit
) {
    private val rule = GameplayNotificationRule(context)

    fun show(): ConsoleDialog = settingsPanel(context, UiText.text("Ocultar notificações durante o jogo"),
        ConsoleGlyph.SETTINGS, ConsolePanelPurpose.SETTINGS_LIST).apply {
        body.addView(text(UiText.text("Silencia notificações comuns e oculta seus avisos na tela durante o jogo. Elas continuam na central de notificações. Chamadas, alarmes e áudio do jogo são permitidos."), 18,
            color = DashboardTheme.muted))
        if (!rule.hasAccess) {
            addMenuItem(UiText.text("Autorizar acesso ao Não Perturbe")) {
                this@GameplayNotificationsPanel.show()
                try {
                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                } catch (_: ActivityNotFoundException) {
                    showFailure()
                }
            }
        }
        val enabled = rule.enabled
        addMenuItem(if (enabled) UiText.text("Desativar") else UiText.text("Ativar")) {
            if (!rule.setEnabled(!enabled)) showFailure()
            this@GameplayNotificationsPanel.show()
        }
        addAction(UiText.text("Voltar"), back)
        setOnCancelListener { back() }
        show()
    }

    private fun showFailure() {
        Toast.makeText(context, UiText.text("Confira o acesso ao Não Perturbe nas configurações do Android."),
            Toast.LENGTH_LONG).show()
    }
}
