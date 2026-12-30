package com.xcloud.tclnative.webrtc

import com.xcloud.tclnative.i18n.UiText

import com.xcloud.tclnative.settings.RumbleOutput
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.InputDevice

internal fun RumbleCommand.scaled(percent: Int): RumbleCommand {
    if (percent == 100) return this
    fun level(value: Int) = if (value == 0) 0 else ((value * percent.coerceIn(1,100) + 50) / 100).coerceIn(1,100)
    return copy(strong=level(strong),weak=level(weak),leftTrigger=level(leftTrigger),rightTrigger=level(rightTrigger))
}

/** USB takes precedence. Only player one can use a handheld's system motor. */
class ControllerRumble(private val deviceFor: (Int) -> Int?, private val usb: UsbControllerRumble?=null,private val phoneVibrator: () -> Vibrator?={ null }) {
    var output = RumbleOutput.AUTO
    var strength = 100
    var systemMotor: () -> Vibrator? = { null }
    private var route = "NONE"
    private var errors = 0L
    private fun deviceMotor() = systemMotor()?.takeIf { it.hasVibrator() }
    private fun integrated(pad: InputDevice): Boolean =
        (Build.VERSION.SDK_INT >= 29 && !pad.isExternal) ||
            Build.MANUFACTURER.equals("AYN", true) || Build.MODEL.contains("AYN Thor", true)

    var motorOrder: ((InputDevice) -> List<Int>?)? = null
    private val separate = mutableMapOf<Int, List<Vibrator>>()
    var directRumble: ((RumbleCommand) -> Boolean)?=null
    var stopDirect: (() -> Unit)?=null
    var directDiagnostics: (() -> String?)?=null
    private val handler=Handler(Looper.getMainLooper())
    private val generation=IntArray(4)
    private val running=mutableMapOf<Int,Vibrator>()
    private var commands=0L
    private var usbCommands=0L
    private var androidCommands=0L
    var touchRumble=false
    @Volatile private var epoch = 0L
    @Volatile var enabled=true
        set(value) { val changed=field!=value;field=value;if(changed && !value) stop() }
    fun play(raw: RumbleCommand) {
        // Called from WebRTC. Disabled effects must not fill the UI queue.
        // A concurrent stop can remove callbacks just before this post.
        val submittedEpoch = epoch
        if (!enabled) return
        handler.post {
            if (!enabled || submittedEpoch != epoch) return@post
            val command = raw.scaled(strength)
            val player = command.player
            if (player !in generation.indices) return@post
            val token = ++generation[player]
            separate.remove(player)?.forEach { runCatching { it.cancel() } }
            running.remove(player)?.let { runCatching { it.cancel() } }
            if(directRumble?.invoke(command)==true) {
                commands++;usbCommands++
                route = "DIRECT_USB"
                return@post
            }
            val id=deviceFor(command.player)
            if(id==null && (command.player!=0 || !touchRumble)) return@post
            commands++
            if(id!=null && usb?.accepts(id)==true) {
                route = "USB"
                usbCommands++;usb.play(command,id)
                return@post
            }
            val pad = id?.let(InputDevice::getDevice)
            val handheld = if (player == 0 && pad != null && output != RumbleOutput.PAD &&
                (output == RumbleOutput.DEVICE || integrated(pad))) deviceMotor() else null
            val forceDevice = handheld != null && output == RumbleOutput.DEVICE
            if (command.intensity == 0 || command.durationMs <= 0) return@post
            val duration = command.durationMs.coerceAtMost(5000).toLong()
            val fallback = when {
                id == null -> phoneVibrator()?.takeIf { it.hasVibrator() }
                forceDevice -> handheld
                else -> runCatching { pad?.vibrator?.takeIf { it.hasVibrator() } }.getOrNull() ?: handheld
            }
            // Use a combined event so the second motor cannot cancel the first.
            // Four actuators are split only after the player identified their roles.
            val order = if (pad != null && !forceDevice && Build.VERSION.SDK_INT >= 31) runCatching {
                val ids = pad.vibratorManager.vibratorIds
                when {
                    ids.size == 2 -> ids.toList()
                    ids.size >= 4 -> motorOrder?.invoke(pad)?.takeIf { saved ->
                        saved.size == 4 && saved.distinct().size == 4 && saved.all { it in ids }
                    }
                    else -> null
                }
            }.getOrNull() else null
            if (fallback == null && order == null) {
                route = "NO_MOTOR"
                return@post
            }
            androidCommands++
            fun vibrateOne(motor: Vibrator) {
                if (Build.VERSION.SDK_INT >= 26) motor.vibrate(VibrationEffect.createOneShot(
                    duration, (command.intensity*255/100).coerceIn(1,255)))
                else motor.vibrate(duration)
            }
            fun fire() {
                if (order != null && pad != null && Build.VERSION.SDK_INT >= 31) {
                    val result = runCatching {
                        val manager = pad.vibratorManager
                        val levels = if (order.size == 2) intArrayOf(maxOf(command.strong,command.leftTrigger),
                            maxOf(command.weak,command.rightTrigger))
                            else intArrayOf(command.strong,command.weak,command.leftTrigger,command.rightTrigger)
                        val combination = android.os.CombinedVibration.startParallel()
                        order.forEachIndexed { i, motor ->
                            if (levels[i] > 0) combination.addVibrator(motor, VibrationEffect.createOneShot(
                                duration, (levels[i] * 255 / 100).coerceIn(1,255)))
                        }
                        separate[player] = order.map { manager.getVibrator(it) }
                        manager.vibrate(combination.combine())
                        route = "PAD_" + order.size
                    }
                    if (result.isSuccess) return
                    errors++
                }
                if (fallback != null) {
                    route = if (fallback === handheld || id == null) "DEVICE" else "PAD"
                    running[player] = fallback
                    runCatching { vibrateOne(fallback) }.onFailure {
                        errors++
                        if (handheld != null && fallback !== handheld) {
                            running[player] = handheld
                            route = "DEVICE"
                            runCatching { vibrateOne(handheld) }.onFailure { errors++ }
                        }
                    }
                }
            }
            val times=(command.repeat+1).coerceAtMost(16)
            fun pulse(left: Int) {
                if(!enabled || generation[command.player]!=token || deviceFor(command.player)!=id) return
                fire()
                if(left>1) handler.postDelayed({ pulse(left-1) },command.durationMs.coerceAtMost(5000)+command.delayMs.toLong())
            }
            if (command.delayMs == 0) pulse(times) else handler.postDelayed({ pulse(times) },command.delayMs.toLong())
        }
    }
    fun stop() {
        epoch++
        generation.indices.forEach { generation[it]++ }
        handler.removeCallbacksAndMessages(null)
        separate.values.flatten().forEach { runCatching { it.cancel() } }
        separate.clear()
        running.values.forEach { runCatching { it.cancel() } }; running.clear()
        usb?.stop()
        stopDirect?.invoke()
    }
    fun diagnostics(): String = UiText.join(UiText.text("Vibração: {0} comandos com destino associado desde a abertura do app; {1} via Android; {2} encaminhados para USB.\n",UiText.nested(commands),UiText.nested(androidCommands),UiText.nested(usbCommands)),(directDiagnostics?.invoke() ?: usb?.status ?: "USB/XInput: OFF"), "\nRUMBLE/route=$route strength=$strength errors=$errors")
    fun describe(): String {
        val devices=InputDevice.getDeviceIds().map { InputDevice.getDevice(it) }.filterNotNull().filter {
            it.sources and InputDevice.SOURCE_GAMEPAD==InputDevice.SOURCE_GAMEPAD ||
                it.sources and InputDevice.SOURCE_JOYSTICK==InputDevice.SOURCE_JOYSTICK }
        return if(devices.isEmpty()) UiText.text("Nenhum controle conectado. Conecte o dongle e pressione um botão.")
        else devices.joinToString("\n\n") { UiText.text("{0} • {1}\nVibração exposta pelo Android: {2}",UiText.nested(it.name),UiText.nested("%04x:%04x".format(it.vendorId,it.productId)),UiText.nested(if(it.vibrator.hasVibrator()) UiText.text("sim") else UiText.text("não"))) } +
            UiText.text("\n\nO dongle e o driver do Android precisam oferecer vibração. Trocar o modo do controle para XInput pode mudar o suporte; o app não altera o firmware.")
    }
    fun testDevice(strength: Int) {
        val vibrator = deviceMotor() ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= 26) vibrator.vibrate(VibrationEffect.createOneShot(250,
                (strength * 255 / 100).coerceIn(1,255)))
            else vibrator.vibrate(250)
        }
    }
    fun test(strength: Int = 50) {
        InputDevice.getDeviceIds().map { InputDevice.getDevice(it) }.filterNotNull().filter {
            it.sources and InputDevice.SOURCE_GAMEPAD==InputDevice.SOURCE_GAMEPAD || it.sources and InputDevice.SOURCE_JOYSTICK==InputDevice.SOURCE_JOYSTICK
        }.forEach { device -> if(device.vibrator.hasVibrator()) runCatching {
            if(Build.VERSION.SDK_INT>=26) device.vibrator.vibrate(VibrationEffect.createOneShot(250,(strength * 255 / 100).coerceIn(1,255))) else device.vibrator.vibrate(250)
        } }
    }
}
