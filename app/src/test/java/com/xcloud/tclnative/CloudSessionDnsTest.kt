package com.xcloud.tclnative

import com.xcloud.tclnative.net.CloudSessionDns
import okhttp3.Dns
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class CloudSessionDnsTest {
    @Test fun requiresTwoSuccessfulLookupsAndFallsBackIfTheSelectedDnsFails() {
        val host = "xbox.example"
        val systemAddress = InetAddress.getByAddress(byteArrayOf(127,0,0,1))
        val alternate = InetAddress.getByAddress(byteArrayOf(127,0,0,2))
        fun dns(lookup: (String) -> List<InetAddress>): Dns = object : Dns {
            override fun lookup(hostname: String) = lookup.invoke(hostname)
        }
        val system = dns { name ->
            if (name == host) Thread.sleep(35)
            listOf(systemAddress)
        }
        val flakyAttempts = AtomicInteger()
        val fastAttempts = AtomicInteger()
        val policy = CloudSessionDns(host, system, listOf(
            CloudSessionDns.Candidate("flaky", dns {
                if (flakyAttempts.incrementAndGet() > 1) throw UnknownHostException(it)
                listOf(systemAddress)
            }),
            CloudSessionDns.Candidate("fast", dns {
                if (fastAttempts.incrementAndGet() > 2) throw UnknownHostException(it)
                listOf(alternate)
            })
        ))
        assertEquals(listOf(systemAddress), policy.lookup("catalog.example"))
        assertEquals(0, fastAttempts.get())
        assertEquals(listOf(alternate), policy.lookup(host))
        assertEquals("fast", policy.activeResolver)
        assertEquals(2, flakyAttempts.get())
        assertEquals(listOf(systemAddress), policy.lookup(host))
        assertEquals("SYSTEM", policy.activeResolver)
    }
    @Test fun sessionsReuseOnlyTheResolverAndRefreshTheChoiceAfterNetworkChangeOrExpiry() {
        val host = "xbox.example"
        val systemAddress = InetAddress.getByAddress(byteArrayOf(127,0,0,1))
        val firstAddress = InetAddress.getByAddress(byteArrayOf(127,0,0,2))
        val newAddress = InetAddress.getByAddress(byteArrayOf(127,0,0,3))
        val attempts = AtomicInteger()
        val time = AtomicLong()
        var network: String? = "wifi"
        val system = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                Thread.sleep(35)
                return listOf(systemAddress)
            }
        }
        val public = object : Dns {
            override fun lookup(hostname: String) = listOf(if (attempts.incrementAndGet() <= 2) firstAddress else newAddress)
        }
        val cache = CloudSessionDns.ResolverCache()
        fun session() = CloudSessionDns(host, system, listOf(CloudSessionDns.Candidate("fast", public)), { network }, time::get, cache)

        assertEquals(listOf(firstAddress), session().lookup(host))
        assertEquals(2, attempts.get())
        val next = session()
        assertEquals(listOf(newAddress), next.lookup(host))
        assertEquals(3, attempts.get())
        assertTrue(next.diagnostics().contains("mode=CACHE"))
        next.lookup(host)
        assertEquals(4, attempts.get())
        assertTrue(next.diagnostics().startsWith("DNS/fast; mode=SESSION"))
        assertTrue(next.diagnostics().contains("DNS_SELECTION/fast; mode=CACHE"))
        network = "ethernet"
        next.lookup(host)
        assertEquals(6, attempts.get())
        assertTrue(next.diagnostics().contains("mode=PROBE"))
        time.addAndGet(TimeUnit.MINUTES.toNanos(5))
        session().lookup(host)
        assertEquals(8, attempts.get())
        network = null
        assertEquals(listOf(systemAddress), next.lookup(host))
        assertEquals(8, attempts.get())
        assertTrue(next.diagnostics().contains("mode=SYSTEM_POLICY"))
    }

    @Test fun unrelatedHostsKeepUsingTheSystemWhileSignalingProbesAreInProgress() {
        val host = "xbox.example"
        val address = InetAddress.getByAddress(byteArrayOf(127,0,0,1))
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val unrelatedResolved = CountDownLatch(1)
        val system = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                // Force a comparison even when the system would normally win immediately.
                if (hostname == host) started.await(2, TimeUnit.SECONDS)
                return listOf(address)
            }
        }
        val blocked = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                started.countDown()
                finish.await(2, TimeUnit.SECONDS)
                return listOf(address)
            }
        }
        val policy = CloudSessionDns(host, system, listOf(CloudSessionDns.Candidate("blocked", blocked)))
        val signaling = Thread { policy.lookup(host) }
        val catalog = Thread {
            policy.lookup("catalog.example")
            unrelatedResolved.countDown()
        }
        signaling.start()
        try {
            assertTrue(started.await(2, TimeUnit.SECONDS))
            catalog.start()
            assertTrue(unrelatedResolved.await(500, TimeUnit.MILLISECONDS))
        } finally {
            finish.countDown()
            signaling.join()
            catalog.join()
        }
    }

    private fun resolver(block: () -> List<InetAddress>) = object : Dns {
        override fun lookup(hostname: String) = block()
    }
    private val answer = listOf(InetAddress.getByAddress(byteArrayOf(127,0,0,1)))

    @Test fun failedCachedSystemDoesNotTrapTheRestOfTheSession() {
        val cache = CloudSessionDns.ResolverCache()
        cache.put(CloudSessionDns.ResolverCache.Key("wifi","xbox.example"), "SYSTEM", 0L)
        val attempts = AtomicInteger()
        val policy = CloudSessionDns("xbox.example", resolver { throw UnknownHostException() },
            listOf(CloudSessionDns.Candidate("usable", resolver { attempts.incrementAndGet(); answer })),
            { "wifi" }, { 1L }, cache)
        assertThrows(UnknownHostException::class.java) { policy.lookup("xbox.example") }
        assertEquals(answer, policy.lookup("xbox.example"))
        assertEquals("usable", policy.activeResolver)
        assertEquals(2, attempts.get())
    }

    @Test fun sameSessionHonorsTheOriginalCacheExpiryWithoutCachingAnswers() {
        val cache = CloudSessionDns.ResolverCache()
        val key = CloudSessionDns.ResolverCache.Key("network", "xbox.example")
        cache.put(key, "SYSTEM", 0L)
        val clock = AtomicLong(TimeUnit.SECONDS.toNanos(299))
        val calls = AtomicInteger()
        val policy = CloudSessionDns(key.host, resolver { calls.incrementAndGet(); answer }, emptyList(),
            { key.network }, clock::get, cache)
        policy.lookup(key.host)
        assertEquals(1,calls.get())
        clock.set(TimeUnit.SECONDS.toNanos(300))
        policy.lookup(key.host)
        assertEquals(3,calls.get())
        assertTrue(policy.diagnostics().contains("mode=PROBE"))
    }

    @Test fun changingPolicyDuringPublicProbeDiscardsThatAnswerAndStopsTheSecondLookup() {
        val external = AtomicInteger()
        val network = java.util.concurrent.atomic.AtomicReference<String?>("wifi")
        val policy = CloudSessionDns("xbox.example", resolver { Thread.sleep(20); answer },
            listOf(CloudSessionDns.Candidate("external",resolver {
                external.incrementAndGet()
                network.set(null)
                listOf(InetAddress.getByAddress(byteArrayOf(127,0,0,2)))
            })), network::get, cache=CloudSessionDns.ResolverCache())
        assertEquals(answer, policy.lookup("xbox.example"))
        assertTrue(policy.diagnostics().contains("NETWORK_CHANGED"))
        assertEquals(answer, policy.lookup("xbox.example"))
        assertEquals(1, external.get())
        assertTrue(policy.diagnostics().contains("SYSTEM_POLICY"))
    }

    @Test fun failedPublicAndEmptySystemAnswersCanRecoverOnNextLookup() {
        val key = CloudSessionDns.ResolverCache.Key("wifi", "xbox.example")
        val cache = CloudSessionDns.ResolverCache()
        cache.put(key,"external",0L)
        val calls = AtomicInteger()
        val policy = CloudSessionDns(key.host, resolver { emptyList() },
            listOf(CloudSessionDns.Candidate("external", resolver {
                if (calls.incrementAndGet()==1) throw UnknownHostException()
                answer
            })), { key.network }, { 1L }, cache)
        assertThrows(UnknownHostException::class.java) { policy.lookup(key.host) }
        assertEquals(answer, policy.lookup(key.host))
        assertEquals(3, calls.get())
    }
}
