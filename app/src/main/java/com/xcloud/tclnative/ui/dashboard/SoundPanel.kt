package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.widget.Toast
import com.xcloud.tclnative.webrtc.MicrophoneCapture
import com.xcloud.tclnative.webrtc.SessionAudioControls
import com.xcloud.tclnative.webrtc.Tone

internal class SoundPanel(
    private val context: Context,
    private val sound: SessionAudioControls?,
    private val test: (() -> Unit)?,
    private val party: (() -> Unit)?,
    private val hold: Boolean,
    private val toggle: () -> Unit,
    private val back: () -> Unit
) {
    fun show() {
        val value = Tone.read(context)
        val page = ConsoleDialog(context,"Dispositivos e som")
        fun apply(tone: Tone) {
            tone.save(context)
            sound?.applyTone(tone)
            show()
        }
        fun band(label: String, current: Int, update: (Int) -> Tone) {
            page.addMenuItem("$label · $current dB") {
                settingsMenu(context, label, ConsoleGlyph.AUDIO, (-6..6 step 2).map { db ->
                    ConsoleAction((if (db == current) "✓  " else "") + "$db dB") { apply(update(db)) }
                }, back = ::show)
            }
        }
        if (sound != null) {
            page.body.addView(page.text("Saída em uso · ${sound.output() ?: "Aguardando Android"}\n${sound.effectStatus}",19))
            page.addMenuItem("Escolher saída") { devices(false) }
            page.addMenuItem("Entrada do microfone") { devices(true) }
        } else page.body.addView(page.text("Selecione a entrada e a saída na partida, em Áudio e microfone.",18))
        test?.let { page.addMenuItem("Testar microfone neste aparelho", it) }
        if (test != null) {
            val capture = MicrophoneCapture.read(context)
            page.addMenuItem("Captura do microfone · ${capture.label}") {
                val options = ConsoleDialog(context, "Captura do microfone")
                options.body.addView(options.text(
                    "O modo compatível usa cancelamento de eco e redução de ruído por software. Vale na próxima partida.", 18
                ))
                MicrophoneCapture.entries.forEach { mode ->
                    val row = options.addMenuItem((if (mode == capture) "✓  " else "○  ") + mode.label) {
                        mode.save(context)
                        show()
                    }
                    if (mode == capture) options.focusFirst(row)
                }
                options.addAction("Voltar", ::show)
                options.setOnCancelListener { show() }
                options.show()
            }
        }
        party?.let { page.addMenuItem("Party Chat · abrir Guia do Xbox", it) }
        page.addMenuItem("Pressionar para falar · " + if (hold) "Ativado" else "Desativado") { toggle() }
        page.body.addView(page.text("Com voz disponível, segure F9 ou o botão Falar na tela. Solte para silenciar.",18))
        page.addMenuItem("Perfil de som") {
            settingsMenu(context,"Perfil de som",ConsoleGlyph.AUDIO,listOf(
                ConsoleAction("Original") { apply(Tone()) },
                ConsoleAction("Diálogos") { apply(Tone(-2,4,-2)) },
                ConsoleAction("Graves") { apply(Tone(4,0,0)) }
            ),back = ::show)
        }
        band("Graves",value.bass) { value.copy(bass = it) }
        band("Médios",value.middle) { value.copy(middle = it) }
        band("Agudos",value.treble) { value.copy(treble = it) }
        if (Build.VERSION.SDK_INT >= 28) page.addMenuItem("Modo noite · " + if (value.night) "Ativado" else "Desativado") {
            apply(value.copy(night = !value.night))
        }
        page.addAction("Voltar",back)
        page.setOnCancelListener { back() }
        page.show()
    }

    private fun devices(input: Boolean) {
        val manager = context.getSystemService(AudioManager::class.java)
        val list = manager.getDevices(if (input) AudioManager.GET_DEVICES_INPUTS else AudioManager.GET_DEVICES_OUTPUTS)
        fun choose(device: AudioDeviceInfo?) {
            val outcome = if (sound?.route(input,device) == true) "Preferência solicitada ao Android." else "Rota indisponível."
            Toast.makeText(context, outcome, Toast.LENGTH_SHORT).show()
            show()
        }
        settingsMenu(context, if (input) "Entrada" else "Saída", ConsoleGlyph.AUDIO,
            listOf(ConsoleAction("Automático") { choose(null) }) + list.map { device ->
                ConsoleAction(SessionAudioControls.deviceLabel(device)) { choose(device) }
            },back = ::show)
    }
}
