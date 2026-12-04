package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import android.widget.LinearLayout
import com.xcloud.tclnative.i18n.UiText

internal object GameMediaPanel {
    fun orientation(context: Context, portrait: Boolean, select: (Boolean) -> Unit, back: () -> Unit) =
        show(context, UiText.text("Orientação da partida"), ConsoleGlyph.DISPLAY,
            UiText.text("No modo retrato, o vídeo mantém a proporção original e os controles ficam abaixo."),
            listOf(false, true).map { option ->
                val label = if (option) UiText.text("Retrato") else UiText.text("Paisagem")
                ConsoleAction(if (option == portrait) "✓  $label" else label) { select(option) }
            }, back)

    fun image(context: Context, capture: (Boolean) -> Unit, back: () -> Unit) =
        show(context, UiText.text("Capturar imagem"), ConsoleGlyph.IMAGE,
            UiText.text("Escolha a imagem original ou a imagem exibida com o tratamento atual."),
            listOf(ConsoleAction(UiText.text("Imagem original")) { capture(true) },
                ConsoleAction(UiText.text("Imagem com tratamento")) { capture(false) }), back)

    fun recording(context: Context, audio: Boolean, start: () -> Unit, back: () -> Unit) =
        show(context, UiText.text("Gravação da partida"), ConsoleGlyph.VIDEO,
            if (audio) UiText.text("Grava o vídeo original e o áudio da sessão em MP4, em até 720p e 30 FPS.")
            else UiText.text("Grava apenas o vídeo neste perfil de áudio, em MP4."),
            listOf(ConsoleAction(UiText.text("Iniciar gravação"), start)), back)

    private fun show(context: Context, title: String, glyph: ConsoleGlyph, description: String,
                     choices: List<ConsoleAction>, back: () -> Unit): ConsoleDialog =
        settingsPanel(context, title, glyph, ConsolePanelPurpose.SETTINGS_LIST).apply {
            body.addView(text(description), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(12) })
            choices.forEach { choice -> addMenuItem(null, choice.label, choice.action) }
            addAction(UiText.text("Voltar"), back)
            setOnCancelListener { back() }
            show()
        }
}
