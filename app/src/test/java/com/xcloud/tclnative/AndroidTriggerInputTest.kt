package com.xcloud.tclnative

import android.os.Looper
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
    @Test fun separatesRawTriggersAndShieldsMenusFromAAndShoulderDuplicatesInEitherOrder() {
        val app = RuntimeEnvironment.getApplication()
        val filter = AndroidTriggerInput(app)
        fun device(id: Int) = ShadowInputDevice.makeInputDeviceNamed("Controller fixture $id").apply {
            ReflectionHelpers.setField(this,"mId",id)
            ReflectionHelpers.setField(this,"mDescriptor","device-$id")
            ReflectionHelpers.setField(this,"mSources",InputDevice.SOURCE_GAMEPAD)
        }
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
        assertTrue(router.updateAndroidTrigger(slot,TriggerSide.LEFT,true))
        router.updateAndroidMotion(slot,GamepadState(leftX = .7f,rightTrigger = .25f))
        assertEquals(GamepadState(leftX = .7f,leftTrigger = 1f,rightTrigger = .25f),router.combined(slot))
        assertTrue(router.updateAndroidTrigger(slot,TriggerSide.LEFT,false))
        assertEquals(GamepadState(leftX = .7f,rightTrigger = .25f),router.combined(slot))
        router.reset()
        assertEquals(GamepadState(),router.combined(slot))
    }
}
