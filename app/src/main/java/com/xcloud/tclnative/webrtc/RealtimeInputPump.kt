package com.xcloud.tclnative.webrtc

import com.xcloud.tclnative.touch.TouchRouteTrace
import com.xcloud.tclnative.diagnostics.NativeLatencyTrace
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport

/** Preserve short button presses while coalescing analog motion into its latest position. */
class GamepadInputBuffer(private val modern: Boolean = false) {
    // Preserve an extra burst on V2. Only an isolated completed tap may
    // cross the usual 100 ms cutoff, and cancellation always clears it.
    private val capacity = if (modern) 16 else 8
    private var lastMotionNs = Long.MIN_VALUE
    private var fastMotion = false
    private val neutral = GamepadState()
    private var latest = neutral
    private var dispatched = neutral
    private var neutralPending = false
    internal var dispatchedEdgeNs = Long.MIN_VALUE
        private set
    private class Edge(val buttons: Int, var leftTrigger: Float, var rightTrigger: Float, val queuedAtNs: Long,
                       val eventNs: Long, val button: Boolean, val trigger: Boolean) {
        var simultaneous: Edge? = null
        fun digital() = buttons or (if (leftTrigger > 0f) 0x10000 else 0) or
            (if (rightTrigger > 0f) 0x20000 else 0)
    }
    internal var dispatchedCount = 0
        private set
    internal var dispatchedOffsetNs = 0L
        private set
    private var stickNs = -1L
    private var stickEvent = -1L
    private var sentStickNs = -1L
    private var sentStickEvent = -1L
    private var sentEdge: Edge? = null
    private val edges = ArrayDeque<Edge>()
    private var motionPending=false
    var coalescedEdges = 0L
        private set
    var expiredEdges = 0L
        private set
    @Synchronized fun update(state: GamepadState, nowNs: Long = System.nanoTime(), eventNs: Long = -1,
                             trace: NativeLatencyTrace? = null): Boolean {
        val button = state.buttons != latest.buttons
        val trigger = (state.leftTrigger>0)!=(latest.leftTrigger>0) || (state.rightTrigger>0)!=(latest.rightTrigger>0)
        val edge = button || trigger
        val stick = state.leftX!=latest.leftX || state.leftY!=latest.leftY || state.rightX!=latest.rightX || state.rightY!=latest.rightY
        if (stick && trace != null) {
            if (stickNs >= 0) trace.replaced(nowNs)
            stickNs = nowNs
            stickEvent = eventNs
        }
        val motion = stick || state.leftTrigger!=latest.leftTrigger || state.rightTrigger!=latest.rightTrigger
        if (modern && stick) {
            fastMotion = lastMotionNs != Long.MIN_VALUE && nowNs - lastMotionNs in 0..12_000_000L
            lastMotionNs = nowNs
        }
        motionPending=motionPending || motion
        // Strength changes within the same held press are analog motion, not a replay queue.
        if(edges.isNotEmpty() && state.leftTrigger>0 && latest.leftTrigger>0 && state.leftTrigger != latest.leftTrigger) {
            val pending=edges.descendingIterator()
            while(pending.hasNext()) { val e=pending.next(); if(e.leftTrigger==0f) break; e.leftTrigger=state.leftTrigger }
        }
        if(edges.isNotEmpty() && state.rightTrigger>0 && latest.rightTrigger>0 && state.rightTrigger != latest.rightTrigger) {
            val pending=edges.descendingIterator()
            while(pending.hasNext()) { val e=pending.next(); if(e.rightTrigger==0f) break; e.rightTrigger=state.rightTrigger }
        }
        latest = state
        if (edge) {
            if (edges.size == capacity) {
                edges.removeFirst()
                coalescedEdges++
            }
            edges.addLast(Edge(state.buttons,state.leftTrigger,state.rightTrigger,nowNs,eventNs,button,trigger))
        }
        return edge || motion
    }
    // Also check the latest state: a stale edge may have expired while the
    // previous (different) report was still on the wire.
    @Synchronized fun isRefresh(previous: GamepadState?) = !hasUrgent() && latest == previous
    // An analog sample may travel with the next edge. Never postpone a
    // release, stick recenter or a direction reversal into the opposite half.
    @Synchronized internal fun replaceableMotion(): Boolean {
        if (!motionPending || !fastMotion || hasEdges()) return false
        return latest.leftTrigger == dispatched.leftTrigger && latest.rightTrigger == dispatched.rightTrigger &&
            sameDirection(dispatched.leftX, latest.leftX) && sameDirection(dispatched.leftY, latest.leftY) &&
            sameDirection(dispatched.rightX, latest.rightX) && sameDirection(dispatched.rightY, latest.rightY)
    }

    private fun sameDirection(before: Float, after: Float) = before == after || before * after > 0f

    @Synchronized internal fun pendingWork(): PadWork = when {
        edges.size > 1 -> PadWork.BURST
        neutralPending || edges.isNotEmpty() -> PadWork.BUTTON
        motionPending -> PadWork.MOTION
        else -> PadWork.NONE
    }

    @Synchronized fun hasEdges() = neutralPending || edges.isNotEmpty()
    @Synchronized fun hasUrgent() = neutralPending || edges.isNotEmpty() || motionPending

    @Synchronized fun cancel(disconnected: Boolean = false) {
        discardBacklog()
        latest = neutral
        if (disconnected) dispatched = neutral
        // Independent of the edge queue: don't expire a release or mix in motion after focus returns.
        neutralPending = dispatched != neutral
    }

    @Synchronized fun next(nowNs: Long = System.nanoTime()) = takeNext(nowNs)

    // Read time after the JNI capacity check, but only if there are actual transitions to age.
    @Synchronized internal fun nextForSend(clockNs: () -> Long) =
        takeNext(if (edges.isEmpty()) 0L else clockNs())

    private fun takeNext(nowNs: Long): GamepadState {
        dispatchedEdgeNs = Long.MIN_VALUE
        dispatchedCount = 0
        dispatchedOffsetNs = 0L
        sentEdge = null
        sentStickNs = -1
        if (neutralPending) {
            neutralPending = false
            dispatched = neutral
            return neutral
        }
        motionPending=false
        if (edges.isNotEmpty()) expireEdges(nowNs)
        sentStickNs = stickNs
        sentStickEvent = stickEvent
        stickNs = -1
        val edge = edges.pollFirst()
        sentEdge = edge
        dispatched = if (edge == null) latest else {
            dispatchedEdgeNs = edge.queuedAtNs
            dispatchedCount = 1
            val last = if (modern && edges.isNotEmpty() && edge.eventNs >= 0) chord(edge) else edge
            latest.copy(buttons=last.buttons,leftTrigger=last.leftTrigger,rightTrigger=last.rightTrigger)
        }
        return dispatched
    }
    // The Android dispatcher can split one physical chord into several callbacks.
    // Only combine already pending, distinct presses OR distinct releases. The
    // first event never waits for partners. Preserve taps, rolls and system keys.
    private fun chord(first: Edge): Edge {
        val before = dispatchedMask()
        var mask = first.digital()
        val delta = mask xor before
        if (delta == 0 || delta and CHORD_MASK.inv() != 0) return first
        val down = delta and mask != 0
        if (down && delta and before != 0) return first
        var last = first
        var earliest = first.eventNs
        var latestEvent = earliest
        while (dispatchedCount < 4) {
            val next = edges.peekFirst() ?: break
            val offset = next.queuedAtNs - first.queuedAtNs
            earliest = minOf(earliest, next.eventNs)
            latestEvent = maxOf(latestEvent, next.eventNs)
            if (offset !in 0..CHORD_NS || earliest < 0 || latestEvent - earliest > CHORD_NS) break
            val bits = next.digital()
            val change = mask xor bits
            if (change == 0 || change and CHORD_MASK.inv() != 0 ||
                change and (if (down) mask else bits) != 0) break
            edges.removeFirst()
            last.simultaneous = next
            last = next
            mask = bits
            dispatchedCount++
            dispatchedOffsetNs += offset
        }
        return last
    }

    // Only the sending thread touches the dispatched fields. A concurrent
    // update while send() is in JNI belongs to the next packet.
    internal fun accepted(trace: NativeLatencyTrace, ns: Long) {
        var edge = sentEdge
        while (edge != null) {
            trace.accepted(ns, edge.queuedAtNs, edge.eventNs, edge.button, edge.trigger, false)
            edge = edge.simultaneous
        }
        if (sentStickNs >= 0) trace.accepted(ns, sentStickNs, sentStickEvent, false, false, true)
    }
    @Synchronized fun expireEdges(nowNs: Long) {
        while (edges.isNotEmpty()) {
            val first = edges.first
            val age = nowNs - first.queuedAtNs
            if (age <= MAX_EDGE_AGE_NS) break
            // A completed tap can straddle the expiry boundary during a stall.
            // Keep only an isolated action and its still-fresh inverse up to
            // the hard limit. Never wait for a release or extend a backlog.
            if (modern && age <= MAX_EDGE_AGE_NS + TAP_GRACE_NS && edges.size == 2 &&
                completedTap(first, edges.last, nowNs)) break
            edges.removeFirst()
            expiredEdges++
            coalescedEdges++
        }
    }
    private fun dispatchedMask() = dispatched.buttons or
        (if (dispatched.leftTrigger > 0f) 0x10000 else 0) or
        (if (dispatched.rightTrigger > 0f) 0x20000 else 0)

    private fun completedTap(press: Edge, release: Edge, now: Long): Boolean {
        if (release.queuedAtNs < press.queuedAtNs || now - release.queuedAtNs !in 0..MAX_EDGE_AGE_NS)
            return false
        val before = dispatchedMask()
        val added = press.digital() xor before
        if (added == 0 || added and CHORD_MASK.inv() != 0 || added and before != 0 ||
            release.digital() != before) return false
        // One action and one trigger can come from a single pad sample.
        // Never resurrect a button roll, both triggers or a system chord.
        val button = added and 0xffff
        val trigger = added ushr 16
        return button and (button - 1) == 0 && trigger and (trigger - 1) == 0
    }
    @Synchronized fun discardBacklog() {
        lastMotionNs = Long.MIN_VALUE
        fastMotion = false
        coalescedEdges += edges.size
        edges.clear()
        stickNs = -1
        motionPending=false
    }

    private companion object {
        const val CHORD_NS = 1_000_000L
        const val CHORD_MASK = 0x3f0f0 // ABXY, shoulders, stick clicks and both triggers
        const val MAX_EDGE_AGE_NS = 100_000_000L
        // A 100 ms cutoff falls inside the sixth frame at 59.94 Hz.
        // Cover the next refresh and scheduler jitter, capped at 120 ms total.
        const val TAP_GRACE_NS = 20_000_000L
    }
}

data class InputMetrics(val bufferedBytes: Long = 0, val maxSchedulerDelayMs: Double = 0.0,
                        val backpressureSkips: Long = 0, val coalescedEdges: Long = 0, val sentState: GamepadState = GamepadState(),
                        val pointerEventsSent: Long=0,val sentBytes: Long=0,val idleReportsSent: Long=0,val initialStateReportsSent: Long=0,
                        val xboxPresses: Long=0,val xboxReleases: Long=0,val expiredGamepadEdges: Long=0,
                        val polls: Long=0,val neutralGamepadReports: Long=0,
                        val earlyDrainSends: Long = 0, val acceptedEdges: Long = 0,
                        val edgeTotalNs: Long = 0, val edgeMaxNs: Long = 0, val stickInterruptions: Long = 0) {
    fun queueDiagnostics(): String {
        val mean = if (acceptedEdges == 0L) "n/d" else (edgeTotalNs / acceptedEdges / 1000).toString()
        val peak = if (acceptedEdges == 0L) "n/d" else (edgeMaxNs / 1000).toString()
        return "INPUT_QUEUE/edges=$acceptedEdges; mean_us=$mean; max_us=$peak; early_sends=$earlyDrainSends; ui_stalls=$stickInterruptions"
    }
}

/** Native sends run independently from decoder/default-coroutine CPU load. Never catch up by replaying old ticks. */
internal class RealtimeInputPump(
    private val bufferedAmount: () -> Long,
    // The sink consumes the readable range synchronously and must not retain the buffer.
    private val send: (ByteBuffer) -> Boolean,
    private val onFailure: () -> Unit,
    private val prioritize: () -> Unit = {},
    initialGamepads: Set<Int> = setOf(0),
    private val touch: NativeTouchBuffer = NativeTouchBuffer(),
    private val inputHz: Int = INPUT_HZ,
    initialTouchDimensions: TouchInputDimensions? = null,
    private val desktop: DesktopInputBuffer = DesktopInputBuffer(),
    private val idleReports: Boolean = false,
    private val initializeTouchSlot: Boolean = false,
    private val clockNs: () -> Long = System::nanoTime,
    private val tryIdleGamepadCadence: Boolean = false,
    private val responsivePad: Boolean = false,
    private val latency: NativeLatencyTrace? = null,
    private val dispatchGuard: PadDispatchGuard? = null,
    private val modern: ModernInput? = null
) {
    init { require(inputHz in 60..INPUT_HZ) }
    private val running = AtomicBoolean(false)
    private val buffers = Array(4) { GamepadInputBuffer(modern != null) }
    private val active = initialGamepads.toMutableSet()
    private val revisions = LongArray(4)
    private var officialTouchSlots = 0
    private val officialTouchTrace = TouchRouteTrace()
    internal fun officialTouchDiagnostics() = "TOUCH_HUD_CHANNEL/${officialTouchTrace.diagnostics()}"
    private val retireAfterNeutral = mutableMapOf<Int,Long>()
    private val lock = Any()
    // The server sends coordinate metadata even to controller-only TVs.
    // responsivePad is negotiated only without touch, desktop or Remote Play.
    @Volatile private var touchDimensions = if (responsivePad || modern != null) null else initialTouchDimensions
    @Volatile private var thread: Thread? = null
    @Volatile private var watchingDrain = false
    @Volatile private var amountChanged = false
    private val priority = if (modern != null) ModernInputPriority() else null

    private val retry = InputQueueRetry(modern != null)
    @Volatile private var joinedEdges = 0L
    @Volatile private var reusedSlots = 0L
    internal fun priorityDiagnostics() = priority?.let { it.diagnostics() + "; chord_edges=$joinedEdges; slot_reuses=$reusedSlots" }.orEmpty()

    // A WebRTC callback is only a hint. Never send, query JNI or wait on the signaling thread.
    fun onBufferedAmountChange() {
        if (watchingDrain && !amountChanged) {
            val now = clockNs()
            priority?.drained(now)
            retry.drained(now)
            amountChanged = true
            thread?.let(LockSupport::unpark)
        }
    }

    @Volatile var metrics = InputMetrics()
        private set
    fun update(state: GamepadState, index: Int = 0, officialTouch: Boolean = false, eventNs: Long = -1,
               androidPrimary: Boolean = false) {
        require(index in 0..3)
        synchronized(lock) {
            val bit = 1 shl index
            officialTouchSlots = if (officialTouch) officialTouchSlots or bit else officialTouchSlots and bit.inv()
            revisions[index]++;retireAfterNeutral.remove(index)
            val now = clockNs()
            if (index == 0) dispatchGuard?.observe(state, androidPrimary, now, eventNs)
            active.add(index)
            if (buffers[index].update(state, now, eventNs, latency)) {
                // A channel can drain without a callback while an unchanged report
                // is parked. Allow a fresh command to recheck capacity immediately.
                if ((responsivePad || modern != null) && watchingDrain) amountChanged = true
                thread?.let(LockSupport::unpark)
            }
        }
    }
    fun desktopKey(key: NativeKey) { desktop.key(key);thread?.let(LockSupport::unpark) }
    fun desktopMouse(mouse: NativeMouse) { desktop.mouse(mouse);thread?.let(LockSupport::unpark) }
    fun releaseDesktop() { desktop.release();thread?.let(LockSupport::unpark) }
    fun resetGamepads() = synchronized(lock) {
        for (index in active) buffers[index].cancel()
        dispatchGuard?.observe(GamepadState(),false,clockNs(),-1)
        if (modern != null && watchingDrain) amountChanged = true
        thread?.let(LockSupport::unpark)
    }

    fun resetInput(desktopActive: Boolean) = synchronized(lock) {
        // Cancel every input source before waking the sender from a focus transition.
        touch.release()
        if (desktopActive) desktop.release()
        resetGamepads()
    }

    fun resetPrimary() = synchronized(lock) {
        if (0 in active) buffers[0].cancel()
        dispatchGuard?.observe(GamepadState(),false,clockNs(),-1)
        if (modern != null && watchingDrain) amountChanged = true
        thread?.let(LockSupport::unpark)
    }

    fun remove(index: Int) = synchronized(lock) {
        active.remove(index)
        if (index == 0) dispatchGuard?.observe(GamepadState(),false,clockNs(),-1)
        retireAfterNeutral.remove(index)
        revisions[index]++
        buffers[index].cancel(disconnected = true)
    }
    /** Auxiliary aim must release its stick before becoming idle. The touch slot stays connected. */
    fun releaseAfterNeutral(index: Int=0, preserveButtonEdges: Boolean = false) {
        require(index in 0..3)
        synchronized(lock) {
            if(index !in active || index in retireAfterNeutral) return
            if (preserveButtonEdges) buffers[index].update(GamepadState(), clockNs())
            else buffers[index].cancel()
            retireAfterNeutral[index]=++revisions[index]
            thread?.let(LockSupport::unpark)
        }
    }
    fun pointers(events: List<NativePointer>) { touch.add(events); thread?.let(LockSupport::unpark) }
    fun setTouchDimensions(dimensions: TouchInputDimensions) {
        if (responsivePad || modern != null) return
        touchDimensions = dimensions
        thread?.let(LockSupport::unpark)
    }
    fun releaseTouch() { touch.release(); thread?.let(LockSupport::unpark) }
    fun start() {
        check(running.compareAndSet(false, true))
        val worker = Thread({
            var publishFinalMetrics: (() -> Unit)? = null
            try {
                prioritize()
                val period = 1_000_000_000L / inputHz
                val idlePeriod = 1_000_000_000L / 60
                // One unchanged TV report per 60 Hz frame. Live input is event driven.
                // A change wakes the worker and bypasses this deadline, including
                // releases, trigger pressure changes and simultaneous sticks.
                val heldPeriod = maxOf(period, idlePeriod)
                val started = clockNs()
                var lastReportAt=started
                var initialStatePending=initializeTouchSlot
                var deadline = started
                var sequence = 1 // Client metadata has already used sequence 0.
                var skipped = 0L
                var polls = 0L
                var neutralGamepadReports = 0L
                val edgeTimes = LongArray(buffers.size)
                var acceptedEdges = 0L
                var edgeTotalNs = 0L
                var edgeMaxNs = 0L
                var earlyDrainSends = 0L
                var maxDelay = 0.0
                var windowStarted = started
                var backpressured = false
                var savingSlot = false
                var spareSlot = false
                val writer = GamepadPacket.Writer()
                val states = HashMap<Int, GamepadState>(4)
                val retirementRevisions = LongArray(4)
                val neutral = GamepadState()
                var sentState = neutral
                var pointerEventsSent = 0L
                var sentBytes = 0L
                var idleReportsSent = 0L
                var initialStateReportsSent = 0L
                var xboxPresses = 0L
                var xboxReleases = 0L
                var xboxHeld = 0
                val lastTouchMask = IntArray(4)
                var queued = 0L
                var lastSnapshot = started - METRICS_INTERVAL_NS
                var publishedBackpressure = false
                fun publishMetrics(now: Long) {
                    synchronized(lock) {
                        metrics = InputMetrics(bufferedBytes = queued, maxSchedulerDelayMs = maxDelay,
                            backpressureSkips = skipped, coalescedEdges = buffers.sumOf { it.coalescedEdges },
                            sentState = sentState, pointerEventsSent = pointerEventsSent, sentBytes = sentBytes,
                            idleReportsSent = idleReportsSent, initialStateReportsSent = initialStateReportsSent,
                            xboxPresses = xboxPresses, xboxReleases = xboxReleases,
                            expiredGamepadEdges = buffers.sumOf { it.expiredEdges }, polls = polls,
                            neutralGamepadReports = neutralGamepadReports, earlyDrainSends = earlyDrainSends,
                            acceptedEdges = acceptedEdges, edgeTotalNs = edgeTotalNs, edgeMaxNs = edgeMaxNs,
                            stickInterruptions = dispatchGuard?.interruptions ?: 0)
                    }
                    lastSnapshot = now
                    publishedBackpressure = backpressured
                }
                publishFinalMetrics = { publishMetrics(clockNs()) }
                while (running.get()) {
                    val now = clockNs()
                    val dimensions = touchDimensions
                    val early = now < deadline
                    if (early) {
                        val canCheck = (!backpressured && !savingSlot) || amountChanged
                        val urgent = canCheck && (synchronized(lock) {
                            retireAfterNeutral.isNotEmpty() || active.any { buffers[it].hasUrgent() }
                        } || desktop.pending() || (dimensions != null && touch.pending()))
                        if (!urgent) {
                            LockSupport.parkNanos(deadline - now)
                            continue
                        }
                    }
                    val resumedEarly = early && backpressured
                    maxDelay = maxOf(maxDelay, (now - deadline).coerceAtLeast(0) / 1_000_000.0)
                    // Arm before sampling to cover a drain racing the JNI call.
                    amountChanged = false
                    // Only this worker writes V2 reports. If the channel was empty
                    // before sending a fixed-size report, at least one slot remains
                    // for the next queued edge. Spend it once, never on a refresh.
                    val reuse = spareSlot && buffers[0].hasEdges()
                    spareSlot = false
                    watchingDrain = !reuse
                    val queryStart = if (latency != null && !reuse) clockNs() else 0L
                    if (reuse) {
                        reusedSlots++
                    } else {
                        queued = bufferedAmount()
                        polls++
                    }
                    val queried = if (!reuse && (latency != null || dispatchGuard != null ||
                        ((responsivePad || modern != null) && queued >= MAX_BUFFERED_BYTES))) clockNs() else now
                    if (!running.get()) break
                    var idleCadence = false
                    var heldCadence = false
                    var work = PadWork.NONE
                    val gamepadBytes=synchronized(lock) {
                        if (queued >= MAX_BUFFERED_BYTES && 0 in active) dispatchGuard?.blocked(queried)
                        if(active.isEmpty()) 0 else 1+23*active.size
                    }
                    val contactCount=if(dimensions == null) 0 else touch.nextCount()
                    val maximum=if (modern != null) 2L * modern.size else maxOf(MAX_BUFFERED_BYTES,2L*(14+gamepadBytes+(if(contactCount==0) 0 else 2+20*contactCount)))
                    // On the TV pad path, keep the second report available for
                    // fresh input. A redundant report must not queue ahead of a
                    // new movement or release. Never consume an edge to decide.
                    val padOnly = (responsivePad || modern != null) && dimensions == null && gamepadBytes > 0
                    val deferRefresh = padOnly && queued in 1 until maximum && !desktop.pending() &&
                        synchronized(lock) {
                            dispatchGuard?.blocked(queried) != true && retireAfterNeutral.isEmpty() && officialTouchSlots == 0 &&
                                states.size == active.size && active.all { buffers[it].isRefresh(states[it]) }
                        }
                    val slotWait = if (priority == null) 0L else {
                        val motion = queued in 1 until maximum && !deferRefresh && synchronized(lock) {
                            0 in active && dispatchGuard?.blocked(queried) != true &&
                                buffers[0].replaceableMotion()
                        }
                        priority.waitNs(now, queued >= maximum, motion)
                    }
                    savingSlot = slotWait > 0
                    if (!reuse) latency?.poll(queried, (now - deadline).coerceAtLeast(0), queried - queryStart,
                        queued, queued >= maximum, deferRefresh)
                    if (deferRefresh) {
                        watchingDrain = false
                        backpressured = false
                    } else if (savingSlot) {
                        // Leave one slot free for a new action. A drain or an input wakes us.
                        backpressured = false
                    } else if (queued >= maximum) {
                        backpressured=true
                        skipped++
                        // Classify live work while expiring the queue, without a second
                        // pass or a second critical section on every blocked retry.
                        synchronized(lock) {
                            for (index in buffers.indices) {
                                if (index !in active) continue
                                val buffer = buffers[index]
                                buffer.expireEdges(now)
                                if (!padOnly) continue
                                val kind = buffer.pendingWork()
                                if (kind > work) work = kind
                            }
                        }
                    } else {
                        watchingDrain = false
                        backpressured=false
                        var edgeMask = 0
                        var retiringMask = 0
                        val touchSlots = synchronized(lock) {
                            for (index in buffers.indices) {
                                if (index !in active) {
                                    states.remove(index)
                                    continue
                                }
                                val buffer = buffers[index]
                                val next = buffer.nextForSend(clockNs)
                                states[index] = if (index == 0 && dispatchGuard?.blocked(queried) == true)
                                    next.copy(leftX=0f, leftY=0f, rightX=0f, rightY=0f) else next
                                if (buffer.dispatchedEdgeNs != Long.MIN_VALUE) {
                                    edgeMask = edgeMask or (1 shl index)
                                    edgeTimes[index] = buffer.dispatchedEdgeNs
                                }
                                val revision = retireAfterNeutral[index] ?: continue
                                if (states[index] != neutral || buffers[index].hasEdges()) continue
                                retirementRevisions[index] = revision
                                retiringMask = retiringMask or (1 shl index)
                            }
                            officialTouchSlots
                        }
                        // Coordinates have no meaning until ServerMetadata establishes their scale.
                        val pointers=if(dimensions == null) emptyList() else touch.next()
                        val desktopFrames=desktop.next()
                        val hasInput=states.isNotEmpty() || pointers.isNotEmpty() || desktopFrames.first.isNotEmpty() || desktopFrames.second.isNotEmpty()
                        // Native touch can start with no physical pads and no finger contacts.
                        // Experimental idle transport report; None never represents a user action.
                        // Compatibility experiment: initialize the already registered touch slot once.
                        // No held control or synthetic finger, and no extra state after real input starts.
                        val initial=initialStatePending && dimensions!=null && !hasInput
                        val idle=idleReports && !hasInput && !initial && now-lastReportAt>=IDLE_REPORT_NS
                        val packet=if (modern != null) modern.encode(states[0] ?: neutral, now, (now-started)/1_000_000.0)
                            else if(initial) writer.neutralTouchSlot(sequence++,(now-started)/1_000_000.0)
                            else if(hasInput || idle) writer.encode(states, sequence++,
                            (now - started) / 1_000_000.0,pointers,dimensions?.width ?: 1,dimensions?.height ?: 1,
                            desktopFrames.first,desktopFrames.second,touchSlots) else null
                        val packetSize = packet?.remaining() ?: 0
                        val sendAt = if (latency != null) clockNs() else 0L
                        if (packet!=null && !send(packet)) {
                            if (running.get()) onFailure()
                            break
                        }
                        if (packet != null) {
                            if (resumedEarly) {
                                earlyDrainSends++
                            }
                            val acceptedAt = if (edgeMask != 0 || latency != null) clockNs() else 0L
                            if (latency != null) {
                                latency.sent(acceptedAt, acceptedAt - sendAt)
                                for (index in buffers.indices) if (index in states) buffers[index].accepted(latency, acceptedAt)
                            }
                            if (edgeMask != 0) {
                                spareSlot = modern != null && !reuse && queued == 0L && buffers[0].hasEdges()
                                priority?.action(acceptedAt)
                                for (index in buffers.indices) {
                                    if (edgeMask and (1 shl index) == 0) continue
                                    val age = (acceptedAt - edgeTimes[index]).coerceAtLeast(0L)
                                    val count = buffers[index].dispatchedCount
                                    if (count > 1) joinedEdges += count - 1
                                    acceptedEdges += count
                                    edgeTotalNs += age * count - buffers[index].dispatchedOffsetNs
                                    edgeMaxNs = maxOf(edgeMaxNs, age)
                                }
                            }
                            lastReportAt=now
                            idleCadence = tryIdleGamepadCadence && dimensions == null && touchSlots == 0 &&
                                states.isNotEmpty() && states.values.all { it == neutral } &&
                                desktopFrames.first.isEmpty() && desktopFrames.second.isEmpty() &&
                                retiringMask == 0 && synchronized(lock) { active.none { buffers[it].hasUrgent() } }
                            if (idleCadence) neutralGamepadReports++
                            // A changed state already refreshed the pad even if a previous report
                            // was draining. Only duplicates wait. New input bypasses the deadline.
                            heldCadence = padOnly && touchSlots == 0 && retiringMask == 0 &&
                                desktopFrames.first.isEmpty() && desktopFrames.second.isEmpty() &&
                                states.size == 1 && states.containsKey(0) && (queued == 0L || states[0] != sentState)
                            if(initial || hasInput) initialStatePending=false
                            var nextXboxHeld = 0
                            for ((index, state) in states) {
                                val slot = 1 shl index
                                val pressed = state.buttons and ControllerRouter.XBOX_BUTTON != 0
                                val wasPressed = xboxHeld and slot != 0
                                if (pressed && !wasPressed) xboxPresses++
                                if (!pressed && wasPressed) xboxReleases++
                                if (pressed) nextXboxHeld = nextXboxHeld or slot
                                if (touchSlots and slot != 0) {
                                    val mask = GamepadPacket.virtualPhysicality(state)
                                    val previous = lastTouchMask[index]
                                    if (mask != previous) {
                                        val down = mask and previous.inv()
                                        val up = previous and mask.inv()
                                        officialTouchTrace.add("slot=$index,D=0x${down.toString(16)},U=0x${up.toString(16)}")
                                        lastTouchMask[index] = mask
                                    }
                                }
                            }
                            xboxHeld = nextXboxHeld
                        }
                        if(pointers.isNotEmpty()) touch.accepted(pointers)
                        if (retiringMask != 0) synchronized(lock) {
                            for (index in buffers.indices) {
                                if (retiringMask and (1 shl index) != 0 && retireAfterNeutral[index] == retirementRevisions[index]) {
                                    // A sensor update racing the send keeps the new aim active.
                                    active.remove(index)
                                    retireAfterNeutral.remove(index)
                                }
                            }
                        }
                        sentState = states[0] ?: neutral
                        pointerEventsSent += pointers.size
                        sentBytes += packetSize
                        if (idle) {
                            idleReportsSent++
                        }
                        if (initial) {
                            initialStateReportsSent++
                        }
                    }
                    val endsDelayWindow = now - windowStarted >= 1_000_000_000
                    if (now - lastSnapshot >= METRICS_INTERVAL_NS || endsDelayWindow ||
                        backpressured != publishedBackpressure || xboxPresses != metrics.xboxPresses ||
                        xboxReleases != metrics.xboxReleases || initialStateReportsSent != metrics.initialStateReportsSent ||
                        idleReportsSent != metrics.idleReportsSent) {
                        publishMetrics(now)
                    }
                    if (endsDelayWindow) { maxDelay = 0.0; windowStarted = now }
                    // An urgent state always resumes the regular schedule from a longer idle wait.
                    // Some SCTP implementations coalesce drain notifications.
                    // A drain hint still bypasses the timer. Only spend
                    // the short retry budget while an actual command waits.
                    val pending = work != PadWork.NONE
                    val recheck = retry.intervalNs(now, work, period, queried - now)
                    val interval = when {
                        savingSlot -> slotWait
                        pending -> recheck
                        // Only a duplicate is blocked. New input and real drain
                        // notifications can still wake us before the retry.
                        modern != null && padOnly && (backpressured || deferRefresh) -> idlePeriod
                        modern != null && !backpressured && !deferRefresh -> modern.nextInterval(now)
                        idleCadence -> idlePeriod
                        heldCadence -> heldPeriod
                        else -> period
                    }
                    // A successful early report already refreshed the full pad.
                    // Pending work still bypasses this deadline on every loop.
                    deadline = when {
                        pending -> retry.deadlineNs(now, deadline, interval)
                        now >= deadline || (padOnly && !backpressured && !deferRefresh) -> now + interval
                        else -> minOf(deadline, now + interval)
                    }
                }
            } catch (error: Exception) {
                if (running.get()) onFailure()
            } finally {
                watchingDrain = false
                publishFinalMetrics?.invoke()
                running.set(false)
            }
        }, "xCloud-Input").apply { isDaemon = true }
        thread = worker
        worker.start()
    }
    fun requestStop() {
        running.set(false)
        thread?.let(LockSupport::unpark)
    }
    fun close() {
        requestStop()
        thread?.let { worker ->
            check(worker !== Thread.currentThread())
            worker.join()
        }
    }
    companion object {
        private const val METRICS_INTERVAL_NS = 100_000_000L
        const val INPUT_HZ = 250
        const val IDLE_REPORT_NS=1_000_000_000L
        // At most two reports queued locally before suppressing additional state snapshots.
        const val MAX_BUFFERED_BYTES = 2 * 38L
    }
}

internal enum class PadWork { NONE, MOTION, BUTTON, BURST }

/** A network that coalesces drain callbacks should not add a full input tick
 * to an action. Base the short window on elapsed time, not on wakeup count:
 * new stick updates and spurious callbacks may wake the worker very often.
 * A continuously blocked queue cannot restart the window on each event. */
internal class InputQueueRetry(private val modern: Boolean = false) {
    private companion object {
        const val HALF_MS = 500_000L
    }

    private var blockedAt = Long.MIN_VALUE
    private var consecutiveHints = 0
    private var lastSlowQuery = Long.MIN_VALUE
    private var pendingDeadline = Long.MIN_VALUE
    private var splitWait = false
    private var fastStep = 0L
    private var lastCostlyRead = Long.MIN_VALUE
    @Volatile private var lastDrain = Long.MIN_VALUE

    fun drained(now: Long) { lastDrain = now }

    // A second edge can wake the worker between polls. Insert a halfway
    // check only when there is room, keeping the original deadline in phase.
    // Otherwise a newly scheduled retry could be later than the old one.
    fun deadlineNs(now: Long, previous: Long, interval: Long): Long {
        // Keep the slower timer as an upper bound across a second edge,
        // an intervening check and the 32/64 ms changes of cadence.
        val original = if (pendingDeadline != Long.MIN_VALUE) pendingDeadline else previous
        pendingDeadline = Long.MIN_VALUE
        val remaining = original - now
        if (fastStep != 0L && interval > fastStep) {
            // Subdivide the existing tick without moving either the tick
            // or its midpoint. No catch-up loop when the worker wakes late.
            val due = if (remaining <= 0L) now + interval else minOf(original, now + interval)
            val slots = (due - now - HALF_MS / 2) / fastStep
            if (slots > 0) {
                pendingDeadline = due
                return due - slots * fastStep
            }
            return due
        }
        if (splitWait && interval in 2_000_000L..4_000_000L) {
            val due = if (remaining <= 0L) now + interval else minOf(original, now + interval)
            if (due - now >= interval / 2 + HALF_MS / 2) {
                pendingDeadline = due
                return due - interval / 2
            }
            return due
        }
        if (remaining <= 0L) return now + interval
        if (interval == HALF_MS && remaining <= 2 * HALF_MS) {
            return if (remaining >= HALF_MS + HALF_MS / 2) original - HALF_MS else original
        }
        return minOf(original, now + interval)
    }

    fun intervalNs(now: Long, work: PadWork, period: Long, queryNs: Long = 0L): Long {
        if (work == PadWork.NONE) {
            pendingDeadline = Long.MIN_VALUE
            splitWait = false
            fastStep = 0L
            if (blockedAt != Long.MIN_VALUE) {
                // Infer reliability once per blockage, never once per callback.
                // A silent clear restores the short fallback on the next action.
                val hint = lastDrain
                consecutiveHints = if (hint >= blockedAt && now - hint in 0..100_000_000L)
                    minOf(consecutiveHints + 1, 8) else 0
            }
            blockedAt = Long.MIN_VALUE
            return period
        }
        if (blockedAt == Long.MIN_VALUE) blockedAt = now
        val age = now - blockedAt
        // A previous drain is not a promise of another callback. A button,
        // trigger or neutral report must not wait a full tick if it is lost.
        // Bound the extra checks to the original stall, even across combos.
        val drain = lastDrain
        val signaled = drain != Long.MIN_VALUE && now - drain in 0..100_000_000L
        // While a pair of transitions is trapped, also check halfway
        // through the input tick. Never spin or extend the original budget.
        // Back off after JNI contention, including preemption during the read.
        if (queryNs >= 100_000L) lastSlowQuery = now
        val cheap = lastSlowQuery == Long.MIN_VALUE || now - lastSlowQuery >= 100_000_000L
        // Standard fallback when there are multiple pending transitions.
        // Reliable drain hints and costly reads both stop extra checks.
        val uncertain = !signaled || consecutiveHints < 8
        splitWait = uncertain && cheap && work == PadWork.BURST && age in 16_000_000L until 64_000_000L
        // A single V2 pad may use shorter checks while a confirmed wait
        // is cheap. A costly poll or preemption backs off across actions.
        if (queryNs >= 12_500L) lastCostlyRead = now
        val light = lastCostlyRead == Long.MIN_VALUE || now - lastCostlyRead >= 100_000_000L
        fastStep = when {
            !modern || period > 4_000_000L || !uncertain || !light || work < PadWork.BUTTON -> 0L
            // Do not duplicate the normal polls on brief stalls. Most
            // releases and channel notifications already arrive in one tick.
            age < 4_000_000L -> 0L
            age < 16_000_000L -> HALF_MS
            age < 32_000_000L -> 1_000_000L
            age < 64_000_000L && work == PadWork.BURST -> 1_000_000L
            age < 96_000_000L -> 2_000_000L
            else -> 0L
        }
        if (uncertain) {
            if (cheap && work == PadWork.BURST && age < 16_000_000L) return HALF_MS
            if (work >= PadWork.BUTTON || cheap) {
                if (age < 16_000_000L) return 1_000_000L
                if (age < 32_000_000L) return 2_000_000L
            }
        }
        return when {
            age < 2_000_000L || (!signaled && age < 8_000_000L) -> 1_000_000L
            age < 8_000_000L || (!signaled && age < 16_000_000L) -> 2_000_000L
            else -> period
        }
    }
}
