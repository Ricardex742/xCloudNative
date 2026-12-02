package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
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
    private val skin = ConsolePanelSkin()
    private val cardInk get() = if (skin.enabled) skin.ink else Color.WHITE
    private val cardMuted get() = if (skin.enabled) skin.muted else DashboardTheme.muted

    fun show(): ConsoleDialog = settingsPanel(context, UiText.text("Perfil da transmissão"), ConsoleGlyph.VIDEO,
        ConsolePanelPurpose.SETTINGS_LIST).apply {
        val value = store.read(game)
        val inherited = game?.let { !store.hasTransmissionOverride(it) } == true
        addScope()
        val (profiles, details) = settingsColumns()
        for (column in listOf(profiles, details)) {
            column.background = skin.settingsCard(scale, group = true)
            column.setPadding(px(14), px(13), px(14), px(13))
        }
        profiles.addView(text(UiText.text("Perfis"), 28, true), LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = px(8)
        })
        if (game != null) {
            profileRow(profiles, UiText.text("Usar o padrão das partidas"), inherited) { store.resetTransmission(game) }
        }
        for (preset in TransmissionPreset.entries) {
            profileRow(profiles, preset.label, !inherited && value.preset == preset, presetSummary(preset)) {
                store.set(game, SessionOptionField.PRESET, preset)
            }
        }
        profileRow(profiles, UiText.text("Personalizado"), !inherited && value.preset == null,
            UiText.text("Ajuste a imagem e a rede")) {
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
                background = skin.settingsCard(scale, selected = game == target)
                setTextColor(cardInk)
            }
            setIcon(button, if (target == null) ConsoleGlyph.SETTINGS else ConsoleGlyph.CONTROLLER, 19)
            scopes.addView(button, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(6) })
        }
        body.addView(scopes, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(10) })
    }

    private fun ConsoleDialog.profileRow(container: LinearLayout, label: String, selected: Boolean,
                                         summary: String? = null, change: () -> Unit) {
        addMenuItem(container, null, label) {
            change()
            this@TransmissionProfilePanel.show()
        }.apply {
            isSelected = selected
            settingsCard(this, label, summary, selected)
            val ring = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (selected) skin.accent else Color.TRANSPARENT)
                setStroke(px(2).coerceAtLeast(1), if (selected) skin.accent else cardMuted)
                setSize(px(13), px(13))
            }
            compoundDrawablePadding = px(8)
            setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, ring, null)
        }
    }

    private data class Field(val label: String, val value: String, val open: () -> Unit)

    private fun ConsoleDialog.addDetails(container: LinearLayout, options: SessionOptions, editable: Boolean) {
        val base = base
        val effective = options.playback(base)
        val title = options.preset?.label ?: UiText.text("Personalizado")
        container.addView(text(title, 28, true, DashboardTheme.accent))
        addSection(UiText.text("Imagem"), container, null)
        addFields(container, editable, listOf(
            Field(UiText.text("Resolução da transmissão"), effective.resolution.label) {
                val values = listOf(null to UiText.text("Padrão do app")) + StreamResolution.entries.map { it to it.label }
                choose(UiText.text("Resolução da transmissão"), ConsoleGlyph.DISPLAY, SessionOptionField.RESOLUTION,
                    values, options.resolution,
                    UiText.text("H.264 leve e Compatibilidade usam 720p mesmo com outra escolha salva. 720p solicita menos banda e trabalho de decodificação. A resolução recebida depende do Xbox, do jogo e da conexão. Aplica-se à próxima partida."))
            },
            Field(UiText.text("FPS de exibição"), effective.presentationRate.label) {
                choose(UiText.text("FPS de exibição"), ConsoleGlyph.VIDEO, SessionOptionField.PRESENTATION_RATE,
                    PresentationRate.entries.map { it to it.label }, options.presentationRate,
                    UiText.text("Limite local. O Xbox decide os FPS recebidos."))
            },
            Field(UiText.text("Proporção da tela"), effective.aspect.label) {
                choose(UiText.text("Proporção da tela"), ConsoleGlyph.DISPLAY, SessionOptionField.ASPECT,
                    listOf(null to UiText.text("Padrão do app")) + VideoAspect.entries.map { it to it.label }, options.aspect)
            },
            Field(UiText.text("Cor local"), options.color.label) {
                choose(UiText.text("Cor local"), ConsoleGlyph.PALETTE, SessionOptionField.COLOR,
                    TransmissionColor.entries.map { it to it.label }, options.color)
            }
        ))
        addSection(UiText.text("Ajustes de rede"), container, null)
        addFields(container, editable, listOf(
            Field(UiText.text("Bitrate máximo"), bitrateLabel(options.maxBitrateKbps)) { bitrate(options.maxBitrateKbps) },
            Field(UiText.text("Adaptação à conexão"), options.networkMode.label) {
                choose(UiText.text("Adaptação à conexão"), ConsoleGlyph.NETWORK, SessionOptionField.NETWORK_MODE,
                    StreamNetworkMode.entries.map { it to it.label }, options.networkMode,
                    UiText.text("Latência reduz a espera. Qualidade suaviza oscilações."))
            }
        ))
        val compatible = base.videoMode == VideoMode.COMPATIBILITY || base.videoCodec == VideoCodecMode.H264_BASELINE
        val estimate = StreamProfile.budget(effective.resolution, compatible, options.maxBitrateKbps, options.networkMode)
        val number = NumberFormat.getNumberInstance(UiText.locale).apply { maximumFractionDigits = 1 }
        container.addView(text(UiText.text("Até {0} GB/h de vídeo no limite escolhido.",
            UiText.nested(number.format(estimate.maximumVideoGbPerHour))), 18, color = DashboardTheme.muted))
        if (editable) addMenuItem(container, ConsoleGlyph.REFRESH, UiText.text("Restaurar padrão")) {
            store.resetTransmission(game)
            this@TransmissionProfilePanel.show()
        }.apply {
            background = skin.settingsCard(scale)
            setTextColor(cardInk)
            setIcon(this, ConsoleGlyph.REFRESH, 18)
        }
    }

    private fun ConsoleDialog.addFields(container: LinearLayout, editable: Boolean, fields: List<Field>) {
        for (pair in fields.chunked(if (wideSettingsGrid) 2 else 1)) {
            val row = LinearLayout(this.context).apply { isBaselineAligned = false }
            container.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(6) })
            for ((index, field) in pair.withIndex()) {
                val card = if (editable) addMenuItem(row, null, field.label, field.open)
                    else text("", 20).also { row.addView(it) }
                settingsCard(card, field.label, field.value)
                if (editable) {
                    val arrow = ConsoleIconDrawable(ConsoleGlyph.CHEVRON_DOWN, px(16), card.textColors)
                    card.compoundDrawablePadding = px(6)
                    card.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, arrow, null)
                }
                card.layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { if (index > 0) marginStart = px(8) }
            }
        }
    }

    private fun ConsoleDialog.settingsCard(card: TextView, label: String, detail: String?, selected: Boolean = false) {
        card.background = skin.settingsCard(scale, selected = selected)
        card.setTextColor(cardInk)
        card.setPadding(px(13), px(7), px(13), px(7))
        card.minimumHeight = touchSize()
        card.maxLines = 4
        card.text = SpannableStringBuilder(label).apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (detail != null) {
                append('\n')
                val start = length
                append(detail)
                setSpan(ForegroundColorSpan(cardMuted), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(RelativeSizeSpan(.88f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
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

    private fun bitrateLabel(kbps: Int): String {
        if (kbps == 0) return UiText.text("Automático")
        val number = NumberFormat.getNumberInstance(UiText.locale).apply { maximumFractionDigits = 3 }
        return "${number.format(kbps / 1000.0)} Mbps"
    }

    private fun presetSummary(preset: TransmissionPreset) = when (preset) {
        TransmissionPreset.BALANCED -> UiText.text("Equilíbrio entre imagem e conexão")
        TransmissionPreset.ECONOMY -> "720p · 5 Mbps"
        TransmissionPreset.LATENCY -> UiText.text("Buffer de vídeo mais curto")
        TransmissionPreset.QUALITY -> UiText.text("Buffer de vídeo mais flexível")
    }
}
