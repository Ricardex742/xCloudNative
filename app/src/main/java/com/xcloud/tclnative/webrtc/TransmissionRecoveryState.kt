package com.xcloud.tclnative.webrtc

import com.xcloud.tclnative.diagnostics.FailureKind
import com.xcloud.tclnative.diagnostics.FailureStage
import com.xcloud.tclnative.diagnostics.SessionFailure
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.net.CloudHttpException

/** Old native callbacks cannot terminate a new transport; the cloud allocation has a separate lifetime. */
class TransmissionRecoveryState {
    enum class Phase { ACTIVE, RELOADING, WAITING_RETRY, SESSION_ENDED, CLOSED }
    @Volatile var phase=Phase.ACTIVE;private set
    @Volatile var epoch=0;private set
    private var requested=0;private var succeeded=0;private var failed=0;private var repaired=0
    private var lastFailure="n/d"
    private var automaticAvailable = false
    private var automaticUsed = false
    // Once interrupted, the old transport can still deliver queued track, input and stats callbacks.
    @Synchronized fun current(token: Int) = epoch == token && (phase == Phase.ACTIVE || phase == Phase.RELOADING)
    @Synchronized fun begin(automatic: Boolean = false): Int? {
        if (automatic && (phase != Phase.WAITING_RETRY || !automaticAvailable || automaticUsed)) return null
        if(phase==Phase.RELOADING || phase==Phase.CLOSED || phase==Phase.SESSION_ENDED) return null
        automaticAvailable = false
        if (automatic) automaticUsed = true
        phase=Phase.RELOADING;epoch++;requested++;return epoch
    }
    @Synchronized fun connected(token: Int): Boolean {
        if(!current(token) || phase!=Phase.RELOADING) return false
        phase=Phase.ACTIVE;succeeded++;return true
    }
    @Synchronized fun failed(token: Int,error: Throwable?=null) {
        if(current(token) && phase==Phase.RELOADING) { phase=if(sessionEnded(error)) Phase.SESSION_ENDED else Phase.WAITING_RETRY;failed++;recordFailure(error) }
    }
    @Synchronized fun interrupted(token: Int,error: Throwable?=null): Boolean {
        if(!current(token) || phase!=Phase.ACTIVE) return false
        phase=if(sessionEnded(error)) Phase.SESSION_ENDED else Phase.WAITING_RETRY
        automaticAvailable = phase == Phase.WAITING_RETRY && error?.let(::transientTransportFailure) == true
        recordFailure(error)
        return true
    }
    @Synchronized fun repaired() { if(phase==Phase.ACTIVE) repaired++ }
    @Synchronized fun close() {
        if (phase == Phase.CLOSED) return
        phase = Phase.CLOSED
        epoch++
    }
    private fun transientTransportFailure(error: Throwable): Boolean {
        val failure = SessionFailure.from(error)
        return when (failure.kind) {
            FailureKind.ICE_FAILED, FailureKind.CHANNEL_CLOSED -> true
            FailureKind.CONNECTION, FailureKind.TIMEOUT, FailureKind.DNS ->
                failure.stage in setOf(FailureStage.TRANSPORT, FailureStage.KEEPALIVE)
            else -> false
        }
    }
    private fun sessionEnded(error: Throwable?)=generateSequence(error) { it.cause }.take(8).any {
        it is XboxServerDisconnectException && it.notice.reason.terminal ||
            it is CloudHttpException && it.status==410 && it.stage in setOf("KEEPALIVE","RECONNECT_KEEPALIVE")
    }
    private fun recordFailure(error: Throwable?) {
        if(error==null) return
        lastFailure=if(error is CloudHttpException) "${error.stage}/HTTP_${error.status}" else
            Regex("^[A-Z_]{1,32}:").find(error.message.orEmpty())?.value?.removeSuffix(":") ?: error.javaClass.simpleName.take(80)
    }
    @Synchronized fun diagnostics()=UiText.text("Recuperação da transmissão: imagem {0} | recargas {1} | concluídas {2} | falhas {3}",
        UiText.nested(repaired),UiText.nested(requested),UiText.nested(succeeded),UiText.nested(failed))+"\n"+
        UiText.text("Última falha da recuperação: {0}",UiText.nested(lastFailure))
}
