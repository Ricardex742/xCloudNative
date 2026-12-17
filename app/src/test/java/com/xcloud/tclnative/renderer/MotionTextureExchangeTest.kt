package com.xcloud.tclnative.renderer

import org.junit.Assert.*
import org.junit.Test

class MotionTextureExchangeTest {
    private val events = mutableListOf<String>()
    private var count = 0
    private var rejectInsert = 0
    private var rejectWait = 0
    private val exchange = MotionTextureExchange(insert = {
        val id = ++count
        events += "signal$id"
        if (rejectInsert == id) null else object : MotionFence {
            override fun waitOnGpu(): Boolean {
                events += "wait$id"
                return id != rejectWait
            }
            override fun close() { events += "close$id" }
        }
    }, finish = { events += "finish" })

    @Test fun drawAndRecycleWaitInOppositeDirectionsAndOnlyFenceTheLastRead() {
        assertTrue(exchange.publish(11))
        exchange.draw(3) { assertFalse(it) }
        repeat(2) { exchange.draw(11) { assertTrue(it); events += "draw" } }
        assertTrue(exchange.recycle(11))
        assertEquals(listOf("signal1","wait1","close1","draw","signal2","draw","close2","signal3",
            "wait3","close3"), events)
        assertEquals(1L, exchange.queued.get())
        assertEquals(1L, exchange.drawn.get())
        assertEquals(0L, exchange.discarded.get())
    }

    @Test fun droppedFrameCanBeReusedWithoutWaitingOrDisturbingOtherSlots() {
        assertTrue(exchange.publish(7))
        assertTrue(exchange.publish(8))
        assertTrue(exchange.recycle(7))
        assertTrue(exchange.publish(7))
        exchange.draw(8) { assertTrue(it) }
        assertTrue(exchange.recycle(8))
        assertTrue(exchange.recycle(7))
        assertEquals(listOf("signal1","signal2","close1","signal3","wait2","close2","signal4",
            "wait4","close4","close3"), events)
        assertEquals(2L, exchange.discarded.get())
    }

    @Test fun failedReadyWaitNeverSamplesAndDisablesFutureHandoffs() {
        rejectWait = 1
        assertTrue(exchange.publish(4))
        repeat(2) { exchange.draw(4) { fail("unready texture") } }
        assertTrue(exchange.recycle(4))
        assertFalse(exchange.publish(4))
        assertEquals(1L, exchange.failures.get())
        assertEquals(1L, exchange.discarded.get())
        assertEquals(listOf("signal1","wait1","close1"), events)
    }

    @Test fun failedReturnWaitRetiresTheSlot() {
        rejectWait = 2
        assertTrue(exchange.publish(4))
        exchange.draw(4) { assertTrue(it) }
        assertFalse(exchange.recycle(4))
        assertFalse(exchange.available)
        assertEquals(1L, exchange.failures.get())
    }

    @Test fun missingReturnSignalDrainsRendererAndSwitchesToSynchronousHandoffs() {
        rejectInsert = 2
        assertTrue(exchange.publish(4))
        exchange.draw(4) { assertTrue(it) }
        assertTrue(exchange.recycle(4))
        assertFalse(exchange.publish(4))
        assertEquals(listOf("signal1","wait1","close1","signal2","finish"), events)
    }

    @Test fun missingProducerSignalLeavesNoLease() {
        rejectInsert = 1
        assertFalse(exchange.publish(4))
        exchange.draw(4) { assertFalse(it) }
        assertTrue(exchange.recycle(4))
        assertEquals(0L, exchange.queued.get())
    }
}
