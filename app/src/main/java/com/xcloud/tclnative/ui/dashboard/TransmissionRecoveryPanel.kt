package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import com.xcloud.tclnative.i18n.FeatureStatus
import com.xcloud.tclnative.i18n.UiText

object TransmissionRecoveryPanel {
    fun reconnecting(context: Context, cancel: () -> Unit): ConsoleDialog =
        settingsPanel(context, UiText.text("Reconectando à partida…"), ConsoleGlyph.NETWORK,
            ConsolePanelPurpose.RECONNECT).apply {
            val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            val indicator = ProgressBar(context).apply {
                isIndeterminate = true
                indeterminateTintList = ColorStateList.valueOf(DashboardTheme.accent)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            row.addView(indicator, LinearLayout.LayoutParams(px(34), px(34)).apply { marginEnd = px(16) })
            row.addView(text(UiText.text("Tentando restabelecer áudio, vídeo e controles na sessão Xbox atual."), 20),
                LinearLayout.LayoutParams(0, -2, 1f))
            body.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14) })
            addAction(UiText.text("Cancelar"), cancel)
            closeCancels = true
            setOnCancelListener { cancel() }
            show()
        }
    fun show(context: Context,repair: () -> Unit,reload: () -> Unit,back: () -> Unit): ConsoleDialog =
        ConsoleDialog(context,UiText.text("Recuperar transmissão")).apply {
            body.addView(text(UiText.text("Recuperar imagem reinicia a exibição e solicita um novo quadro. Recarregar transmissão tenta refazer áudio, vídeo e controles na sessão Xbox atual. O jogo continua rodando durante a tentativa."),19,color=DashboardTheme.muted))
            addMenuItem(UiText.text("Recuperar imagem"),repair)
            addMenuItem(FeatureStatus.REVIEW.label(UiText.text("Recarregar transmissão"))) {
                ConsoleDialogs.message(context,UiText.text("Recarregar transmissão"),
                    UiText.text("A conexão atual será substituída. A tentativa usa a mesma sessão Xbox e não inicia outra partida nem entra em uma nova fila. Se o Xbox já encerrou a sessão, não será possível recuperá-la. O microfone voltará mudo."),
                    listOf(ConsoleAction(UiText.text("Recarregar transmissão"),reload),ConsoleAction(UiText.text("Voltar")) { show(context,repair,reload,back) }),
                    onCancel={ show(context,repair,reload,back) })
            }
            addAction(UiText.text("Voltar"),back);setOnCancelListener { back() };show()
        }
    fun failed(context: Context, retry: () -> Unit, disconnect: () -> Unit, back: () -> Unit,
               sessionEnded: Boolean = false, compatibility: (() -> Unit)? = null): ConsoleDialog =
        if(sessionEnded) ConsoleDialogs.message(context,UiText.text("Sessão Xbox encerrada"),
            UiText.text("O Xbox informou que esta sessão não está mais ativa. Reconectar não pode recuperá-la. Volte ao catálogo para iniciar outra partida."),
            listOf(ConsoleAction(UiText.text("Voltar ao catálogo"),disconnect)),onCancel=disconnect)
        else settingsPanel(context, UiText.text("Transmissão interrompida"), ConsoleGlyph.NETWORK,
            ConsolePanelPurpose.SETTINGS_LIST).apply {
            body.addView(text(UiText.text("A transmissão não voltou. Você pode tentar reconectar enquanto a sessão Xbox estiver ativa. A tentativa não abre outra partida ou uma nova fila."), 20))
            if (compatibility != null) addMenuItem(UiText.text("Usar compatibilidade na próxima abertura"), compatibility)
            addAction(UiText.text("Tentar reconectar"), retry)
            addAction(UiText.text("Menu da partida"), back)
            addAction(UiText.text("Encerrar partida"), disconnect)
            setOnCancelListener { back() }
            show()
        }
}
