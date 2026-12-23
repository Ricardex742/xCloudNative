package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import com.xcloud.tclnative.diagnostics.NetworkSnapshot
import com.xcloud.tclnative.i18n.FeatureStatus
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.RemotePlayProfile
import com.xcloud.tclnative.settings.RemotePlayProfileStore
import com.xcloud.tclnative.settings.RemoteResolution
import com.xcloud.tclnative.signaling.RemoteConsole
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

internal class RemotePlayProfilePanel(
    private val context: Context,
    private val console: RemoteConsole,
    private val store: RemotePlayProfileStore,
    private val updated: () -> Unit
) {
    private var page: ConsoleDialog? = null

    fun show() {
        val profile = store.read(console.serverId)
        replace(UiText.text("Perfil do console"), ConsoleGlyph.SLIDERS) {
            body.addView(text(console.name, 24, true))
            addSetting(UiText.text("Resolução"), profile.resolution.label, ConsoleGlyph.DISPLAY) {
                choices(UiText.text("Resolução"), RemoteResolution.entries, profile.resolution, { it.label }) {
                    save(profile.copy(resolution = it))
                }
            }
            if (profile.resolution == RemoteResolution.QHD)
                body.addView(text("Se o Xbox enviar vídeo abaixo de 1440p por 15 s, o app pedirá 1080p.", 18))
            fun state(active: Boolean) = if (active) "Ativado" else "Desativado"
            addSetting("Preferir rede local", state(profile.preferLan), ConsoleGlyph.NETWORK) {
                save(profile.copy(preferLan = !profile.preferLan))
            }
            addSetting("Só tela · controle ligado ao Xbox", state(profile.screenOnly), ConsoleGlyph.CONTROLLER) {
                save(profile.copy(screenOnly = !profile.screenOnly))
            }
            addSetting(UiText.text("Bitrate máximo"), SessionOptionsPanel.bitrateLabel(profile.maxBitrateKbps), ConsoleGlyph.SPEED) {
                choices(UiText.text("Bitrate máximo"), SessionOptionsPanel.bitrateOptions, profile.maxBitrateKbps,
                    { SessionOptionsPanel.bitrateLabel(it) }) { save(profile.copy(maxBitrateKbps = it)) }
            }
            addSetting(FeatureStatus.REVIEW.label(UiText.text("Microfone no Remote Play")), microphoneLabel(profile), ConsoleGlyph.MICROPHONE) {
                replace(FeatureStatus.REVIEW.label(UiText.text("Microfone no Remote Play")), ConsoleGlyph.MICROPHONE) {
                    body.addView(text(UiText.text("O microfone começa mudo. Você pode ativá-lo na partida quando o Xbox oferecer o canal de voz."), 20))
                    listOf(false, true).forEach { enabled ->
                        choice(microphoneLabel(profile.copy(microphone = enabled)), profile.microphone == enabled) {
                            save(profile.copy(microphone = enabled))
                        }
                    }
                    returnTo(::show)
                }
            }
            body.addView(text(UiText.text("As opções valem na próxima conexão."), 18, color = DashboardTheme.muted))
            returnTo { }
        }
    }

    fun diagnostics() = replace(UiText.text("Diagnóstico de conexão"), ConsoleGlyph.NETWORK) {
        body.addView(text(console.name, 24, true))
        addSection(UiText.text("Rede deste aparelho"))
        body.addView(text(NetworkSnapshot.read(context), 20))
        addSection(UiText.text("Última rota de vídeo observada"))
        val route = store.lastRoute(console.serverId)
        if (route == null) {
            body.addView(text(UiText.text("Conecte-se ao console para medir a rota de vídeo."), 20))
        } else {
            body.addView(text(route.route.label, 22, true))
            body.addView(text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, UiText.locale)
                .format(Date(route.atMs)), 18, color = DashboardTheme.muted))
            route.rttMs?.let {
                val ms = NumberFormat.getNumberInstance(UiText.locale).apply { maximumFractionDigits = 1 }.format(it)
                body.addView(text(UiText.text("Ping (RTT): {0} ms", UiText.nested(ms)), 20))
            }
        }
        if (console.powerState == RemoteConsole.PowerState.STANDBY) {
            addSection(UiText.text("Conectar em espera"))
            body.addView(text(UiText.text("Com HDMI-CEC ativo, confira se o Xbox liga a TV ou troca a entrada ao conectar."), 20))
        }
        returnTo { }
    }

    private fun save(profile: RemotePlayProfile) {
        store.save(console.serverId, profile)
        updated()
        show()
    }

    private fun microphoneLabel(profile: RemotePlayProfile) =
        if (profile.microphone) UiText.text("Ativado") else UiText.text("Desativado")

    private fun <T> choices(title: String, values: List<T>, current: T, label: (T) -> String,
                            select: (T) -> Unit) = replace(title, ConsoleGlyph.SLIDERS) {
        values.forEach { value -> choice(label(value), value == current) { select(value) } }
        returnTo(::show)
    }

    private fun ConsoleDialog.choice(label: String, active: Boolean, select: () -> Unit) {
        val row = addMenuItem(if (active) "✓  $label" else label, select)
        if (active) focusFirst(row)
    }

    private fun ConsoleDialog.returnTo(back: () -> Unit) {
        addAction(UiText.text("Voltar"), back)
        setOnCancelListener { back() }
    }

    private fun replace(title: String, glyph: ConsoleGlyph, content: ConsoleDialog.() -> Unit): ConsoleDialog {
        page?.dismiss()
        return settingsPanel(context, title, glyph, ConsolePanelPurpose.SETTINGS_LIST).apply {
            page = this
            content()
            show()
        }
    }

    fun close() {
        page?.dismiss()
        page = null
    }
}
