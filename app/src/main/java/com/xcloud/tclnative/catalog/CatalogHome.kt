package com.xcloud.tclnative.catalog

import com.xcloud.tclnative.signaling.GameTitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Only the authenticated title endpoint may establish membership. Disk data is presentation only. */
internal object CatalogHome {
    /** The title request uses the cloud bearer, independently of the console transfer token. */
    suspend fun start(
        authorizeConsole: suspend () -> Unit,
        fetch: suspend () -> List<GameTitle>
    ): Result<List<GameTitle>> = coroutineScope {
        val titles = async {
            try { Result.success(fetch()) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { Result.failure(error) }
        }
        authorizeConsole()
        titles.await()
    }

    /** One request at a time. A failed/empty renewal leaves the live dashboard intact. */
    suspend fun refresh(
        original: List<GameTitle>,
        awaitVisible: suspend () -> Unit,
        ready: () -> Boolean,
        fetch: suspend () -> List<GameTitle>,
        publish: suspend (List<GameTitle>, List<GameTitle>) -> Unit,
        intervalMs: Long = 15 * 60_000L
    ) = coroutineScope {
        var previous = original
        while (isActive) {
            delay(intervalMs)
            awaitVisible()
            if (!ready()) continue
            val fresh = try { fetch() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { continue }
            if (fresh.isEmpty() || fresh == previous || !ready()) continue
            publish(previous, fresh)
            previous = fresh
        }
    }

    fun merge(previous: List<GameTitle>, fresh: List<GameTitle>, known: List<GameTitle>): List<GameTitle> {
        val nativeIds = previous.mapTo(hashSetOf()) { it.titleId }
        val byId = known.associateBy { it.titleId }
        val titles = fresh.map { game ->
            nativeIds.add(game.titleId)
            val old = byId[game.titleId]
            if (old == null || game.productId != null && game.productId != old.productId) game
            else game.withMetadataFallback(old)
        }
        // Preserve separately resolved gallery products, never resurrect a removed native title.
        return titles + known.filter { it.titleId !in nativeIds }
    }
}
