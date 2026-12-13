package com.xcloud.tclnative

import com.xcloud.tclnative.net.PadChannel
import com.xcloud.tclnative.net.onLocalNetwork
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.signaling.GameTitle
import com.xcloud.tclnative.webrtc.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class AndroidPlayFeaturesTest {
    @Test fun pairedSocketVerifiesApprovalAndAcceptsOnlyGamepadData() {
        val executor = Executors.newSingleThreadExecutor()
        val local = InetAddress.getLoopbackAddress()
        val host = PadChannel.keys()
        val handset = PadChannel.keys()
        val pressed = GamepadState(4, .6f, -.4f, rightTrigger = 1f)
        try {
            ServerSocket(0, 1, local).use { listener ->
                listener.soTimeout = 5000
                repeat(2) {
                    val server = executor.submit<String> {
                        listener.accept().use { socket ->
                            val channel = PadChannel(socket, host, true)
                            assertArrayEquals(handset.public.encoded, channel.peer)
                            channel.approve()
                            assertEquals(GamepadState(), channel.receive())
                            assertEquals(pressed, channel.receive())
                            assertEquals(GamepadState(), channel.receive())
                            assertThrows(IllegalArgumentException::class.java) { channel.receive() }
                            channel.code
                        }
                    }
                    Socket(local, listener.localPort).use { socket ->
                        val client = PadChannel(socket, handset, false)
                        client.waitForApproval(socket)
                        client.send(GamepadState())
                        client.send(pressed)
                        client.send(GamepadState())
                        client.send(pressed.copy(leftX = Float.NaN))
                        assertEquals(6, client.code.length)
                        assertEquals(client.code, server.get(5, TimeUnit.SECONDS))
                    }
                }
            }
        } finally { executor.shutdownNow() }
    }

    @Test fun reconnectWaitsForReleaseBeforeForwardingMovement() {
        val gate = com.xcloud.tclnative.net.NeutralPadGate()
        val held = GamepadState(4, .4f)
        assertFalse(gate.accept(held))
        assertFalse(gate.accept(held.copy(buttons = 0)))
        assertTrue(gate.accept(GamepadState()))
        assertTrue(gate.accept(held))
    }

    @Test fun tabletLayoutChangesPositionsWithoutLosingBindings() {
        val normal = VirtualGamepad(1920,1200).controls.associateBy { it.id }
        val spaced = VirtualGamepad(1920,1200, spaced = true).controls.associateBy { it.id }
        assertEquals(normal.keys,spaced.keys)
        assertTrue(normal.any { (id, key) -> key.x != spaced.getValue(id).x })
        spaced.forEach { (id, key) ->
            assertEquals(normal.getValue(id).binding,key.binding)
            assertTrue(key.x in 0f..1920f && key.y in 0f..1200f)
        }
    }

    @Test fun preferOnlyHostCandidatesOnTheLocalNetwork() {
        val local = listOf(InetAddress.getByName("192.168.4.2") to 24)
        fun host(ip: String, type: String = "host") = onLocalNetwork("candidate:2 1 udp 211 $ip 1234 typ $type", local)
        assertTrue(host("192.168.4.7"))
        assertFalse(host("192.168.4.2"))
        assertFalse(host("192.168.5.7"))
        assertFalse(host("192.168.4.7", "relay"))
        assertFalse(host("name.local"))
        assertFalse(onLocalNetwork("", local))
    }

    @Test fun screenOnlyDoesNotEnableTouchAndQhdRequiresAnExplicitConsoleProfile() {
        fun launch(profile: RemotePlayProfile) = PlaybackLaunchPlan.resolve(
            PlaybackSettings(resolution = StreamResolution.QHD_1440), SessionOptions(),
            GameTitle("game", "Demo"), InputDeviceProfile(false,true), remote = true, remoteProfile = profile)
        val remote = launch(RemotePlayProfile(resolution = RemoteResolution.QHD, screenOnly = true))
        assertEquals(TouchMode.OFF, remote.touchMode)
        assertEquals(StreamResolution.QHD_1440, remote.settings.resolution)
        assertEquals(StreamResolution.HD_1080, launch(RemotePlayProfile()).settings.resolution)
    }

    @Test fun swappingPlayersClearsHeldButtonsAndReconnectionPreservesSlots() {
        val pad = ControllerRouter()
        pad.beginSession(true)
        assertEquals(0, pad.slot(3, "a"))
        assertEquals(1, pad.slot(8, "b"))
        pad.update(1,GamepadState(16))
        assertTrue(pad.makePrimary(ControllerSource.Android(8)))
        assertEquals(GamepadState(), pad.combined(1))
        assertEquals(0, pad.remove(8))
        assertEquals(1, pad.remove(3))
        assertEquals(1, pad.slot(22, "a"))
        assertEquals(0, pad.slot(44, "b"))
        pad.beginSession(true, true)
        assertFalse(pad.makePrimary(ControllerSource.Android(44)))
    }

    @Test fun toneControlsHaveBoundedGain() {
        val tone = Tone(10, -3, -10)
        assertEquals(6, tone.level(250))
        assertEquals(-3, tone.level(300))
        assertEquals(-6, tone.level(4000))
    }
}
