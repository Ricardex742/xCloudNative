package com.xcloud.tclnative

import com.xcloud.tclnative.webrtc.ControllerRouter
import com.xcloud.tclnative.webrtc.GamepadState
import org.junit.Assert.*
import org.junit.Test

class DigitalTriggerRouterTest {
    @Test fun digitalL2AndR2PressAndReleaseDriveTriggers() {
        val router = ControllerRouter()
        val slot = router.slot(10)!!

        assertTrue(router.updateAndroidTrigger(slot, deviceId = 10, keyCode = 104, isRight = false, down = true))
        assertEquals(1f, router.physical(slot).leftTrigger, 0.0001f)
        assertEquals(0f, router.physical(slot).rightTrigger, 0.0001f)

        assertTrue(router.updateAndroidTrigger(slot, deviceId = 10, keyCode = 105, isRight = true, down = true))
        assertEquals(1f, router.physical(slot).leftTrigger, 0.0001f)
        assertEquals(1f, router.physical(slot).rightTrigger, 0.0001f)

        // Duplicate press is ignored.
        assertFalse(router.updateAndroidTrigger(slot, deviceId = 10, keyCode = 105, isRight = true, down = true))

        assertTrue(router.updateAndroidTrigger(slot, deviceId = 10, keyCode = 104, isRight = false, down = false))
        assertEquals(0f, router.physical(slot).leftTrigger, 0.0001f)
        assertEquals(1f, router.physical(slot).rightTrigger, 0.0001f)

        assertTrue(router.updateAndroidTrigger(slot, deviceId = 10, keyCode = 105, isRight = true, down = false))
        assertEquals(0f, router.physical(slot).rightTrigger, 0.0001f)
    }

    @Test fun stickMotionPreservesHeldDigitalTriggersAndAnalogValues() {
        val router = ControllerRouter()
        val slot = router.slot(10)!!

        assertTrue(router.updateAndroidTrigger(slot, deviceId = 10, keyCode = 105, isRight = true, down = true))
        router.updateAndroidMotion(slot, GamepadState(leftX = 0.5f, rightY = -0.25f, leftTrigger = 0.4f, rightTrigger = 0f))

        val state = router.physical(slot)
        assertEquals(0.5f, state.leftX, 0.0001f)
        assertEquals(-0.25f, state.rightY, 0.0001f)
        assertEquals(0.4f, state.leftTrigger, 0.0001f)
        assertEquals(1f, state.rightTrigger, 0.0001f)

        assertTrue(router.updateAndroidTrigger(slot, deviceId = 10, keyCode = 105, isRight = true, down = false))
        assertEquals(0f, router.physical(slot).rightTrigger, 0.0001f)
        assertEquals(0.4f, router.physical(slot).leftTrigger, 0.0001f)
    }

    @Test fun resetClearsHeldDigitalTriggers() {
        val router = ControllerRouter()
        val slot = router.slot(10)!!

        assertTrue(router.updateAndroidTrigger(slot, deviceId = 10, keyCode = 104, isRight = false, down = true))
        router.reset()
        assertEquals(0f, router.physical(slot).leftTrigger, 0.0001f)
    }
}
