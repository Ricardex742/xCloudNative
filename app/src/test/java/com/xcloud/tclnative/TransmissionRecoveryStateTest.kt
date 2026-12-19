package com.xcloud.tclnative

import com.xcloud.tclnative.webrtc.TransmissionRecoveryState
import com.xcloud.tclnative.ui.PlaybackTransport
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class TransmissionRecoveryStateTest {
    @Test fun oneAutomaticReconnectIsConsumedForTheEntireXboxSession() {
        val state = TransmissionRecoveryState()
        assertNull(state.begin(automatic = true))
        val failure = java.io.IOException("TRANSPORT: ICE FAILED")
        assertTrue(state.interrupted(0, failure))
        val token = requireNotNull(state.begin(automatic = true))
        assertTrue(state.connected(token))
        assertTrue(state.interrupted(token, failure))
        assertNull(state.begin(automatic = true))
        assertNotNull(state.begin())
    }

    @Test fun codecAndTerminalErrorsDoNotStartAutomaticReconnect() {
        val state = TransmissionRecoveryState()
        assertTrue(state.interrupted(0, java.io.IOException("VIDEO_CODEC: falha no decoder")))
        assertNull(state.begin(automatic = true))
        val token = requireNotNull(state.begin())
        assertTrue(state.connected(token))
        assertTrue(state.interrupted(token, com.xcloud.tclnative.net.CloudHttpException("KEEPALIVE", 410, null, null)))
        assertNull(state.begin(automatic = true))
        assertNull(state.begin())
    }

    @Test fun cancellingAutomaticReconnectLeavesTheCurrentAllocationManuallyRetryable() {
        val state = TransmissionRecoveryState()
        assertTrue(state.interrupted(0, java.io.IOException("CHANNELS: input fechado")))
        val token = requireNotNull(state.begin(automatic = true))
        state.failed(token)
        assertFalse(state.connected(token))
        assertNull(state.begin(automatic = true))
        assertNotNull(state.begin())
    }

    @Test fun expiredXboxAllocationCannotBeRetriedAndOtherHttpErrorsRemainRetryable() {
        for(stage in listOf("KEEPALIVE","RECONNECT_KEEPALIVE")) {
            val state=TransmissionRecoveryState();val token=state.begin()!!
            state.failed(token,com.xcloud.tclnative.net.CloudHttpException(stage,410,"SessionNotActive",null))
            assertEquals(TransmissionRecoveryState.Phase.SESSION_ENDED,state.phase)
            assertNull(state.begin());assertFalse(state.current(token));assertFalse(state.connected(token))
            assertTrue(state.diagnostics().contains("HTTP_410"))
        }
        for(status in listOf(429,500,503)) {
            val state=TransmissionRecoveryState();val token=state.begin()!!
            state.failed(token,com.xcloud.tclnative.net.CloudHttpException("RECONNECT_KEEPALIVE",status,null,null))
            assertEquals(TransmissionRecoveryState.Phase.WAITING_RETRY,state.phase);assertNotNull(state.begin())
        }
    }
    @Test fun doublePressIsIgnoredAndOldCallbacksCannotCompleteOrInterruptTheNewAttempt() {
        val state=TransmissionRecoveryState();val old=state.epoch
        val token=state.begin()!!
        assertNull(state.begin());assertFalse(state.current(old));assertFalse(state.interrupted(old));assertFalse(state.connected(old))
        assertTrue(state.connected(token));assertEquals(TransmissionRecoveryState.Phase.ACTIVE,state.phase)
        assertFalse(state.connected(token))
    }
    @Test fun failedAttemptCanBeRetriedButTheClosedGameCannot() {
        val state=TransmissionRecoveryState();val one=state.begin()!!;state.failed(one)
        assertEquals(TransmissionRecoveryState.Phase.WAITING_RETRY,state.phase)
        val two=state.begin()!!;state.failed(one)
        assertEquals(TransmissionRecoveryState.Phase.RELOADING,state.phase)
        state.close();assertFalse(state.connected(two));assertFalse(state.current(two));assertNull(state.begin())
    }
    @Test fun aTransportFailureOffersOnlyOneInterruptionUntilTheUserRetries() {
        val state=TransmissionRecoveryState()
        assertTrue(state.interrupted(0));assertFalse(state.interrupted(0))
        val token=state.begin()!!;assertFalse(state.interrupted(token))
        assertTrue(state.connected(token));assertTrue(state.interrupted(token))
    }
    @Test fun failedRecoveryDiagnosticsNeverIncludePrivateExceptionMessages() {
        val state=TransmissionRecoveryState();val token=state.begin()!!
        state.failed(token,java.io.IOException("SDP_OFFER: token=private-value account=private-user"))
        val report=state.diagnostics()
        assertTrue(report.contains("SDP_OFFER"));assertFalse(report.contains("private-value"));assertFalse(report.contains("private-user"))
    }
    @Test fun missingReplacementFrameBecomesARetryableFailureRatherThanCancellingTheSession() = runBlocking {
        val state=TransmissionRecoveryState();val token=state.begin()!!
        val error=runCatching { PlaybackTransport(token).awaitFirstFrame(10) }.exceptionOrNull()!!
        assertTrue(error is java.io.IOException);assertFalse(error is CancellationException)
        state.failed(token,error);assertEquals(TransmissionRecoveryState.Phase.WAITING_RETRY,state.phase)
        assertTrue(state.diagnostics().contains("RECONNECT_FRAME_TIMEOUT"));assertNotNull(state.begin())
    }
    @Test fun aKnownTransportFailureWinsOverASimultaneousFirstFrame() = runBlocking {
        val error=java.io.IOException("transport failed")
        val replacement = PlaybackTransport(1)
        replacement.firstFrame.complete(Unit)
        replacement.failure.complete(error)
        val result=runCatching { replacement.awaitFirstFrame(1000) }
        assertEquals(error.javaClass,result.exceptionOrNull()!!.javaClass)
        assertEquals(error.message,result.exceptionOrNull()!!.message)
    }
    @Test fun startupPrefersAnAlreadySubmittedFrameAndSignalsDoNotCarryOver() = runBlocking {
        val startup = PlaybackTransport(0)
        val replacement = PlaybackTransport(1)
        startup.firstFrame.complete(Unit)
        startup.failure.complete(java.io.IOException("old connection"))
        startup.awaitFirstFrame()
        assertFalse(replacement.firstFrame.isCompleted)
        assertFalse(replacement.failure.isCompleted)
    }
    @Test fun cancellationByTheGameOwnerStillCancelsTheFrameWait() = runBlocking {
        var afterWait=false
        val job=launch { PlaybackTransport(1).awaitFirstFrame(30_000);afterWait=true }
        yield();job.cancelAndJoin()
        assertTrue(job.isCancelled);assertFalse(afterWait)
    }

    @Test fun callbacksAreStaleAsSoonAsTheConnectionIsInterruptedOrAReloadFails() {
        val state = TransmissionRecoveryState()
        assertTrue(state.interrupted(0))
        assertFalse(state.current(0))
        val retry = state.begin()!!
        assertTrue(state.current(retry))
        state.failed(retry)
        assertFalse(state.current(retry))
        val next = state.begin()!!
        assertTrue(state.connected(next))
        assertFalse(state.current(retry))
        assertTrue(state.current(next))
    }

    @Test fun anAttachmentFailureReachesTheFrameWaitAndDoesNotEscapeTheCallback() = runBlocking {
        for (epoch in 0..1) {
            val transport = PlaybackTransport(epoch)
            transport.attachVideo({ true }) { error("retired renderer") }
            val error = runCatching { transport.awaitFirstFrame(500) }.exceptionOrNull()
            assertTrue(error is com.xcloud.tclnative.diagnostics.RenderFailureException)
            assertTrue(isActive)
        }
    }

    @Test fun attachmentPreservesCancellationAndIgnoresErrorsFromRetiredTracks() = runBlocking {
        val transport = PlaybackTransport(1)
        transport.attachVideo({ false }) { fail("stale track was attached") }
        var current = true
        transport.attachVideo({ current }) {
            current = false
            error("retired during detach")
        }
        val cancelled = runCatching {
            transport.attachVideo({ true }) { throw CancellationException("left") }
        }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
        assertFalse(transport.failure.isCompleted)
    }
}
