package org.webrtc

import org.junit.Assert.*
import org.junit.Test

class DirectFrameQueueTest {
    private val queue = DirectFrameQueue()
    private val frame = DirectFrameQueue.Frame()
    private val ms = 1_000_000L

    @Test fun emptyDecoderSleepsUntilInputOrShutdownAndSurvivesAReconfiguration() {
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
        val seconds = java.util.concurrent.TimeUnit.SECONDS
        try {
            val awake = pool.submit { queue.awaitInputIfEmpty() }
            queue.queue(1, 10, 0)
            awake.get(2, seconds)
            pool.submit { queue.awaitInputIfEmpty() }.get(2, seconds)
            assertTrue(queue.take(1, 1, frame))
            val pending = pool.submit { queue.awaitInputIfEmpty() }
            queue.stopWaiting()
            pending.get(2, seconds)
            pool.submit { queue.awaitInputIfEmpty() }.get(2, seconds)
            queue.clear()
            val resumed = pool.submit { queue.awaitInputIfEmpty() }
            queue.queue(2, 20, 2)
            resumed.get(2, seconds)
            assertTrue(queue.take(2, 3, frame))
        } finally {
            queue.stopWaiting()
            pool.shutdownNow()
        }
    }

    @Test fun quietNetworkCannotExpireTheCodecAndAContinuousStallStillTrips() {
        assertNull(queue.stallReason(0))
        queue.queue(1, 10, 0)
        assertTrue(queue.take(1, 5 * ms, frame))
        assertNull(queue.stallReason(5_000 * ms))
        queue.queue(2, 20, 5_000 * ms)
        // Even with an outstanding submission, a long input gap opens a new window.
        assertNull(queue.stallReason(10_000 * ms))
        for (i in 1..17) assertNull(queue.stallReason((10_000 + 100 * i) * ms))
        assertEquals("NO_CODEC_OUTPUT", queue.stallReason(11_800 * ms))
        assertTrue(queue.take(2, 11_810 * ms, frame))
        assertNull(queue.stallReason(11_820 * ms))
        queue.clear()
        assertNull(queue.stallReason(20_000 * ms))
    }

    @Test fun missingFirstInputSlotIsBoundedButAQuietConnectionResetsIt() {
        for (i in 0..17) {
            assertNull(queue.stallReason(i * 100 * ms))
            queue.inputTimeout()
        }
        assertEquals("NO_CODEC_INPUT", queue.stallReason(1_800 * ms))
        assertNull(queue.stallReason(4_000 * ms))
        queue.inputTimeout()
        queue.queue(1, 1, 4_100 * ms)
        assertTrue(queue.take(1, 4_105 * ms, frame))
        for (i in 1..20) assertNull(queue.stallReason((4_100 + i * 100) * ms))
    }

    @Test fun onlyAStalePictureWithAKnownNewerTimestampCanBeSuperseded() {
        queue.queue(100, 1, 0)
        queue.queue(200, 1, ms)
        assertTrue(queue.take(100, 5 * ms, frame))
        assertFalse(frame.checkForNewer)
        queue.queue(300, 0, 40 * ms)
        assertTrue(queue.take(200, 55 * ms, frame))
        assertTrue(frame.checkForNewer)
        assertFalse(queue.take(100, 60 * ms, frame))
        assertFalse(queue.take(400, 70 * ms, frame))
        assertTrue(queue.take(300, 140 * ms, frame))
        assertFalse(frame.checkForNewer)
        assertEquals(0L, frame.captureNs)
        assertFalse(queue.take(300, 150 * ms, frame))
    }

    @Test fun boundedReorderingKeepsCaptureTimesAndDurationsAfterWraparound() {
        for (i in 1L..140L) queue.queue(i, -i, i * ms)
        assertFalse(queue.take(12, 200 * ms, frame))
        for (i in listOf(140L, 98L, 14L, 13L)) {
            assertTrue(queue.take(i, 200 * ms, frame))
            assertEquals(-i, frame.captureNs)
            assertEquals((200 - i) * ms, frame.ageNs)
        }
        assertTrue(queue.diagnostics().contains("evicted=12 unmatched=1"))
        queue.clear()
        assertFalse(queue.take(20, 220 * ms, frame))
        assertTrue(queue.diagnostics().contains("pending=0"))
    }

    @Test fun skippedDecoderOutputsDoNotDisplaceReorderedMatchesOrChangeTheLateCutoff() {
        val expected = java.util.TreeSet<Long>()
        val random = java.util.Random(60)
        repeat(30_000) { i ->
            val pts = i.toLong()
            if (expected.size == DirectFrameQueue.CAPACITY) expected.pollFirst()
            expected.add(pts)
            queue.queue(pts, -pts, pts * ms)
            if (i % 7 == 0) return@repeat
            val output = when (i % 5) {
                0 -> expected.first()
                1 -> pts
                else -> pts - random.nextInt(150)
            }
            val matched = expected.remove(output)
            assertEquals(matched, queue.take(output, (pts + 5) * ms, frame))
            if (matched) {
                assertEquals(-output, frame.captureNs)
                assertEquals((pts + 5 - output) * ms, frame.ageNs)
                assertEquals(frame.ageNs >= 50 * ms && expected.higher(output) != null, frame.checkForNewer)
            }
        }
        for (pts in expected) assertTrue(queue.take(pts, 31_000 * ms, frame))
        assertTrue(queue.diagnostics().contains("pending=0 "))
    }

    @Test fun nativeTimingIndexMatchesTheOriginalMapsWithRepeatsLossAndReordering() {
        val random = java.util.Random(307)
        for (capacity in listOf(32, 128)) {
            val expected = linkedMapOf<Long, Long>()
            val actual = DecoderMeasurements.Timings(capacity)
            repeat(100_000) { i ->
                val key = when (i % 19) {
                    0 -> Long.MIN_VALUE
                    1 -> Long.MAX_VALUE
                    else -> random.nextInt(3 * capacity).toLong()
                }
                when {
                    i % 4001 == 0 -> { expected.clear(); actual.clear() }
                    random.nextInt(5) < 3 -> {
                        if (expected.size >= capacity) expected.remove(expected.keys.first())
                        expected[key] = i.toLong()
                        actual.put(key, i.toLong())
                    }
                    else -> assertEquals(expected.remove(key) ?: -1L, actual.take(key))
                }
            }
            for ((key, value) in expected) assertEquals(value, actual.take(key))
        }
    }

    @Test fun sameStaleCutoffAppliesToCodecMeasurements() {
        val measurements = DecoderMeasurements()
        assertEquals(6, measurements.recordDuration(6 * ms + 42))
        assertNull(measurements.recordDuration(-1))
        assertNull(measurements.recordDuration(1_000 * ms))
        val snapshot = measurements.snapshot()
        assertEquals(1L, snapshot.frames)
        assertEquals(6 * ms + 42, snapshot.totalNs)
        assertEquals(2L, snapshot.staleFrames)
    }
}
