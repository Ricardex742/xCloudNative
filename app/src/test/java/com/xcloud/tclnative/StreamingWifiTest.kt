package com.xcloud.tclnative

import com.xcloud.tclnative.net.StreamingWifi
import org.junit.Assert.*
import org.junit.Test

class StreamingWifiTest {
    @Test fun lockFollowsActivePlaybackAndRouteWithoutStackingRequests() {
        var held = 0
        var requests = 0
        val wifi = StreamingWifi {
            requests++
            held++
            val release: () -> Unit = { held-- }
            release
        }
        wifi.update(false, true)
        wifi.update(true, false)
        assertEquals(0, requests)
        repeat(8) { wifi.update(true, true) }
        assertEquals(1, requests)
        assertEquals(1, held)
        assertEquals("STREAM_WIFI/HELD", wifi.diagnostics())
        wifi.update(true, false)
        assertEquals(0, held)
        wifi.update(true, true)
        assertEquals(2, requests)
        repeat(3) { wifi.update(false, true) }
        assertEquals(0, held)
        assertEquals("STREAM_WIFI/IDLE", wifi.diagnostics())
    }

    @Test fun rejectedLockIsOptionalAndCanRetryAfterResume() {
        var attempts = 0
        val wifi = StreamingWifi {
            attempts++
            if (attempts == 1) throw SecurityException()
            ({})
        }
        repeat(4) { wifi.update(true, true) }
        assertEquals(1, attempts)
        assertEquals("STREAM_WIFI/UNAVAILABLE", wifi.diagnostics())
        wifi.update(false, false)
        wifi.update(true, true)
        assertEquals("STREAM_WIFI/HELD", wifi.diagnostics())
    }
}
