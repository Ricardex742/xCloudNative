package com.xcloud.tclnative.webrtc

import com.xcloud.tclnative.i18n.UiText

import java.util.ArrayDeque

data class TouchInputDimensions(val width: Int, val height: Int) {
    init { require(width in 1..16384 && height in 1..16384) }
}

data class NativePointer(val id: Int, val x: Float, val y: Float, val type: Int, val pressure: Float = 1f,
                         val width: Float = 1f/1920, val height: Float = 1f/1080) {
    init { require(id in 0..32 && type in 1..3 && x.isFinite() && y.isFinite() && pressure.isFinite() &&
        width.isFinite() && height.isFinite() && width >= 0 && height >= 0) }
}

/** Keep contact transitions, coalesce motion, and resync contacts after a stalled channel overflows. */
class NativeTouchBuffer {
    private val queue=ArrayDeque<List<NativePointer>>()
    private val active=mutableMapOf<Int,NativePointer>()
    private val known=mutableMapOf<Int,NativePointer>()
    // Includes a batch in send(). Only this sender consumes the queue, and send failure stops it.
    private val dispatched = mutableMapOf<Int, NativePointer>()
    private var receivedDown=0L; private var receivedUp=0L; private var receivedMove=0L
    private var sentDown=0L; private var sentUp=0L; private var sentMove=0L
    private var mergedMoves=0L; private var resyncs=0L; private var peakBatches=0
    @Synchronized fun add(events: List<NativePointer>) {
        require(events.size<=10)
        if(events.isEmpty()) return
        for (pointer in events) {
            when (pointer.type) {
                1 -> receivedDown++
                2 -> receivedUp++
                3 -> receivedMove++
            }
            known[pointer.id] = pointer
            if (pointer.type == 2) active.remove(pointer.id) else active[pointer.id] = pointer
        }
        val previous = queue.peekLast()
        if(events.all { it.type==3 } && previous?.all { it.type==3 }==true) {
            // Partial updates may concern different fingers: keep each one's latest position.
            val latest = if (previous.all { old -> events.any { it.id == old.id } }) {
                events.toList()
            } else {
                val byId = LinkedHashMap<Int, NativePointer>(previous.size + events.size)
                for (pointer in previous) byId[pointer.id] = pointer
                for (pointer in events) byId[pointer.id] = pointer
                byId.values.toList()
            }
            if(latest.size<=10) {
                mergedMoves+=previous.size+events.size-latest.size
                queue.removeLast();queue.addLast(latest)
            } else queue.addLast(events.toList())
        } else queue.addLast(events.toList())
        peakBatches=maxOf(peakBatches,queue.size)
        if(queue.size>32) {
            resyncs++
            queue.clear()
            known.values.map { it.copy(type=2,pressure=0f) }.chunked(10).forEach(queue::addLast)
            active.values.map { it.copy(type=1) }.chunked(10).forEach(queue::addLast)
        }
    }
    @Synchronized fun next(): List<NativePointer> = if(queue.isEmpty()) emptyList() else queue.removeFirst().also { batch ->
        for (pointer in batch) {
            if (pointer.type == 2) {
                dispatched.remove(pointer.id)
                if (pointer.id !in active) known.remove(pointer.id)
            } else dispatched[pointer.id] = pointer
        }
    }
    @Synchronized fun pending() = queue.isNotEmpty()
    @Synchronized fun nextCount() = queue.peekFirst()?.size ?: 0
    /** Called only after DataChannel.send accepted the actual packet; not a game acknowledgement. */
    @Synchronized fun accepted(events: List<NativePointer>) {
        for (pointer in events) {
            when (pointer.type) {
                1 -> sentDown++
                2 -> sentUp++
                3 -> sentMove++
            }
        }
    }
    @Synchronized fun diagnostics(): String = UiText.join(UiText.text("Fila de toque nativo: entrada D/U/M {0}/{1}/{2}; ",UiText.nested(receivedDown),UiText.nested(receivedUp),UiText.nested(receivedMove)),"aceitos pelo canal D/U/M $sentDown/$sentUp/$sentMove; lotes pendentes ${queue.size}, pico $peakBatches; ",UiText.text("movimentos consolidados {0}; ressincronizações {1}",UiText.nested(mergedMoves),UiText.nested(resyncs)))
    @Synchronized fun release() {
        // Focus loss / mode change cancels pending gestures. Keep only necessary releases.
        queue.clear()
        known.clear()
        active.clear()
        for ((id, pointer) in dispatched) known[id] = pointer.copy(type = 2, pressure = 0f)
        known.values.chunked(10).forEach(queue::addLast)
    }
}
