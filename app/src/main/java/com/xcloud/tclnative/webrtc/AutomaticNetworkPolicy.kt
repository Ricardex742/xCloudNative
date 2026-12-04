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
    @Synchronized fun collect(samples: Collection<RtcSample>) {
        val byId=samples.associateBy { it.id }
        val video=samples.filter { it.type=="inbound-rtp" && it.values["active"]!=false &&
            (it.values["kind"] ?: it.values["mediaType"])=="video" }.maxByOrNull { (it.values["bytesReceived"] as? Number)?.toLong() ?: 0 }
        val transport=byId[video?.values?.get("transportId")]
            ?: samples.firstOrNull { it.type=="transport" && it.values["selectedCandidatePairId"] is String }
        val selected=byId[transport?.values?.get("selectedCandidatePairId")]?.takeIf { it.type=="candidate-pair" }
        if (selected == null) {
            current = UiText.text("Rota ICE: seleção ainda não informada pelo WebRTC")
            lastRemote = null
            return
        }
        if(pairId!=null && pairId!=selected.id) changes++
        pairId=selected.id
        val local=byId[selected.values["localCandidateId"]]
        val remote=byId[selected.values["remoteCandidateId"]]
        val rttMs = (selected.values["currentRoundTripTime"] as? Number)?.toDouble()
            ?.times(1000)?.takeIf { it.isFinite() && it >= 0 }
        val rtt = rttMs?.let { String.format(Locale.US, "%.1f ms", it) } ?: "n/d"
        if (remotePrefixes != null) {
            lastRemote = RemoteRouteObservation(remoteMediaRoute(local, remote, remotePrefixes), rttMs, System.currentTimeMillis())
        }
        val alternatives=samples.count { it.type=="candidate-pair" && it.id!=selected.id && it.values["state"]=="succeeded" }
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
