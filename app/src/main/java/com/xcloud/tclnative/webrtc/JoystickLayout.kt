package com.xcloud.tclnative.webrtc

import android.view.InputDevice
import android.view.MotionEvent

/** Motion ranges belong to one Android device generation and input source.
 * Cache calibration only. Read the pressure and position from each new event. */
internal class JoystickLayout(private val device: InputDevice?, private val source: Int) {
    fun matches(next: InputDevice?, nextSource: Int) = device === next && source == nextSource

    private inner class Axis(primary: Int, alternate: Int? = null) {
        private val id = if (alternate != null && device?.getMotionRange(primary, source) == null &&
            device?.getMotionRange(alternate, source) != null) alternate else primary
        private val range = device?.getMotionRange(id, source)?.let { ControllerAxisRange(it.min, it.max, it.flat) }
        fun stick(e: MotionEvent, deadzone: Boolean = false) = ControllerAxes.stick(e.getAxisValue(id), range, deadzone)
        fun pressure(e: MotionEvent) = ControllerAxes.trigger(e.getAxisValue(id), range)
    }

    private val hatX = Axis(MotionEvent.AXIS_HAT_X)
    private val hatY = Axis(MotionEvent.AXIS_HAT_Y)
    private val x = Axis(MotionEvent.AXIS_X)
    private val y = Axis(MotionEvent.AXIS_Y)
    private val rx = Axis(MotionEvent.AXIS_Z, MotionEvent.AXIS_RX)
    private val ry = Axis(MotionEvent.AXIS_RZ, MotionEvent.AXIS_RY)
    private val lt = Axis(TriggerSide.LEFT.primaryAxis)
    private val brake = Axis(TriggerSide.LEFT.alternateAxis)
    private val rt = Axis(TriggerSide.RIGHT.primaryAxis)
    private val gas = Axis(TriggerSide.RIGHT.alternateAxis)

    fun read(e: MotionEvent): GamepadState {
        val h = hatX.stick(e)
        val v = hatY.stick(e)
        var buttons = 0
        if (v < -.5f) buttons = buttons or 256
        if (v > .5f) buttons = buttons or 512
        if (h < -.5f) buttons = buttons or 1024
        if (h > .5f) buttons = buttons or 2048
        return GamepadState(buttons, x.stick(e, true), y.stick(e, true), rx.stick(e), ry.stick(e),
            maxOf(lt.pressure(e), brake.pressure(e)), maxOf(rt.pressure(e), gas.pressure(e)))
    }
}
