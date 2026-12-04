package com.xcloud.tclnative

import com.xcloud.tclnative.net.AppUpdate
import com.xcloud.tclnative.net.AppUpdates
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class AppUpdatesTest {
    private fun apk(version: String) =
        "https://github.com/Ricardex742/xCloudNative/releases/download/v$version/xCLOUD-$version.apk"

    private fun release(version: String = "0.51.0", url: String = apk(version),
                        state: String = "uploaded", prerelease: Boolean = false, draft: Boolean = false) =
        MockResponse().setBody("""
            {"tag_name":"v$version","draft":$draft,"prerelease":$prerelease,"assets":[
              {"name":"xCLOUD-$version.apk","state":"$state","size":58757398,"browser_download_url":"$url"}
            ]}
        """.trimIndent())

    @Test fun comparesVersionNumbersAndUsesTheCanonicalUploadedApk() = runBlocking {
        MockWebServer().use { server ->
            val updates = AppUpdates(server.url("/releases/latest"))
            server.enqueue(release("0.51.10"))
            assertEquals(AppUpdate.Available("0.51.10", apk("0.51.10")), updates.check("0.51.9"))
            server.enqueue(release())
            assertEquals(AppUpdate.Available("0.51.0", apk("0.51.0")), updates.check("0.51.0-rc.1"))
            server.enqueue(release())
            assertEquals(AppUpdate.Current, updates.check("0.51.0"))
            server.enqueue(release())
            assertEquals(AppUpdate.Current, updates.check("0.52.0"))
            val request = server.takeRequest()
            assertEquals("/releases/latest", request.path)
            assertEquals("application/vnd.github+json", request.getHeader("Accept"))
        }
    }

    @Test fun neverOffersMirroredOrUnfinishedApks() = runBlocking {
        MockWebServer().use { server ->
            val updates = AppUpdates(server.url("/releases/latest"))
            server.enqueue(release(url = "https://example.com/xCLOUD-0.51.0.apk"))
            assertEquals(AppUpdate.ApkUnavailable, updates.check("0.50.0"))
            server.enqueue(release(state = "starter"))
            assertEquals(AppUpdate.ApkUnavailable, updates.check("0.50.0"))
        }
    }

    @Test fun neverReportsCurrentWhenGithubFailsOrReturnsAnUnpublishedVersion() {
        MockWebServer().use { server ->
            val updates = AppUpdates(server.url("/releases/latest"))
            server.enqueue(release(prerelease = true))
            assertThrows(IOException::class.java) { runBlocking { updates.check("0.50.0") } }
            server.enqueue(release(draft = true))
            assertThrows(IOException::class.java) { runBlocking { updates.check("0.50.0") } }
            server.enqueue(MockResponse().setResponseCode(429))
            assertThrows(IOException::class.java) { runBlocking { updates.check("0.50.0") } }
        }
    }
}
