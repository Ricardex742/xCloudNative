package com.xcloud.tclnative

import com.xcloud.tclnative.net.FixedNetworkUnavailableException
import com.xcloud.tclnative.net.PlaybackNetwork
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PlaybackNetworkTest {
    @Test fun noEligibleNetworkCannotFallBackToTheDefaultClient() {
        val policy = PlaybackNetwork({ true }) { null }
        assertFalse(policy.allowed())
        assertThrows(FixedNetworkUnavailableException::class.java) {
            policy.client(OkHttpClient()) { throw AssertionError("Default client used") }
        }
    }

    @Test fun fixedClientsShareTheirOwnPoolUntilTheAndroidNetworkChanges() {
        var network = ShadowNetwork.newInstance(101)
        val policy = PlaybackNetwork({ true }) { network }
        val base = OkHttpClient()
        val first = policy.client(base)
        val next = policy.client(base)
        assertSame(network.socketFactory, first.socketFactory)
        assertNotSame(base.dns, first.dns)
        assertNotSame(base.connectionPool, first.connectionPool)
        assertSame(first.connectionPool, next.connectionPool)
        assertSame(first.dns, next.dns)

        network = ShadowNetwork.newInstance(102)
        val replacement = policy.client(base)
        assertSame(network.socketFactory, replacement.socketFactory)
        assertNotSame(first.connectionPool, replacement.connectionPool)
    }

    @Test fun keepAliveWaitsWithoutSendingWhileFixedNetworkIsUnavailable() = runTest {
        var restricted = true
        var sends = 0
        val policy = PlaybackNetwork({ restricted }) { null }
        val client = OkHttpClient()
        val maintenance = launch {
            policy.whenAllowed {
                assertSame(client, policy.client(client))
                sends++
            }
        }
        advanceTimeBy(90_000)
        assertEquals(0, sends)
        assertTrue(maintenance.isActive)
        restricted = false
        runCurrent()
        assertEquals(1, sends)
    }
}
