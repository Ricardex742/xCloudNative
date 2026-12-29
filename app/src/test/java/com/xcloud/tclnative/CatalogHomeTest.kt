package com.xcloud.tclnative

import com.xcloud.tclnative.catalog.CatalogHome
import com.xcloud.tclnative.signaling.GameTitle
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogHomeTest {
    private val a = GameTitle("a", "A")
    private val b = GameTitle("b", "B")
    private val c = GameTitle("c", "C")

    @Test fun independentRequestsOverlapButBothMustFinishBeforeLaunch() = runTest {
        val games = CatalogHome.start({ delay(320) }, { delay(220); listOf(a) })
        assertEquals(320L, currentTime)
        assertEquals(listOf(a), games.getOrThrow())
    }

    @Test fun noPublicationWhenTokenFailsAndTitleErrorsStaySeparate() = runTest {
        val cause = IOException("catalog")
        assertSame(cause, CatalogHome.start({}, { throw cause }).exceptionOrNull())
        val denied = IOException("console")
        val completed = CompletableDeferred<Unit>()
        val error = runCatching {
            CatalogHome.start({ delay(5); throw denied }, {
                try { awaitCancellation() } finally { completed.complete(Unit) }
            })
        }.exceptionOrNull()
        assertEquals(denied.message, error?.message)
        assertTrue(completed.isCompleted)
    }

    @Test fun quietRefreshWaitsForForegroundAndRejectsLateResults() = runTest {
        val visible = CompletableDeferred<Unit>()
        var ready = true
        var calls = 0
        val updates = mutableListOf<List<GameTitle>>()
        val task = launch {
            CatalogHome.refresh(listOf(a), { visible.await() }, { ready }, {
                when (++calls) {
                    1 -> throw IOException()
                    2 -> emptyList()
                    3 -> listOf(a)
                    4 -> { ready = false; listOf(c) }
                    else -> listOf(b)
                }
            }, { old, fresh -> assertEquals(listOf(a), old); updates.add(fresh) }, intervalMs = 100L)
        }
        advanceTimeBy(350)
        assertEquals(0, calls)
        visible.complete(Unit)
        advanceTimeBy(490)
        assertEquals(4, calls)
        assertTrue(updates.isEmpty())
        ready = true
        advanceTimeBy(500)
        task.cancelAndJoin()
        assertEquals(listOf(listOf(b)), updates)
    }

    @Test fun keepOnlyPublicArtAndSeparatelyResolvedGamesWhenMembershipChanges() {
        val entitled = a.copy(posterUrl="cover", userPrograms=listOf("old"), freeToPlay=true)
        val merged = CatalogHome.merge(listOf(a,b), listOf(a), listOf(entitled,b,c))
        assertEquals(listOf(a.copy(posterUrl="cover"), c), merged)
        val replaced = a.copy(productId="other")
        assertEquals(listOf(replaced), CatalogHome.merge(listOf(a), listOf(replaced), listOf(entitled)))
    }
}
