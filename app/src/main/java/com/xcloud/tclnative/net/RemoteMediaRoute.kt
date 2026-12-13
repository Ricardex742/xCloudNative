package com.xcloud.tclnative.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.webrtc.RtcSample
import java.net.InetAddress

internal enum class RemoteMediaRoute {
    LAN, RELAY, PUBLIC_DIRECT, PRIVATE_UNCONFIRMED, UNKNOWN;

    val label get() = when (this) {
        LAN -> UiText.text("Direta na rede local")
        RELAY -> UiText.text("Via retransmissão")
        PUBLIC_DIRECT -> UiText.text("Direta por endereço público")
        PRIVATE_UNCONFIRMED -> UiText.text("Rota privada, rede local não confirmada")
        UNKNOWN -> UiText.text("Rota não identificada")
    }
}

internal data class RemoteRouteObservation(val route: RemoteMediaRoute, val rttMs: Double?, val atMs: Long)

internal fun remoteMediaRoute(local: RtcSample?, remote: RtcSample?, networkPrefixes: () -> List<Pair<InetAddress, Int>>): RemoteMediaRoute {
    fun candidateType(candidate: RtcSample?) = candidate?.values?.get("candidateType") as? String
    val localType = candidateType(local)
    val remoteType = candidateType(remote)
    if (localType == "relay" || remoteType == "relay") return RemoteMediaRoute.RELAY
    if (localType == null || remoteType == null) return RemoteMediaRoute.UNKNOWN
    val remoteAddress = candidateAddress(remote) ?: return RemoteMediaRoute.UNKNOWN
    if (localType == "host" && remoteType == "host") {
        val localAddress = candidateAddress(local)
        val sharedSubnet = localAddress != null && networkPrefixes().any { (address, prefix) ->
            address == localAddress && sameSubnet(address, remoteAddress, prefix)
        }
        if (sharedSubnet) return RemoteMediaRoute.LAN
    }
    val bytes = remoteAddress.address
    val carrierNat = bytes.size == 4 && bytes[0].toInt() == 100 && (bytes[1].toInt() and 0xc0) == 0x40
    val uniqueLocal = bytes.size == 16 && (bytes[0].toInt() and 0xfe) == 0xfc
    return when {
        remoteAddress.isAnyLocalAddress || remoteAddress.isLoopbackAddress || remoteAddress.isMulticastAddress -> RemoteMediaRoute.UNKNOWN
        remoteAddress.isSiteLocalAddress || remoteAddress.isLinkLocalAddress || carrierNat || uniqueLocal -> RemoteMediaRoute.PRIVATE_UNCONFIRMED
        else -> RemoteMediaRoute.PUBLIC_DIRECT
    }
}

internal fun onLocalNetwork(sdp: String, prefixes: List<Pair<InetAddress, Int>>): Boolean {
    val parts = sdp.trim().split(Regex("\\s+"))
    if (parts.getOrNull(6) != "typ" || parts.getOrNull(7) != "host") return false
    val address = numericAddress(parts[4]) ?: return false
    return prefixes.any { (local, prefix) -> local != address && sameSubnet(local,address,prefix) }
}

private fun candidateAddress(candidate: RtcSample?): InetAddress? {
    val address = (candidate?.values?.get("address") ?: candidate?.values?.get("ip")) as? String ?: return null
    return numericAddress(address)
}

private fun numericAddress(address: String): InetAddress? {
    if (':' in address) {
        if (!address.matches(Regex("[0-9a-fA-F:.]{2,45}"))) return null
        return runCatching { InetAddress.getByName(address) }.getOrNull()
    }
    if (!address.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))) return null
    val parts = address.split('.').map { it.toInt().takeIf { value -> value <= 255 } ?: return null }
    return InetAddress.getByAddress(parts.map(Int::toByte).toByteArray())
}

internal fun sameSubnet(local: InetAddress, remote: InetAddress, prefix: Int): Boolean {
    val left = local.address
    val right = remote.address
    if (left.size != right.size || prefix !in 1..left.size * 8) return false
    val fullBytes = prefix / 8
    if ((0 until fullBytes).any { left[it] != right[it] }) return false
    val remaining = prefix % 8
    if (remaining == 0) return true
    val mask = 0xff shl (8 - remaining)
    return (left[fullBytes].toInt() and mask) == (right[fullBytes].toInt() and mask)
}

internal fun activeRemotePrefixes(context: Context): List<Pair<InetAddress, Int>> = runCatching {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
    val network = manager.activeNetwork ?: return emptyList()
    val capabilities = manager.getNetworkCapabilities(network) ?: return emptyList()
    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return emptyList()
    manager.getLinkProperties(network)?.linkAddresses.orEmpty().map { it.address to it.prefixLength }
}.getOrDefault(emptyList())
