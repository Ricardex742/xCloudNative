package com.xcloud.tclnative

import com.xcloud.tclnative.webrtc.IceFamilyPolicy
import com.xcloud.tclnative.settings.IpPreference
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import org.webrtc.IceCandidate
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class IceFamilyPolicyTest {
    private val four=IceCandidate("0",0,"candidate:1 1 UDP 100 192.0.2.1 1000 typ host")
    private val six=IceCandidate("0",0,"candidate:2 1 UDP 100 2001:db8::1 1000 typ host")
    @Test fun completeSingleStackSkipsOnlyTheWaitAndNeverDropsOrReordersTheBackup() = runTest {
        for ((preference, first, other) in listOf(Triple(IpPreference.IPV4, four, six),
            Triple(IpPreference.IPV6, six, four))) {
            val routes = listOf(other, first)
            for (local in listOf(null, 4, 6)) {
                val start = currentTime
                val order = mutableListOf<IceCandidate>()
                val probes = mutableListOf<Int?>()
                val result = IceFamilyPolicy.add(routes, preference, { order.add(it) },
                    { awaitCancellation() }, { probes.add(it) }, local)
                val skip = local != null && local != preference.preferredFamily
                assertEquals(if (skip) 0L else IceFamilyPolicy.HEAD_START_MS, currentTime - start)
                assertEquals(local.takeIf { skip }, result.skippedForLocalFamily)
                assertEquals(listOf(first, other), order)
                assertEquals(listOf(preference.preferredFamily, null), probes)
            }
        }
    }

    @Test fun preferredFailureIsProgressWhileAutomaticFailureStillReachesTheSessionHandler() {
        assertFalse(IceFamilyPolicy.connectionMessage("FAILED",true).contains("FAILED"))
        assertTrue(IceFamilyPolicy.connectionMessage("FAILED",true).contains("IPv4"))
        assertTrue(IceFamilyPolicy.connectionMessage("FAILED",false).contains("FAILED"))
        assertTrue(IceFamilyPolicy.connectionMessage("CLOSED",true).contains("CLOSED"))
    }
    @Test fun anUnreachableIpv6GetsIpv4AfterAtMostTheBoundedHeadStart()=runTest {
        val added=mutableListOf<IceCandidate>()
        val result=IceFamilyPolicy.add(listOf(four,six),true,{ added.add(it);true },{ awaitCancellation() })
        assertTrue(result.ipv6First);assertEquals(listOf(six,four),added)
        assertEquals(750L,currentTime)
    }
    @Test fun rejectedOrFailedIpv6StillGetsIpv4WithoutWaiting()=runTest {
        val added=mutableListOf<IceCandidate>()
        val result=IceFamilyPolicy.add(listOf(four,six),true,{ added.add(it);it===four },{fail("No accepted IPv6")})
        assertEquals(1,result.rejected);assertEquals(listOf(six,four),added);assertEquals(0L,currentTime)
        added.clear()
        IceFamilyPolicy.add(listOf(four,six),true,{ added.add(it);true },{throw IOException("preferred family failed")})
        assertEquals(listOf(six,four),added);assertEquals(0L,currentTime)
    }
    @Test fun automaticOrSingleFamilyAddsImmediatelyAndNeverFiltersValidRoutes()=runTest {
        for((candidates,preference) in listOf(listOf(four,six) to false,listOf(four) to true,listOf(six) to true)) {
            val added=mutableListOf<IceCandidate>()
            val result=IceFamilyPolicy.add(candidates,preference,{ added.add(it);true },{fail("No head start needed")})
            assertEquals(candidates,added);assertFalse(result.ipv6First);assertEquals(0L,currentTime)
        }
    }
    @Test fun sessionCancellationDoesNotAddCandidatesToAClosingPeer()=runTest {
        val added=mutableListOf<IceCandidate>()
        val task=launch { IceFamilyPolicy.add(listOf(four,six),true,{added.add(it);true},{awaitCancellation()}) }
        runCurrent();task.cancelAndJoin();advanceUntilIdle()
        assertEquals(listOf(six),added)
    }
    @Test fun ipv4PreferenceHasTheSameBoundedFallbackAndPreservesIpv6()=runTest {
        val added=mutableListOf<IceCandidate>()
        val result=IceFamilyPolicy.add(listOf(six,four),IpPreference.IPV4,{added.add(it);true},{awaitCancellation()})
        assertEquals(4,result.preferredFamily);assertEquals(listOf(four,six),added);assertEquals(750L,currentTime)
        assertTrue(IceFamilyPolicy.connectionMessage("FAILED",4).contains("tentando IPv6"))
        assertFalse(IceFamilyPolicy.connectionMessage("FAILED",4).contains("FAILED"))
    }

    @Test fun partialRejectionPreservesAutomaticAndSingleStackConnectivity() = runTest {
        val other = IceCandidate("0",0,"candidate:3 1 UDP 99 192.0.2.2 1001 typ host")
        for ((preference, routes) in listOf(IpPreference.AUTO to listOf(six,four),
                IpPreference.IPV6 to listOf(other,four), IpPreference.IPV4 to listOf(four,other))) {
            val added = mutableListOf<IceCandidate>()
            val result = IceFamilyPolicy.add(routes,preference,{ added.add(it); it===four },{fail()})
            assertEquals(routes,added)
            assertEquals(1,result.rejected)
        }
        assertEquals(0L,currentTime)
    }

    @Test fun cancellationBetweenAutomaticCandidatesStopsBeforeTheNextOne() = runTest {
        val added = mutableListOf<IceCandidate>()
        launch {
            IceFamilyPolicy.add(listOf(six,four),IpPreference.AUTO,{ added.add(it); cancel(); true },{fail()})
        }.join()
        assertEquals(listOf(six),added)
    }

    @Test fun opaqueNamesDoNotProveDualStackOrDelayNumericCandidates() = runTest {
        val name = IceCandidate("0",0,"candidate:3 1 UDP 99 device.local 1001 typ host")
        val added = mutableListOf<IceCandidate>()
        IceFamilyPolicy.add(listOf(six,name),IpPreference.IPV4,{ added.add(it);true },{awaitCancellation()})
        assertEquals(0L,currentTime)
        assertEquals(listOf(six,name),added)
    }

    @Test fun refusingAllRoutesStillFailsAndEndsThePreferenceProbe() = runTest {
        for (preference in IpPreference.entries) {
            var tries = 0
            var probe: Int? = null
            try {
                IceFamilyPolicy.add(listOf(six,four), preference,{ tries++; false },{ fail() },{ probe=it })
                fail("No accepted route")
            } catch (error: IOException) {
                assertTrue(error.message.orEmpty().startsWith("ICE_REMOTE"))
            }
            assertEquals(2,tries)
            assertNull(probe)
        }
    }
}
