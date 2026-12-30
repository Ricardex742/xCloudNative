package com.xcloud.tclnative

import com.xcloud.tclnative.settings.IpPreference
import com.xcloud.tclnative.webrtc.*
import org.junit.Assert.*
import org.junit.Test
import org.webrtc.PeerConnection

class AutomaticNetworkPolicyTest {
    @Test fun transportKeepsDefaultTrafficClassForEveryFamily() {
        for (family in IpPreference.values()) {
            val config=PeerConnection.RTCConfiguration(emptyList())
            config.enableDscp=true
            AutomaticNetworkPolicy.configure(config,family)
            assertFalse(config.enableDscp)
        }
    }

    @Test fun automaticChecksLiveAndBackupRoutesWithoutFilteringFamiliesOrRestartingIce() {
        val config=PeerConnection.RTCConfiguration(emptyList())
        AutomaticNetworkPolicy.configure(config,IpPreference.AUTO)
        assertEquals(PeerConnection.CandidateNetworkPolicy.ALL,config.candidateNetworkPolicy)
        assertFalse(config.disableIPv6OnWifi);assertEquals(5,config.maxIPv6Networks)
        assertEquals(1000,config.iceBackupCandidatePairPingInterval)
        assertEquals(1000,config.stableWritableConnectionPingIntervalMs)
        assertEquals(1000,config.iceCheckIntervalStrongConnectivityMs)
        assertEquals(250,config.iceCheckIntervalWeakConnectivityMs)
        assertEquals(200,config.iceCheckMinInterval)
        assertEquals(PeerConnection.ContinualGatheringPolicy.GATHER_ONCE,config.continualGatheringPolicy)
    }
    private fun sample(id: String,type: String,vararg data: Pair<String,Any>)=RtcSample(id,type,1.0,mapOf(*data))
    private fun stats(selected: String="p4",rtt: Double=.04)=listOf(
        sample("video","inbound-rtp","kind" to "video","transportId" to "t","bytesReceived" to 123L),
        sample("t","transport","selectedCandidatePairId" to selected),
        sample("p4","candidate-pair","localCandidateId" to "l4","remoteCandidateId" to "r4","state" to "succeeded","currentRoundTripTime" to rtt),
        sample("p6","candidate-pair","localCandidateId" to "l6","remoteCandidateId" to "r6","state" to "succeeded","nominated" to true,"currentRoundTripTime" to .001),
        sample("l4","local-candidate","address" to "192.0.2.40"),sample("r4","remote-candidate","address" to "198.51.100.40"),
        sample("l6","local-candidate","address" to "2001:db8::4"),sample("r6","remote-candidate","address" to "2001:db8::6")
    )
    @Test fun reportsActualTransportRouteEvenWhenBackupHasBetterRttAndNeverLogsAddresses() {
        val monitor=NetworkRouteMonitor(IpPreference.AUTO)
        val collector = StreamStatsCollector(monitor)
        collector.collect(stats())
        val report=monitor.diagnostics()
        assertTrue(report,report.contains("IPv4 → IPv4 | RTT 40.0 ms"))
        assertTrue(report.contains("pares alternativos validados: 1"));assertTrue(report.contains("mudanças observadas: 0"))
        assertFalse(report.contains("192.0.2"));assertFalse(report.contains("2001:db8"))
        collector.collect(stats("p6"));assertTrue(monitor.diagnostics().contains("IPv6 → IPv6 | RTT 1.0 ms"))
        assertTrue(monitor.diagnostics().contains("mudanças observadas: 1"))
        collector.collect(stats("p6"));assertTrue(monitor.diagnostics().contains("mudanças observadas: 1"))
    }
    @Test fun missingSelectionAndInvalidRttDoNotPretendAValidatedRouteOrLatency() {
        val monitor=NetworkRouteMonitor(IpPreference.AUTO)
        val collector = StreamStatsCollector(monitor)
        collector.collect(stats().filterNot { it.type=="transport" })
        assertTrue(monitor.diagnostics().contains("seleção ainda não informada"))
        collector.collect(stats(rtt=Double.NaN));assertTrue(monitor.diagnostics().contains("RTT n/d"))
        collector.collect(stats(rtt=-1.0));assertTrue(monitor.diagnostics().contains("RTT n/d"))
    }

    @Test fun missingVideoPairMustNotBorrowRttFromAnUnrelatedTransport() {
        val fixture = stats().map { if (it.id=="t") it.copy(values=emptyMap()) else it } +
            sample("audio","transport","selectedCandidatePairId" to "p6")
        assertNull(StreamStatsCollector().collect(fixture).rttMs)
        val routes = NetworkRouteMonitor(IpPreference.AUTO)
        StreamStatsCollector(routes).collect(fixture)
        assertTrue(routes.diagnostics().contains("seleção ainda não informada"))
    }

    @Test fun aNominatedBackupAloneIsNotEvidenceOfTheSelectedRtt() {
        val fixture = stats().filterNot { it.type=="transport" }
        assertNull(StreamStatsCollector().collect(fixture).rttMs)
    }

    @Test fun routeAndRttFollowActiveVideoEvenWithLargerRetiredStream() {
        val monitor = NetworkRouteMonitor(IpPreference.IPV4)
        val collector = StreamStatsCollector(monitor)
        fun frame(time: Double, bytes: Long) = (stats() + listOf(
            sample("t6","transport","selectedCandidatePairId" to "p6"),
            sample("video6","inbound-rtp","kind" to "video","transportId" to "t6","bytesReceived" to bytes)
        )).map { it.copy(timestampUs=time) }
        assertEquals(40.0,collector.collect(frame(1.0,1)).rttMs!!,0.01)
        assertEquals(1.0,collector.collect(frame(2.0,50)).rttMs!!,0.01)
        val details = monitor.diagnostics()
        assertTrue(details,details.contains("IPv6 → IPv6 | RTT 1.0 ms"))
        assertTrue(details,details.contains("mudanças observadas: 1"))
        assertTrue(details,details.contains("pares alternativos validados: 0"))
        collector.collect(emptyList())
        assertTrue(monitor.diagnostics().contains("seleção ainda não informada"))
    }

    @Test fun explicitSelectionIsScopedToTheVideoTransportAndMustBeUnique() {
        val fixture = stats().map {
            when (it.id) {
                "t" -> it.copy(values=emptyMap())
                "p6" -> it.copy(values=it.values + mapOf("selected" to true, "transportId" to "t"))
                else -> it
            }
        }
        val collector = StreamStatsCollector()
        assertEquals(1.0,collector.collect(fixture).rttMs!!,0.01)
        val extra = sample("backup","candidate-pair","selected" to true,"transportId" to "t",
            "state" to "succeeded","currentRoundTripTime" to .5)
        assertNull(collector.collect(fixture+extra).rttMs)
        assertNull(collector.collect(fixture.map {
            if (it.id=="p6") it.copy(values=it.values+("transportId" to "other")) else it
        }).rttMs)
    }
}
