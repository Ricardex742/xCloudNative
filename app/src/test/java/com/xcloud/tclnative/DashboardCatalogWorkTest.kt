package com.xcloud.tclnative

import com.xcloud.tclnative.catalog.DashboardCatalogWork
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardCatalogWorkTest {
    @Test fun queuedArtworkCanReachLoadingWithoutRestartingDashboardWork() = runTest {
        val gate = com.xcloud.tclnative.catalog.CatalogWorkGate(foreground = false)
        val work = DashboardCatalogWork(this, StandardTestDispatcher(testScheduler), gate)
        val delivered = mutableListOf<String>()
        val playing = CompletableDeferred<Unit>()
        gate.pause()
        gate.setLoadingArt(true)
        work.start { owner ->
            owner.publish(metadata = true) { delivered.add("cover") }
            playing.await()
            owner.publish(metadata = true) { delivered.add("next") }
        }
        launch { gate.await(); delivered.add("catalog") }
        runCurrent()
        assertTrue(delivered.isEmpty())
        gate.setForeground(true)
        runCurrent()
        assertEquals(listOf("cover"), delivered)
        gate.setLoadingArt(false)
        playing.complete(Unit)
        runCurrent()
        assertEquals(listOf("cover"), delivered)
        gate.resume()
        runCurrent()
        assertEquals(setOf("cover", "catalog", "next"), delivered.toSet())
    }

    @Test fun lateUpdatesWaitForBothTheCatalogAndForegroundWithoutCrossingAccounts() = runTest {
        val gate = com.xcloud.tclnative.catalog.CatalogWorkGate()
        val work = DashboardCatalogWork(this, StandardTestDispatcher(testScheduler), gate)
        val reply = CompletableDeferred<Unit>()
        val visible = mutableListOf<Int>()
        work.start { owner ->
            reply.await()
            repeat(24) { index -> owner.publish { visible.add(index) } }
        }
        runCurrent()
        gate.pause()
        reply.complete(Unit)
        runCurrent()
        assertTrue(visible.isEmpty())
        gate.setForeground(false)
        gate.resume()
        runCurrent()
        assertTrue(visible.isEmpty())
        gate.setForeground(true)
        runCurrent()
        assertEquals((0 until 24).toList(), visible)
        gate.pause()
        work.start { owner -> owner.publish { visible.add(24) } }
        runCurrent()
        work.start { owner -> owner.publish { visible.add(25) } }
        runCurrent()
        gate.resume()
        runCurrent()
        assertEquals((0 until 24).toList() + 25, visible)
    }

    @Test fun retiredDashboardCannotPublishALateResultAcrossReloadOrSignOut() = runTest {
        val work = DashboardCatalogWork(this, StandardTestDispatcher(testScheduler))
        val firstReply = CompletableDeferred<Unit>()
        val secondReply = CompletableDeferred<Unit>()
        val delivered = mutableListOf<String>()
        val retired = mutableListOf<String>()
        work.start { old ->
            withContext(NonCancellable) {
                firstReply.await()
                if (old.isCurrent()) delivered += "old" else retired += "old"
            }
        }
        runCurrent()
        work.start { current ->
            delivered += "current"
            withContext(NonCancellable) {
                secondReply.await()
                if (current.isCurrent()) delivered += "after sign out" else retired += "signed out"
            }
        }
        runCurrent()
        firstReply.complete(Unit)
        runCurrent()
        work.cancel()
        secondReply.complete(Unit)
        runCurrent()
        assertEquals(listOf("current"), delivered)
        assertEquals(listOf("old", "signed out"), retired)
    }
}
