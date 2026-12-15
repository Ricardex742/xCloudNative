package com.xcloud.tclnative

import com.xcloud.tclnative.webrtc.ControllerRouter
import com.xcloud.tclnative.webrtc.ControllerSource
import com.xcloud.tclnative.webrtc.GamepadPacket
import com.xcloud.tclnative.webrtc.GamepadState
import com.xcloud.tclnative.webrtc.TriggerSide.LEFT
import com.xcloud.tclnative.webrtc.TriggerSide.RIGHT
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class DigitalTriggerRouterTest {
    private val router = ControllerRouter()
    private val slot = checkNotNull(router.slot(11))

    @Test fun heldButtonsSurviveBothSticksAndHatAndReleaseIndependently() {
        assertTrue(router.updateAndroidTrigger(slot, 11, LEFT, true))
        assertTrue(router.updateAndroidTrigger(slot, 11, RIGHT, true))
        assertFalse(router.updateAndroidTrigger(slot, 11, RIGHT, true))
        router.updateAndroidKey(slot, 11, 96, 16, true)
        router.updateAndroidMotion(slot, GamepadState(buttons = 256, leftX = .7f, rightY = -.2f))
        assertEquals(GamepadState(buttons = 272, leftX = .7f, rightY = -.2f, leftTrigger = 1f, rightTrigger = 1f),
            router.physical(slot))
        assertTrue(router.updateAndroidTrigger(slot, 11, LEFT, false))
        assertFalse(router.updateAndroidTrigger(slot, 11, LEFT, false))
        router.updateAndroidMotion(slot, GamepadState())
        assertEquals(GamepadState(buttons = 16, rightTrigger = 1f), router.physical(slot))
        assertTrue(router.updateAndroidTrigger(slot, 11, RIGHT, false))
        assertEquals(GamepadState(buttons = 16), router.physical(slot))
    }

    @Test fun aThresholdKeyCannotFlattenPartialPressureEvenAfterReturningToNeutral() {
        assertTrue(router.updateAndroidTrigger(slot, 11, LEFT, true))
        router.updateAndroidMotion(slot, GamepadState(rightTrigger = .35f))
        assertFalse(router.updateAndroidTrigger(slot, 11, RIGHT, true))
        assertEquals(.35f, router.physical(slot).rightTrigger, 0f)
        router.updateAndroidMotion(slot, GamepadState(rightTrigger = .42f))
        assertFalse(router.updateAndroidTrigger(slot, 11, RIGHT, false))
        assertEquals(GamepadState(leftTrigger = 1f, rightTrigger = .42f), router.physical(slot))
        val packet = ByteBuffer.wrap(GamepadPacket.encode(router.combined(slot), 1, 0.0)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(65535, packet.getShort(26).toInt() and 65535)
        assertEquals((.42f * 65535).toInt(), packet.getShort(28).toInt() and 65535)
        router.updateAndroidMotion(slot, GamepadState())
        assertFalse(router.updateAndroidTrigger(slot, 11, RIGHT, true))
        assertEquals(GamepadState(leftTrigger = 1f), router.physical(slot))
    }

    @Test fun undeclaredAxisCanTakeOverAnEarlyButtonWithoutARebound() {
        assertTrue(router.updateAndroidTrigger(slot, 11, LEFT, true))
        for (pressure in listOf(.02f, .33f, .64f, 1f, .001f, 0f)) {
            router.updateAndroidMotion(slot, GamepadState(leftTrigger = pressure))
            assertEquals(pressure, router.physical(slot).leftTrigger, 0f)
        }
        assertFalse(router.updateAndroidTrigger(slot, 11, LEFT, false))
        router.reset()
        assertTrue(router.updateAndroidTrigger(slot, 11, LEFT, true))
        router.reset()
        router.updateAndroidMotion(slot, GamepadState())
        assertEquals(GamepadState(), router.combined(slot))
    }

    @Test fun slotsRejectStaleReleasesWhenDevicesReconnectOrSwitchPlayers() {
        router.beginSession(true)
        assertEquals(0, router.slot(11, "first"))
        assertEquals(1, router.slot(12, "second"))
        router.updateAndroidMotion(0, GamepadState(leftTrigger = .4f))
        assertTrue(router.updateAndroidTrigger(1, 12, LEFT, true))
        assertEquals(.4f, router.combined(0).leftTrigger, 0f)
        router.remove(12)
        assertEquals(1, router.slot(22, "second"))
        assertEquals(GamepadState(), router.combined(1))
        assertTrue(router.updateAndroidTrigger(1, 22, LEFT, true))
        assertFalse(router.updateAndroidTrigger(1, 12, LEFT, false))
        assertEquals(1f, router.combined(1).leftTrigger, 0f)
        assertTrue(router.makePrimary(ControllerSource.Android(22)))
        assertEquals(GamepadState(), router.combined(1))
        assertTrue(router.updateAndroidTrigger(0, 22, LEFT, true))
        assertFalse(router.updateAndroidTrigger(0, 11, LEFT, false))
        assertEquals(1f, router.combined(0).leftTrigger, 0f)
        val usb = ControllerSource.Usb("port", 1, 2, 0, "pad")
        assertEquals(0, router.attachUsb(usb, 22))
        assertFalse(router.updateAndroidTrigger(0, 22, LEFT, true))
        assertEquals(GamepadState(), router.combined(0))
    }
}
