package com.xcloud.tclnative.ui.dashboard

import com.xcloud.tclnative.i18n.UiText

import android.content.Context
import android.view.InputDevice
import android.app.Activity
import com.xcloud.tclnative.settings.ControllerProfile
import com.xcloud.tclnative.settings.ControllerProfileStore
import com.xcloud.tclnative.settings.StickCurve
import com.xcloud.tclnative.webrtc.UsbControllerRumble
import com.xcloud.tclnative.webrtc.ControllerSource

class ControllerProfilePanel(private val context: Context,private val store: ControllerProfileStore,private val usbSources: () -> List<com.xcloud.tclnative.webrtc.ControllerSource.Usb> = { emptyList() },
    private val hiddenAndroid: (Int) -> Boolean={ false },private val changed: () -> Unit={}) {
    internal var gamePrefix: String? = null
    internal var gameName: String? = null
    internal var player: (ControllerSource) -> Int? = { null }
    internal var primary: ((ControllerSource) -> Unit)? = null

    fun show(back: () -> Unit): ConsoleDialog {
        val devices=InputDevice.getDeviceIds().map(InputDevice::getDevice).filterNotNull().filter(UsbControllerRumble::isGamepad).filterNot { hiddenAndroid(it.id) }
        if(devices.isEmpty() && usbSources().isEmpty()) return ConsoleDialogs.message(context,UiText.text("Perfis de controle"),UiText.text("Conecte um controle e pressione um botão para o Android identificá-lo."),
            listOf(ConsoleAction(UiText.text("Voltar"),back)),onCancel=back)
        return settingsMenu(context,UiText.text("Perfis de controle"),ConsoleGlyph.CONTROLLER,devices.map { device -> ConsoleAction(listOfNotNull(player(ControllerSource.Android(device.id))?.let { "P${it + 1}" }, device.name).joinToString(" · ")) {
            edit(device, back)
        } }+
            usbSources().map { source -> ConsoleAction(listOfNotNull(player(source)?.let { "P${it + 1}" }, source.name + " • USB").joinToString(" · ")) { selectScope(source.name, source.profileKey, source, back) } },back=back)
    }
    fun edit(device: InputDevice,back: () -> Unit): ConsoleDialog {
        return selectScope(device.name, store.key(device), ControllerSource.Android(device.id), back)
    }
    private fun selectScope(name: String, key: String, source: ControllerSource, back: () -> Unit): ConsoleDialog {
        val scope = gamePrefix
        val device = (source as? ControllerSource.Android)?.deviceId?.let(InputDevice::getDevice)
        val triggers = (context as? Activity)?.takeIf { device != null }?.let(AppControllerWindows::triggers)
        if (scope == null && primary == null && triggers == null) return edit(name,key,back)
        val rows = mutableListOf(ConsoleAction("Perfil padrão") { edit(name, key, back) })
        if (device != null && triggers != null) {
            val fallback = triggers.digitalFallback(device)
            val label = UiText.text("Gatilhos digitais")
            val status = if (fallback) UiText.text("Ativado") else UiText.text("Desativado")
            rows += ConsoleAction(UiText.text("{0} · {1}", UiText.nested(label), UiText.nested(status))) {
                ConsoleDialogs.message(context, label,
                    UiText.text("Ative se L2 ou R2 não responder. O app usa o botão até detectar pressão no eixo do mesmo gatilho. Para controles analógicos, deixe desativado."),
                    listOf(ConsoleAction(if (fallback) UiText.text("Desativar") else UiText.text("Ativar")) {
                        triggers.setDigitalFallback(device, !fallback)
                        selectScope(name, key, source, back)
                    }, ConsoleAction(UiText.text("Voltar")) { selectScope(name, key, source, back) }),
                    onCancel = { selectScope(name, key, source, back) })
            }
            val enabled = triggers.enabled(device)
            rows += ConsoleAction("Filtro de gatilhos duplicados · " + if (enabled) "Ativado" else "Desativado") {
                ConsoleDialogs.message(context, "Filtro de gatilhos duplicados",
                    "Use quando L2 ou R2 também aciona A, LB ou RB. O filtro espera até 24 ms por um sinal do gatilho neste controle.",
                    listOf(ConsoleAction(if (enabled) "Desativar" else "Ativar") {
                        triggers.setEnabled(device, !enabled)
                        selectScope(name,key,source,back)
                    }, ConsoleAction("Voltar") { selectScope(name,key,source,back) }),
                    onCancel = { selectScope(name,key,source,back) })
            }
        }
        primary?.let { choose ->
            rows += ConsoleAction("Usar como jogador 1") { choose(source); show(back) }
        }
        if (scope != null) {
            val scoped = scope + key
            rows += ConsoleAction("Somente em ${gameName.orEmpty()}") {
                edit(name, scoped, back, key)
            }
            if (store.has(scoped)) rows += ConsoleAction("Voltar ao perfil padrão neste jogo") {
                store.reset(scoped)
                changed()
                show(back)
            }
        }
        return settingsMenu(context, name, ConsoleGlyph.CONTROLLER, rows, back = { show(back) })
    }
    private fun edit(name: String,key: String,back: () -> Unit, base: String? = null): ConsoleDialog {
        val value=store.read(if (base != null && !store.has(key)) base else key)
        fun save(profile: ControllerProfile) { store.save(key,profile);changed();edit(name,key,back,base) }
        fun choices(title: String,values: List<Pair<String,Boolean>>,apply: (Int)->Unit) {
            settingsPanel(context,title,ConsoleGlyph.SLIDERS).apply {
                values.forEachIndexed { i,(label,selected) -> val row=addMenuItem(UiText.text("{0}  {1}",UiText.nested(if(selected) "✓" else "○"),UiText.nested(label))) { apply(i) };if(selected) focusFirst(row) }
                addAction(UiText.text("Voltar")) { edit(name,key,back,base) };setOnCancelListener { edit(name,key,back,base) };show()
            }
        }
        val deadzones=listOf(0,2,5,10,15,20,30,40);val sensitivity=listOf(25,50,75,100,125,150,175,200)
        return settingsMenu(context,UiText.text("Ajustar {0}",UiText.nested(name)),ConsoleGlyph.CONTROLLER,listOf(
            ConsoleAction(UiText.text("Zona morta esquerda: {0}%",UiText.nested(value.leftDeadzone))) { choices(UiText.text("Zona morta esquerda"),deadzones.map { "$it%" to (it==value.leftDeadzone) }) { save(value.copy(leftDeadzone=deadzones[it])) } },
            ConsoleAction(UiText.text("Zona morta direita: {0}%",UiText.nested(value.rightDeadzone))) { choices(UiText.text("Zona morta direita"),deadzones.map { "$it%" to (it==value.rightDeadzone) }) { save(value.copy(rightDeadzone=deadzones[it])) } },
            ConsoleAction(UiText.text("Sensibilidade esquerda: {0}%",UiText.nested(value.leftSensitivity))) { choices(UiText.text("Sensibilidade esquerda"),sensitivity.map { "$it%" to (it==value.leftSensitivity) }) { save(value.copy(leftSensitivity=sensitivity[it])) } },
            ConsoleAction(UiText.text("Sensibilidade direita: {0}%",UiText.nested(value.rightSensitivity))) { choices(UiText.text("Sensibilidade direita"),sensitivity.map { "$it%" to (it==value.rightSensitivity) }) { save(value.copy(rightSensitivity=sensitivity[it])) } },
            ConsoleAction(UiText.text("Curva: {0}",UiText.nested(value.curve.label))) { choices(UiText.text("Curva dos analógicos"),StickCurve.entries.map { it.label to (it==value.curve) }) { save(value.copy(curve=StickCurve.entries[it])) } },
            ConsoleAction(UiText.text("Inverter Y esquerdo: {0}",UiText.nested(if(value.invertLeftY) UiText.text("Sim") else UiText.text("Não")))) { save(value.copy(invertLeftY=!value.invertLeftY)) },
            ConsoleAction(UiText.text("Inverter Y direito: {0}",UiText.nested(if(value.invertRightY) UiText.text("Sim") else UiText.text("Não")))) { save(value.copy(invertRightY=!value.invertRightY)) },
            ConsoleAction(UiText.text("Zona morta dos gatilhos: {0}%",UiText.nested(value.triggerDeadzone))) { choices(UiText.text("Gatilhos"),deadzones.map { "$it%" to (it==value.triggerDeadzone) }) { save(value.copy(triggerDeadzone=deadzones[it])) } },
            ConsoleAction(UiText.text("Trocar LT e RT: {0}",UiText.nested(if(value.swapTriggers) UiText.text("Sim") else UiText.text("Não")))) { save(value.copy(swapTriggers=!value.swapTriggers)) },
            ConsoleAction(UiText.text("Remapear botões")) {
                settingsMenu(context,UiText.text("Remapear — Menu + View reservado"),ConsoleGlyph.CONTROLLER,BUTTONS.map { (source,label) ->
                    ConsoleAction(UiText.text("{0} → {1}",UiText.nested(label),UiText.nested(BUTTONS[value.mapping[source] ?: source] ?: UiText.text("Desativado")))) {
                        val targets=listOf(0 to UiText.text("Desativado"))+BUTTONS.toList()
                        choices(UiText.text("Destino de {0}",UiText.nested(label)),targets.map { it.second to (it.first==(value.mapping[source] ?: source)) }) {
                            save(value.copy(mapping=value.mapping+(source to targets[it].first)))
                        }
                    }
                },back={ edit(name,key,back,base) })
            },
            ConsoleAction("Copiar perfil de outro controle") {
                val keys = store.savedDevices(key)
                if (keys.isEmpty()) ConsoleDialogs.message(context, name, "Nenhum outro perfil salvo neste escopo.",
                    listOf(ConsoleAction("Voltar") { edit(name,key,back,base) }), onCancel = { edit(name,key,back,base) })
                else settingsMenu(context, "Perfis salvos", ConsoleGlyph.CONTROLLER, keys.map { other ->
                    val profile = store.read(other)
                    ConsoleAction("${other.substringAfterLast('/').take(24)} · L ${profile.leftSensitivity}% · R ${profile.rightSensitivity}%") {
                        save(profile)
                    }
                }, back = { edit(name, key, back, base) })
            },
            ConsoleAction(UiText.text("Restaurar este controle")) { store.reset(key);changed();edit(name,key,back,base) }
        ),back={ show(back) })
    }
    companion object {
        val BUTTONS=linkedMapOf(2 to "Xbox",4 to "Menu",8 to "View",16 to "A",32 to "B",64 to "X",128 to "Y",
            256 to "↑",512 to "↓",1024 to "←",2048 to "→",4096 to "LB",8192 to "RB",16384 to "L3",32768 to "R3")
    }
}
