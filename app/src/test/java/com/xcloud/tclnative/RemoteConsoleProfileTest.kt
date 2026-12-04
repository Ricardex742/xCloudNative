package com.xcloud.tclnative

import java.net.InetAddress
import com.xcloud.tclnative.net.RemoteMediaRoute
import com.xcloud.tclnative.net.RemoteRouteObservation
import com.xcloud.tclnative.net.remoteMediaRoute
import com.xcloud.tclnative.settings.RemotePlayProfile
import com.xcloud.tclnative.settings.RemotePlayProfileStore
import com.xcloud.tclnative.settings.RemoteResolution
import com.xcloud.tclnative.webrtc.RtcSample
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RemoteConsoleProfileTest {
    @Test fun profilesAndRouteHistoryStayWithTheAuthenticatedAccountAndConsole() {
        val context = RuntimeEnvironment.getApplication()
        val store = RemotePlayProfileStore(context, "first-account")
        val test = RemotePlayProfile(RemoteResolution.FULL_HD, 8000, microphone = true)
        val check = RemoteRouteObservation(RemoteMediaRoute.RELAY, 18.5, 12345)
        store.save("first-console", test)
        store.saveRoute("first-console", check)
        assertEquals(test, RemotePlayProfileStore(context, "first-account").read("first-console"))
        assertEquals(check, RemotePlayProfileStore(context, "first-account").lastRoute("first-console"))
        assertEquals(RemotePlayProfile(), store.read("second-console"))
        assertNull(store.lastRoute("second-console"))
        assertEquals(RemotePlayProfile(), RemotePlayProfileStore(context, "second-account").read("first-console"))
        assertNull(RemotePlayProfileStore(context, "second-account").lastRoute("first-console"))
    }

    @Test fun rtcRouteDistinguishesOnLinkRelayPublicAndAmbiguousCandidates() {
        val prefixes = listOf(InetAddress.getByName("192.168.0.25") to 24, InetAddress.getByName("fd00:100::12") to 64)
        fun candidate(address: String, type: String = "host") =
            RtcSample(address, "remote-candidate", 0.0, mapOf("candidateType" to type, "address" to address))
        val local = candidate("192.168.0.25")
        assertEquals(RemoteMediaRoute.LAN, remoteMediaRoute(local, candidate("192.168.0.79")) { prefixes })
        assertEquals(RemoteMediaRoute.LAN, remoteMediaRoute(candidate("fd00:100::12"), candidate("fd00:100::ff")) { prefixes })
        assertEquals(RemoteMediaRoute.PRIVATE_UNCONFIRMED, remoteMediaRoute(local, candidate("192.168.1.79")) { prefixes })
        assertEquals(RemoteMediaRoute.PRIVATE_UNCONFIRMED, remoteMediaRoute(local, candidate("192.168.0.79")) { emptyList() })
        assertEquals(RemoteMediaRoute.RELAY, remoteMediaRoute(local, candidate("187.1.1.23", "relay")) { prefixes })
        assertEquals(RemoteMediaRoute.PUBLIC_DIRECT, remoteMediaRoute(local, candidate("187.1.1.23", "srflx")) { prefixes })
        assertEquals(RemoteMediaRoute.UNKNOWN, remoteMediaRoute(local, candidate("candidate.local")) { prefixes })
    }
}
