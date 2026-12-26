package com.xcloud.tclnative

import com.xcloud.tclnative.webrtc.*
import com.xcloud.tclnative.settings.StreamNetworkMode
import com.xcloud.tclnative.settings.DevicePerformancePolicy
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class PadDispatchGuardTest {
    @Test fun stableHoldsDoNotNeedMotionEventsAndOnlyOneProbeIsPending() {
        var now = 0L
        val pending = ArrayList<Runnable>()
        val guard = PadDispatchGuard(pending::add) { now }
        guard.observe(GamepadState(rightX=1f), true, now, now)
        repeat(2000) {
            now += 16_666_667
            assertFalse(guard.blocked(now))
            if (pending.isNotEmpty()) pending.removeAt(0).run()
        }
        repeat(60) { now += 16_666_667; guard.blocked(now) }
        assertTrue(guard.blocked(now))
        assertEquals(1, pending.size)
        assertEquals(1L, guard.interruptions)
        pending.single().run()
        assertTrue(guard.blocked(now))
        assertFalse(guard.blocked(now + 33_333_333))
        guard.observe(GamepadState(leftX=1f), false, now, now)
        assertFalse(guard.blocked(now + 1_000_000_000))
    }

    @Test fun stalledUiCentersOnlySticksAndFreshInputIsNotDelayed() {
        val clock = AtomicLong(0)
        val guard = PadDispatchGuard({ true }, clock::get)
        val states = mutableListOf<ByteArray>()
        val held = GamepadState(16, .4f, .5f, -.8f, .6f, .9f, .8f)
        val centered = held.copy(leftX=0f,leftY=0f,rightX=0f,rightY=0f)
        val done = CountDownLatch(1)
        lateinit var pump: RealtimeInputPump
        pump = RealtimeInputPump({ 0L }, { packet ->
            states.add(ByteArray(packet.remaining()).also { packet.get(it) })
            when(states.size) {
                1 -> clock.set(50_000_000L)
                2 -> clock.set(166_000_000L)
                3 -> pump.update(held.copy(leftX=1f), eventNs=clock.get(), androidPrimary=true)
                4 -> pump.update(GamepadState(), eventNs=clock.get(), androidPrimary=true)
                5 -> { pump.requestStop();done.countDown() }
            }
            true
        }, { fail() }, clockNs=clock::get,responsivePad=true,dispatchGuard=guard)
        pump.update(held,eventNs=0L,androidPrimary=true)
        pump.start()
        try { assertTrue(done.await(2,TimeUnit.SECONDS)) } finally { pump.close() }
        listOf(held,held,centered,held.copy(leftX=1f),GamepadState()).forEachIndexed { i, state ->
            assertArrayEquals(GamepadPacket.encode(state,i+1,when(i) { 0 -> 0.0; 1 -> 50.0; else -> 166.0 }),states[i])
        }
        assertEquals(1L,pump.metrics.stickInterruptions)
    }

    @Test fun lateWorkerDoesNotInterruptAHealthyHold() {
        var time=0L
        val guard=PadDispatchGuard({ it.run();true }) { time }
        guard.observe(GamepadState(leftY=1f),true,time,time)
        repeat(12) {
            time+=500_000_000
            assertFalse(guard.blocked(time))
        }
        assertEquals(0L,guard.interruptions)
    }

    @Test fun lowMemoryCloudTvGetsJitterHeadroomWithoutForcingOtherModes() {
        val stick=DevicePerformancePolicy.forDevice(1024L*1024*1024,128,false)
        fun limit(mode:StreamNetworkMode, tv:Boolean=true, low:Boolean=true) =
            VideoLatencyPolicy.playoutLimit(mode,low,stick,tv)
        assertEquals("WebRTC-ForcePlayoutDelay/min_ms:0,max_ms:100/",
            VideoLatencyPolicy.fieldTrials(limit(StreamNetworkMode.DEFAULT)))
        assertNull(limit(StreamNetworkMode.DEFAULT,tv=false))
        assertNull(limit(StreamNetworkMode.DEFAULT,low=false))
        assertNull(limit(StreamNetworkMode.QUALITY))
        assertNull(limit(StreamNetworkMode.NONE))
        assertEquals(40,limit(StreamNetworkMode.LATENCY))
    }
}
