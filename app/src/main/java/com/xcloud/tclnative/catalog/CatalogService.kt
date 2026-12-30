package com.xcloud.tclnative.catalog

import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.net.readResponse
import com.xcloud.tclnative.net.checkedBody
import com.xcloud.tclnative.signaling.GameTitle
import com.xcloud.tclnative.settings.CloudOffering
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.UUID
import java.nio.ByteBuffer
import okio.ByteString.Companion.toByteString

/** Public metadata and gallery cards never grant a cloud launch ID or account entitlement. */
class CatalogService(
    private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build(),
    private val baseUrl: String = "https://catalog.gamepass.com",
    private val storeBaseUrl: String = if (baseUrl == "https://catalog.gamepass.com")
        "https://displaycatalog.mp.microsoft.com" else baseUrl,
    private val cache: CatalogCache? = null,
    private val beforeRequest: suspend () -> Unit = {}
) {
    // Keep the catalog market and game language independent of the interface language.
    private val storeLanguages: String get() =
        listOf(UiText.language.tag.lowercase(), "en-us").distinct().joinToString(",")

    data class Progress(val covers: Int, val total: Int, val finished: Boolean, val failed: Boolean)
    suspend fun hydrate(games: List<GameTitle>, onProgress: suspend (Progress) -> Unit = {},
                        onBatch: suspend (List<GameTitle>) -> Unit) = withContext(Dispatchers.IO) {
        var current = cache?.restore(games) ?: games
        onBatch(current)
        onProgress(Progress(current.count { it.posterUrl != null || it.tileUrl != null }, games.size, false, false))
        val mutex = Mutex()
        val slots = Semaphore(4)
        var completed = 0
        var failed = false
        val chunks = games.filter { it.productId != null }.chunked(50)
        suspend fun publishBatch(enriched: List<GameTitle>, finished: Boolean) = mutex.withLock {
            val updates = enriched.associateBy { it.titleId }
            // Keep metadata from other successful requests when a result only fills some fields.
            val updated = current.map { old -> updates[old.titleId]?.withMetadataFallback(old) ?: old }
            val changed = updated != current
            if (!finished && !changed) return@withLock
            if (changed) current = updated
            if (finished) {
                completed++
                failed = failed || enriched.any { it.posterUrl == null && it.tileUrl == null }
            }
            if (changed) onBatch(current)
            onProgress(Progress(current.count { it.posterUrl != null || it.tileUrl != null }, games.size,
                finished && completed == chunks.size, failed))
        }
        coroutineScope {
            chunks.map { batch -> async {
                slots.withPermit {
                    beforeRequest()
                    var enriched = batch
                    try {
                        val data = storeProducts(batch.mapNotNull { it.productId }.distinct(), storeLanguages)
                        enriched = merge(enriched, data)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Retry missing art using the older Game Pass provider. */ }
                    val missing = enriched.filter { it.posterUrl == null && it.tileUrl == null }
                    if (missing.isNotEmpty()) try {
                        // Apply the completed response before the gate can suspend this fallback.
                        publishBatch(enriched, finished = false)
                        beforeRequest()
                        val url = "$baseUrl/v3/products".toHttpUrl().newBuilder().addQueryParameter("market", "BR")
                            .addQueryParameter("language", UiText.language.tag).addQueryParameter("hydration", "RemoteHighSapphire0").build()
                        val body = JSONObject().put("Products", JSONArray(missing.mapNotNull { it.productId })).toString()
                            .toRequestBody("application/json".toMediaType())
                        val request = Request.Builder().url(url).header("calling-app-name", "Xbox Cloud Gaming Web")
                            .header("calling-app-version", "26.1.0").post(body).build()
                        val data = client.newCall(request).readResponse { JSONObject(it.checkedBody("CATALOG_ART")) }
                        enriched = merge(enriched, data)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { }
                    publishBatch(enriched, finished = true)
                }
            } }.awaitAll()
        }
        // Some catalog versions omit productId but retain the Xbox title ID. Resolve these
        // against the Store alternate-ID endpoint instead of guessing an ID from the game name.
        val lookups = current.filter { it.productId == null && it.xboxTitleId != null }
        coroutineScope {
            lookups.map { game -> async {
                slots.withPermit {
                    beforeRequest()
                    try {
                        val url = "$storeBaseUrl/v7.0/products/lookup".toHttpUrl().newBuilder()
                            .addQueryParameter("alternateId", "XboxTitleId").addQueryParameter("value", game.xboxTitleId)
                            .addQueryParameter("market", "BR").addQueryParameter("languages", storeLanguages)
                            .addQueryParameter("fieldsTemplate", "details").addQueryParameter("top", "1").build()
                        val data = client.newCall(Request.Builder().url(url).build()).readResponse {
                            JSONObject(it.checkedBody("STORE_LOOKUP"))
                        }
                        StoreMetadata.products(data).firstOrNull()?.let { product -> mutex.withLock {
                            current = current.map { if (it.titleId == game.titleId) StoreMetadata.enrich(it, product) else it }
                            onBatch(current)
                            onProgress(Progress(current.count { it.posterUrl != null || it.tileUrl != null }, games.size, false, failed))
                        } }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { mutex.withLock { failed = true } }
                }
            } }.awaitAll()
        }
        if (cache != null) {
            beforeRequest()
            cache.save(current)
        }
        onProgress(Progress(current.count { it.posterUrl != null || it.tileUrl != null }, games.size, true,
            failed || current.any { it.posterUrl == null && it.tileUrl == null }))
    }
    suspend fun gallery(id: String): List<String>? = withContext(Dispatchers.IO) {
        beforeRequest()
        try {
            val url = "$baseUrl/sigls/v2".toHttpUrl().newBuilder().addQueryParameter("id", id)
                .addQueryParameter("market", "BR").addQueryParameter("language", UiText.language.tag).build()
            client.newCall(Request.Builder().url(url).build()).readResponse {
                galleryIds(JSONArray(it.checkedBody("CATALOG_GALLERY", maxBytes = 16L * 1024 * 1024)))
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }

    suspend fun officialGallery(kind: OfficialGalleryKind, offering: CloudOffering = CloudOffering.XGPUWEB): OfficialGallery = withContext(Dispatchers.IO) {
        beforeRequest()
        val url = "$baseUrl/sigls/v3".toHttpUrl().newBuilder().addQueryParameter("id", kind.id)
            .addQueryParameter("market", "BR").addQueryParameter("language", UiText.language.tag)
            .addQueryParameter("subscriptionContext", "none").addQueryParameter("platformContext", offering.platformContext).build()
        client.newCall(Request.Builder().url(url).build()).readResponse {
            OfficialGallery.parse(kind, JSONArray(it.checkedBody("OFFICIAL_GALLERY", maxBytes = 16L * 1024 * 1024)))
        }
    }

    private suspend fun storeProducts(ids: List<String>, languages: String): JSONObject {
        val url = "$storeBaseUrl/v7.0/products".toHttpUrl().newBuilder()
            .addQueryParameter("bigIds", ids.joinToString(","))
            .addQueryParameter("market", "BR").addQueryParameter("languages", languages)
            .addQueryParameter("fieldsTemplate", "details").addQueryParameter("actionFilter", "Browse").build()
        return client.newCall(Request.Builder().url(url).header("Accept", "application/json").build())
            .readResponse { JSONObject(it.checkedBody("STORE_ART")) }
    }

    suspend fun gameDetails(productId: String): StoreGameDetails? = withContext(Dispatchers.IO) {
        if (!productId.matches(Regex("[A-Za-z0-9]{12}"))) return@withContext null
        beforeRequest()
        try {
            StoreMetadata.products(storeProducts(listOf(productId), storeLanguages))
                .firstOrNull { it.optString("ProductId", it.optString("StoreId")).equals(productId, true) }
                ?.let(StoreMetadata::gameDetails)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /** Hydrate unmatched public products without inserting them into the authenticated native catalog. */
    suspend fun hydrateOfficialGallery(gallery: OfficialGallery, knownProducts: Set<String>,
                                      knownEnglishProducts: Set<String> = emptySet(),
                                      knownGenreProducts: Set<String> = emptySet(),
                                      offering: CloudOffering = CloudOffering.XGPUWEB,
                                      onBatch: suspend (OfficialGallery) -> Unit) = withContext(Dispatchers.IO) {
        var current = gallery
        var failed = false
        // Native metadata has already been loaded. Reuse it instead of downloading it a second time.
        for (batch in gallery.products.filter { it.productId !in knownProducts }.chunked(50)) {
            beforeRequest()
            try {
                val url = "$baseUrl/v3/products".toHttpUrl().newBuilder()
                    .addQueryParameter("market", "BR").addQueryParameter("language", UiText.language.tag)
                    .addQueryParameter("hydration", "RemoteLowJade0").build()
                val uuid=UUID.randomUUID()
                val cv=ByteBuffer.allocate(16).putLong(uuid.mostSignificantBits).putLong(uuid.leastSignificantBits)
                    .array().toByteString().base64().trimEnd('=')+".0"
                val body=JSONObject().put("Products",JSONArray(batch.map { it.productId })).toString().toRequestBody("application/json".toMediaType())
                val data = client.newCall(Request.Builder().url(url).header("MS-CV",cv)
                    .header("Calling-App-Name","Xbox Cloud Gaming Web").header("Calling-App-Version","26.1.0").post(body).build()).readResponse {
                    JSONObject(it.checkedBody("GALLERY_ART"))
                }
                val wanted = batch.map { it.productId }.toSet()
                val updates = StoreMetadata.products(data).mapNotNull { StoreMetadata.galleryProduct(it, offering) }
                    .filter { it.productId in wanted }.associateBy { it.productId }
                if (updates.size != wanted.size || updates.values.any { it.name == null || it.cloudSupported == null }) failed = true
                current = current.copy(products = current.products.map { updates[it.productId] ?: it })
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failed = true }
            onBatch(current)
        }
        current = current.copy(metadataComplete = true, metadataFailed = failed)
        onBatch(current)
        fun needsEnglish(product: GalleryProduct) = gallery.kind == OfficialGalleryKind.PURCHASED &&
            product.englishName == null && product.productId !in knownEnglishProducts
        val missingDetails = current.products.filter { product ->
            product.cloudSupported != false && (needsEnglish(product) ||
                product.genres.isEmpty() && product.productId !in knownGenreProducts)
        }
        for (batch in missingDetails.chunked(50)) {
            beforeRequest()
            val wanted = batch.map { it.productId }.toSet()
            val metadata = try {
                StoreMetadata.products(storeProducts(wanted.toList(), "en-us"))
                    .mapNotNull { StoreMetadata.galleryProduct(it, offering) }.filter { it.productId in wanted }.associateBy { it.productId }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { emptyMap() }
            if (metadata.isEmpty()) continue
            current = current.copy(products = current.products.map { product ->
                val details = metadata[product.productId] ?: return@map product
                product.copy(
                    englishName = if (needsEnglish(product)) details.englishName ?: details.name else product.englishName,
                    genres = product.genres.ifEmpty { details.genres }
                )
            })
            onBatch(current)
        }
    }
    companion object {
        const val RECENTLY_ADDED = "44a55037-770f-4bbf-bde5-a9fa27dba1da"
        fun galleryIds(data: JSONArray): List<String> = (0 until data.length()).mapNotNull {
            data.optJSONObject(it)?.optString("id")?.takeIf { id -> id.isNotBlank() }
        }.distinct()
        fun imageUrl(raw: String?): String? {
            val value = raw?.trim()?.let { if (it.startsWith("//")) "https:$it" else it } ?: return null
            return runCatching { value.toHttpUrl().takeIf { it.isHttps }?.toString() }.getOrNull()
        }
        @Deprecated("Use officialGallery(OfficialGalleryKind.GAME_PASS), with SIGL v3 and the cloud platform context.")
        const val GAME_PASS = "29a81209-df6f-41fd-a528-2ae6b91f719c"
        const val FREE_TO_PLAY = "d8f4afcd-882a-49e3-86b3-f61fa0172b75"
        fun merge(games: List<GameTitle>, response: JSONObject): List<GameTitle> = StoreMetadata.merge(games, response)
    }
}
