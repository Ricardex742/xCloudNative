package com.xcloud.tclnative.webrtc

import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.net.RemoteRouteObservation
import com.xcloud.tclnative.net.remoteMediaRoute

import com.xcloud.tclnative.settings.IpPreference
import org.webrtc.PeerConnection
import java.net.InetAddress
import java.util.Locale

/** M137 checks the live pair and backups. The native ICE controller and peer decide migration. */
object AutomaticNetworkPolicy {
    fun configure(config: PeerConnection.RTCConfiguration,preference: IpPreference) {
        // Keep media and SCTP on the default traffic class, including on manual IP profiles.
        config.enableDscp = false
        config.candidateNetworkPolicy=PeerConnection.CandidateNetworkPolicy.ALL
        config.disableIPv6OnWifi=false
        config.maxIPv6Networks=5
        if(preference!=IpPreference.AUTO) return
        // Lightweight STUN checks, no second media stream, forced removal or ICE restart.
        config.iceBackupCandidatePairPingInterval=1000
        config.stableWritableConnectionPingIntervalMs=1000
        config.iceCheckIntervalStrongConnectivityMs=1000
        config.iceCheckIntervalWeakConnectivityMs=250
        config.iceCheckMinInterval=200
    }
}

/** Observe the actual transport selection, never infer it from candidate order or a fast backup. */
class NetworkRouteMonitor(private val preference: IpPreference,
                          private val remotePrefixes: (() -> List<Pair<InetAddress, Int>>)? = null) {
    private var pairId: String?=null
    private var changes=0
    private var current=UiText.text("Rota ICE: aguardando estatísticas")
    private var lastRemote: RemoteRouteObservation? = null

    @Synchronized internal fun remoteObservation() = lastRemote
    @Synchronized internal fun observe(byId: Map<String, RtcSample>, transport: RtcSample?,
                                      selected: RtcSample?, rttMs: Double?) {
        if (selected == null) {
            current = UiText.text("Rota ICE: seleção ainda não informada pelo WebRTC")
            lastRemote = null
            return
        }
        if(pairId!=null && pairId!=selected.id) changes++
        pairId=selected.id
        val local=byId[selected.values["localCandidateId"]]
        val remote=byId[selected.values["remoteCandidateId"]]
        val rtt = rttMs?.let { String.format(Locale.US, "%.1f ms", it) } ?: "n/d"
        if (remotePrefixes != null) {
            lastRemote = RemoteRouteObservation(remoteMediaRoute(local, remote, remotePrefixes), rttMs, System.currentTimeMillis())
        }
        val singleTransport = byId.values.count { it.type == "transport" } == 1
        val alternatives = byId.values.count {
            it.type == "candidate-pair" && it.id != selected.id && it.values["state"] == "succeeded" &&
                (it.values["transportId"]?.let { id -> id == transport?.id } ?: singleTransport)
        }
        current=UiText.text("Rota ICE: {0} → {1} | RTT {2} | mudanças observadas: {3} | pares alternativos validados: {4}",UiText.nested(family(local)),UiText.nested(family(remote)),UiText.nested(rtt),UiText.nested(changes),UiText.nested(alternatives))
    }
    @Synchronized fun diagnostics(): String = UiText.join(UiText.text("Rede: {0}\n",UiText.nested(preference.label)),current,lastRemote?.let { "\n" + it.route.label }.orEmpty(),if(preference==IpPreference.AUTO) UiText.text("\nAutomático: verificações contínuas de conectividade/RTT; seleção pelo WebRTC e servidor. Alternativas dependem da rede disponível.") else "")
    private fun family(candidate: RtcSample?): String {
        val address=(candidate?.values?.get("address") ?: candidate?.values?.get("ip")) as? String ?: return "n/d"
        return when {
            address.contains(':') -> "IPv6"
            address.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) -> "IPv4"
            else -> "n/d"
        }
    }
}
