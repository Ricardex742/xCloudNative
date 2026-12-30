package com.xcloud.tclnative

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Looper
import android.view.MotionEvent
import com.xcloud.tclnative.webrtc.AndroidControllerMonitor
import org.robolectric.util.ReflectionHelpers.ClassParameter
import android.view.InputDevice
import android.view.KeyEvent
import com.xcloud.tclnative.webrtc.AndroidTriggerInput
import com.xcloud.tclnative.webrtc.ControllerRouter
import com.xcloud.tclnative.webrtc.GamepadState
import com.xcloud.tclnative.webrtc.TriggerSide
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowInputDevice
import org.robolectric.shadows.ShadowKeyEvent
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class AndroidTriggerInputTest {
    private fun device(id: Int, vararg axes: Int) = ShadowInputDevice.makeInputDeviceNamed("Controller fixture $id").apply {
        ReflectionHelpers.setField(this, "mId", id)
        ReflectionHelpers.setField(this, "mDescriptor", "device-$id")
        ReflectionHelpers.setField(this, "mSources", InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK)
        ReflectionHelpers.setField(this, "mMotionRanges", ArrayList<InputDevice.MotionRange>())
        for (axis in axes) {
            ReflectionHelpers.callInstanceMethod<Unit>(InputDevice::class.java, this, "addMotionRange",
                ClassParameter.from(Int::class.javaPrimitiveType, axis),
                ClassParameter.from(Int::class.javaPrimitiveType, InputDevice.SOURCE_JOYSTICK),
                ClassParameter.from(Float::class.javaPrimitiveType, -1f), ClassParameter.from(Float::class.javaPrimitiveType, 1f),
                ClassParameter.from(Float::class.javaPrimitiveType, 0f), ClassParameter.from(Float::class.javaPrimitiveType, 0f),
                ClassParameter.from(Float::class.javaPrimitiveType, 0f))
        }
    }

    private fun key(device: InputDevice, time: Long, code: Int, scan: Int = 0, action: Int = KeyEvent.ACTION_DOWN,
                    repeat: Int = 0, flags: Int = 0) =
        KeyEvent(time, time, action, code, repeat, 0, device.id, scan, flags, InputDevice.SOURCE_GAMEPAD).also {
            Shadow.extract<ShadowKeyEvent>(it).setDevice(device)
        }

    private fun motion(id: Int, time: Long, axis: Int, value: Float, apply: (MotionEvent) -> Unit) {
        val pointer = MotionEvent.PointerProperties().apply { this.id = 0 }
        val coords = MotionEvent.PointerCoords().apply { x = .5f; setAxisValue(axis, value) }
        val event = MotionEvent.obtain(0, time, MotionEvent.ACTION_MOVE, 1, arrayOf(pointer), arrayOf(coords),
            0, 0, 1f, 1f, id, 0, InputDevice.SOURCE_JOYSTICK, 0)
        try { apply(event) } finally { event.recycle() }
    }

    @Test fun triggerSettingsAreReadOncePerPadAndRefreshOnChangesOrReusedIds() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("physical_trigger_filter", Context.MODE_PRIVATE)
        var reads = 0
        val counted = object : SharedPreferences by prefs {
            override fun getBoolean(key: String?, defValue: Boolean): Boolean {
                reads++
                return prefs.getBoolean(key, defValue)
            }
        }
        val filter = AndroidTriggerInput(object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = counted
        })
        val editor = AndroidTriggerInput(app)
        val first = device(61)
        val second = device(62)
        try {
            for (i in 0 until 1000) {
                val pad = if (i % 2 == 0) first else second
                motion(pad.id, 100L + i, MotionEvent.AXIS_X, .4f) {
                    filter.observe(it, pad, 0f, 0f)
                }
                assertFalse(filter.digitalFallback(pad))
            }
            assertEquals(4, reads)
            editor.setEnabled(first, true)
            editor.setDigitalFallback(second, true)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(filter.enabled(first))
            assertFalse(filter.digitalFallback(first))
            assertFalse(filter.enabled(second))
            assertTrue(filter.digitalFallback(second))
            val replacement = device(63)
            ReflectionHelpers.setField(replacement, "mId", first.id)
            assertFalse(filter.enabled(replacement))
            filter.forget(second.id)
            val before = reads
            assertTrue(filter.digitalFallback(second))
            assertEquals(before + 2, reads)
        } finally {
            editor.setEnabled(first, false)
            editor.setDigitalFallback(second, false)
            AndroidControllerMonitor.clear()
        }
    }

    @Test fun advertisedAxesProtectKeyFirstAnalogPadsAndAllowOptInForInertAxes() {
        val app = RuntimeEnvironment.getApplication()
        val filter = AndroidTriggerInput(app)
        val primary = device(41, MotionEvent.AXIS_RTRIGGER)
        val alternate = device(42, MotionEvent.AXIS_GAS, MotionEvent.AXIS_BRAKE)
        val presses = mutableListOf<Pair<Int, TriggerSide>>()
        fun press(pad: InputDevice, time: Long, code: Int) {
            assertTrue(filter.dispatch(key(pad, time, code), { true }, { _, d, side -> presses.add(d.id to side) }) {
                fail("Unexpected button"); false
            })
        }
        try {
            press(primary, 10, KeyEvent.KEYCODE_BUTTON_R2)
            press(alternate, 20, KeyEvent.KEYCODE_BUTTON_R2)
            press(alternate, 30, KeyEvent.KEYCODE_BUTTON_L2)
            assertTrue(presses.isEmpty())
            assertEquals(GamepadState(), AndroidControllerMonitor.snapshot().state)
            press(primary, 40, KeyEvent.KEYCODE_BUTTON_L2)
            assertEquals(listOf(41 to TriggerSide.LEFT), presses)
            filter.setDigitalFallback(primary, true)
            assertTrue(AndroidTriggerInput(app).digitalFallback(primary))
            assertFalse(filter.enabled(primary))
            press(primary, 50, KeyEvent.KEYCODE_BUTTON_R2)
            assertEquals(GamepadState(rightTrigger = 1f), AndroidControllerMonitor.snapshot().state)
            press(alternate, 60, KeyEvent.KEYCODE_BUTTON_R2)
            assertEquals(listOf(41 to TriggerSide.LEFT, 41 to TriggerSide.RIGHT), presses)
            motion(42, 61, MotionEvent.AXIS_GAS, -.5f) {
                assertEquals(.25f, TriggerSide.RIGHT.pressure(it, alternate), .0001f)
            }
        } finally {
            filter.setDigitalFallback(primary, false)
            AndroidControllerMonitor.clear()
        }
    }

    @Test fun controllerSnapshotsStayImmutableAcrossDuplicateKeysAndSimultaneousActions() {
        val pad = device(75)
        val other = device(76)
        val monitor = AndroidControllerMonitor
        monitor.clear()
        try {
            val press = key(pad, 400, KeyEvent.KEYCODE_BUTTON_A)
            repeat(2) { monitor.key(press, pad, null, false) }
            monitor.key(key(pad, 400, KeyEvent.KEYCODE_BUTTON_B), pad, null, false)
            motion(75, 400, MotionEvent.AXIS_X, -.4f) { monitor.motion(it, pad, .6f, 0f) }
            val held = monitor.snapshot()
            monitor.key(key(pad, 400, KeyEvent.KEYCODE_BUTTON_A, action = KeyEvent.ACTION_UP), pad, null, false)
            motion(75, 401, MotionEvent.AXIS_X, .2f) { monitor.motion(it, pad, 0f, 0f) }
            assertEquals(GamepadState(buttons = 32, leftX = .2f), monitor.snapshot().state)
            monitor.key(key(other, 400, KeyEvent.KEYCODE_BUTTON_A), other, null, false)
            assertEquals(GamepadState(buttons = 16), monitor.snapshot().state)
            monitor.forget(other.id)
            assertEquals(AndroidControllerMonitor.Snapshot(3, 1, 2), monitor.snapshot())
            assertEquals(2L, held.down)
            assertEquals(GamepadState(buttons = 48, leftX = -.4f, leftTrigger = .6f), held.state)
        } finally { monitor.clear() }
    }

    @Test fun monitorSeparatesControllersAndDoesNotDropQuickReleasesOrTranslateScanCodesTwice() {
        val filter = AndroidTriggerInput(RuntimeEnvironment.getApplication())
        val one = device(51)
        val two = device(52)
        val events = mutableListOf<TriggerSide>()
        fun send(e: KeyEvent) {
            assertTrue(filter.dispatch(e, { true }, { _, _, side -> events.add(side) }) { false })
        }
        AndroidControllerMonitor.clear()
        try {
            send(key(one, 100, KeyEvent.KEYCODE_BUTTON_A, 312))
            send(key(one, 101, KeyEvent.KEYCODE_BUTTON_A, 312, repeat = 2))
            assertEquals(GamepadState(leftTrigger = 1f), AndroidControllerMonitor.snapshot().state)
            send(key(two, 102, KeyEvent.KEYCODE_BUTTON_R2))
            assertEquals(GamepadState(rightTrigger = 1f), AndroidControllerMonitor.snapshot().state)
            motion(51, 103, MotionEvent.AXIS_RTRIGGER, .35f, filter::observe)
            assertEquals(GamepadState(leftX = .5f, leftTrigger = 1f, rightTrigger = .35f), AndroidControllerMonitor.snapshot().state)
            send(key(one, 104, KeyEvent.KEYCODE_BUTTON_R2))
            assertEquals(.35f, AndroidControllerMonitor.snapshot().state.rightTrigger, .0001f)
            motion(51, 105, MotionEvent.AXIS_RTRIGGER, 0f, filter::observe)
            assertEquals(GamepadState(leftX = .5f, leftTrigger = 1f), AndroidControllerMonitor.snapshot().state)
            send(key(one, 106, KeyEvent.KEYCODE_BUTTON_A, 312, KeyEvent.ACTION_UP, 1, KeyEvent.FLAG_CANCELED))
            assertEquals(GamepadState(leftX = .5f), AndroidControllerMonitor.snapshot().state)
            assertEquals(listOf(TriggerSide.LEFT, TriggerSide.RIGHT, TriggerSide.RIGHT, TriggerSide.LEFT), events)
            filter.forget(52)
            motion(52, 107, MotionEvent.AXIS_RTRIGGER, 0f, filter::observe)
            assertEquals(GamepadState(leftX = .5f), AndroidControllerMonitor.snapshot().state)
            AndroidControllerMonitor.resetInputs()
            assertEquals(GamepadState(), AndroidControllerMonitor.snapshot().state)
            assertEquals(3L, AndroidControllerMonitor.snapshot().moves)
        } finally {
            AndroidControllerMonitor.clear()
        }
    }

    @Test fun separatesRawTriggersAndShieldsMenusFromAAndShoulderDuplicatesInEitherOrder() {
        val app = RuntimeEnvironment.getApplication()
        val filter = AndroidTriggerInput(app)
        val affected = device(11)
        val other = device(12)
        val keys = mutableListOf<Pair<Int,Int>>()
        val triggers = mutableListOf<Pair<TriggerSide,Int>>()
        val main = shadowOf(Looper.getMainLooper())
        fun event(time: Long, key: Int, scan: Int, action: Int = KeyEvent.ACTION_DOWN, id: Int = 11) {
            val e = KeyEvent(time,time,action,key,0,0,id,scan,0,InputDevice.SOURCE_GAMEPAD)
            Shadow.extract<ShadowKeyEvent>(e).setDevice(if (id == affected.id) affected else other)
            assertEquals(scan, e.scanCode)
            assertEquals(time, e.eventTime)
            assertEquals(id, e.device?.id)
            assertTrue(filter.dispatch(e, focused = { true }, onTrigger = { k, _, side ->
                triggers.add(side to k.action)
            }) { k -> keys.add(k.keyCode to k.action); true })
        }
        try {
            filter.setEnabled(affected,true)
            // The unrelated controller still dispatches immediately.
            event(100,KeyEvent.KEYCODE_BUTTON_A,304,id = 12)
            assertEquals(listOf(KeyEvent.KEYCODE_BUTTON_A to KeyEvent.ACTION_DOWN),keys)
            keys.clear()

            // A arrives before the trigger key. The key labeled LB actually has the L2 scan code.
            event(120,KeyEvent.KEYCODE_BUTTON_A,304)
            event(124,KeyEvent.KEYCODE_BUTTON_L1,312)
            event(126,KeyEvent.KEYCODE_BUTTON_L1,310)
            main.idleFor(Duration.ofMillis(30))
            event(160,KeyEvent.KEYCODE_BUTTON_A,304,KeyEvent.ACTION_UP)
            event(160,KeyEvent.KEYCODE_BUTTON_L1,310,KeyEvent.ACTION_UP)
            event(160,KeyEvent.KEYCODE_BUTTON_L1,312,KeyEvent.ACTION_UP)
            assertTrue("unexpected keys $keys; decoded triggers $triggers",keys.isEmpty())
            assertEquals(listOf(TriggerSide.LEFT to KeyEvent.ACTION_DOWN,TriggerSide.LEFT to KeyEvent.ACTION_UP),triggers)

            // The right trigger arrives first on the next press, followed by the accidental A and RB.
            event(200,KeyEvent.KEYCODE_BUTTON_R1,313)
            event(200,KeyEvent.KEYCODE_BUTTON_A,304)
            event(202,KeyEvent.KEYCODE_BUTTON_R1,311)
            event(208,KeyEvent.KEYCODE_BUTTON_A,304,KeyEvent.ACTION_UP)
            event(208,KeyEvent.KEYCODE_BUTTON_R1,311,KeyEvent.ACTION_UP)
            main.idleFor(Duration.ofMillis(30))
            assertTrue(keys.isEmpty())

            // The player can still press A intentionally, even while holding RT.
            event(325,KeyEvent.KEYCODE_BUTTON_A,304)
            event(331,KeyEvent.KEYCODE_BUTTON_A,304,KeyEvent.ACTION_UP)
            main.idleFor(Duration.ofMillis(30))
            assertEquals(listOf(KeyEvent.KEYCODE_BUTTON_A to KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_BUTTON_A to KeyEvent.ACTION_UP),keys)
        } finally {
            filter.setEnabled(affected,false)
        }
    }

    @Test fun digitalTriggerFallbackSurvivesJoystickMotionAndRestoresNeutralOnRelease() {
        val router = ControllerRouter()
        router.beginSession(false)
        val slot = checkNotNull(router.slot(11))
        assertTrue(router.updateAndroidTrigger(slot,11,TriggerSide.LEFT,true))
        router.updateAndroidMotion(slot,GamepadState(leftX = .7f,rightTrigger = .25f))
        assertEquals(GamepadState(leftX = .7f,leftTrigger = 1f,rightTrigger = .25f),router.combined(slot))
        assertTrue(router.updateAndroidTrigger(slot,11,TriggerSide.LEFT,false))
        assertEquals(GamepadState(leftX = .7f,rightTrigger = .25f),router.combined(slot))
        router.reset()
        assertEquals(GamepadState(),router.combined(slot))
    }

    @Test fun joystickCalibrationTracksTheSourceAndKeepsAlternateAxesAndTriggerPressure() {
        val pad = device(3, MotionEvent.AXIS_RX, MotionEvent.AXIS_RY, MotionEvent.AXIS_GAS)
        val layout = com.xcloud.tclnative.webrtc.JoystickLayout(pad, InputDevice.SOURCE_JOYSTICK)
        assertTrue(layout.matches(pad, InputDevice.SOURCE_JOYSTICK))
        assertFalse(layout.matches(pad, InputDevice.SOURCE_GAMEPAD))
        assertFalse(layout.matches(device(3), InputDevice.SOURCE_JOYSTICK))
        motion(3, 100, MotionEvent.AXIS_RX, -.75f) { assertEquals(-.75f, layout.read(it).rightX, 0f) }
        motion(3, 101, MotionEvent.AXIS_GAS, .5f) {
            val state = layout.read(it)
            assertEquals(.75f, state.rightTrigger, 0f)
            assertEquals(0f, state.rightX, 0f)
        }
        motion(3, 102, MotionEvent.AXIS_HAT_Y, -1f) { assertEquals(256, layout.read(it).buttons) }
    }

    @Test fun cachedProfileFollowsTitleSaveResetAndRestore() {
        val store = com.xcloud.tclnative.settings.ControllerProfileStore(org.robolectric.RuntimeEnvironment.getApplication())
        val pad = device(17)
        val key = store.key(pad)
        val profile = com.xcloud.tclnative.settings.ControllerProfile(invertRightY = true)
        store.save(key, profile)
        assertEquals(profile, store.readFor(pad, "a/"))
        store.save("a/$key", profile.copy(invertRightY = false))
        assertFalse(store.readFor(pad, "a/").invertRightY)
        assertTrue(store.readFor(pad, "b/").invertRightY)
        store.invalidate()
        assertFalse(store.readFor(pad, "a/").invertRightY)
        store.reset("a/$key")
        assertTrue(store.readFor(pad, "a/").invertRightY)
        store.reset(key)
        assertFalse(store.readFor(pad, "a/").invertRightY)
    }
}
