package com.xcloud.tclnative.signaling

import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Protocol
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy

/** Per allocation. Only counts, times and address families leave the process. */
internal class SignalingRouteTrace {
    private var family = "n/d"
    private var previous: InetAddress? = null
    private var changes = 0
    private var acquisitions = 0
    private var failures = 0
    private var dnsSamples = 0
    private var dnsNs = 0L
    private var connections = 0
    private var connectionNs = 0L

    @Synchronized internal fun acquired(address: InetAddress?, proxy: Boolean) {
        acquisitions++
        if (proxy) {
            family = "PROXY"
            previous = null
            return
        }
        family = when (address) {
            is Inet4Address -> "IPv4"
            is Inet6Address -> "IPv6"
            else -> "n/d"
        }
        if (address != null && previous != null && previous != address) changes++
        previous = address
    }

    // OkHttp may overlap a queue estimate with polling. Each call owns its clocks.
    fun listener() = object : EventListener() {
        private var dnsStartNs = 0L
        private var connectStartNs = 0L

        override fun dnsStart(call: Call, domainName: String) { dnsStartNs = System.nanoTime() }
        override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
            val elapsed = System.nanoTime() - dnsStartNs
            synchronized(this@SignalingRouteTrace) {
                dnsSamples++
                dnsNs += elapsed
            }
        }
        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
            connectStartNs = System.nanoTime()
        }
        override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
            if (protocol == null) return
            val elapsed = System.nanoTime() - connectStartNs
            synchronized(this@SignalingRouteTrace) {
                connections++
                connectionNs += elapsed
            }
        }
        override fun connectFailed(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy,
                                   protocol: Protocol?, ioe: IOException) {
            synchronized(this@SignalingRouteTrace) { failures++ }
        }
        override fun connectionAcquired(call: Call, connection: Connection) {
            acquired(connection.socket().inetAddress, connection.route().proxy.type() != Proxy.Type.DIRECT)
        }
    }

    @Synchronized fun diagnostics(): String {
        fun meanUs(ns: Long, samples: Int) = if (samples > 0) (ns / samples / 1000).toString() else "n/d"
        return "SIGNAL_HTTP/last=$family; acquisitions=$acquisitions; endpoint_changes=$changes" +
            "; dns_samples=$dnsSamples; dns_mean_us=${meanUs(dnsNs, dnsSamples)}" +
            "; connects=$connections; connect_mean_us=${meanUs(connectionNs, connections)}; connect_failed=$failures"
    }
}
