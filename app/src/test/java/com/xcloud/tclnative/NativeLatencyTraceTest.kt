package com.xcloud.tclnative

import com.xcloud.tclnative.diagnostics.NativeLatencyTrace
import com.xcloud.tclnative.settings.MarkerButton
import com.xcloud.tclnative.settings.MarkerShortcut
import com.xcloud.tclnative.diagnostics.SessionHealth
import com.xcloud.tclnative.webrtc.GamepadInputBuffer
import com.xcloud.tclnative.webrtc.GamepadState
import com.xcloud.tclnative.webrtc.RealtimeInputPump
import com.xcloud.tclnative.webrtc.TouchInputDimensions
import com.xcloud.tclnative.webrtc.StreamMetrics
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class NativeLatencyTraceTest {
    private val start = 123_000_000_000L
    private fun trace() = NativeLatencyTrace().also { it.begin(start / 1_000_000) }

    @Test fun chordUsesBothButtonsOnceAndKeepsOnlyTheLastThreeBoundedWindows() {
        val t = trace()
        for (s in 0..7200) {
            val ns = start + s * 1_000_000_000L
            t.track(ns, true)
            t.drawing(ns + 30_000)
            if (s % 100 == 10) {
                assertFalse(t.buttons(0x4000) { ns })
                assertTrue(t.buttons(0xc010) { ns })
                assertFalse(t.buttons(0xc000) { ns })
                assertFalse(t.buttons(0) { ns })
                assertFalse(t.mark(ns + 500_000_000))
            }
            t.sample(ns, StreamMetrics(intervalSeconds = 1.0, rttMs = 40.5), 12.0)
        }
        val json = SessionHealth(nativeLatency = t.snapshot()).json()
        val rows = json.getJSONObject("nativeLatency").getJSONArray("seconds")
        assertEquals(27, rows.length())
        assertEquals(6_905_000L, rows.getJSONObject(0).getLong("ms"))
        assertEquals(7_113_000L, rows.getJSONObject(26).getLong("ms"))
        assertEquals(40_500, rows.getJSONObject(0).getInt("rttUs"))
        assertEquals(12_000, rows.getJSONObject(0).getInt("audioBufferUs"))
        rows.getJSONObject(0).put("extra", "not an observation")
        val saved = SessionHealth.read(JSONObject(json.toString())).nativeLatency!!
        assertEquals(listOf(6_910_000L, 7_010_000L, 7_110_000L), saved.marksMs)
        assertFalse(saved.json().toString().contains("extra"))
        assertEquals(7201, saved.json().getJSONObject("total").getJSONArray("rendererWait").getInt(0))
        assertNull(SessionHealth.read(JSONObject()).nativeLatency)
    }

    @Test fun markerCanBeDisabledAndChangedLiveWithoutErasingHistoryOrFiringOnHeldKeys() {
        val t = trace()
        t.track(start, true)
        assertTrue(t.buttons(0xc000) { start })
        val chord = MarkerShortcut(false, MarkerButton.LB, MarkerButton.Y)
        t.configureMarker(chord, 0)
        assertFalse(t.buttons(0xffff) { error("disabled shortcut must not read the clock") })
        val next = chord.copy(enabled = true)
        t.configureMarker(next, next.mask)
        assertFalse(t.buttons(next.mask) { error("held when enabled") })
        assertFalse(t.buttons(0xc000) { error("old shortcut") })
        assertFalse(t.buttons(MarkerButton.Y.bit) { error("only one button") })
        assertTrue(t.buttons(next.mask) { start + 10_000_000_000 })
        assertFalse(t.buttons(next.mask) { error("held after marking") })
        assertEquals(listOf(0L, 10_000L), t.snapshot()!!.marksMs)
    }

    @Test fun eachOfTheTwentyEightPairsNeedsBothButtonsInEitherOrder() {
        val masks = mutableSetOf<Int>()
        for (a in MarkerButton.entries) for (b in MarkerButton.entries) {
            if (a == b) continue
            val t = trace()
            val value = MarkerShortcut(true, a, b)
            masks.add(value.mask)
            t.configureMarker(value, 0)
            assertFalse(t.buttons(a.bit) { start })
            assertTrue(t.buttons(a.bit or b.bit) { start })
            assertFalse(t.buttons(b.bit) { start })
            assertTrue(t.buttons(b.bit or a.bit) { start + 9_000_000_000 })
        }
        assertEquals(28, masks.size)
    }

    @Test fun countsQueueDelayForAcceptedTransitionsAndOnlyTheLatestStickSample() {
        val t = trace()
        val b = GamepadInputBuffer()
        b.update(GamepadState(leftX = .2f), start + 1_000_000, start, t)
        b.update(GamepadState(leftX = .3f, buttons = 16), start + 2_000_000, start + 1_000_000, t)
        b.update(GamepadState(leftX = .3f, buttons = 16, leftTrigger = .7f), start + 3_000_000, trace = t)
        assertEquals(16, b.next(start + 4_000_000).buttons)
        b.accepted(t, start + 5_000_000)
        assertEquals(.7f, b.next(start + 6_000_000).leftTrigger, 0f)
        b.accepted(t, start + 7_000_000)
        b.update(GamepadState(), start + 8_000_000, trace = t)
        b.cancel()
        b.next(start + 9_000_000)
        b.accepted(t, start + 10_000_000)
        val row = t.snapshot()!!.json().getJSONObject("total")
        assertEquals(1, row.getInt("stickReplaced"))
        for (key in listOf("buttonQueue", "stickQueue", "triggerQueue")) assertEquals(1, row.getJSONArray(key).getInt(0))
        assertEquals(3000, row.getJSONArray("stickQueue").getInt(4))
        assertEquals(4000, row.getJSONArray("buttonEventToChannel").getInt(4))
        assertEquals(4000, row.getJSONArray("triggerQueue").getInt(4))
        assertFalse(row.has("triggerEventToChannel"))
    }

    @Test fun noFramePairingAcrossAmbiguousDeliveryGenerationSurfaceOrVisibilityChanges() {
        val t = trace()
        t.track(start, true)
        t.track(start + 1, true)
        t.drawing(start + 2)
        t.track(start + 3, false)
        t.drawing(start + 4)
        t.submitted(start + 100_000, 0, 0)
        t.reset(false)
        assertFalse(t.mark(start + 5_000_000))
        t.reset(true)
        val now = start + 20_000_000_000L
        t.track(now, true)
        t.drawing(now + 100_000)
        t.submitted(now + 1_000_000, now + 100_000, now + 600_000)
        t.submitted(now + 52_000_000, 0, 0)
        val row = t.snapshot()!!.json().getJSONObject("total")
        assertEquals(1, row.getInt("ambiguous"))
        assertEquals(1, row.getJSONArray("rendererWait").getInt(0))
        assertEquals(100, row.getJSONArray("rendererWait").getInt(4))
        assertEquals(1, row.getJSONArray("eglGap").getInt(0))
        assertEquals(1, row.getInt("over50Ms"))
        assertEquals(400, row.getJSONArray("drawToEgl").getInt(4))
        assertFalse(row.has("codec"))
    }

    @Test fun percentileBoundsUseNearestRankAndKeepTheExactMaximum() {
        val t = trace()
        for (i in 1..100) t.codec(start + i * 1_000_000L, i * 1_000_000L)
        val row = t.snapshot()!!.json().getJSONObject("total").getJSONArray("codec")
        assertEquals(listOf(100L, 52000L, 96000L, 100000L, 100000L, 100L), List(6) { row.getLong(it) })
    }

    @Test fun partiallyOccupiedChannelKeepsTheSecondSlotForATapAndFocusRelease() {
        val t = trace()
        val sent = mutableListOf<Int>()
        val time = AtomicLong(start)
        val done = CountDownLatch(1)
        var polls = 0
        lateinit var pump: RealtimeInputPump
        pump = RealtimeInputPump({
            time.addAndGet(4_000_000)
            if (++polls == 4) pump.update(GamepadState(buttons = 16))
            38L
        }, { packet ->
            val bits = packet.getShort(16).toInt()
            sent.add(bits)
            if (bits == 16) pump.resetGamepads()
            if (polls >= 5) { pump.requestStop(); done.countDown() }
            true
        }, { fail("input") }, clockNs = time::get, responsivePad = true, latency = t,
            initialTouchDimensions = TouchInputDimensions(1920,1080))
        // Metadata can arrive both before input startup and again after a refresh.
        pump.setTouchDimensions(TouchInputDimensions(1280,720))
        pump.start()
        try { assertTrue(done.await(3, TimeUnit.SECONDS)) } finally { pump.close() }
        assertEquals(listOf(0, 16, 0), sent)
        val row = t.snapshot()!!.json().getJSONObject("total")
        assertEquals(2, row.getInt("refreshDeferred"))
        assertEquals(3, row.getInt("acceptedReports"))
        assertEquals(1, row.getJSONArray("buttonQueue").getInt(0))
    }

    @Test fun changeAcceptedInSecondSlotDoesNotTriggerAnEarlyDuplicateWhenChannelDrains() {
        val sent = mutableListOf<Pair<Long, Int>>()
        val done = CountDownLatch(1)
        var now = start
        lateinit var pump: RealtimeInputPump
        pump = RealtimeInputPump({ if (sent.isEmpty()) 38L else 0L }, { packet ->
            sent.add((now - start) to packet.getShort(16).toInt())
            when (sent.size) {
                2 -> pump.update(GamepadState())
                3 -> { pump.requestStop(); done.countDown() }
            }
            true
        }, { fail("input") }, clockNs = {
            // After the first press, step past the fast polling period, then
            // freeze at 17 ms. The release must go out at the same clock tick.
            if (sent.size == 1) now = minOf(now + 5_000_000, start + 17_000_000)
            now
        }, responsivePad = true)
        pump.update(GamepadState(buttons = 16))
        pump.start()
        try { assertTrue(done.await(3, TimeUnit.SECONDS)) } finally { pump.close() }
        assertEquals(listOf(0L to 16, 17_000_000L to 16, 17_000_000L to 0), sent)
    }

    @Test fun heldPadNeverDelaysStickTriggerOrButtonChanges() {
        val done = CountDownLatch(1)
        val time = AtomicLong(start)
        var index = 0
        val sent = mutableListOf<Int>()
        val pad = GamepadState(buttons = 16, leftX = .7f, rightY = -.6f)
        val sequence = listOf(pad, pad.copy(leftX = .8f), pad.copy(rightTrigger = .2f),
            pad.copy(rightTrigger = .9f), pad.copy(buttons = 48), GamepadState())
        lateinit var pump: RealtimeInputPump
        pump = RealtimeInputPump({ 0 }, { packet ->
            sent.add(packet.getShort(16).toInt())
            time.addAndGet(1_000_000)
            if (++index == sequence.size) { pump.requestStop(); done.countDown() }
            else pump.update(sequence[index])
            true
        }, { fail("input") }, clockNs = time::get, responsivePad = true)
        pump.update(sequence[0])
        pump.start()
        try { assertTrue(done.await(3, TimeUnit.SECONDS)) } finally { pump.close() }
        assertEquals(sequence.map { it.buttons }, sent)
    }
}
