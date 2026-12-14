package com.xcloud.tclnative

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.media.tv.TvContract
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.xcloud.tclnative.catalog.GameLibrary
import com.xcloud.tclnative.catalog.PlayRecord
import com.xcloud.tclnative.home.*
import com.xcloud.tclnative.signaling.GameTitle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

class TestTvProvider : ContentProvider() {
    val channels=mutableMapOf<Long,ContentValues>()
    val programs=mutableMapOf<Long,ContentValues>()
    private var next=1L
    override fun onCreate()=true
    private fun rows(uri: Uri)=if(uri.pathSegments.first()=="channel") channels else programs
    override fun query(uri: Uri,projection: Array<out String>?,selection: String?,args: Array<out String>?,sort: String?): Cursor {
        val columns=projection!!.toList()
        return MatrixCursor(columns.toTypedArray()).apply {
            rows(uri).filter { (id,v) ->
                (uri.pathSegments.getOrNull(1)?.toLongOrNull()?.let { it == id } ?: true) &&
                    (uri.getQueryParameter("channel")?.let { it==v.getAsString("channel_id") } ?: true)
            }
                .forEach { (id,v) -> addRow(columns.map { if(it=="_id") id else v[it] }) }
        }
    }
    override fun insert(uri: Uri,values: ContentValues?): Uri {
        val id=next++; rows(uri)[id]=ContentValues(values)
        return ContentUris.withAppendedId(uri,id)
    }
    override fun update(uri: Uri,values: ContentValues?,where: String?,args: Array<out String>?): Int {
        rows(uri)[ContentUris.parseId(uri)] = ContentValues(values); return 1
    }
    override fun delete(uri: Uri,where: String?,args: Array<out String>?): Int {
        val id=ContentUris.parseId(uri)
        rows(uri).remove(id)
        if(uri.pathSegments.first()=="channel") programs.entries.removeAll { it.value.getAsLong("channel_id")==id }
        return 1
    }
    override fun openFile(uri: Uri,mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(
        File(context!!.cacheDir,"tv-channel-logo.png"),ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_READ_WRITE)
    override fun getType(uri: Uri)="vnd.android.cursor.item/test"
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
class HomeShortcutsTest {
    @Test fun coldShortcutWaitsThroughLoginAndRecreationThenLaunchesOnlyTheAuthenticatedCatalogIdOnce() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        val context=controller.get()
        val intent=GameLaunchLink.intent(context,"FORTNITE")
        val pending=PendingGameLaunch()
        assertTrue(pending.receive(intent))
        val restored=PendingGameLaunch(pending.titleId) // Login/recreation must keep the requested game.
        val game=GameTitle("FORTNITE","Fortnite")
        assertEquals(game,restored.consume(listOf(game)))
        assertNull(restored.consume(listOf(game))) // Back/cancel cannot relaunch the queue.
        assertTrue(restored.receive(intent))
        assertNull(restored.consume(listOf(GameTitle("OTHER","Other account catalog"))))
        assertNull(restored.titleId)
        controller.pause().stop().destroy()
    }
    @Test fun linksRejectServiceUrlsExtraPathsQueriesAndMissingCatalogIds() {
        listOf("https://example.com/FORTNITE","xcloud://other/FORTNITE","xcloud://play/FORTNITE/other",
            "xcloud://play/FORTNITE?token=secret","xcloud://play/FORTNITE#extra","xcloud://play/%2F..%2F",
            "xcloud://play/","xcloud://play/"+"a".repeat(129)).forEach {
            assertNull(it,GameLaunchLink.parse(Intent(Intent.ACTION_VIEW,Uri.parse(it))))
        }
    }
    @Test fun tvFavoritesCreateOneChannelWithDirectPlayTilesUpdateArtAndRemoveUnfavoritedGames() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        val context=controller.get()
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK,true)
        val provider=Robolectric.buildContentProvider(TestTvProvider::class.java).create().get()
        ShadowContentResolver.registerProviderInternal("android.media.tv",provider)
        val publisher=HomeShortcuts(context)
        publisher.enable(true)
        val first=GameTitle("FORTNITE","Fortnite",posterUrl="https://store-images.s-microsoft.com/fortnite")
        val second=GameTitle("HADES2","Hades II")
        val channel=publisher.sync(listOf(first,second))
        assertNotNull(channel); assertEquals(1,provider.channels.size); assertEquals(2,provider.programs.size)
        val tile=provider.programs.values.single { it.getAsString("title")=="Fortnite" }
        val parsed=Intent.parseUri(tile.getAsString(TvContract.PreviewPrograms.COLUMN_INTENT_URI),Intent.URI_INTENT_SCHEME)
        assertEquals("FORTNITE",GameLaunchLink.parse(parsed))
        assertFalse(parsed.toUri(0).contains("token"))
        publisher.sync(listOf(first.copy(posterUrl="https://store-images.s-microsoft.com/new-cover")))
        assertEquals(1,provider.channels.size); assertEquals(1,provider.programs.size)
        assertEquals("https://store-images.s-microsoft.com/new-cover",provider.programs.values.single().getAsString("poster_art_uri"))
        publisher.enable(false); publisher.sync(emptyList())
        assertTrue(provider.channels.isEmpty()); assertTrue(provider.programs.isEmpty())
        controller.pause().stop().destroy()
    }

    @Test fun recentChannelUsesAccountPlayOrderAndKeepsFavoritesIndependent() {
        val context = Robolectric.setupActivity(Activity::class.java)
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        val provider = Robolectric.buildContentProvider(TestTvProvider::class.java).create().get()
        ShadowContentResolver.registerProviderInternal("android.media.tv", provider)
        val recent = HomeShortcuts(context, HomeChannel.RECENT)
        val favorites = HomeShortcuts(context)
        val first = GameTitle("FORTNITE", "Fortnite", tileUrl = "https://store-images.s-microsoft.com/tile")
        val second = GameTitle("HADES2", "Hades II", posterUrl = "https://store-images.s-microsoft.com/poster")
        val catalog = listOf(first, second)
        val library = GameLibrary(context, "account-one")
        val other = GameLibrary(context, "account-two")
        fun sync(library: GameLibrary) = recent.sync(HomeShortcuts.recentGames(catalog, library.records()))
        fun cards(channel: Long?) = provider.programs.values.filter { it.getAsLong("channel_id") == channel }
            .sortedByDescending { it.getAsInteger("weight") }

        assertNull(sync(library))
        assertTrue(provider.channels.isEmpty())
        favorites.enable(true)
        val favoritesId = favorites.sync(listOf(first))
        recent.enable(true)
        val recentId = sync(library)
        assertNotNull(recentId)
        assertTrue(cards(recentId).isEmpty())
        assertEquals(0, recent.programCount(checkNotNull(recentId)))
        library.recordPlayed(first.titleId, 100L)
        library.recordPlayed(second.titleId, 200L)
        assertEquals(recentId, sync(library))
        val cards = cards(recentId)
        assertEquals(2, recent.programCount(recentId))
        assertEquals(second.titleId, cards.first().getAsString("content_id"))
        assertFalse(recent.isBrowsable(recentId))
        provider.channels.getValue(recentId).put("browsable", 1)
        assertTrue(recent.isBrowsable(recentId))
        assertEquals(listOf("Hades II", "Fortnite"), cards.map { it.getAsString("title") })
        assertEquals(listOf(second.posterUrl, first.tileUrl), cards.map { it.getAsString("poster_art_uri") })
        assertEquals(TvContract.PreviewPrograms.ASPECT_RATIO_1_1, cards[1].getAsInteger("poster_art_aspect_ratio").toInt())
        assertEquals(12, cards[1].getAsInteger("type").toInt()) // TvContractCompat.TYPE_GAME
        val launch = Intent.parseUri(cards[1].getAsString("intent_uri"), Intent.URI_INTENT_SCHEME)
        assertEquals(first.titleId, GameLaunchLink.parse(launch))

        library.recordPlayed(first.titleId, 300L)
        assertEquals(recentId, sync(library))
        assertEquals(listOf("Fortnite", "Hades II"), cards(recentId).map { it.getAsString("title") })
        other.recordPlayed(second.titleId, 400L)
        assertEquals(recentId, sync(other))
        assertEquals(listOf("Hades II"), cards(recentId).map { it.getAsString("title") })
        recent.sync(emptyList()) // Signed out.
        assertTrue(cards(recentId).isEmpty())
        recent.enable(false)
        assertNull(sync(other))
        assertEquals(setOf(favoritesId), provider.channels.keys)
        assertEquals(listOf("Fortnite"), cards(favoritesId).map { it.getAsString("title") })
    }

    @Test fun recentSelectionCapsAndDeduplicatesPlayableTitles() {
        val catalog = (1..12).map { GameTitle("GAME$it", "Game $it") } + GameTitle("invalid/link", "Invalid")
        val records = (1..12).associate { "game$it" to PlayRecord(it.toLong(), 1) } + mapOf(
            "missing" to PlayRecord(100L, 1), "invalid/link" to PlayRecord(90L, 1),
            "GAME11" to PlayRecord(80L, 2), "GAME2" to PlayRecord(70L, 0)
        )
        assertEquals(listOf(11, 12) + (10 downTo 3), HomeShortcuts.recentGames(catalog, records)
            .map { it.titleId.removePrefix("GAME").toInt() })
    }

    @Test fun onlyTheSolePublishedChannelCanUseTheDefaultChannelRequest() {
        val context = Robolectric.setupActivity(Activity::class.java)
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        val provider = Robolectric.buildContentProvider(TestTvProvider::class.java).create().get()
        ShadowContentResolver.registerProviderInternal("android.media.tv", provider)
        val recent = HomeShortcuts(context, HomeChannel.RECENT)
        val favorites = HomeShortcuts(context)
        recent.enable(true)
        val recentId = checkNotNull(recent.sync(listOf(GameTitle("FORTNITE", "Fortnite"))))

        assertTrue(recent.isOnlyPublishedChannel(recentId))
        assertFalse(recent.isOnlyPublishedChannel(recentId + 1))
        favorites.enable(true)
        val favoriteId = checkNotNull(favorites.sync(emptyList()))
        assertFalse(recent.isOnlyPublishedChannel(recentId))
        assertFalse(favorites.isOnlyPublishedChannel(favoriteId))
    }
}
