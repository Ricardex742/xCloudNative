package com.xcloud.tclnative.net

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Resolves only the Xbox signaling hostname. The system handles all other hostnames. */
internal class CloudSessionDns(
    private val host: String,
    private val system: Dns,
    private val candidates: List<Candidate> = publicResolvers,
    private val networkKey: (() -> String?)? = null,
    private val clockNs: () -> Long = System::nanoTime,
    private val cache: ResolverCache = sharedCache
) : Dns {
    internal data class Candidate(val name: String, val resolver: Dns)
    private data class Sample(val candidate: Candidate, val addresses: List<InetAddress>, val worstMs: Double)
    private data class Choice(val network: String?, val resolver: Candidate, val chosenAt: Long)
    private val systemCandidate = Candidate("SYSTEM", system)
    private var chosen: Choice? = null
    @Volatile private var lastLookup = "DNS/SYSTEM; mode=PENDING"
    @Volatile private var lastSelection: String? = null
    internal val activeResolver get() = lastLookup.substringAfter("DNS/").substringBefore(';')
    fun diagnostics(): String {
        val lookup = lastLookup
        val selection = lastSelection
        return if (selection != null && selection != lookup) "$lookup\nDNS_SELECTION/${selection.substringAfter('/')}" else lookup
    }

    override fun lookup(hostname: String): List<InetAddress> =
        if (hostname.equals(host, ignoreCase = true)) lookupSignaling(hostname) else system.lookup(hostname)

    @Synchronized private fun lookupSignaling(hostname: String): List<InetAddress> {
        val start = clockNs()
        val network = networkKey?.invoke()
        if (networkKey != null && network == null) {
            chosen = null
            return resolveSystem(hostname, start, "SYSTEM_POLICY")
        }
        val key = network?.let { ResolverCache.Key(it, host.lowercase(Locale.ROOT)) }
        val existing = chosen?.takeIf { it.network == network && start - it.chosenAt in 0 until CHOICE_TTL_NS }
        val choice = existing ?: key?.let { cache.get(it, start) }?.let { entry ->
            val resolver = if (entry.name == systemCandidate.name) systemCandidate else candidates.firstOrNull { it.name == entry.name }
            resolver?.let { Choice(network, it, entry.chosenAt) }
        }
        if (choice == null) {
            chosen = null
            val measured = benchmark(hostname, network)
            if (networkKey?.invoke() != network) return resolveSystem(hostname, start, "NETWORK_CHANGED")
            if (measured == null) return fallback(hostname, start, network, "NO_PROBE_RESULT")
            val selected = Choice(network, measured.candidate, clockNs())
            chosen = selected
            if (key != null) cache.put(key, selected.resolver.name, selected.chosenAt)
            record(selected.resolver.name, start, "PROBE")
            return measured.addresses
        }
        val resolver = choice.resolver
        val addresses = try {
            resolve(resolver.resolver, hostname)
        } catch (error: UnknownHostException) {
            chosen = null
            if (key != null) cache.remove(key, resolver.name)
            if (networkKey?.invoke() != network) return resolveSystem(hostname, start, "NETWORK_CHANGED")
            record(resolver.name, start, "FAILED")
            if (resolver === systemCandidate) throw error
            return fallback(hostname, start, network, "FALLBACK")
        }
        if (networkKey?.invoke() != network) {
            chosen = null
            return resolveSystem(hostname, start, "NETWORK_CHANGED")
        }
        chosen = choice
        record(resolver.name, start, if (existing != null) "SESSION" else "CACHE")
        return addresses
    }

    private fun resolve(dns: Dns, hostname: String) =
        dns.lookup(hostname).ifEmpty { throw UnknownHostException(hostname) }

    private fun fallback(hostname: String, start: Long, network: String?, mode: String): List<InetAddress> {
        val addresses = resolveSystem(hostname, start, mode)
        // A failed fallback must not pin the broken resolver during the next /state retry.
        if (networkKey?.invoke() == network) chosen = Choice(network, systemCandidate, clockNs())
        return addresses
    }

    private fun resolveSystem(hostname: String, start: Long, mode: String) =
        try { resolve(system, hostname).also { record(systemCandidate.name, start, mode) } }
        catch (failure: UnknownHostException) {
            record(systemCandidate.name, start, "FAILED")
            throw failure
        }

    private fun record(resolver: String, start: Long, mode: String) {
        val result = "DNS/$resolver; mode=$mode; lookup_ms=${(clockNs() - start).coerceAtLeast(0) / 1_000_000}"
        if (mode != "SESSION") lastSelection = result
        lastLookup = result
    }

    private fun probe(candidate: Candidate, hostname: String, network: String?): Sample? {
        var worst = 0.0
        var addresses = emptyList<InetAddress>()
        repeat(2) {
            if (Thread.currentThread().isInterrupted) return null
            if (candidate !== systemCandidate && networkKey?.invoke() != network) return null
            val start = System.nanoTime()
            addresses = resolve(candidate.resolver, hostname)
            worst = maxOf(worst, (System.nanoTime() - start) / 1_000_000.0)
        }
        return Sample(candidate, addresses, worst)
    }

    private fun benchmark(hostname: String, network: String?): Sample? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1250)
        val checks = ArrayList<Future<Sample?>>(candidates.size + 1)
        fun submit(candidate: Candidate) = workers.submit<Sample?> {
            probe(candidate, hostname, network)
        }.also { checks.add(it) }
        fun result(check: Future<Sample?>, waitNs: Long): Sample? = try {
            check.get(waitNs.coerceAtLeast(0), TimeUnit.NANOSECONDS)
        } catch (_: ExecutionException) { null }
          catch (_: TimeoutException) { null }

        try {
            // Two fast system lookups already win the 5 ms tie-break, even against a
            // hypothetical zero-cost resolver. Do not send ten unnecessary DoH queries.
            val systemCheck = submit(systemCandidate)
            val early = result(systemCheck, TimeUnit.MILLISECONDS.toNanos(10))
            if (early != null && early.worstMs <= SYSTEM_MARGIN_MS) return early
            if (networkKey?.invoke() != network) return null
            candidates.forEach { submit(it) }
            val samples = checks.mapNotNull { result(it, deadline - System.nanoTime()) }
            val fastest = samples.minByOrNull { it.worstMs } ?: return null
            return samples.firstOrNull { it.candidate === systemCandidate && it.worstMs <= fastest.worstMs + SYSTEM_MARGIN_MS }
                ?: fastest
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw UnknownHostException(hostname)
        } finally {
            checks.forEach { if (!it.isDone) it.cancel(true) }
        }
    }

    /** Cache only the resolver choice. The next connection always resolves the name again. */
    internal class ResolverCache {
        data class Key(val network: String, val host: String)
        data class Entry(val name: String, val chosenAt: Long)
        private val values = LinkedHashMap<Key, Entry>(16, .75f, true)

        @Synchronized fun get(key: Key, now: Long): Entry? {
            val entry = values[key] ?: return null
            if (now - entry.chosenAt in 0 until CHOICE_TTL_NS) return entry
            values.remove(key)
            return null
        }
        @Synchronized fun put(key: Key, resolver: String, now: Long) {
            values[key] = Entry(resolver, now)
            if (values.size > 16) values.remove(values.keys.first())
        }
        @Synchronized fun remove(key: Key, resolver: String) {
            if (values[key]?.name == resolver) values.remove(key)
        }
    }

    private companion object {
        const val SYSTEM_MARGIN_MS = 5.0
        const val CHOICE_TTL_NS = 300_000_000_000L
        val sharedCache = ResolverCache()
        val https = OkHttpClient.Builder().callTimeout(600, TimeUnit.MILLISECONDS)
            .followRedirects(false).followSslRedirects(false).build()
        val publicResolvers by lazy { listOf(
            Candidate("Cloudflare", encrypted("https://cloudflare-dns.com/dns-query", "1.1.1.1", "2606:4700:4700::1111")),
            Candidate("Google", encrypted("https://dns.google/dns-query", "8.8.8.8", "2001:4860:4860::8888")),
            Candidate("Quad9", encrypted("https://dns.quad9.net/dns-query", "9.9.9.9", "2620:fe::fe")),
            Candidate("AdGuard", encrypted("https://unfiltered.adguard-dns.com/dns-query", "94.140.14.140", "2a10:50c0::1:ff")),
            Candidate("OpenDNS", encrypted("https://doh.opendns.com/dns-query", "146.112.41.2"))
        ) }
        val workers = Executors.newFixedThreadPool(6) { task -> Thread(task, "xCloud-DNS").apply { isDaemon = true } }

        fun encrypted(endpoint: String, vararg bootstrap: String): Dns = DnsOverHttps.Builder()
            .client(https).url(endpoint.toHttpUrl())
            .bootstrapDnsHosts(bootstrap.map(InetAddress::getByName)).includeIPv6(true).build()
    }
}
