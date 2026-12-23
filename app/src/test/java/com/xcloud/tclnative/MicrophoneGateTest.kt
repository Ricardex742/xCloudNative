package com.xcloud.tclnative

import com.xcloud.tclnative.diagnostics.*
import com.xcloud.tclnative.webrtc.*
import org.junit.Assert.*
import org.junit.Test

class MicrophoneGateTest {
    private val events = mutableListOf<String>()
    private val gate = MicrophoneGate({ events += "mute=$it" }, { events += "source=$it" })
    private fun flush(allowed: Boolean = true) = gate.reconcile({ allowed }) { events += "rtc=$it" }

    @Test fun silentEntryAndReleaseBeforeNegotiationDoNotStartCapture() {
        flush()
        gate.request(true)
        gate.request(false)
        flush()
        assertEquals(listOf("mute=true"), events)
        assertFalse(gate.recording)
    }

    @Test fun muteStopsClockBeforeRecorderAndRepeatedTapIsIdempotent() {
        repeat(50) {
            events.clear()
            gate.request(true)
            flush()
            assertFalse(gate.request(true))
            gate.request(false)
            assertEquals("mute=true", events.last())
            flush()
            flush()
            assertEquals(listOf("source=true","rtc=true","mute=false","mute=true","rtc=false","source=false"), events)
            assertFalse(gate.recording)
        }
    }

    @Test fun losingPermissionOrFocusDuringNativeStartNeverUnmutes() {
        gate.request(true)
        var allowed = true
        gate.reconcile({ allowed }) { running ->
            events += "rtc=$running"
            allowed = false
        }
        assertFalse(gate.requested)
        assertFalse(gate.recording)
        assertFalse("mute=false" in events)
        assertEquals("source=false", events.last())
        gate.request(true)
        flush(false)
        assertFalse(gate.requested)
        assertFalse("mute=false" in events)
    }

    @Test fun nativeErrorOrHoldReleaseDuringStartClosesRecorder() {
        gate.request(true)
        gate.reconcile({ true }) { if (it) gate.request(false) }
        assertFalse(gate.recording)
        assertFalse("mute=false" in events)
        assertEquals("source=false", events.last())
    }

    @Test fun onlyMissingRecorderBlocksNeedAClock() {
        var slept = 0L
        val clock = CaptureClock { slept += it }
        repeat(6000) { assertEquals(42L, clock.onBlock(960,42L)) }
        assertEquals(0L, slept)
        repeat(6000) { assertEquals(0L, clock.onBlock(0,0L)) }
        assertEquals(60_000L, slept)
        assertEquals(6000L, clock.emptyBlocks)
    }

    @Test fun exitTraceIsBoundedAndPostMatchAudioCountersStaySeparateFromTransport() {
        val sample = MicrophoneSnapshot(true,false,false,789,8,42)
        val trace = MicrophoneExitTrace.encode(sample,1234,23,24)
        assertTrue(trace.size <= 128)
        assertTrue(trace.decodeToString().startsWith("MIC/MUTED t=1234 nativeMiB=23>24"))
        val tracker = SessionReportTracker("Game", "Android", "1080p",60) { 0L }
        tracker.begin(0,"Wi-Fi")
        tracker.microphoneSnapshot = { sample }
        tracker.add(1000, StreamMetrics(transportSentBytes=9999L), InputMetrics())
        val json = tracker.finish(1200,SessionEnd.USER)!!.shareableJson("1")
        assertEquals(sample, MicrophoneSnapshot.read(json.getJSONObject("microphone")))
        assertEquals(9999L,json.getLong("sentBytes"))
        assertNull(tracker.microphoneSnapshot)
        assertNull(MicrophoneSnapshot.read(null))
    }
}
