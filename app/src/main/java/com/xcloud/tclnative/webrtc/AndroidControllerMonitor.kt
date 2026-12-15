package com.xcloud.tclnative.webrtc

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent

/** Bounded observations even in menus. No serial numbers or credentials; synthetic local actions excluded. */
object AndroidControllerMonitor {
    data class Snapshot(val down: Long=0,val up: Long=0,val moves: Long=0,val name: String="",val state: GamepadState=GamepadState())
    private var value=Snapshot()
    private class Pad(val name: String) {
        val triggers = AndroidTriggerState()
        var state = GamepadState()
        var lastMotion = Long.MIN_VALUE
    }

    private val pads = mutableMapOf<Int, Pad>()
    private var current: Int? = null
    private var last = ""

    @Synchronized fun clear() {
        resetInputs()
        value = Snapshot()
    }

    @Synchronized fun resetInputs() {
        pads.clear()
        current = null
        last = ""
        value = value.copy(name = "", state = GamepadState())
    }

    @Synchronized fun forget(id: Int) {
        pads.remove(id)
        if (current == id) {
            current = null
            last = ""
            value = value.copy(name = "", state = GamepadState())
        }
    }

    @Synchronized fun snapshot() = value

    private fun pad(id: Int, device: InputDevice?) = pads.getOrPut(id) {
        Pad(device?.name?.take(80) ?: "Android $id")
    }

    @Synchronized internal fun key(event: KeyEvent, device: InputDevice, side: TriggerSide?, digital: Boolean) {
        val token = "${device.id}:${event.eventTime}:${event.action}:${event.keyCode}:${event.scanCode}:${event.repeatCount}:${event.isCanceled}"
        if (last == token) return
        last = token
        val down = event.action == KeyEvent.ACTION_DOWN && !event.isCanceled
        val pad = pad(device.id, device)
        if (side != null && digital && (!down || event.repeatCount == 0)) pad.triggers.key(side, down)
        // A mislabelled BTN_TL2/BTN_TR2 must not also light up A or a shoulder button.
        val mask = if (side != null) 0 else when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> 16;KeyEvent.KEYCODE_BUTTON_B -> 32;KeyEvent.KEYCODE_BUTTON_X -> 64;KeyEvent.KEYCODE_BUTTON_Y -> 128
            KeyEvent.KEYCODE_BUTTON_START -> 4;KeyEvent.KEYCODE_BUTTON_SELECT -> 8;KeyEvent.KEYCODE_BUTTON_MODE -> 2
            KeyEvent.KEYCODE_DPAD_UP -> 256;KeyEvent.KEYCODE_DPAD_DOWN -> 512;KeyEvent.KEYCODE_DPAD_LEFT -> 1024;KeyEvent.KEYCODE_DPAD_RIGHT -> 2048
            KeyEvent.KEYCODE_BUTTON_L1 -> 4096;KeyEvent.KEYCODE_BUTTON_R1 -> 8192;KeyEvent.KEYCODE_BUTTON_THUMBL -> 16384;KeyEvent.KEYCODE_BUTTON_THUMBR -> 32768
            else -> 0
        }
        val buttons = pad.state.buttons
        pad.state = pad.state.copy(
            buttons = if (down) buttons or mask else buttons and mask.inv(),
            leftTrigger = pad.triggers.leftValue, rightTrigger = pad.triggers.rightValue
        )
        current = device.id
        value = value.copy(down = value.down + if (down) 1 else 0, up = value.up + if (down) 0 else 1,
            name = pad.name, state = pad.state)
    }

    @Synchronized internal fun motion(event: MotionEvent, device: InputDevice?, left: Float, right: Float) {
        if (event.deviceId < 0 || device?.isVirtual == true) return
        val pad = pad(event.deviceId, device)
        pad.triggers.motion(left, right)
        val lt = pad.triggers.leftValue
        val rt = pad.triggers.rightValue
        // Throttle stick-only updates, never a trigger transition (including a rapid release).
        if (pad.lastMotion == Long.MIN_VALUE || event.eventTime - pad.lastMotion !in 0..49 ||
            lt != pad.state.leftTrigger || rt != pad.state.rightTrigger) {
            pad.lastMotion = event.eventTime
            pad.state = pad.state.copy(
                leftX = event.getAxisValue(MotionEvent.AXIS_X), leftY = event.getAxisValue(MotionEvent.AXIS_Y),
                rightX = event.getAxisValue(MotionEvent.AXIS_Z), rightY = event.getAxisValue(MotionEvent.AXIS_RZ),
                leftTrigger = lt, rightTrigger = rt
            )
        }
        current = event.deviceId
        value = value.copy(moves = value.moves + 1, name = pad.name, state = pad.state)
    }
}
