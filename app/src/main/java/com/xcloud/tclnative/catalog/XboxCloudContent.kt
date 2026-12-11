package com.xcloud.tclnative.catalog

import android.os.SystemClock
import com.xcloud.tclnative.auth.XalAuthenticator.XboxSocialAccount
import com.xcloud.tclnative.net.CloudHttpException
import com.xcloud.tclnative.net.checkedBody
import com.xcloud.tclnative.net.readResponse
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

internal data class XboxCampaign(
    val title: String, val subtitle: String?, val image: String, val productId: String?,
    val collection: LibraryTab?, val gamePass: Boolean
) {
    val key get() = listOf(productId ?: collection?.name, title, image).joinToString("|")
}

internal data class XboxRewardActivity(val title: String, val description: String?, val points: Long?, val completed: Boolean)
internal data class XboxRewardItem(val id: String, val title: String, val description: String?, val points: Long)
internal enum class XboxRedemption { CONFIRMED, VERIFICATION_REQUIRED }
internal data class XboxRewardsOverview(
    val access: Boolean, val balance: Long? = null, val unclaimed: Long = 0,
    val activities: List<XboxRewardActivity> = emptyList(), val catalog: List<XboxRewardItem> = emptyList()
)

internal data class XboxInboxItem(
    val actionId: String, val category: String, val type: String, val subscriptionId: String,
    val date: String?, val seen: Boolean, val read: Boolean,
    val title: String?, val body: String?, val actor: String?, val location: String?,
    val xboxTitleId: String?, val productId: String?
) {
    fun subscription() = JSONObject().put("SubscriptionCategory", category)
        .put("SubscriptionType", type).put("SubscriptionId", subscriptionId)
}

/** One instance per dashboard account. Credentials stay in memory and never reach editorial or artwork hosts. */
internal class XboxCloudContent(
    private val account: suspend () -> XboxSocialAccount,
    private val stillCurrent: () -> Boolean,
    client: OkHttpClient = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
) {
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    private val accountLock = Mutex()
    private var cachedGrant: XboxSocialAccount? = null
    private var grantAt = 0L
    private val redemptionLock = Mutex()
    private val attemptedRedemptions = mutableSetOf<String>()

    private suspend fun grant() = accountLock.withLock {
        check(stillCurrent())
        val now = SystemClock.elapsedRealtime()
        cachedGrant?.takeIf { now - grantAt < 4 * 60_000 } ?: account().also {
            check(stillCurrent())
            cachedGrant = it
            grantAt = now
        }
    }

    suspend fun people(query: String, language: String): List<XboxFriend> {
        val term = query.trim().take(100)
        if (term.length < 2) return emptyList()
        val url = "https://peoplehub.xboxlive.com/users/me/people/search/decoration/detail,preferredColor".toHttpUrl()
            .newBuilder().addQueryParameter("q", term).addQueryParameter("maxItems", "20").build()
        return XboxFriends.parse(get(url, "PEOPLE_SEARCH", "7", language, grant().authorization), sortByPresence = false)
    }

    suspend fun inbox(language: String): List<XboxInboxItem> {
        val grant = grant()
        val url = inboxQuery(inboxUrl(grant)).build()
        return parseInbox(get(url, "XBOX_INBOX", "1", language, grant.authorization))
    }

    suspend fun unseenNotifications(language: String): Int {
        val grant = grant()
        val url = inboxQuery(inboxUrl(grant).newBuilder().addPathSegment("unseen").build()).build()
        return get(url, "XBOX_INBOX_UNSEEN", "1", language, grant.authorization)
            .optInt("UnseenCount", -1).takeIf { it >= 0 } ?: throw IOException("XBOX_INBOX_UNSEEN_FORMAT")
    }

    suspend fun markInboxRead(items: Collection<XboxInboxItem>, language: String) {
        updateInbox(items.filterNot(XboxInboxItem::read), "LastRead", language)
    }

    suspend fun markInboxSeen(items: Collection<XboxInboxItem>, language: String) {
        updateInbox(items.filterNot(XboxInboxItem::seen), "LastSeen", language)
    }

    private suspend fun updateInbox(items: Collection<XboxInboxItem>, update: String, language: String) {
        val subscriptions = items.distinctBy { Triple(it.category, it.type, it.subscriptionId) }
        if (subscriptions.isEmpty()) return
        val grant = grant()
        val url = inboxUrl(grant).newBuilder().addPathSegments("subscriptions/batch").build()
        post(url, "XBOX_INBOX_UPDATE", language, grant.authorization, JSONObject()
            .put("Items", JSONArray(subscriptions.map(XboxInboxItem::subscription))).put("UpdateType", update))
    }

    suspend fun rewards(language: String, summaryOnly: Boolean = false): XboxRewardsOverview {
        val grant = grant()
        val url = rewardsUrl(grant, "programInfo").newBuilder()
            .addQueryParameter("filter", if (summaryOnly) "profile" else "profile,catalog,activities,spotlights").build()
        return parseRewards(get(url, "REWARDS", "5", language, grant.authorization))
    }

    suspend fun claimRewards(language: String) {
        val grant = grant()
        post(rewardsUrl(grant, "claimPoints"), "REWARDS_CLAIM", language, grant.authorization, JSONObject())
    }

    suspend fun redeem(item: XboxRewardItem, language: String): XboxRedemption = redemptionLock.withLock {
        val grant = grant()
        check(item.id !in attemptedRedemptions)
        val current = rewards(language)
        require(current.access && (current.balance ?: 0) >= item.points &&
            current.catalog.any { it.id == item.id && it.points == item.points })
        // Leave the item locked for this dashboard if the service took the request but the reply was lost.
        attemptedRedemptions.add(item.id)
        val url = rewardsUrl(grant, "redeemPoints")
        val data = JSONObject().put("transactionId", UUID.randomUUID().toString()).put("item", item.id)
        val response = post(url, "REWARDS_REDEEM", language, grant.authorization, data)
        val json = JSONObject(response)
        if (json.optBoolean("isChallenged")) return@withLock XboxRedemption.VERIFICATION_REQUIRED
        if (json.optJSONObject("attributes")?.text("OrderId") != null) XboxRedemption.CONFIRMED
        else throw IOException("REWARDS_ORDER_UNCONFIRMED")
    }

    suspend fun campaigns(language: String, market: String): List<XboxCampaign> {
        val url = "https://arc.msn.com/v4/api/selection".toHttpUrl().newBuilder()
            .addQueryParameter("placement", "3014063528").addQueryParameter("bcnt", "10")
            .addQueryParameter("locale", language).addQueryParameter("country", market)
            .addQueryParameter("asid", UUID.randomUUID().toString()).addQueryParameter("nct", "0")
            .addQueryParameter("fmt", "json").addQueryParameter("clr", "Play Xbox")
            .addQueryParameter("app", "Play Xbox").addQueryParameter("device", "web").build()
        return parseCampaigns(get(url, "XBOX_CAMPAIGNS", null, language, null))
    }

    private fun accountId(grant: XboxSocialAccount): String =
        grant.xuid?.takeIf { it.matches(Regex("[0-9]{1,20}")) } ?: throw IOException("XBOX_ACCOUNT_ID_UNAVAILABLE")

    private fun inboxUrl(grant: XboxSocialAccount) =
        "https://notificationinbox.xboxlive.com/users/".toHttpUrl().newBuilder()
            .addPathSegment(accountId(grant)).addPathSegment("inbox").build()

    private fun inboxQuery(url: HttpUrl) = url.newBuilder().addQueryParameter("maxItems", "100").apply {
        for (category in notificationCategories) addQueryParameter("subscriptionCategory", category)
    }

    private fun rewardsUrl(grant: XboxSocialAccount, operation: String) =
        "https://xgrant.xboxlive.com/users/".toHttpUrl().newBuilder()
            .addPathSegment("xuid(" + accountId(grant) + ")").addPathSegment(operation).build()

    private fun request(url: HttpUrl, contract: String?, language: String, authorization: String?) =
        Request.Builder().url(url).header("Accept", "application/json").header("Accept-Language", language).apply {
            contract?.let { header("x-xbl-contract-version", it) }
            authorization?.let { header("Authorization", it) }
        }

    private suspend fun get(url: HttpUrl, stage: String, contract: String?, language: String, authorization: String?): JSONObject {
        return JSONObject(send(request(url, contract, language, authorization).build(), stage))
    }

    private suspend fun post(url: HttpUrl, stage: String, language: String, authorization: String, data: JSONObject): String {
        val request = request(url, "1", language, authorization)
            .post(data.toString().toRequestBody("application/json".toMediaType())).build()
        return send(request, stage)
    }

    private suspend fun send(request: Request, stage: String): String {
        check(stillCurrent())
        try {
            return http.newCall(request).readResponse { it.checkedBody(stage, maxBytes = 2L * 1024 * 1024) }
                .also { check(stillCurrent()) }
        } catch (failure: CloudHttpException) {
            if (failure.status == 401) accountLock.withLock {
                if (cachedGrant?.authorization == request.header("Authorization")) cachedGrant = null
            }
            throw failure
        }
    }

    companion object {
        private val productPattern = Regex("[A-Z0-9]{12}")
        private val notificationCategories = listOf(
            "Microsoft.Xbox.People", "Microsoft.Xbox.Multiplayer", "Microsoft.Xbox.Achievements",
            "Microsoft.Xbox.Rewards", "Microsoft.Xbox.GamePass", "Microsoft.Xbox.Media", "UGN.Wishlist"
        )

        private fun JSONObject.text(key: String) = optString(key).trim()
            .takeIf { it.isNotBlank() && it != "null" }?.take(1200)
        private fun JSONObject.items(key: String, limit: Int = 60) = optJSONArray(key).objects(limit)
        private fun JSONArray?.objects(limit: Int): List<JSONObject> =
            (0 until minOf(this?.length() ?: 0, limit)).mapNotNull { this?.optJSONObject(it) }
        private fun JSONObject.points(key: String) = optLong(key, -1).takeIf { it >= 0 }
        private fun String?.productId() = this?.uppercase(java.util.Locale.ROOT)?.takeIf(productPattern::matches)

        fun parseCampaigns(json: JSONObject): List<XboxCampaign> {
            val batch = json.optJSONObject("batchrsp") ?: throw IOException("XBOX_CAMPAIGNS_FORMAT")
            val items = batch.optJSONArray("items") ?: throw IOException("XBOX_CAMPAIGNS_ITEMS")
            return items.objects(10).mapNotNull { item ->
                val creative = runCatching { JSONObject(item.optString("item")) }.getOrNull() ?: return@mapNotNull null
                val ad = creative.optJSONObject("ad") ?: return@mapNotNull null
                val title = ad.text("title") ?: return@mapNotNull null
                val art = CatalogService.imageUrl(ad.text("heroImageUri") ?: ad.text("featuredHeroImageUri"))
                    ?.toHttpUrl()?.takeIf { it.host == "res.public.onecdn.static.microsoft" ||
                        it.host.endsWith(".xboxlive.com") || it.host.endsWith(".s-microsoft.com") }
                    ?.toString() ?: return@mapNotNull null
                val action = ad.text("actionLink")
                val path = when {
                    action?.startsWith("/") == true && !action.startsWith("//") -> action
                    else -> action?.let { runCatching { it.toHttpUrl() }.getOrNull() }
                        ?.takeIf { it.isHttps && it.host == "play.xbox.com" }?.encodedPath
                }?.substringBefore('?')?.trimEnd('/').orEmpty()
                val product = ad.text("bigId").productId() ?: Regex("(?:^|/)products/([a-zA-Z0-9]{12})$")
                    .find(path)?.groupValues?.get(1).productId()
                val collection = when (path.substringAfterLast('/')) {
                    "buy-and-stream", "stream-your-own-game" -> LibraryTab.PURCHASED
                    "game-pass", "all-games" -> LibraryTab.GAME_PASS
                    else -> null
                }
                XboxCampaign(title, ad.text("subtitle"), art, product, collection,
                    creative.items("rdr", 8).any { it.text("u").equals("Game Pass", ignoreCase = true) })
            }.distinctBy(XboxCampaign::key)
        }

        fun parseRewards(json: JSONObject): XboxRewardsOverview {
            if (!json.has("hasProgramAccess") || json.isNull("hasProgramAccess")) throw IOException("REWARDS_FORMAT")
            if (!json.optBoolean("hasProgramAccess")) return XboxRewardsOverview(false)
            val balance = json.points("balance") ?: throw IOException("REWARDS_BALANCE")
            val programs = json.items("programOfferings", 20)
            val activities = programs.flatMap { it.items("activities", 40) }.distinctBy { it.text("activityId") }
                .mapNotNull { activity ->
                    val title = activity.text("title") ?: return@mapNotNull null
                    val status = activity.optString("status")
                    XboxRewardActivity(title, activity.text("description"), activity.points("rewardsPoints"),
                        status.equals("completed", true) || status.equals("claimed", true))
                }
            val catalog = (json.items("catalog", 80) + programs.flatMap { program ->
                program.items("redeemables", 30).mapNotNull { it.optJSONObject("fullCatalogItem") }
            }).distinctBy { it.text("name") }.mapNotNull { item ->
                val attributes = item.optJSONObject("attributes")
                if (attributes?.optString("hidden").equals("true", true) || item.text("provider").equals("test", true)
                    || item.optJSONObject("variableAmountDetails") != null
                    || attributes?.optString("auto_redeem.item").equals("true", true)) return@mapNotNull null
                val id = item.text("name") ?: return@mapNotNull null
                val title = item.text("title") ?: attributes?.text("title") ?: return@mapNotNull null
                val price = item.points("price")?.takeIf { it > 0 } ?: return@mapNotNull null
                XboxRewardItem(id, title, item.text("description") ?: attributes?.text("desc.sc_description"), price)
            }
            return XboxRewardsOverview(true, balance, json.points("unclaimedBalance") ?: 0, activities.take(50), catalog.take(60))
        }

        fun parseInbox(json: JSONObject): List<XboxInboxItem> =
            json.items("items", 100).mapNotNull { item ->
                val action = item.optJSONArray("Actions")?.optJSONObject(0) ?: return@mapNotNull null
                val id = action.text("ActionId") ?: return@mapNotNull null
                val category = action.text("SubscriptionCategory") ?: return@mapNotNull null
                val type = action.text("SubscriptionType") ?: return@mapNotNull null
                val subscriptionId = action.text("SubscriptionId") ?: return@mapNotNull null
                val launch = action.optJSONObject("LaunchInfo")
                val options = item.optJSONObject("NotificationOptions")
                val local = options?.optJSONObject("LocalizationInfo")
                val actor = action.optJSONObject("Actor")
                val location = options?.optJSONObject("Location")
                XboxInboxItem(id, category, type, subscriptionId, action.text("ActionTime"),
                    item.optBoolean("Seen"), item.optBoolean("MarkedRead"),
                    local?.text("title") ?: launch?.text("title"),
                    local?.text("body") ?: launch?.text("body"),
                    actor?.text("UniqueModernGamertag") ?: actor?.text("ClassicGamertag") ?: actor?.text("ModernGamertag"),
                    location?.text("Name") ?: launch?.text("title_name"),
                    normalizeXboxTitleId(location?.text("Id") ?: launch?.text("titleId")),
                    (launch?.text("targetId") ?: launch?.text("productId") ?: id).productId())
            }.distinctBy { listOf(it.category, it.type, it.subscriptionId, it.actionId) }
    }
}
