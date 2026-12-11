package com.xcloud.tclnative

import com.xcloud.tclnative.auth.XalAuthenticator.XboxSocialAccount
import com.xcloud.tclnative.catalog.LibraryTab
import com.xcloud.tclnative.catalog.XboxCloudContent
import com.xcloud.tclnative.catalog.XboxRedemption
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class XboxCloudContentTest {
    private val received = mutableListOf<Request>()
    private var current = true
    private var grantCalls = 0

    private fun content(answer: (Request) -> String) = XboxCloudContent(
        account = { grantCalls++; XboxSocialAccount("XBL3.0 x=demo;demo", "12345") },
        stillCurrent = { current },
        client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            received.add(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(answer(request).toResponseBody("application/json".toMediaType())).build()
        }.build()
    )

    @Test fun peopleSearchKeepsServerRankingAndEncodesGamertag() = runBlocking {
        val service = content { """
            {"people":[{"xuid":"3","gamertag":"Nova","uniqueModernGamertag":"Nova#42","presenceState":"offline"},
            {"xuid":"5","gamertag":"Nova","presenceState":"online"},{"xuid":"3","gamertag":"Duplicate"}]}
        """.trimIndent() }
        assertTrue(service.people("N", "pt-BR").isEmpty())
        assertTrue(received.isEmpty())
        val people = service.people("Nova #42", "pt-BR")
        assertEquals(listOf("Nova#42", "Nova"), people.map { it.gamertag })
        val request = received.single()
        assertEquals("peoplehub.xboxlive.com", request.url.host)
        assertEquals("Nova #42", request.url.queryParameter("q"))
        assertEquals("7", request.header("x-xbl-contract-version"))
    }

    @Test fun readUsesXboxSubscriptionIdentifiersAndUnseenEndpoint() = runBlocking {
        val service = content { request ->
            when {
                request.url.encodedPath.endsWith("/unseen") -> """{"UnseenCount":1}"""
                request.method == "POST" -> ""
                else -> """
                    {"items":[{"Seen":false,"MarkedRead":false,"Actions":[
                      {"ActionId":"42","SubscriptionCategory":"Microsoft.Xbox.People","SubscriptionType":"Follower",
                       "SubscriptionId":"real-id","Actor":{"ClassicGamertag":"Example","Id":"987"}}]}]}
                """.trimIndent()
            }
        }
        assertEquals(1, service.unseenNotifications("pt-BR"))
        val item = service.inbox("pt-BR").single()
        assertEquals("Example", item.actor)
        assertFalse(item.read)
        service.markInboxRead(listOf(item, item), "pt-BR")
        val write = received.last()
        assertEquals("/users/12345/inbox/subscriptions/batch", write.url.encodedPath)
        val payload = JSONObject(Buffer().apply { write.body!!.writeTo(this) }.readUtf8())
        assertEquals("LastRead", payload.getString("UpdateType"))
        assertEquals(1, payload.getJSONArray("Items").length())
        assertEquals("real-id", payload.getJSONArray("Items").getJSONObject(0).getString("SubscriptionId"))
        service.markInboxSeen(listOf(item), "pt-BR")
        val seen = JSONObject(Buffer().apply { received.last().body!!.writeTo(this) }.readUtf8())
        assertEquals("LastSeen", seen.getString("UpdateType"))
        assertEquals(1, grantCalls)
    }

    @Test fun redemptionRechecksCurrentPriceAndRequiresOrderConfirmation() = runBlocking {
        val service = content { request ->
            when {
                request.url.encodedPath.endsWith("/redeemPoints") -> """{"attributes":{"OrderId":"confirmed-order"}}"""
                else -> rewardsJson
            }
        }
        val overview = service.rewards("pt-BR")
        assertEquals(1000L, overview.balance)
        assertEquals(25L, overview.unclaimed)
        assertEquals(listOf("Earn"), overview.activities.map { it.title })
        val item = overview.catalog.single()
        assertEquals("Xbox test reward", item.title)
        assertTrue(runCatching { service.redeem(item.copy(points = 5), "pt-BR") }.isFailure)
        assertTrue(received.all { it.method == "GET" })
        assertEquals(XboxRedemption.CONFIRMED, service.redeem(item, "pt-BR"))
        assertTrue(runCatching { service.redeem(item, "pt-BR") }.isFailure)
        val request = received.single { it.method == "POST" }
        assertEquals("xgrant.xboxlive.com", request.url.host)
        val body = JSONObject(Buffer().apply { request.body!!.writeTo(this) }.readUtf8())
        assertEquals("sku-1", body.getString("item"))
        assertFalse(body.getString("transactionId").isBlank())
    }

    @Test fun editorialFeedHasValidatedActionsAndNeverReceivesXboxCredentials() = runBlocking {
        val service = content {
            val items = JSONArray(listOf(creative, unsafeCreative).map { JSONObject().put("item", it) })
            JSONObject().put("batchrsp", JSONObject().put("items", items)).toString()
        }
        val campaign = service.campaigns("pt-BR", "BR").single()
        assertEquals("Editorial title", campaign.title)
        assertEquals("Editorial subtitle", campaign.subtitle)
        assertEquals(LibraryTab.PURCHASED, campaign.collection)
        assertTrue(campaign.gamePass)
        val request = received.single()
        assertEquals("arc.msn.com", request.url.host)
        assertEquals("3014063528", request.url.queryParameter("placement"))
        assertEquals("BR", request.url.queryParameter("country"))
        assertNull(request.header("Authorization"))
        assertEquals(0, grantCalls)
        current = false
        assertTrue(runCatching { service.inbox("pt-BR") }.isFailure)
        assertEquals(1, received.size)
    }

    private companion object {
        val creative = """
            {"ad":{"title":"Editorial title","subtitle":"Editorial subtitle","actionLink":"/gallery/buy-and-stream",
            "heroImageUri":"https://res.public.onecdn.static.microsoft/creative/test.png"},"rdr":[{"u":"Game Pass"}]}
        """.trimIndent()
        val unsafeCreative = """
            {"ad":{"title":"Excluded art","actionLink":"https://example.org/products/9N4PT8HGCDHQ",
            "heroImageUri":"https://example.org/track.png"}}
        """.trimIndent()
        val rewardsJson = """
            {"hasProgramAccess":true,"balance":1000,"unclaimedBalance":25,
            "programOfferings":[{"activities":[{"activityId":"earn","title":"Earn","rewardsPoints":25,"status":"completed"}]}],
            "catalog":[{"name":"sku-1","price":150,"attributes":{"title":"Xbox test reward"}},
            {"name":"sku-variable","price":1,"attributes":{"title":"Variable amount"},"variableAmountDetails":{}}]}
        """.trimIndent()
    }
}
