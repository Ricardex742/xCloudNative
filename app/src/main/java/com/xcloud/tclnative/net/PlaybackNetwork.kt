package com.xcloud.tclnative.net

import android.net.LinkProperties
import android.net.Network
import android.os.Build
import kotlinx.coroutines.delay
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetAddress

/** Keep Android's DNS64 synthesis on translated networks and respect Private DNS. */
internal fun LinkProperties.requiresSystemDns(): Boolean {
    if (Build.VERSION.SDK_INT >= 28 && isPrivateDnsActive) return true
    if (Build.VERSION.SDK_INT >= 30 && nat64Prefix != null) return true
    return linkAddresses.none { it.address is java.net.Inet4Address }
}

/** Routes only playback traffic. The rest of the app keeps Android's default networking. */
class PlaybackNetwork(private val fixedOnly: () -> Boolean, private val fixedNetwork: () -> Network?) {
    private class Route(val network: Network) {
        val connections = ConnectionPool()
        val sockets = network.socketFactory
        val dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = network.getAllByName(hostname).toList()
        }
    }
    private var route: Route? = null
    internal val restricted get() = fixedOnly()
    internal fun allowed() = !restricted || fixedNetwork() != null

    internal fun client(base: OkHttpClient): OkHttpClient = client(base) { base }

    @Synchronized
    internal fun client(base: OkHttpClient, unrestricted: () -> OkHttpClient): OkHttpClient {
        if (!restricted) return unrestricted()
        val network = fixedNetwork() ?: throw FixedNetworkUnavailableException()
        val selected = route?.takeIf { it.network == network } ?: Route(network).also {
            route?.connections?.evictAll()
            route = it
        }
        return base.newBuilder().socketFactory(selected.sockets).connectionPool(selected.connections)
            .dns(selected.dns).build()
    }

    internal suspend fun <T> whenAllowed(send: suspend () -> T): T {
        while (true) {
            while (!allowed()) delay(500)
            try { return send() }
            catch (_: FixedNetworkUnavailableException) { /* The network changed before creating the call. */ }
        }
    }
}

internal class FixedNetworkUnavailableException : IOException("PLAYBACK_FIXED_NETWORK_UNAVAILABLE")
