package com.xcloud.tclnative.webrtc

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.SparseArray
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.math.abs

internal enum class TriggerSide(val keyCode: Int, val primaryAxis: Int, val alternateAxis: Int) {
    LEFT(KeyEvent.KEYCODE_BUTTON_L2, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE),
    RIGHT(KeyEvent.KEYCODE_BUTTON_R2, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS);

    fun hasAnalogAxis(device: InputDevice): Boolean = device.motionRanges.any {
        (it.axis == primaryAxis || it.axis == alternateAxis) &&
            it.isFromSource(InputDevice.SOURCE_JOYSTICK) &&
            it.max.isFinite() && it.min.isFinite() && it.max > it.min
    }

    fun pressure(event: MotionEvent, device: InputDevice?): Float {
        fun axis(id: Int): Float {
            val range = device?.getMotionRange(id, event.source)
            return ControllerAxes.trigger(event.getAxisValue(id), range?.min ?: 0f, range?.max ?: 1f)
        }
        return maxOf(axis(primaryAxis), axis(alternateAxis))
    }

    companion object {
        // Linux evdev BTN_TL2 and BTN_TR2 survive a bad Android key-layout translation.
        fun from(scanCode: Int, keyCode: Int) = when (scanCode) {
            312 -> LEFT
            313 -> RIGHT
            else -> entries.firstOrNull { it.keyCode == keyCode }
        }
    }
}

/** Optional correction for devices that emit a second key event when a trigger crosses its threshold. */
internal class AndroidTriggerInput(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("physical_trigger_filter", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private class State {
        val analogDown = BooleanArray(2)
        private val digitalDown = BooleanArray(2)
        val latestPress = LongArray(2) { -1 }
        val suppressed = mutableSetOf<Pair<Int, Int>>()
        val pending = mutableMapOf<Pair<Int, Int>, Pending>()

        fun record(side: TriggerSide, pressed: Boolean, time: Long, digital: Boolean = false) {
            val index = side.ordinal
            val previous = analogDown[index] || digitalDown[index]
            val bits = if (digital) digitalDown else analogDown
            bits[index] = pressed
            if (pressed && !previous) latestPress[index] = time
        }
    }

    private class Pending(val press: KeyEvent) {
        var release: KeyEvent? = null
    }

    private val devices = mutableMapOf<Int, State>()

    // Joystick input and preference notifications run on the UI thread. Keep a
    // strong reference to the listener since SharedPreferences holds it weakly.
    private class Options(val descriptor: String?, val filter: Boolean, val digital: Boolean)
    private val saved = SparseArray<Options>()
    private val invalidate = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> saved.clear() }

    init { prefs.registerOnSharedPreferenceChangeListener(invalidate) }

    private fun options(device: InputDevice): Options {
        val descriptor = device.descriptor
        val cached = saved[device.id]
        if (cached != null && cached.descriptor == descriptor) return cached
        return Options(descriptor, prefs.getBoolean(descriptor, false),
            prefs.getBoolean("digital:$descriptor", false)).also { saved.put(device.id, it) }
    }

    fun enabled(device: InputDevice) = options(device).filter

    fun setEnabled(device: InputDevice, enabled: Boolean) {
        prefs.edit().putBoolean(device.descriptor, enabled).apply()
        forget(device.id)
    }

    // Some drivers advertise an axis but only ever report L2/R2 keys. Opt in per pad,
    // never promote a normal analog threshold key to full pressure by default.
    fun digitalFallback(device: InputDevice) = options(device).digital

    fun setDigitalFallback(device: InputDevice, enabled: Boolean) {
        prefs.edit().putBoolean("digital:${device.descriptor}", enabled).apply()
        forget(device.id)
    }

    fun forget(device: Int) {
        saved.remove(device)
        devices.remove(device)
        AndroidControllerMonitor.forget(device)
    }

    fun dispatch(
        event: KeyEvent,
        focused: () -> Boolean,
        onTrigger: (KeyEvent, InputDevice, TriggerSide) -> Unit = { _, _, _ -> },
        send: (KeyEvent) -> Boolean
    ): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return send(event)
        val device = event.device?.takeIf { !it.isVirtual && AndroidGamepadPolicy.supportsGamepad(it.sources) }
            ?: return send(event)
        val side = TriggerSide.from(event.scanCode, event.keyCode)
        val down = event.action == KeyEvent.ACTION_DOWN && !event.isCanceled
        val digital = side != null && (!down || !side.hasAnalogAxis(device) || digitalFallback(device))
        AndroidControllerMonitor.key(event, device, side, digital)
        if (side != null) {
            if (down && event.repeatCount != 0) return true
            if (enabled(device)) {
                devices.getOrPut(device.id, ::State).record(side, down, event.eventTime, digital = true)
            }
            if (digital) onTrigger(event, device, side)
            return true
        }
        val candidates = conflictingSides(event.keyCode)
        if (candidates.isEmpty() || !enabled(device)) return send(event)

        val state = devices.getOrPut(device.id, ::State)
        val key = event.keyCode to event.scanCode
        if (state.suppressed.contains(key)) {
            if (!down) state.suppressed.remove(key)
            return true
        }
        val waiting = state.pending[key]
        if (waiting != null) {
            if (!down) waiting.release = KeyEvent(event)
            return true
        }
        if (!down || event.repeatCount > 0) return send(event)

        val pending = Pending(KeyEvent(event))
        state.pending[key] = pending
        handler.postDelayed({
            if (devices[device.id] !== state || state.pending.remove(key) !== pending) return@postDelayed
            val duplicate = candidates.any { side ->
                closeToTrigger(pending.press.eventTime, state.latestPress[side.ordinal])
            }
            if (!focused() || duplicate) {
                if (pending.release == null) state.suppressed.add(key)
            } else if (pending.release?.isCanceled != true) {
                send(pending.press)
                pending.release?.takeIf { focused() }?.let(send)
            }
        }, WINDOW_MS)
        return true
    }

    /** Called even in our menus, where no joystick samples are forwarded to the Xbox. */
    fun observe(event: MotionEvent) {
        if (event.actionMasked != MotionEvent.ACTION_MOVE || !event.isFromSource(InputDevice.SOURCE_JOYSTICK)) return
        val device = event.device
        val left = TriggerSide.LEFT.pressure(event, device)
        val right = TriggerSide.RIGHT.pressure(event, device)
        observe(event, device, left, right)
    }

    fun observe(event: MotionEvent, device: InputDevice?, left: Float, right: Float) {
        AndroidControllerMonitor.motion(event, device, left, right)
        if (device == null || !enabled(device)) return
        val state = devices.getOrPut(device.id, ::State)
        for (side in TriggerSide.entries) {
            val value = if (side == TriggerSide.LEFT) left else right
            val threshold = if (state.analogDown[side.ordinal]) .08f else .19f
            state.record(side, value >= threshold, event.eventTime)
        }
    }

    companion object {
        private const val WINDOW_MS = 24L

        fun closeToTrigger(time: Long, triggerTime: Long) =
            triggerTime >= 0 && abs(time - triggerTime) <= WINDOW_MS

        fun conflictingSides(keyCode: Int): List<TriggerSide> = when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> TriggerSide.entries
            KeyEvent.KEYCODE_BUTTON_L1 -> listOf(TriggerSide.LEFT)
            KeyEvent.KEYCODE_BUTTON_R1 -> listOf(TriggerSide.RIGHT)
            else -> emptyList()
        }
    }
}
