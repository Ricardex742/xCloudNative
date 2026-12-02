package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import android.content.res.ColorStateList
import android.widget.LinearLayout
import android.widget.SeekBar
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.PlaybackSettingsStore
import com.xcloud.tclnative.settings.PresentationRate
import com.xcloud.tclnative.settings.SessionOptionField
import com.xcloud.tclnative.settings.SessionOptions
import com.xcloud.tclnative.settings.SessionOptionsStore
import com.xcloud.tclnative.settings.StreamNetworkMode
import com.xcloud.tclnative.settings.TransmissionColor
import com.xcloud.tclnative.settings.TransmissionPreset
import com.xcloud.tclnative.settings.VideoAspect
import com.xcloud.tclnative.settings.VideoCodecMode
import com.xcloud.tclnative.settings.VideoMode
import com.xcloud.tclnative.webrtc.StreamProfile
import com.xcloud.tclnative.webrtc.StreamResolution
import java.text.NumberFormat

internal class TransmissionProfilePanel(
    private val context: Context,
    private val store: SessionOptionsStore,
    private val gameId: String?,
    private val gameName: String?,
    initialGame: String?,
    private val back: () -> Unit
) {
    private var game = initialGame
    private val base get() = PlaybackSettingsStore(context).read()

    fun show(): ConsoleDialog = settingsPanel(context, UiText.text("Perfil da transmissão"), ConsoleGlyph.VIDEO,
        ConsolePanelPurpose.SETTINGS_LIST).apply {
        val value = store.read(game)
        val inherited = game?.let { !store.hasTransmissionOverride(it) } == true
        addScope()
        val (profiles, details) = settingsColumns()
        addSection(UiText.text("Perfis"), profiles, ConsoleGlyph.SLIDERS)
        if (game != null) {
            profileRow(profiles, UiText.text("Usar o padrão das partidas"), inherited) { store.resetTransmission(game) }
        }
        for (preset in TransmissionPreset.entries) {
            profileRow(profiles, preset.label, !inherited && value.preset == preset) {
                store.set(game, SessionOptionField.PRESET, preset)
            }
        }
        profileRow(profiles, UiText.text("Personalizado"), !inherited && value.preset == null) {
            store.set(game, SessionOptionField.PRESET, null)
        }
        addDetails(details, value, !inherited && value.preset == null)
        addAction(UiText.text("Voltar"), back)
        setOnCancelListener { back() }
        show()
    }

    private fun ConsoleDialog.addScope() {
        if (gameId == null) return
        val scopes = LinearLayout(this.context).apply { isBaselineAligned = false }
        val global = UiText.text("Padrão das partidas")
        val selected = UiText.text("Este jogo: {0}", UiText.nested(gameName ?: gameId))
        for ((target, title) in listOf(null to global, gameId to selected)) {
            val button = keyButton(UiText.join(if (game == target) "✓ " else "", title)) {
                game = target
                dismiss()
                this@TransmissionProfilePanel.show()
            }.apply {
                isSelected = game == target
                minimumHeight = touchSize()
            }
            setIcon(button, if (target == null) ConsoleGlyph.SETTINGS else ConsoleGlyph.CONTROLLER, 19)
            scopes.addView(button, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(6) })
        }
        body.addView(scopes)
    }

    private fun ConsoleDialog.profileRow(container: LinearLayout, label: String, selected: Boolean, change: () -> Unit) {
        addMenuItem(container, null, label) {
            change()
            this@TransmissionProfilePanel.show()
        }.apply {
            isSelected = selected
            text = UiText.join(if (selected) "✓  " else "○  ", label)
        }
    }

    private fun ConsoleDialog.addDetails(container: LinearLayout, options: SessionOptions, editable: Boolean) {
        val base = base
        val effective = options.playback(base)
        val resolution = UiText.text("Resolução: {0}", UiText.nested(effective.resolution.label))
        val rate = settingLabel(UiText.text("FPS de exibição"), effective.presentationRate.label)
        val aspect = UiText.text("Proporção: {0}", UiText.nested(effective.aspect.label))
        val color = settingLabel(UiText.text("Cor local"), options.color.label)
        addSection(UiText.text("Imagem"), container, ConsoleGlyph.IMAGE)
        if (editable) {
            addMenuItem(container, ConsoleGlyph.DISPLAY, resolution) {
                val values = listOf(null to UiText.text("Padrão do app")) + StreamResolution.entries.map { it to it.label }
                choose(UiText.text("Resolução da transmissão"), ConsoleGlyph.DISPLAY, SessionOptionField.RESOLUTION,
                    values, options.resolution,
                    UiText.text("H.264 leve e Compatibilidade usam 720p mesmo com outra escolha salva. 720p solicita menos banda e trabalho de decodificação. A resolução recebida depende do Xbox, do jogo e da conexão. Aplica-se à próxima partida."))
            }
            addMenuItem(container, ConsoleGlyph.VIDEO, rate) {
                choose(UiText.text("FPS de exibição"), ConsoleGlyph.VIDEO, SessionOptionField.PRESENTATION_RATE,
                    PresentationRate.entries.map { it to it.label }, options.presentationRate,
                    UiText.text("Limite local. O Xbox decide os FPS recebidos."))
            }
            addMenuItem(container, ConsoleGlyph.DISPLAY, aspect) {
                choose(UiText.text("Proporção da tela"), ConsoleGlyph.DISPLAY, SessionOptionField.ASPECT,
                    listOf(null to UiText.text("Padrão do app")) + VideoAspect.entries.map { it to it.label }, options.aspect)
            }
            addMenuItem(container, ConsoleGlyph.PALETTE, color) {
                choose(UiText.text("Cor local"), ConsoleGlyph.PALETTE, SessionOptionField.COLOR,
                    TransmissionColor.entries.map { it to it.label }, options.color)
            }
        } else {
            container.addView(text("$resolution\n$rate", 20))
        }

        val cap = UiText.text("Bitrate máximo: {0}", UiText.nested(bitrateLabel(options.maxBitrateKbps)))
        val network = settingLabel(UiText.text("Adaptação à conexão"), options.networkMode.label)
        addSection(UiText.text("Ajustes de rede"), container, ConsoleGlyph.NETWORK)
        if (editable) {
            addMenuItem(container, ConsoleGlyph.SPEED, cap) { bitrate(options.maxBitrateKbps) }
            addMenuItem(container, ConsoleGlyph.NETWORK, network) {
                choose(UiText.text("Adaptação à conexão"), ConsoleGlyph.NETWORK, SessionOptionField.NETWORK_MODE,
                    StreamNetworkMode.entries.map { it to it.label }, options.networkMode,
                    UiText.text("Latência reduz a espera. Qualidade suaviza oscilações."))
            }
            addMenuItem(container, ConsoleGlyph.REFRESH, UiText.text("Restaurar padrão")) {
                store.resetTransmission(game)
                this@TransmissionProfilePanel.show()
            }
        } else {
            container.addView(text("$cap\n$network", 20))
        }
        val compatible = base.videoMode == VideoMode.COMPATIBILITY || base.videoCodec == VideoCodecMode.H264_BASELINE
        val estimate = StreamProfile.budget(effective.resolution, compatible, options.maxBitrateKbps, options.networkMode)
        val number = NumberFormat.getNumberInstance(UiText.locale).apply { maximumFractionDigits = 1 }
        container.addView(text(UiText.text("Até {0} GB/h de vídeo no limite escolhido.",
            UiText.nested(number.format(estimate.maximumVideoGbPerHour))), 18, color = DashboardTheme.muted))
    }

    private fun <T> choose(title: String, glyph: ConsoleGlyph, field: SessionOptionField,
                           values: List<Pair<T, String>>, selected: T, description: String? = null): ConsoleDialog =
        settingsPanel(context, title, glyph, ConsolePanelPurpose.SETTINGS_LIST).apply {
            description?.let { body.addView(text(it, 19, color = DashboardTheme.muted)) }
            for ((value, label) in values) {
                profileRow(body, label, value == selected) { store.set(game, field, value) }
            }
            addAction(UiText.text("Voltar")) { this@TransmissionProfilePanel.show() }
            setOnCancelListener { this@TransmissionProfilePanel.show() }
            show()
        }

    private fun bitrate(current: Int): ConsoleDialog =
        settingsPanel(context, UiText.text("Bitrate máximo"), ConsoleGlyph.SPEED, ConsolePanelPurpose.SETTINGS_LIST).apply {
            profileRow(body, UiText.text("Automático"), current == 0) { store.set(game, SessionOptionField.BITRATE, 0) }
            val slider = SeekBar(this.context).apply {
                tag = "transmission-bitrate"
                max = 49
                progress = ((if (current == 0) 12000 else current) / 1000 - 1).coerceIn(0, max)
                minimumHeight = touchSize()
                isFocusable = true
                keyProgressIncrement = 1
                val accent = ColorStateList.valueOf(ConsolePanelSkin().accent)
                progressTintList = accent
                thumbTintList = accent
                contentDescription = UiText.text("Bitrate máximo")
            }
            val label = text(bitrateLabel((slider.progress + 1) * 1000), 22, true)
            body.addView(label)
            body.addView(slider, LinearLayout.LayoutParams(-1, touchSize()))
            slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    label.text = bitrateLabel((progress + 1) * 1000)
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
            addMenuItem(ConsoleGlyph.SPEED, UiText.text("Salvar")) {
                store.set(game, SessionOptionField.BITRATE, (slider.progress + 1) * 1000)
                this@TransmissionProfilePanel.show()
            }
            addAction(UiText.text("Voltar")) { this@TransmissionProfilePanel.show() }
            setOnCancelListener { this@TransmissionProfilePanel.show() }
            show()
        }

    private fun bitrateLabel(kbps: Int) = if (kbps == 0) UiText.text("Automático") else "${kbps / 1000} Mbps"
    private fun settingLabel(label: String, value: String) = UiText.text("{0}: {1}", UiText.nested(label), UiText.nested(value))
}
