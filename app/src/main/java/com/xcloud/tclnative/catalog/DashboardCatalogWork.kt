package com.xcloud.tclnative.catalog

import com.xcloud.tclnative.signaling.GameTitle
import com.xcloud.tclnative.settings.CloudOffering
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owns background catalog work and its publication rights for one dashboard at a time. */
internal class DashboardCatalogWork(
    private val scope: CoroutineScope,
    private val ui: CoroutineDispatcher = Dispatchers.Main,
    private val gate: CatalogWorkGate? = null
) {
    private var job: Job? = null
    private var current: Load? = null

    fun start(load: suspend CoroutineScope.(Load) -> Unit) {
        cancel()
        val owner = Load()
        current = owner
        job = scope.launch { load(owner) }
    }

    fun cancel() {
        current = null
        job?.cancel()
        job = null
    }

    inner class Load {
        fun isCurrent(): Boolean = current === this

        suspend fun publish(metadata: Boolean = false, block: () -> Unit) = withContext(ui) {
            // A response already in flight may finish after the player takes over.
            // Only metadata can also serve the foreground loading screen.
            if (metadata) gate?.awaitMetadata() else gate?.await()
            if (isCurrent()) block()
        }

        suspend fun enrich(
            catalog: CatalogService,
            games: List<GameTitle>,
            knownGames: () -> List<GameTitle>,
            onMetadata: (List<GameTitle>) -> Unit,
            onProgress: (CatalogService.Progress) -> Unit,
            onGallery: (OfficialGalleryKind, OfficialGallery?) -> Unit,
            onGalleryUpdate: (OfficialGallery) -> Unit,
            onAdded: (List<String>?) -> Unit,
            offering: CloudOffering = CloudOffering.XGPUWEB
        ) = coroutineScope {
            val native = async {
                var lastProgress: CatalogService.Progress? = null
                catalog.hydrate(games, onProgress = { progress ->
                    if (lastProgress != progress) publish(metadata = true) { onProgress(progress) }
                    lastProgress = progress
                }) { hydrated -> publish(metadata = true) { onMetadata(hydrated) } }
                val known = knownGames()
                withContext(Dispatchers.Default) { KnownProducts(known) }
            }
            OfficialGalleryKind.entries.forEach { kind ->
                launch {
                    val gallery = try { catalog.officialGallery(kind, offering) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                    publish { onGallery(kind, gallery) }
                    if (gallery == null) return@launch
                    val known = native.await()
                    catalog.hydrateOfficialGallery(gallery, known.artwork, known.english, known.genres,
                        offering = offering) { hydrated ->
                        publish { onGalleryUpdate(hydrated) }
                    }
                }
            }
            launch {
                val added = catalog.gallery(CatalogService.RECENTLY_ADDED)
                publish { onAdded(added) }
            }
        }
    }

    // One read-only snapshot shared by all three gallery fetches.
    private class KnownProducts(games: List<GameTitle>) {
        val artwork = hashSetOf<String>()
        val english = hashSetOf<String>()
        val genres = hashSetOf<String>()
        init {
            for (game in games) {
                val key = game.productId?.let(GamePassCatalog::productKey) ?: continue
                if (game.name != game.titleId && (game.posterUrl != null || game.tileUrl != null)) artwork.add(key)
                if (game.englishName != null) english.add(key)
                if (game.genres.isNotEmpty()) genres.add(key)
            }
        }
    }
}
