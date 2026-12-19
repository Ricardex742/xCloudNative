package com.xcloud.tclnative.ui

import androidx.annotation.MainThread
import com.xcloud.tclnative.diagnostics.PlaybackOrigin
import com.xcloud.tclnative.diagnostics.PlaybackTimeline
import com.xcloud.tclnative.webrtc.MediaCleanup
import com.xcloud.tclnative.webrtc.TransmissionRecoveryState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Queues playback behind the previous owner's cleanup. The queue is confined to the UI thread. */
internal class PlaybackCoordinator<Peer : Any, Allocation : Any>(
    private val scope: CoroutineScope,
    private val clearRenderer: suspend () -> Unit,
    private val detachTrack: suspend () -> Unit,
    private val closePeer: suspend (Peer) -> Unit,
    private val stopAllocation: suspend (Allocation) -> Unit,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val peerDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val allocationReleaseGraceMs: Long = 1_500,
    private val onCleanupFailure: (Exception) -> Unit
) {
    inner class Attempt(val generation: Int, val timeline: PlaybackTimeline, val allocation: Allocation) {
        val recovery = TransmissionRecoveryState()
        val initialTransport = PlaybackTransport(recovery.epoch)
        private val mediaLock = Mutex()
        private val localMediaClosed = CompletableDeferred<Unit>()
        private var allocationCleanup: Deferred<MediaCleanup>? = null
        private var peerEpoch = 0
        // Changes on Main even when retirement wins before the factory has acquired mediaLock.
        @Volatile private var transportRevision = 0
        @Volatile var peer: Peer? = null
            private set
        @Volatile var released = false
            private set
        @Volatile var readyPeer: Peer? = null
            private set

        // Register on the constructor dispatcher before returning to Main. Cancellation at the
        // dispatch boundary can discard the return value after native resources have been created.
        suspend fun createPeer(factory: () -> Peer): Peer {
            val epoch = recovery.epoch
            val revision = transportRevision
            fun verifyOwner() {
                if (released || generation != this@PlaybackCoordinator.generation ||
                    revision != transportRevision || !recovery.current(epoch)) {
                    throw CancellationException("Retired playback transport")
                }
            }
            val created = withContext(peerDispatcher) {
                mediaLock.withLock {
                    verifyOwner()
                    check(peer == null) { "Playback already owns media" }
                    factory().also {
                        peer = it
                        peerEpoch = epoch
                    }
                }
            }
            // The dispatcher hop can race with a detach, including one that already disposed it.
            mediaLock.withLock {
                verifyOwner()
                check(peer === created)
                readyPeer = created
            }
            return created
        }

        @MainThread
        suspend fun releaseTransport() = withContext(NonCancellable) {
            transportRevision++
            mediaLock.withLock {
                val retired = peer ?: return@withLock
                readyPeer = null
                peer = null
                val cleanup = MediaCleanup(clockMs)
                cleanup.step("track") { detachTrack() }
                cleanup.step("rtc") { closePeer(retired) }
                recordCleanup(peerEpoch, cleanup)
                cleanup.throwIfFailed()
            }
        }

        suspend fun release() = withContext(NonCancellable) {
            val stop = finishAllocationAfterMedia()
            mediaLock.withLock {
                if (released) return@withLock
                released = true
                recovery.close()
                val retired = peer
                readyPeer = null
                peer = null
                val cleanup = MediaCleanup(clockMs)
                try {
                    cleanup.step("renderer") { clearRenderer() }
                    if (retired != null) cleanup.step("rtc") { closePeer(retired) }
                } finally {
                    localMediaClosed.complete(Unit)
                }
                cleanup.append(stop.await())
                recordCleanup(null, cleanup)
                cleanup.throwIfFailed()
            }
        }

        // The server lease is independent of a stuck native renderer or RTC worker.
        // Its one cleanup job is joined before another attempt can reuse this client.
        fun finishAllocationAfterMedia(): Deferred<MediaCleanup> =
            allocationCleanup ?: scope.async(NonCancellable, start = CoroutineStart.UNDISPATCHED) {
                withTimeoutOrNull(allocationReleaseGraceMs) { localMediaClosed.await() }
                MediaCleanup(clockMs).apply { step("allocation") { stopAllocation(allocation) } }
            }.also { allocationCleanup = it }

        private fun recordCleanup(epoch: Int?, cleanup: MediaCleanup) {
            val steps = cleanup.completedSteps().mapNotNull { step ->
                val stage = PlaybackTimeline.CleanupStage.entries.firstOrNull { it.name.equals(step.name, ignoreCase = true) }
                    ?: return@mapNotNull null
                PlaybackTimeline.Cleanup(stage, step.durationMs, step.failed)
            }
            timeline.recordCleanup(epoch, steps)
        }
    }

    data class Closing(val generation: Int, val job: Job?)

    @Volatile var generation = 0
        private set
    @Volatile private var active: Attempt? = null
    private var mediaOwner: Job? = null
    val peer: Peer? get() = active?.takeIf { it.generation == generation }?.readyPeer
    val allocation: Allocation? get() = active?.takeIf { it.generation == generation && !it.released }?.allocation
    var job: Job? = null
        private set

    @OptIn(ExperimentalCoroutinesApi::class)
    @MainThread
    fun start(origin: PlaybackOrigin = PlaybackOrigin.CATALOG, allocation: Allocation, prepare: () -> Unit,
              onCleanupBlocked: () -> Unit = {},
              play: suspend CoroutineScope.(Attempt) -> Unit) {
        val previous = mediaOwner
        val next = ++generation
        job?.cancel()
        active?.finishAllocationAfterMedia()
        val timeline = PlaybackTimeline(next, origin, clockMs)
        prepare()
        job = scope.launch(start = CoroutineStart.ATOMIC) {
            val released = previous == null || withTimeoutOrNull(CLEANUP_WAIT_MS) {
                previous.join()
                true
            } == true
            if (!released) {
                if (generation == next) onCleanupBlocked()
                return@launch
            }
            ensureActive()
            if (generation != next) return@launch
            val attempt = Attempt(next, timeline, allocation)
            mediaOwner = currentCoroutineContext().job
            active = attempt
            try {
                coroutineScope { play(attempt) }
            } finally {
                try { attempt.release() }
                catch (error: Exception) { onCleanupFailure(error) }
                finally { active = null; mediaOwner = null }
            }
        }
    }

    @MainThread
    fun cancel(): Closing {
        val closing = Closing(++generation, mediaOwner ?: job)
        job?.cancel()
        active?.finishAllocationAfterMedia()
        return closing
    }

    companion object {
        const val CLEANUP_WAIT_MS = 5_000L
    }
}
