package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.DeviceInputPolicy
import com.xcloud.tclnative.settings.InputDeviceProfile
import com.xcloud.tclnative.signaling.GameTitle
import com.xcloud.tclnative.webrtc.DesktopKeys

internal class GameControlsPanel(
    private val context: Context,
    private val game: GameTitle,
    private val controllerConnected: Boolean,
    private val openTouch: ((() -> Unit) -> Unit)?,
    private val openSettings: ((() -> Unit) -> Unit)?,
    private val back: () -> Unit
) {
    fun show(): ConsoleDialog =
        settingsPanel(context, UiText.text("Controles neste jogo"), ConsoleGlyph.CONTROLLER,
            ConsolePanelPurpose.SETTINGS_LIST).apply {
            val touchDevice = InputDeviceProfile.read(context).touchDevice
            val nativeTouch = DeviceInputPolicy.supportsNativeTouch(game)
            val officialOverlay = game.offersOfficialTouch()
            val unknown = UiText.text("Sem informação do Xbox")
            val announced = UiText.text("Informado pelo Xbox")
            val controllerKnown = game.supportedInputTypes.any { it.equals("Controller", true) || it.equals("Gamepad", true) }
            val controller = if (controllerConnected) UiText.text("Controle conectado") else UiText.text("Nenhum controle conectado")
            val touch = when {
                nativeTouch -> announced
                officialOverlay -> UiText.text("O Xbox informa um layout de toque para este jogo.")
                else -> unknown
            }

            body.addView(text(game.name, 25, true))
            detail(UiText.text("Controle físico"), ConsoleGlyph.CONTROLLER,
                UiText.join(if (controllerKnown) announced else unknown, " · ", controller))
            detail(UiText.text("Toque nativo"), ConsoleGlyph.TOUCH,
                if (touchDevice) touch else UiText.join(touch, "\n", UiText.text("Tela sem toque neste dispositivo.")))
            if (touchDevice) detail(UiText.text("Controle virtual"), ConsoleGlyph.CONTROLLER,
                UiText.text("Mostra botões na tela para jogar, inclusive em jogos sem toque nativo."))
            detail(UiText.text("Mouse e teclado"), ConsoleGlyph.KEYBOARD,
                if (DesktopKeys.nativeSupported(game.supportedInputTypes)) announced else unknown)

            val reopen: () -> Unit = { show() }
            if (touchDevice) openTouch?.let { action ->
                addSetting(UiText.text("Jogar com toque"),
                    UiText.text("A preferência de toque vale para as próximas partidas, em todos os jogos."),
                    ConsoleGlyph.TOUCH) { action(reopen) }
            }
            openSettings?.let { action ->
                addMenuItem(ConsoleGlyph.SETTINGS, UiText.text("Configurações de controles")) { action(reopen) }
            }
            addAction(UiText.text("Voltar"), back)
            setOnCancelListener { back() }
            show()
        }

    private fun ConsoleDialog.detail(title: String, glyph: ConsoleGlyph, description: String) {
        addSection(title, body, glyph)
        body.addView(text(description, 19, color = DashboardTheme.muted))
    }
}
