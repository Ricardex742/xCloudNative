package com.xcloud.tclnative

import com.xcloud.tclnative.webrtc.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class ModernInputTest {
    private val neutral = GamepadState()
    @Test fun isolatedTapSurvivesOneLateRefreshAtEveryPollingPhase() {
        // Include nominal 60 Hz rounded both ways, 59.94 Hz and slightly late events.
        for (period in longArrayOf(16_000_000L, 16_666_666L, 16_666_667L, 16_683_350L, 17_000_000L)) {
            checkTapPhases(period)
        }
    }

    private fun checkTapPhases(period: Long) {
        for (stride in 1..8) for (phase in 0 until stride) for (duration in listOf(2,4,6,8))
            for (kind in 0..2) {
                val queue = GamepadInputBuffer(modern = true)
                val transitions = mutableListOf<Boolean>()
                var down = false
                repeat(24) { i ->
                    val active = i in 8 until 8 + duration
                    val axis = (i+1)/32f
                    val time = 1_000_000_000L + i * period
                    queue.update(GamepadState(buttons = if (kind != 1 && active) 16 else 0,
                        rightTrigger = if (kind != 0 && active) 0.8f else 0f, leftX = axis), time, time)
                    if ((i + phase + 1) % stride == 0 || i == 23) {
                        while (queue.hasUrgent()) {
                            val state = queue.next(time)
                            assertEquals(axis, state.leftX, 0f)
                            if (kind == 2) assertEquals(state.buttons != 0, state.rightTrigger > 0f)
                            val pressed = state.buttons != 0 || state.rightTrigger > 0f
                            if (pressed != down) transitions.add(pressed)
                            down = pressed
                        }
                    }
                }
                assertEquals("period=$period stride=$stride phase=$phase duration=$duration kind=$kind",
                    listOf(true, false), transitions)
            }
    }

    @Test fun tapGraceIsBoundedAndNeverResurrectsSystemOrUnrelatedActions() {
        fun tap(at: Long, buttons: Int, last: Int = 0, modern: Boolean = true): Int {
            val queue = GamepadInputBuffer(modern)
            queue.update(GamepadState(buttons = buttons), 0)
            queue.update(GamepadState(buttons = last), 32_000_000L)
            queue.expireEdges(103_000_000L)
            return queue.next(at*1_000_000L).buttons
        }
        assertEquals(16, tap(120,16))
        assertEquals(0, tap(121,16))
        assertEquals(0, tap(112,16,modern=false))
        assertEquals(0, tap(112,4))
        assertEquals(0, tap(112,48))
        assertEquals(32, tap(112,16,32))
    }

    @Test fun aCombinedActionAndTriggerShareOnlyTheBoundedGracePeriod() {
        fun replay(ms: Long, releaseAt: Long = 40, after: GamepadState = neutral): GamepadState {
            val buffer = GamepadInputBuffer(modern = true)
            buffer.update(GamepadState(buttons = 16, rightTrigger = .8f), 0)
            buffer.update(after, releaseAt * 1_000_000L)
            return buffer.next(ms * 1_000_000L)
        }
        assertEquals(16, replay(119).buttons)
        assertEquals(.8f, replay(120).rightTrigger, 0f)
        assertEquals(neutral, replay(121))
        assertEquals(neutral, replay(119, 2))
        assertEquals(32, replay(113, after = GamepadState(buttons = 32)).buttons)
        assertEquals(neutral, replay(150))
    }

    @Test fun neutralCanWaitForKeepaliveWhileUnacknowledgedInputAndActiveSticksKeepTheirProbes() {
        val v2 = ModernInput(10, 10)
        v2.packet(neutral, 0)
        assertEquals(16_000_000L, v2.nextInterval(0))
        assertTrue(v2.consumeAck(ack(1), 1_000_000L))
        assertEquals(499_000_000L, v2.nextInterval(1_000_000L))
        assertNotNull(v2.packet(GamepadState(rightX = .8f), 2))
        assertTrue(v2.consumeAck(ack(2), 3_000_000L))
        assertEquals(32_000_000L, v2.nextInterval(3_000_000L))
    }

    private fun ack(id: Int) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply {
        putShort(33).putShort(1024).putInt(id)
        position(2)
    }
    private fun ModernInput.packet(state: GamepadState, ms: Long): ByteBuffer? =
        encode(state, ms * 1_000_000L, ms.toDouble())?.let {
            ByteBuffer.wrap(it.array().clone()).order(ByteOrder.LITTLE_ENDIAN)
        }

    @Test fun onlySupportedPadSessionsOptInToAdvertisedChannels() {
        for (v in 0..7) assertEquals(v == 0, InputNegotiation.eligible(v and 1 != 0,v and 2 != 0,v and 4 != 0))
        fun version(value: Any, maximum: Any?, nestedString: Boolean = false): Int {
            val input = JSONObject().put("useUnreliableInput",value).put("inputChannelMaxVersion",maximum)
            val overrides = JSONObject().put("inputConfiguration",input)
            return InputNegotiation.advertisedVersion(JSONObject().put("clientStreamingConfigOverrides",
                if (nestedString) overrides.toString() else overrides).toString())
        }
        assertEquals(9,version(true,9,true))
        assertEquals(10,version(true,null))
        assertEquals(0,version(false,10))
        assertEquals(0,version("true",10))
        for (invalid in listOf(8,11,"10",9.5)) assertEquals(0,version(true,invalid))
        for (invalid in listOf("","{}","[","null")) assertEquals(0,InputNegotiation.advertisedVersion(invalid))
        assertEquals("unreliableinput" to "2.0",InputNegotiation.channels(true).first())
        assertFalse(InputNegotiation.active("input", true))
        assertFalse(InputNegotiation.active("reliableinput", false))
    }

    @Test fun onlyReliableMetadataMayPrecedeTheHandshakeAndRegistrationRunsOnce() {
        val channels = listOf("message","control","reliableinput","unreliableinput","ack")
        fun checkOrder(order: List<String>) {
            val h = ChannelHandshake()
            h.selectInput(true)
            assertTrue(h.onOpen("input").isEmpty())
            val sent = mutableListOf<ChannelMessage>()
            for ((index,name) in order.withIndex()) {
                val batch = if (name == "ack") h.onHandshakeAck() else h.onOpen(name)
                assertEquals(index == order.lastIndex,h.ready)
                assertEquals(index == order.lastIndex, batch.any(h.gamepadSync::startsDelivery))
                if (name == "ack") assertTrue(h.onHandshakeAck().isEmpty())
                else assertTrue(h.onOpen(name).isEmpty())
                sent += batch
            }
            val metadata = sent.single { it.binary }
            assertEquals("reliableinput",metadata.channel)
            assertArrayEquals(byteArrayOf(8,0,1,0,0,0,0,0,0,0,0,0,0,0,0),metadata.bytes)
            assertTrue(h.onHandshakeAck().isEmpty())
        }
        fun permutations(left: List<String>, result: List<String>) {
            if (left.isEmpty()) checkOrder(result)
            else for (name in left) permutations(left-name,result+name)
        }
        permutations(channels, emptyList())
    }

    @Test fun versionsHaveExactHeadersTransitionOrderAnalogSignsAndTrailingSections() {
        for (version in 9..10) {
            val writer = ModernInput(version,version)
            val state = GamepadState(0xffff,1f,-1f,-1f,1f,0.5f,1f)
            val b = writer.packet(state,2)!!
            assertEquals(if (version == 9) 60 else 61,b.remaining())
            assertEquals(512,b.short.toInt())
            assertEquals(2,b.int)
            assertEquals(2.0,b.double,0.0)
            assertEquals(1,b.int)
            assertEquals(1,b.get().toInt())
            assertEquals(0,b.get().toInt())
            repeat(16) { assertEquals(if(it==11) 0 else 1,b.get().toInt()) }
            for (n in listOf(32767,-1,32767,32767,-32767,-32767)) assertEquals(n,b.short.toInt())
            assertEquals(0x3ff7ff,b.int)
            while (b.hasRemaining()) assertEquals(0,b.get().toInt())
        }
    }

    @Test fun lostPressIsCountedInReleaseAndLateAcksCannotMaskLaterInput() {
        val writer = ModernInput(10,9)
        val down = GamepadState(16 or 32768)
        writer.packet(down,0)
        val released = writer.packet(neutral,1)!!
        assertEquals(2,released.get(32).toInt())
        assertEquals(2,released.get(27).toInt())
        assertEquals(0,released.getInt(48))
        for (id in listOf(1,1,3)) assertTrue(writer.consumeAck(ack(id), 5_000_000))
        assertNull(writer.packet(neutral,16))
        val retry = writer.packet(neutral,17)!!
        assertEquals(4,retry.getInt(2))
        assertEquals(2,retry.getInt(14))
        assertArrayEquals(released.array().drop(14).toByteArray(),retry.array().drop(14).toByteArray())
        val accepted = ack(2)
        assertTrue(writer.consumeAck(accepted,20_000_000))
        assertEquals(2,accepted.position())
        assertTrue(writer.diagnostics().contains("acks=2; retries=1; ack_us=19000"))
        assertNull(writer.packet(neutral,33))
        assertEquals(3,writer.packet(down,34)!!.getInt(14))
        assertFalse(writer.consumeAck(ByteBuffer.allocate(6),40_000_000))
        assertFalse(writer.consumeAck(ByteBuffer.allocate(2),40_000_000))
    }

    @Test fun idleRetriesAreBoundedAndSettleDoesNotChangePrecisionOrDuplicateEdges() {
        val writer = ModernInput(9,9)
        val held = GamepadState(buttons=16,leftX=.05f)
        val first = writer.packet(held,0)!!
        val settled = writer.packet(held,16)!!
        assertEquals(first.getShort(40),settled.getShort(40))
        assertEquals(0xc1000,first.getInt(48))
        assertEquals(0x1000,settled.getInt(48))
        for (ms in listOf(32L,48L,64L)) {
            val retry = writer.packet(held,ms)!!
            assertEquals(1,retry.get(32).toInt())
            assertEquals(2,retry.getInt(14))
        }
        assertNull(writer.packet(held,80))
        assertEquals(3,writer.packet(held,564)!!.getInt(14))
        assertEquals(4,writer.packet(neutral,565)!!.getInt(14))
    }

    @Test fun analogResendLeavesRoomForTheNext60HzSampleWithoutHoldingNewCommands() {
        val writer = ModernInput(10,10)
        writer.packet(neutral,0)
        val stick = GamepadState(rightY=.65f)
        writer.packet(stick,1)
        assertNull(writer.packet(stick,17))
        assertEquals(3,writer.packet(stick.copy(buttons=16),18)!!.getInt(14))
        assertEquals(4,writer.packet(neutral,19)!!.getInt(14))
        assertEquals(4,writer.packet(neutral,35)!!.getInt(14))
        assertEquals(5,writer.packet(stick,36)!!.getInt(14))
        assertEquals(5,writer.packet(stick,56)!!.getInt(14))
    }

    @Test fun eachButtonCounterWrapsAsAnUnsignedByteAndOldAcksExpire() {
        val writer = ModernInput(10,10)
        repeat(260) { i ->
            val b = writer.packet(if (i%2 == 0) GamepadState(16) else neutral,i.toLong())!!
            assertEquals((i+1) and 255,b.get(32).toInt() and 255)
        }
        writer.consumeAck(ack(1),300_000_000)
        assertTrue(writer.diagnostics().contains("acks=0;"))
        writer.consumeAck(ack(260),301_000_000)
        assertNull(writer.packet(neutral,305))
    }

    @Test fun cumulativeCountersSurviveLossDuplicateAcksAndWrapDuringComplexInput() {
        val writer = ModernInput(10,10)
        val last = IntArray(16)
        val recovered = IntArray(16)
        val expected = IntArray(16)
        val buttons = intArrayOf(256,512,1024,2048,4,8,16384,32768,4096,8192,2,0,16,32,64,128)
        var bits = 0
        repeat(16_384) { index ->
            val slot = index % buttons.size
            if (buttons[slot] != 0) {
                bits = bits xor buttons[slot]
                expected[slot]++
            }
            val state = GamepadState(bits,leftY=if (index%2 == 0) 1f else -1f,
                rightX=(index%101)*.01f, rightTrigger=if (index%3 == 0) 1f else 0f)
            val packet = writer.encode(state,index*8_000_000L,index*8.0)!!
            // Drop three consecutive datagrams in each complete group of ten.
            if (index % 10 >= 7) return@repeat
            val frameId = packet.getInt(14)
            repeat(16) { i ->
                val count = packet.get(20+i).toInt() and 255
                recovered[i] += (count-last[i]) and 255
                last[i] = count
            }
            assertTrue(writer.consumeAck(ack(frameId),index*8_000_000L+1))
            assertTrue(writer.consumeAck(ack(frameId-1),index*8_000_000L+2))
        }
        assertArrayEquals(expected,recovered)
        assertTrue(writer.diagnostics().contains("acks=11470;"))
    }

    @Test fun reservationRequiresBothCongestionAndActionsAndCannotBeExtendedByMotion() {
        val policy = ModernInputPriority()
        fun wait(ms: Long, full: Boolean = false, motion: Boolean = true) =
            policy.waitNs(ms * 1_000_000L, full, motion)
        assertEquals(0L,wait(1,full=true))
        assertEquals(0L,wait(2)) // no button or trigger yet
        policy.action(3_000_000L)
        assertEquals(2_000_000L,wait(4))
        assertEquals(1_000_000L,wait(5))
        assertEquals(0L,wait(6)) // no drain callbacks
        policy.drained(7_000_000L)
        assertEquals(2_000_000L,wait(8))
        assertEquals(2_000_000L,wait(10))
        assertEquals(1_000_000L,wait(13))
        assertEquals(0L,wait(14))
        assertEquals(2_000_000L,wait(15))
        assertEquals(0L,wait(16,motion=false))
        policy.action(16_000_000L)
        assertTrue(policy.diagnostics().contains("combined_actions=1"))
        assertEquals(0L,wait(117)) // interaction window elapsed
        policy.action(251_000_000L)
        assertEquals(0L,wait(252)) // pressure window elapsed
    }

    @Test fun silentQueueNeedsRepeatedPressureForLongerReservationAndNeverHoldsAnEdge() {
        val policy = ModernInputPriority()
        fun wait(ms: Long, full: Boolean = false, motion: Boolean = true) =
            policy.waitNs(ms*1_000_000L,full,motion)
        policy.action(0L)
        assertEquals(0L,wait(1,full=true))
        assertEquals(0L,wait(4,full=true))
        for (t in listOf(5L,7L,9L)) assertEquals(2_000_000L,wait(t))
        assertEquals(0L,wait(11))
        assertEquals(2_000_000L,wait(12))
        assertEquals(0L,wait(13,motion=false))
        assertEquals(2_000_000L,wait(70))
        assertEquals(0L,wait(72))
    }

    @Test fun onlyFastContinuousStickSamplesCanShareTheNextButtonPacket() {
        val held = GamepadState(leftX=.4f,rightY=-.8f)
        fun mayShare(next: GamepadState, ms: Long = 8L): Boolean {
            val buffer = GamepadInputBuffer(modern=true)
            buffer.update(held,0)
            buffer.next(0)
            buffer.update(next,ms*1_000_000L)
            return buffer.replaceableMotion()
        }
        val motion = held.copy(leftX=.5f)
        assertTrue(mayShare(motion))
        assertFalse(mayShare(motion,16))
        assertFalse(mayShare(motion.copy(buttons=16)))
        assertFalse(mayShare(motion.copy(leftTrigger=.4f)))
        assertFalse(mayShare(motion.copy(rightY=0f)))
        assertFalse(mayShare(motion.copy(rightY=.1f)))
        assertFalse(mayShare(motion.copy(leftY=.3f)))
        assertFalse(mayShare(neutral))
    }

    @Test fun simultaneousV2EdgesShareOneSnapshotAndEachKeepsItsOwnCounter() {
        for (version in 9..10) {
            val buffer = GamepadInputBuffer(modern=true)
            val writer = ModernInput(version,version)
            val keys = 0x1030
            val press = GamepadState(buttons=keys,leftTrigger=.8f)
            val events = listOf(GamepadState(16),GamepadState(48),GamepadState(keys),press,
                press.copy(buttons=0x1020),press.copy(buttons=0x1000),press.copy(buttons=0),neutral)
            for ((i,state) in events.withIndex()) buffer.update(state,i*200_000L,i*200_000L)
            for ((i,expected) in listOf(press,neutral).withIndex()) {
                val sent = buffer.next(4_000_000L)
                assertEquals(expected,sent)
                assertEquals(4,buffer.dispatchedCount)
                assertEquals(1_200_000L,buffer.dispatchedOffsetNs)
                val packet = writer.packet(sent,4L+i)!!
                for (position in listOf(28,32,33)) assertEquals(i+1,packet.get(position).toInt())
                assertEquals(GamepadPacket.trigger(expected.leftTrigger),packet.getShort(36))
            }
            assertFalse(buffer.hasEdges())
        }
    }

    @Test fun chordsNeverMergeTapsRollsSystemKeysUnknownTimingOrLegacyReports() {
        fun check(masks: List<Int>, source: Long = 0L, arrival: Long = 0L, modern: Boolean = true) {
            val buffer = GamepadInputBuffer(modern)
            for ((i,mask) in masks.withIndex()) buffer.update(GamepadState(mask),i*arrival,i*source)
            for (mask in masks) assertEquals(mask,buffer.next(4_000_000L).buttons)
            assertFalse(buffer.hasEdges())
        }
        check(listOf(16,0,16))
        check(listOf(16,32,64))
        check(listOf(16,16 or 0x100))
        check(listOf(4,20))
        check(listOf(16,48),source=1_100_000L)
        check(listOf(16,48),arrival=1_100_000L)
        check(listOf(16,48),source=-1L)
        check(listOf(16,48),modern=false)
    }

    @Test fun joinedEdgesKeepTheirOwnQueueTimesAndCancelStillCentersThePad() {
        val now = AtomicLong(1_000_000L)
        val packets = LinkedBlockingQueue<ByteBuffer>()
        val pump = RealtimeInputPump({0L},{ b ->
            packets.offer(ByteBuffer.wrap(b.array().clone()).order(ByteOrder.LITTLE_ENDIAN))
        },{ fail("send") },clockNs=now::get,modern=ModernInput(10,10))
        fun next() = packets.poll(2,TimeUnit.SECONDS) ?: throw AssertionError("lost input")
        try {
            pump.update(GamepadState(16),eventNs=now.get())
            now.addAndGet(500_000L)
            pump.update(GamepadState(48),eventNs=now.get())
            now.set(3_000_000L)
            pump.start()
            val pressed = next()
            assertEquals(1,pressed.get(32).toInt())
            assertEquals(1,pressed.get(33).toInt())
            pump.resetGamepads()
            assertEquals(0,next().getInt(48))
        } finally { pump.close() }
        assertEquals(2L,pump.metrics.acceptedEdges)
        assertEquals(3_500_000L,pump.metrics.edgeTotalNs)
        assertEquals(2_000_000L,pump.metrics.edgeMaxNs)
        assertTrue("chord_edges=1" in pump.priorityDiagnostics())
    }

    @Test fun v2PreservesSixteenRecentEdgesWithoutReplayingExpiredInput() {
        val buffer = GamepadInputBuffer(modern=true)
        repeat(16) { i -> buffer.update(GamepadState(buttons=if(i%2==0) 16 else 0),i*2_000_000L) }
        repeat(16) { i -> assertEquals(if(i%2==0) 16 else 0,buffer.next(35_000_000L).buttons) }
        assertEquals(0L,buffer.coalescedEdges)
        buffer.update(GamepadState(buttons=32),40_000_000L)
        buffer.update(neutral,45_000_000L)
        assertEquals(neutral,buffer.next(150_000_000L))
        assertEquals(2L,buffer.expiredEdges)
    }

    @Test fun pendingStickTravelsWithReleaseEvenBeforeTheChannelDrains() {
        val writer = ModernInput(10,10)
        val queued = AtomicLong(122)
        val now = AtomicLong(1_000_000L)
        val packets = LinkedBlockingQueue<ByteBuffer>()
        val pump = RealtimeInputPump(queued::get,{ b ->
            packets.offer(ByteBuffer.wrap(b.array().clone()).order(ByteOrder.LITTLE_ENDIAN))
        },{ fail("send") },clockNs=now::get,modern=writer)
        fun next() = packets.poll(2,TimeUnit.SECONDS) ?: throw AssertionError("lost input")
        fun await(condition: () -> Boolean) {
            val end = System.nanoTime()+TimeUnit.SECONDS.toNanos(2)
            while (!condition() && System.nanoTime()<end) Thread.yield()
            assertTrue(condition())
        }
        val down = GamepadState(buttons=16,leftX=.5f)
        try {
            pump.update(down)
            pump.start()
            await { pump.metrics.backpressureSkips>0 }
            queued.set(61)
            pump.onBufferedAmountChange()
            assertEquals(1,next().get(32).toInt())
            now.set(9_000_000L)
            pump.update(down.copy(leftX=.7f))
            await { "slot_reservations=1;" in pump.priorityDiagnostics() }
            assertTrue(packets.isEmpty())
            now.set(10_000_000L)
            pump.update(GamepadState(leftX=.8f))
            val packet = next()
            assertEquals(2,packet.get(32).toInt())
            assertEquals(GamepadPacket.axis(.8f),packet.getShort(40))
            assertTrue(packets.isEmpty())
        } finally { pump.close() }
        assertEquals(2L,pump.metrics.acceptedEdges)
        assertTrue(pump.priorityDiagnostics().contains("combined_actions=1"))
    }

    @Test fun pairedV2EdgesReuseOnlyOneSlotAfterAnEmptyRead() {
        for (version in listOf(9, 10)) for (preloaded in listOf(false, true)) {
            val writer = ModernInput(version, version)
            val size = writer.size.toLong()
            val amount = AtomicLong(if (preloaded) size else 0)
            val checks = AtomicLong()
            val full = java.util.concurrent.CountDownLatch(1)
            val packets = LinkedBlockingQueue<Pair<Long, Int>>()
            val pump = RealtimeInputPump({
                checks.incrementAndGet()
                amount.get().also { if (it >= 2 * size) full.countDown() }
            }, { data ->
                val bytes = amount.addAndGet(data.remaining().toLong())
                packets.add(bytes to data.get(32).toInt())
                true
            }, { fail("send") }, clockNs = { 1_000_000L }, modern = writer)
            try {
                pump.update(GamepadState(buttons = 16))
                pump.update(neutral)
                pump.update(GamepadState(buttons = 16))
                pump.start()
                assertTrue(full.await(2, TimeUnit.SECONDS))
                assertEquals((if (preloaded) 2 * size else size) to 1, packets.remove())
                if (!preloaded) assertEquals(2 * size to 2, packets.remove())
                assertTrue(packets.isEmpty())
                assertEquals(2L, checks.get())
                amount.set(0)
                pump.onBufferedAmountChange()
                if (preloaded) assertEquals(size to 2, packets.poll(2, TimeUnit.SECONDS))
                assertEquals((if (preloaded) 2 * size else size) to 3, packets.poll(2, TimeUnit.SECONDS))
                assertTrue("slot_reuses=1" in pump.priorityDiagnostics())
            } finally { pump.close() }
            assertEquals(3L, pump.metrics.acceptedEdges)
        }
    }

    @Test fun pumpResumesAfterCongestionAndCentersHeldInputOnMenu() {
        val writer = ModernInput(10,10)
        val queued = AtomicLong(122)
        val now = AtomicLong(1_000_000L)
        val packets = LinkedBlockingQueue<ByteBuffer>()
        val pump = RealtimeInputPump(queued::get,{ b ->
            packets.offer(ByteBuffer.wrap(b.array().clone()).order(ByteOrder.LITTLE_ENDIAN))
        },{ fail("send") },clockNs=now::get,modern=writer)
        fun next() = packets.poll(2,TimeUnit.SECONDS) ?: throw AssertionError("lost input")
        try {
            pump.update(GamepadState(16,leftX=.1f))
            pump.update(GamepadState(0,leftX=.9f,rightTrigger=1f))
            pump.start()
            queued.set(0)
            now.addAndGet(4_000_000)
            pump.onBufferedAmountChange()
            assertEquals(1,next().get(32).toInt())
            val release = next()
            assertEquals(2,release.get(32).toInt())
            assertEquals(65535,release.getShort(38).toInt() and 65535)
            assertTrue(release.getShort(40)>29000)
            pump.resetInput(false)
            val centered = next()
            assertEquals(0,centered.getInt(48))
            assertEquals(0,centered.getInt(40))
        } finally { pump.close() }
        assertEquals(2L,pump.metrics.acceptedEdges)
    }
}
