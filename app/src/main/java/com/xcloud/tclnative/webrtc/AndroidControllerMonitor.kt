package com.xcloud.tclnative.webrtc

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent

/** Bounded observations even in menus. No serial numbers or credentials; synthetic local actions excluded. */
object AndroidControllerMonitor {
    data class Snapshot(val down: Long=0,val up: Long=0,val moves: Long=0,val name: String="",val state: GamepadState=GamepadState())
    // Sampling is frequent, but immutable snapshots are only read by diagnostics.
    private var presses = 0L
    private var releases = 0L
    private var moves = 0L
    private class Pad(val id: Int, val name: String) {
        val triggers = AndroidTriggerState()
        var buttons = 0
        var leftX = 0f
        var leftY = 0f
        var rightX = 0f
        var rightY = 0f
        var lastMotion = Long.MIN_VALUE

        fun state() = GamepadState(buttons, leftX, leftY, rightX, rightY, triggers.leftValue, triggers.rightValue)
    }

    private val pads = mutableMapOf<Int, Pad>()
    private var current: Pad? = null
    // A window can observe the same Android key twice. Compare the fields
    // directly without formatting text or retaining a recyclable KeyEvent.
    private var lastPad: Pad? = null
    private var lastTime = 0L
    private var lastAction = 0
    private var lastCode = 0
    private var lastScan = 0
    private var lastRepeat = 0
    private var lastCancelled = false

    @Synchronized fun clear() {
        resetInputs()
        presses = 0
        releases = 0
        moves = 0
    }

    @Synchronized fun resetInputs() {
        pads.clear()
        current = null
        lastPad = null
    }

    @Synchronized fun forget(id: Int) {
        pads.remove(id)
        if (current?.id == id) {
            current = null
            lastPad = null
        }
        if (lastPad?.id == id) lastPad = null
    }

    @Synchronized fun snapshot(): Snapshot {
        val pad = current ?: return Snapshot(presses, releases, moves)
        return Snapshot(presses, releases, moves, pad.name, pad.state())
    }

    private fun pad(id: Int, device: InputDevice?): Pad {
        current?.let { if (it.id == id) return it }
        return pads.getOrPut(id) { Pad(id, device?.name?.take(80) ?: "Android $id") }
    }

    @Synchronized internal fun key(event: KeyEvent, device: InputDevice, side: TriggerSide?, digital: Boolean) {
        val pad = pad(device.id, device)
        val time = event.eventTime
        val action = event.action
        val code = event.keyCode
        val scan = event.scanCode
        val repeat = event.repeatCount
        val cancelled = event.isCanceled
        if (lastPad === pad && time == lastTime && action == lastAction && code == lastCode &&
            scan == lastScan && repeat == lastRepeat && cancelled == lastCancelled) return
        lastPad = pad
        lastTime = time
        lastAction = action
        lastCode = code
        lastScan = scan
        lastRepeat = repeat
        lastCancelled = cancelled
        val down = action == KeyEvent.ACTION_DOWN && !cancelled
        if (side != null && digital && (!down || repeat == 0)) pad.triggers.key(side, down)
        // A mislabelled BTN_TL2/BTN_TR2 must not also light up A or a shoulder button.
        val mask = if (side != null) 0 else when (code) {
            KeyEvent.KEYCODE_BUTTON_A -> 16;KeyEvent.KEYCODE_BUTTON_B -> 32;KeyEvent.KEYCODE_BUTTON_X -> 64;KeyEvent.KEYCODE_BUTTON_Y -> 128
            KeyEvent.KEYCODE_BUTTON_START -> 4;KeyEvent.KEYCODE_BUTTON_SELECT -> 8;KeyEvent.KEYCODE_BUTTON_MODE -> 2
            KeyEvent.KEYCODE_DPAD_UP -> 256;KeyEvent.KEYCODE_DPAD_DOWN -> 512;KeyEvent.KEYCODE_DPAD_LEFT -> 1024;KeyEvent.KEYCODE_DPAD_RIGHT -> 2048
            KeyEvent.KEYCODE_BUTTON_L1 -> 4096;KeyEvent.KEYCODE_BUTTON_R1 -> 8192;KeyEvent.KEYCODE_BUTTON_THUMBL -> 16384;KeyEvent.KEYCODE_BUTTON_THUMBR -> 32768
            else -> 0
        }
        pad.buttons = if (down) pad.buttons or mask else pad.buttons and mask.inv()
        current = pad
        if (down) presses++ else releases++
    }

    @Synchronized internal fun motion(event: MotionEvent, device: InputDevice?, left: Float, right: Float) {
        if (event.deviceId < 0 || device?.isVirtual == true) return
        val pad = pad(event.deviceId, device)
        val lt = pad.triggers.leftValue
        val rt = pad.triggers.rightValue
        pad.triggers.motion(left, right)
        // Throttle stick-only updates, never a trigger transition (including a rapid release).
        if (pad.lastMotion == Long.MIN_VALUE || event.eventTime - pad.lastMotion !in 0..49 ||
            lt != pad.triggers.leftValue || rt != pad.triggers.rightValue) {
            pad.lastMotion = event.eventTime
            pad.leftX = event.getAxisValue(MotionEvent.AXIS_X)
            pad.leftY = event.getAxisValue(MotionEvent.AXIS_Y)
            pad.rightX = event.getAxisValue(MotionEvent.AXIS_Z)
            pad.rightY = event.getAxisValue(MotionEvent.AXIS_RZ)
        }
        current = pad
        moves++
    }
}
