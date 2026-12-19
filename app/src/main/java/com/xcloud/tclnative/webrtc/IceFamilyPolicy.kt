package com.xcloud.tclnative.webrtc

import com.xcloud.tclnative.settings.IpPreference
import org.webrtc.IceCandidate
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

object IceFamilyPolicy {
    const val HEAD_START_MS=750L
    const val IPV6_HEAD_START_MS=HEAD_START_MS
    fun connectionMessage(state: String?,probingIpv6: Boolean): String = connectionMessage(state,if(probingIpv6) 6 else null)
    fun connectionMessage(state: String?,preferredFamily: Int?): String =
        if(preferredFamily!=null && state=="FAILED") "ICE: preferência IPv$preferredFamily sem conexão; tentando IPv${if(preferredFamily==6) 4 else 6}" else "ICE: $state"
    private val separator = Regex("\\s+")
    private val ipv4 = Regex("""[0-9]{1,3}(\.[0-9]{1,3}){3}""")
    internal fun family(candidate: IceCandidate): Int? {
        val address = candidate.sdp.split(separator, limit = 6).getOrNull(4) ?: return null
        return when {
            ':' in address -> 6
            ipv4.matches(address) -> 4
            else -> null // A name, including mDNS, says nothing about the address family.
        }
    }

    fun isIpv6(candidate: IceCandidate) = family(candidate) == 6
    fun ordered(candidates: List<IceCandidate>,preferIpv6: Boolean): List<IceCandidate> =
        if(preferIpv6) candidates.filter(::isIpv6)+candidates.filterNot(::isIpv6) else candidates

    data class Attempt(val preferredFamily: Int? = null, val rejected: Int = 0,
                       val skippedForLocalFamily: Int? = null) {
        val ipv6First get() = preferredFamily == 6
    }
    suspend fun add(candidates: List<IceCandidate>,preferIpv6: Boolean,add: (IceCandidate)->Boolean,
                    awaitPreferred: suspend () -> Unit): Attempt =
        add(candidates,if(preferIpv6) IpPreference.IPV6 else IpPreference.AUTO,add,awaitPreferred)
    suspend fun add(candidates: List<IceCandidate>, preference: IpPreference, add: (IceCandidate)->Boolean,
                    awaitPreferred: suspend () -> Unit): Attempt =
        add(candidates, preference, add, awaitPreferred, {})
    internal suspend fun add(candidates: List<IceCandidate>, preference: IpPreference, add: (IceCandidate)->Boolean,
                             awaitPreferred: suspend () -> Unit, onProbe: (Int?) -> Unit,
                             singleLocalFamily: Int? = null): Attempt {
        val preferred = preference.preferredFamily
        val alternate = if (preferred == 6) 4 else 6
        val dual = preferred != null && candidates.any { family(it) == preferred } &&
            candidates.any { family(it) == alternate }
        // A missing local family is evidence against delaying the alternatives,
        // not proof of unreachability (NAT64, VPN or a new interface). Keep all routes.
        val skipDelay = dual && singleLocalFamily == alternate
        val (first, remaining) = if (dual) candidates.partition { family(it) == preferred }
            else candidates to emptyList()
        val context = currentCoroutineContext()
        var accepted = 0
        fun submit(routes: List<IceCandidate>) {
            for (candidate in routes) {
                context.ensureActive()
                if (add(candidate)) accepted++
            }
            context.ensureActive()
        }
        if (dual) onProbe(preferred)
        try {
            submit(first)
            if (dual && !skipDelay && accepted > 0) {
                try { withTimeoutOrNull(HEAD_START_MS) { awaitPreferred() } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: IOException) { /* Try the alternate family immediately. */ }
            }
        } finally {
            if (dual) onProbe(null)
        }
        submit(remaining)
        if (accepted == 0) throw IOException("ICE_REMOTE: nenhum candidato aceito pelo WebRTC")
        return Attempt(if (dual) preferred else null, candidates.size - accepted,
            singleLocalFamily.takeIf { skipDelay })
    }
}
