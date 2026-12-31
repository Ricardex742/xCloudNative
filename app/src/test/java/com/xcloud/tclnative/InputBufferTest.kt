package com.xcloud.tclnative

import com.xcloud.tclnative.webrtc.GamepadInputBuffer
import com.xcloud.tclnative.webrtc.GamepadState
import com.xcloud.tclnative.webrtc.InputMetrics
import com.xcloud.tclnative.webrtc.InputQueueRetry
import com.xcloud.tclnative.webrtc.PadWork
import com.xcloud.tclnative.webrtc.RealtimeInputPump
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

// Capture the borrowed bytes the same way WebRTC consumes them before crossing JNI.
internal fun ByteBuffer.readInputPacket(): ByteArray = ByteArray(remaining()).also { get(it) }

class InputBufferTest {
    @Test fun analogMotionAndBurstsShareTheOriginalDeadlineEvenAfterAnIntermittentDrain() {
        val retry = InputQueueRetry()
        fun at(ms: Long, kind: PadWork) =
            retry.intervalNs(ms * 1_000_000L, kind, 4_000_000L)
        assertEquals(4_000_000L, at(0, PadWork.NONE))
        retry.drained(500_000L)
        assertEquals(1_000_000L, at(1, PadWork.MOTION))
        assertEquals(1_000_000L, at(10, PadWork.MOTION))
        assertEquals(500_000L, at(12, PadWork.BURST))
        assertEquals(2_000_000L, at(17, PadWork.MOTION))
        assertEquals(2_000_000L, at(31, PadWork.BURST))
        assertEquals(4_000_000L, at(33, PadWork.BURST))
        assertEquals(4_000_000L, at(34, PadWork.NONE))
        assertEquals(1_000_000L, at(35, PadWork.BUTTON))
    }

    @Test fun pairedEdgesKeepOriginalRetryAcrossIntervalBoundaries() {
        fun next(retry: InputQueueRetry, ms: Long, due: Long, work: PadWork, cost: Long = 0): Long {
            val now = ms * 1_000_000L
            val interval = retry.intervalNs(now, work, 4_000_000L, cost)
            return retry.deadlineNs(now, due * 1_000_000L, interval) / 1_000_000L
        }
        val pair = PadWork.BURST
        for (edge in listOf(16L, 31L, 32L, 63L, 64L)) {
            val retry = InputQueueRetry()
            retry.intervalNs(0L, PadWork.BUTTON, 4_000_000L)
            val half = if (edge < 32) 1L else 2L
            val due = edge + half * 2
            val early = next(retry, edge, edge, pair)
            if (edge < 64) {
                assertEquals(edge + half, early)
                assertEquals(due, next(retry, early, early, pair))
            } else assertEquals(due, early)
        }
        val retry = InputQueueRetry()
        retry.intervalNs(0L, pair, 4_000_000L)
        assertEquals(33L, next(retry, 31, 31, pair, 100_000L))
        assertEquals(37L, next(retry, 33, 33, pair))
    }

    @Test fun fastV2ChecksKeepBothTheReleaseAndTheOriginalDeadline() {
        val retry = InputQueueRetry(modern = true)
        fun deadline(now: Long, due: Long, kind: PadWork, cost: Long = 3000): Long =
            retry.deadlineNs(now, due, retry.intervalNs(now, kind, 4_000_000L, cost))
        val press = PadWork.BUTTON
        val pair = PadWork.BURST
        assertEquals(1_000_000L, deadline(0, 0, press))
        val first = deadline(4_000_000L, 4_000_000L, press)
        assertEquals(4_500_000L, first)
        // A release before the midpoint must never reschedule into the past.
        assertEquals(first, deadline(4_150_000L, first, pair))
        assertEquals(5_000_000L, deadline(first, first, pair))
        for (i in 32L..35L) {
            val now = i * 1_000_000L
            assertEquals(now + 1_000_000L, deadline(now, now, pair))
        }
        assertEquals(66_000_000L, deadline(64_000_000L, 64_000_000L, pair))
        assertEquals(100_000_000L, deadline(96_000_000L, 96_000_000L, pair))
        retry.intervalNs(98_000_000L, PadWork.NONE, 4_000_000L)
        assertEquals(100_000_000L, deadline(99_000_000L, 99_000_000L, press, 12_500L))
        assertEquals(101_000_000L, deadline(100_000_000L, 100_000_000L, press))
    }

    @Test fun digitalPairsAreDetectedWithoutConsumingAMovementOrARelease() {
        val pad = GamepadInputBuffer(modern = true)
        assertEquals(PadWork.NONE, pad.pendingWork())
        pad.update(GamepadState(leftX = .2f), 0)
        assertEquals(PadWork.MOTION, pad.pendingWork())
        pad.update(GamepadState(leftX = .4f, buttons = 16), 1)
        assertEquals(PadWork.BUTTON, pad.pendingWork())
        pad.update(GamepadState(leftX = .5f), 2)
        assertEquals(PadWork.BURST, pad.pendingWork())
        assertEquals(GamepadState(leftX = .5f, buttons = 16), pad.next(3))
        assertEquals(PadWork.BUTTON, pad.pendingWork())
        pad.cancel()
        assertEquals(PadWork.BUTTON, pad.pendingWork())
        assertEquals(GamepadState(), pad.next(4))
        assertEquals(PadWork.NONE, pad.pendingWork())
    }

    @Test fun anExpensiveChannelQuerySuppressesExtraWakeupsAcrossBlocks() {
        val retry = InputQueueRetry()
        fun waitNs(ms: Long, kind: PadWork, cost: Long = 0L) =
            retry.intervalNs(ms * 1_000_000L, kind, 4_000_000L, cost)
        assertEquals(500_000L, waitNs(0, PadWork.BURST))
        assertEquals(1_000_000L, waitNs(1, PadWork.BURST, 100_000L))
        assertEquals(2_000_000L, waitNs(9, PadWork.MOTION))
        assertEquals(4_000_000L, waitNs(10, PadWork.NONE))
        assertEquals(1_000_000L, waitNs(90, PadWork.BURST))
        assertEquals(500_000L, waitNs(101, PadWork.BURST))
    }

    @Test fun extraEdgeNeverMovesTheExistingDeadlineLaterAtAnyPhase() {
        val retry = InputQueueRetry()
        for (offset in 0L..999_999L step 13_647L) {
            val now = 5_000_000L + offset
            val original = 6_000_000L
            val next = retry.deadlineNs(now, original, 500_000L)
            assertTrue(next in (now + 1)..original)
            if (next < original) {
                assertTrue(next - now >= 250_000L)
                assertEquals(original, retry.deadlineNs(next, next, 500_000L))
            }
        }
        assertEquals(5_500_000L, retry.deadlineNs(5_000_000L, 9_000_000L, 500_000L))
        assertEquals(5_000_000L, retry.deadlineNs(4_900_000L, 5_000_000L, 2_000_000L))
    }

    @Test fun v2ActionsKeepABoundedRetryEvenWhenDrainCallbacksBecomeIntermittent() {
        val retry = InputQueueRetry()
        fun waitMs(ms: Long, digital: Boolean, pending: Boolean = true) =
            retry.intervalNs(ms * 1_000_000L, when {
                !pending -> PadWork.NONE
                digital -> PadWork.BUTTON
                else -> PadWork.MOTION
            }, 4_000_000L) / 1_000_000L
        assertEquals(1L, waitMs(0, false))
        assertEquals(1L, waitMs(8, false))
        retry.drained(8_500_000L)
        assertEquals(1L, waitMs(9, false))
        assertEquals(1L, waitMs(10, true))
        assertEquals(1L, waitMs(15, true))
        assertEquals(2L, waitMs(16, true))
        retry.drained(26_000_000L)
        assertEquals(2L, waitMs(31, true))
        assertEquals(4L, waitMs(32, true))
        assertEquals(4L, waitMs(34, false))
        assertEquals(4L, waitMs(35, true))
        assertEquals(4L, waitMs(36, false, pending = false))
        assertEquals(1L, waitMs(37, true))
    }

    @Test fun aLostDrainCannotCostAWholeTickDuringAV2ButtonBurst() {
        for (signal in listOf(false, true)) {
            val retry = InputQueueRetry()
            if (signal) retry.drained(0L)
            // A new action or a redundant callback cannot renew the fast budget.
            var time = 0L
            var polls = 0
            while (time < 100_000_000L) {
                if (signal && time == 12_000_000L) retry.drained(time)
                val delay = retry.intervalNs(time, PadWork.BUTTON, 4_000_000L)
                assertEquals(when {
                    time < 16_000_000L -> 1_000_000L
                    time < 32_000_000L -> 2_000_000L
                    else -> 4_000_000L
                }, delay)
                polls++
                time += delay
            }
            assertEquals(41, polls)
        }
    }

    @Test fun repeatedReliableDrainsSavePollsButOneSilentClearRearmsTheFallback() {
        val retry = InputQueueRetry()
        fun waitAt(ms: Long, blocked: Boolean = true) =
            retry.intervalNs(ms * 1_000_000L, if (blocked) PadWork.BUTTON else PadWork.NONE, 4_000_000L)
        repeat(8) { i ->
            val time = 20L * i
            waitAt(time)
            assertEquals(1_000_000L, waitAt(time + 8))
            repeat(3) { retry.drained((time + 10) * 1_000_000L) }
            waitAt(time + 11, false)
        }
        waitAt(160)
        assertEquals(4_000_000L, waitAt(168))
        waitAt(172, false)
        waitAt(180)
        assertEquals(1_000_000L, waitAt(188))
    }

    @Test fun diagnosticSnapshotsAreThrottledWithoutSlowingPacketsAndFinalBytesAreAccurate() {
        val clock = java.util.concurrent.atomic.AtomicLong()
        val snapshots = java.util.IdentityHashMap<InputMetrics, Boolean>()
        val offered = java.util.concurrent.CountDownLatch(50)
        var sentBytes = 0L
        var sharedBuffer: ByteBuffer? = null
        lateinit var pump: RealtimeInputPump
        pump = RealtimeInputPump({ 0 }, { packet ->
            snapshots[pump.metrics] = true
            if (sharedBuffer == null) sharedBuffer = packet
            assertSame(sharedBuffer, packet)
            sentBytes += packet.readInputPacket().size
            clock.addAndGet(4_000_000)
            offered.countDown()
            if (offered.count == 0L) pump.requestStop()
            true
        }, { fail("Unexpected send failure") }, clockNs = clock::get)
        pump.start()
        try {
            assertTrue(offered.await(2, java.util.concurrent.TimeUnit.SECONDS))
        } finally { pump.close() }
        assertTrue(snapshots.size in 2..4)
        assertEquals(50L * 38, sentBytes)
        assertEquals(sentBytes, pump.metrics.sentBytes)
    }

    @Test fun officialTapInNativeModeReleasesOnlyAfterItsQueuedPress() {
        val packets = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
        val pump = com.xcloud.tclnative.webrtc.RealtimeInputPump({ 0 }, { packets.offer(it.readInputPacket()); true },
            { fail("Send failed") }, initialGamepads = emptySet())
        try {
            pump.update(GamepadState(buttons = 16))
            pump.releaseAfterNeutral(preserveButtonEdges = true)
            pump.start()
            val buttons = List(2) {
                val packet = packets.poll(2, java.util.concurrent.TimeUnit.SECONDS) ?: error("Missing gamepad packet")
                java.nio.ByteBuffer.wrap(packet).order(java.nio.ByteOrder.LITTLE_ENDIAN).getShort(16).toInt()
            }
            assertEquals(listOf(16, 0), buttons)
        } finally {
            pump.close()
        }
    }

    @Test fun guideCountersCountEdgesAcceptedByTheChannel() {
        val pump=com.xcloud.tclnative.webrtc.RealtimeInputPump({0},{true},{fail("Input failed")})
        try {
            pump.update(GamepadState(buttons=2))
            pump.update(GamepadState(buttons=2,leftX=.6f))
            pump.update(GamepadState())
            pump.start()
            val end=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(2)
            while(pump.metrics.xboxReleases==0L && System.nanoTime()<end) Thread.sleep(1)
            assertEquals(1L,pump.metrics.xboxPresses)
            assertEquals(1L,pump.metrics.xboxReleases)
        } finally { pump.close() }
    }
    @Test fun resettingInputDiscardsUnsentPressesInsteadOfReplayingThemAfterFocusLoss() {
        val packets = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
        val pump = com.xcloud.tclnative.webrtc.RealtimeInputPump({ 0 }, { packets.offer(it.readInputPacket()); true }, { fail("Send failed") })
        try {
            pump.update(GamepadState(buttons = 16))
            pump.update(GamepadState())
            pump.update(GamepadState(buttons = 16))
            pump.resetGamepads()
            pump.start()
            repeat(3) {
                val packet = packets.poll(2, java.util.concurrent.TimeUnit.SECONDS)
                assertNotNull(packet)
                assertEquals(0, java.nio.ByteBuffer.wrap(packet).order(java.nio.ByteOrder.LITTLE_ENDIAN).getShort(16).toInt())
            }
        } finally { pump.close() }
    }
    @Test fun diagnosticInputBytesCountOnlyPacketsActuallyAcceptedByTheChannel() {
        val sent=java.util.concurrent.atomic.AtomicLong()
        val pump=com.xcloud.tclnative.webrtc.RealtimeInputPump({0},{ sent.addAndGet(it.readInputPacket().size.toLong()); true },
            { fail("Input failed") },initialGamepads=emptySet(),
            initialTouchDimensions=com.xcloud.tclnative.webrtc.TouchInputDimensions(1920,1080))
        try {
            pump.start()
            Thread.sleep(30)
            assertEquals(0L,pump.metrics.sentBytes); assertEquals(0L,sent.get())
            pump.pointers(listOf(com.xcloud.tclnative.webrtc.NativePointer(1,.25f,.5f,1)))
            pump.pointers(listOf(com.xcloud.tclnative.webrtc.NativePointer(1,.25f,.5f,2,0f)))
            val end=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(2)
            while(pump.metrics.pointerEventsSent<2 && System.nanoTime()<end) Thread.sleep(1)
            assertEquals(2L,pump.metrics.pointerEventsSent)
        } finally { pump.close() }
        assertEquals(72L,sent.get()); assertEquals(sent.get(),pump.metrics.sentBytes)
    }
    @Test fun cameraChangesWakeThePumpAndCoalesceWithoutReplayingStaleMotion() {
        val input=GamepadInputBuffer()
        assertTrue(input.update(GamepadState(rightX=.2f)))
        assertTrue(input.hasUrgent()); assertFalse(input.hasEdges())
        input.update(GamepadState(rightX=.8f))
        assertEquals(.8f,input.next().rightX,0f); assertFalse(input.hasUrgent())
        assertTrue(input.update(GamepadState()))
        assertTrue(input.hasUrgent()); assertEquals(0f,input.next().rightX,0f)
    }
    @Test fun quickCompositeTriggerActionsKeepTheirPressAndReleaseSnapshots() {
        val input=GamepadInputBuffer()
        input.update(GamepadState(buttons=16,rightTrigger=1f))
        input.update(GamepadState())
        val pressed=input.next(); val released=input.next()
        assertEquals(16,pressed.buttons); assertEquals(1f,pressed.rightTrigger,0f)
        assertEquals(GamepadState(),released)
        input.update(GamepadState(leftTrigger=1f)); input.update(GamepadState())
        assertEquals(1f,input.next().leftTrigger,0f); assertEquals(0f,input.next().leftTrigger,0f)
    }
    @Test fun nativePumpKeepsBothPlayersAndDisconnectingOneDoesNotReleaseTheOther() {
        val received=java.util.concurrent.LinkedBlockingQueue<ByteArray>()
        val pump=com.xcloud.tclnative.webrtc.RealtimeInputPump({ 0 },{ received.offer(it.readInputPacket()); true },{ fail("Send failed") })
        fun next(count: Int): ByteArray {
            val end=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(2)
            while(System.nanoTime()<end) {
                val data=received.poll(100,java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                if(data[14].toInt()==count) return data
            }
            throw AssertionError("No packet with $count players")
        }
        try {
            pump.update(GamepadState(buttons=16),0); pump.update(GamepadState(buttons=32),1)
            pump.start()
            val both=java.nio.ByteBuffer.wrap(next(2)).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            assertEquals(16,both.getShort(16).toInt()); assertEquals(32,both.getShort(39).toInt())
            pump.remove(1)
            val one=java.nio.ByteBuffer.wrap(next(1)).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            assertEquals(16,one.getShort(16).toInt())
        } finally { pump.close() }
    }
    @Test fun quickPressAndReleaseBetweenPeriodicTicksAreBothPreserved() {
        val input = GamepadInputBuffer()
        assertTrue(input.update(GamepadState(buttons = 16)))
        assertTrue(input.update(GamepadState()))
        assertEquals(16, input.next().buttons)
        assertEquals(0, input.next().buttons)
        assertEquals(0, input.next().buttons)
    }
    @Test fun analogMotionUsesTheLatestStateInsteadOfQueuingOldPositions() {
        val input = GamepadInputBuffer()
        repeat(100) { input.update(GamepadState(leftX = it / 100f)) }
        assertFalse(input.hasEdges())
        assertEquals(0.99f, input.next().leftX, 0.001f)
    }
    @Test fun congestionDropsOldButtonStatesButPreservesTheCurrentRelease() {
        val input = GamepadInputBuffer()
        input.update(GamepadState(buttons = 16)); input.update(GamepadState())
        input.discardBacklog()
        assertFalse(input.hasEdges())
        assertEquals(0, input.next().buttons)
        assertEquals(2L, input.coalescedEdges)
    }
    @Test fun excessiveTransitionsCannotBecomeAnUnboundedInputReplay() {
        val input = GamepadInputBuffer()
        repeat(40) { input.update(GamepadState(buttons = if (it % 2 == 0) 16 else 0)) }
        var pending = 0
        while (input.hasEdges()) { input.next(); pending++ }
        assertTrue(pending <= 8)
        assertTrue(input.coalescedEdges > 0)
        assertEquals(0, input.next().buttons)
    }

    @Test fun liveInputPumpDoesNotFloodABlockedChannelAndPreservesARecentTap() {
        val queued = java.util.concurrent.atomic.AtomicLong(com.xcloud.tclnative.webrtc.RealtimeInputPump.MAX_BUFFERED_BYTES)
        val clock = java.util.concurrent.atomic.AtomicLong()
        val received = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
        val pump = com.xcloud.tclnative.webrtc.RealtimeInputPump(
            { queued.get() }, { received.offer(it.readInputPacket()); true }, { fail("Unexpected send failure") }, clockNs = clock::get)
        try {
            pump.start()
            val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2)
            while (pump.metrics.backpressureSkips == 0L && System.nanoTime() < deadline) Thread.sleep(1)
            assertTrue(pump.metrics.backpressureSkips > 0)
            assertTrue(received.isEmpty())
            pump.update(GamepadState(buttons = 16), officialTouch = true)
            pump.update(GamepadState(), officialTouch = true)
            queued.set(0)
            clock.set(4_000_000)
            fun nextButtons(): Int {
                val packet = received.poll(2, java.util.concurrent.TimeUnit.SECONDS)
                assertNotNull(packet)
                return java.nio.ByteBuffer.wrap(packet).order(java.nio.ByteOrder.LITTLE_ENDIAN).getShort(16).toInt()
            }
            assertEquals(16, nextButtons())
            assertEquals(0, nextButtons())
        } finally { pump.close() }
    }

    @Test fun optionalIdleCadenceResumesImmediatelyForActiveGamepads() {
        val clock = java.util.concurrent.atomic.AtomicLong()
        val received = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
        val milliseconds = java.util.concurrent.TimeUnit.MILLISECONDS
        val pump = com.xcloud.tclnative.webrtc.RealtimeInputPump(
            { 0 }, { received.offer(it.readInputPacket()); true }, { fail("Unexpected send failure") },
            clockNs = clock::get, tryIdleGamepadCadence = true)
        fun buttons(): Int {
            val packet = requireNotNull(received.poll(2_000, milliseconds))
            return java.nio.ByteBuffer.wrap(packet).order(java.nio.ByteOrder.LITTLE_ENDIAN).getShort(16).toInt()
        }
        try {
            pump.start()
            assertEquals(0, buttons())
            clock.set(4_000_000)
            assertNull(received.poll(50, milliseconds))
            pump.update(GamepadState(buttons = 16))
            assertEquals(16, buttons())
            clock.set(8_000_000)
            assertEquals(16, buttons())
            pump.update(GamepadState())
            assertEquals(0, buttons())
        } finally { pump.close() }
        assertTrue(pump.metrics.neutralGamepadReports > 0)
    }

    @Test fun staleTapExpiresWithoutReplayingThePressOrLosingTheCurrentRelease() {
        val input = GamepadInputBuffer()
        input.update(GamepadState(buttons = 16), 0)
        input.update(GamepadState(), 1_000_000)
        assertEquals(0, input.next(120_000_000).buttons)
        assertEquals(2L, input.expiredEdges)
        assertFalse(input.hasEdges())
    }

    @Test fun pumpCloseWaitsForAnInFlightSendBeforeItsChannelCanBeDisposed() {
        val sending = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val closed = java.util.concurrent.CountDownLatch(1)
        val seconds = java.util.concurrent.TimeUnit.SECONDS
        val pump = com.xcloud.tclnative.webrtc.RealtimeInputPump({ 0 }, {
            sending.countDown()
            release.await()
            true
        }, { fail("Unexpected send failure") })
        pump.start()
        try {
            assertTrue(sending.await(2, seconds))
            Thread { pump.close(); closed.countDown() }.start()
            assertFalse(closed.await(350, java.util.concurrent.TimeUnit.MILLISECONDS))
        } finally {
            release.countDown()
            pump.close()
        }
        assertTrue(closed.await(2, seconds))
    }
    @Test fun failedNativeSendTerminatesThePumpAndReportsFailure() {
        val failures = java.util.concurrent.atomic.AtomicInteger()
        val failed = java.util.concurrent.CountDownLatch(1)
        val pump = com.xcloud.tclnative.webrtc.RealtimeInputPump({ 0 }, { false }, { failures.incrementAndGet(); failed.countDown() })
        try {
            pump.start()
            assertTrue(failed.await(2, java.util.concurrent.TimeUnit.SECONDS))
        } finally { pump.close() }
        assertEquals(1, failures.get())
    }
    @Test fun firstNativeTapSurvivesChannelStartupAndStartsAfterMetadataSequenceZero() {
        val touch=com.xcloud.tclnative.webrtc.NativeTouchBuffer()
        touch.add(listOf(com.xcloud.tclnative.webrtc.NativePointer(7,.25f,.5f,1)))
        touch.add(listOf(com.xcloud.tclnative.webrtc.NativePointer(7,.25f,.5f,2,0f)))
        val received=java.util.concurrent.LinkedBlockingQueue<ByteArray>()
        val pump=com.xcloud.tclnative.webrtc.RealtimeInputPump({0},{ received.offer(it.readInputPacket()); true },{ fail("Input failed") },
            initialGamepads=emptySet(),touch=touch,
            initialTouchDimensions=com.xcloud.tclnative.webrtc.TouchInputDimensions(1920,1080))
        try {
            pump.start()
            val down=java.nio.ByteBuffer.wrap(received.poll(2,java.util.concurrent.TimeUnit.SECONDS)!!).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val up=java.nio.ByteBuffer.wrap(received.poll(2,java.util.concurrent.TimeUnit.SECONDS)!!).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            assertEquals(4,down.getShort(0).toInt()); assertEquals(1,down.getInt(2)); assertEquals(2,up.getInt(2))
            assertEquals(7,down.getInt(23)); assertEquals(480,down.getInt(27)); assertEquals(540,down.getInt(31))
            assertEquals(1,down.get(35).toInt()); assertEquals(2,up.get(35).toInt())
        } finally { pump.close() }
    }

    @Test fun focusResetBetweenTwoIdenticalPressesSendsNeutralBeforeTheNewPress() {
        val clock = java.util.concurrent.atomic.AtomicLong()
        val frames = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
        val held = GamepadState(buttons = 16, rightTrigger = 1f, leftX = .7f)
        lateinit var pump: RealtimeInputPump
        pump = RealtimeInputPump({ 0 }, { packet ->
            val bytes = packet.readInputPacket()
            if (bytes[2].toInt() == 1) {
                // Simulate a focus transition while send() still owns the first packet.
                pump.resetGamepads()
                pump.update(held)
            }
            frames.offer(bytes)
            true
        }, { fail("Input failed") }, clockNs = clock::get)
        pump.update(held)
        try {
            pump.start()
            val expected = listOf(held, GamepadState(), held)
            for ((i, state) in expected.withIndex()) {
                assertArrayEquals(com.xcloud.tclnative.webrtc.GamepadPacket.encode(state, i + 1, 0.0),
                    frames.poll(2, java.util.concurrent.TimeUnit.SECONDS))
            }
        } finally { pump.close() }
    }

    @Test fun drainHintResumesBlockedTapBeforeNextTickAndRechecksCapacity() {
        for (hz in listOf(60, 250)) {
            val clock = java.util.concurrent.atomic.AtomicLong()
            val queued = java.util.concurrent.atomic.AtomicLong(200)
            val polls = java.util.concurrent.atomic.AtomicInteger()
            val checkedAgain = java.util.concurrent.CountDownLatch(1)
            val sent = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
            val pump = RealtimeInputPump({
                val amount = queued.get()
                if (polls.incrementAndGet() == 2) checkedAgain.countDown()
                amount
            }, { sent.offer(it.readInputPacket()); true }, { fail("Input failed") },
                inputHz = hz, clockNs = clock::get)
            pump.update(GamepadState(buttons = 16))
            pump.update(GamepadState())
            try {
                pump.start()
                val end = System.nanoTime() + 2_000_000_000L
                while (pump.metrics.backpressureSkips == 0L && System.nanoTime() < end) Thread.sleep(1)
                assertEquals(1L, pump.metrics.backpressureSkips)
                pump.onBufferedAmountChange()
                assertTrue(checkedAgain.await(2, java.util.concurrent.TimeUnit.SECONDS))
                assertTrue(sent.isEmpty())
                clock.set(1_000_000)
                queued.set(0)
                pump.onBufferedAmountChange()
                listOf(16, 0).forEachIndexed { index, buttons ->
                    assertArrayEquals(com.xcloud.tclnative.webrtc.GamepadPacket.encode(GamepadState(buttons), index + 1, 1.0),
                        sent.poll(2, java.util.concurrent.TimeUnit.SECONDS))
                }
            } finally { pump.close() }
            assertEquals(2L, pump.metrics.backpressureSkips)
            assertEquals(1L, pump.metrics.earlyDrainSends)
            assertEquals(2L, pump.metrics.acceptedEdges)
            assertEquals(2_000_000L, pump.metrics.edgeTotalNs)
            assertEquals(1_000_000L, pump.metrics.edgeMaxNs)
        }
    }

    @Test fun drainDuringFirstCapacityCheckIsNotLostAndDoesNotWakeNeutralPolling() {
        val sent = java.util.concurrent.CountDownLatch(1)
        val polls = java.util.concurrent.atomic.AtomicInteger()
        lateinit var pump: RealtimeInputPump
        pump = RealtimeInputPump({
            if (polls.incrementAndGet() == 1) {
                pump.onBufferedAmountChange()
                100L
            } else 0L
        }, { sent.countDown(); true }, { fail("Send failed") }, clockNs = { 0L })
        pump.update(GamepadState(rightX = .4f))
        try {
            pump.start()
            assertTrue(sent.await(2, java.util.concurrent.TimeUnit.SECONDS))
            repeat(100) { pump.onBufferedAmountChange() }
        } finally { pump.close() }
        assertEquals(2, polls.get())
        assertEquals(0L, pump.metrics.acceptedEdges)
        assertTrue(pump.metrics.queueDiagnostics().contains("mean_us=n/d"))
    }

    @Test fun edgeTimingExcludesRejectedPacketsAndCountsAllPlayersWhenAccepted() {
        for (success in listOf(false, true)) {
            val clock = java.util.concurrent.atomic.AtomicLong()
            val sent = java.util.concurrent.CountDownLatch(1)
            val pump = RealtimeInputPump({ 0 }, {
                clock.set(3_000_000)
                sent.countDown()
                success
            }, {}, clockNs = clock::get)
            pump.update(GamepadState(buttons = 32))
            clock.set(1_000_000)
            pump.update(GamepadState(rightTrigger = .4f), 1)
            try {
                pump.start()
                assertTrue(sent.await(2, java.util.concurrent.TimeUnit.SECONDS))
            } finally { pump.close() }
            assertEquals(if (success) 2L else 0L, pump.metrics.acceptedEdges)
            assertEquals(if (success) 5_000_000L else 0L, pump.metrics.edgeTotalNs)
            assertEquals(if (success) 3_000_000L else 0L, pump.metrics.edgeMaxNs)
        }
    }

    @Test fun canceledAnalogMotionReleasesBeforeNewAimEvenAfterAStall() {
        val buffer = GamepadInputBuffer()
        buffer.update(GamepadState(leftX = .7f), 0)
        buffer.next(0)
        buffer.cancel()
        buffer.cancel()
        buffer.update(GamepadState(rightX = .6f), 1)
        assertEquals(GamepadState(), buffer.next(200_000_000))
        assertTrue(buffer.hasUrgent())
        assertEquals(GamepadState(rightX = .6f), buffer.next(200_000_000))
        assertFalse(buffer.hasUrgent())
    }

    @Test fun delayedChannelQueryExpiresPastTapBeforeItCanBeReplayed() {
        val clock = java.util.concurrent.atomic.AtomicLong()
        val frames = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
        val pump = RealtimeInputPump({ clock.set(200_000_000); 0L },
            { frames.offer(it.readInputPacket()); true }, { fail("Input failed") }, clockNs = clock::get)
        pump.update(GamepadState(buttons = 16))
        pump.update(GamepadState())
        try {
            pump.start()
            val packet = frames.poll(2, java.util.concurrent.TimeUnit.SECONDS) ?: error("Missing state")
            assertEquals(0, packet[16].toInt())
        } finally { pump.close() }
        assertEquals(2L, pump.metrics.expiredGamepadEdges)
        assertEquals(0L, pump.metrics.acceptedEdges)
    }

    @Test fun stoppingDuringCapacityCheckDoesNotSendAQueuedCommand() {
        val checked = java.util.concurrent.CountDownLatch(1)
        val sends = java.util.concurrent.atomic.AtomicInteger()
        lateinit var pump: RealtimeInputPump
        pump = RealtimeInputPump({ pump.requestStop(); checked.countDown(); 0L },
            { sends.incrementAndGet(); true }, { fail("Unexpected failure") })
        pump.update(GamepadState(buttons = 16))
        try {
            pump.start()
            assertTrue(checked.await(2, java.util.concurrent.TimeUnit.SECONDS))
        } finally { pump.close() }
        assertEquals(0, sends.get())
    }

    @Test fun disconnectingThePrimarySlotCancelsItsBacklogWithoutLosingPlayerTwo() {
        val frames = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
        val pump = RealtimeInputPump({ 0L }, { frames.offer(it.readInputPacket()); true },
            { fail("Input failed") }, clockNs = { 0L })
        pump.update(GamepadState(buttons = 16))
        pump.update(GamepadState(buttons = 32), 1)
        pump.resetPrimary()
        try {
            pump.start()
            val expected = mapOf(0 to GamepadState(), 1 to GamepadState(buttons = 32))
            assertArrayEquals(com.xcloud.tclnative.webrtc.GamepadPacket.encode(expected, 1, 0.0),
                frames.poll(2, java.util.concurrent.TimeUnit.SECONDS))
        } finally { pump.close() }
    }
}
