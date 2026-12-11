package com.xcloud.tclnative

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.widget.HorizontalScrollView
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.core.view.allViews
import androidx.recyclerview.widget.RecyclerView
import com.xcloud.tclnative.catalog.GameLibrary
import com.xcloud.tclnative.catalog.LibraryTab
import com.xcloud.tclnative.i18n.AppLanguage
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.AppearanceSettingsStore
import com.xcloud.tclnative.settings.BackgroundMotion
import com.xcloud.tclnative.settings.ConsoleScene
import com.xcloud.tclnative.settings.UiTheme
import com.xcloud.tclnative.signaling.GameTitle
import com.xcloud.tclnative.ui.dashboard.ArtworkBackend
import com.xcloud.tclnative.ui.dashboard.ArtworkRequest
import com.xcloud.tclnative.ui.dashboard.BackgroundMotionPolicy
import com.xcloud.tclnative.ui.dashboard.DashboardTheme
import com.xcloud.tclnative.ui.dashboard.FixedArtworkView
import com.xcloud.tclnative.ui.dashboard.GameDashboardView
import com.xcloud.tclnative.ui.dashboard.XboxCloudDock
import com.xcloud.tclnative.ui.dashboard.XboxCloudHome
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],qualifiers="w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class XboxCloudThemeTest {
    @Test fun nativeHomeUsesTheLiveCatalogAndReturnsFromLibrary() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        UiText.apply(activity, AppLanguage.PORTUGUESE)
        val appearance = AppearanceSettingsStore(activity)
        appearance.selectLayout(UiTheme.XBOX_CLOUD)
        DashboardTheme.apply(activity, appearance.read())
        val backend = ArtworkBackend.get(activity)
        fun artwork(file: String, width: Int, height: Int): String {
            val url = "xbox-cloud-theme/$file"
            val size = backend.policy.sizeFor(width,height)
            val bitmap = javaClass.getResourceAsStream("/showcase/$file")!!.use(BitmapFactory::decodeStream)
            val fit = size.fit(bitmap.width,bitmap.height)
            val resized = Bitmap.createScaledBitmap(bitmap,fit.width,fit.height,true)
            if (resized !== bitmap) bitmap.recycle()
            backend.cache.put(ArtworkRequest.create(url,size.width,size.height),resized)
            return url
        }
        val games = listOf("007 First Light","1000xRESIST","15 in 1 Solitaire","If You're a Ghost Call Me Here",
            "30 Birds","33 Immortals").mapIndexed { index, name ->
            artwork("poster-$index.png",160,160)
            GameTitle("xbox-cloud-$index",name,productId="9N%010d".format(index),posterUrl=artwork("poster-$index.png",240,360),
                tileUrl=artwork("poster-$index.png",320,320),
                heroUrl=if(index==0) artwork("hero-0.jpg",576,324) else null)
        }
        val game = games.first()
        val library = GameLibrary(activity, "xbox-cloud-native-theme-test")
        library.saveCloudRecent(games.map { it.titleId })
        val played = mutableListOf<GameTitle>()
        var openedSearch = 0
        val dashboard = GameDashboardView(activity,library,played::add,{ openedSearch++ },{},{})
        try {
            activity.setContentView(dashboard)
            dashboard.setGames(games)
            dashboard.setAddedGallery(games.mapNotNull { it.productId })
            dashboard.setGamePassProducts(games.drop(2).mapNotNull { it.productId }.toSet())
            settle(dashboard,1280,720)
            assertEquals(UiTheme.XBOX_CLOUD, appearance.read())
            val home = dashboard.allViews.filterIsInstance<XboxCloudHome>().single()
            val dock = dashboard.allViews.filterIsInstance<XboxCloudDock>().single()
            val grid = dashboard.allViews.filterIsInstance<RecyclerView>().single()
            assertTrue(home.isShown)
            assertTrue(dock.isShown)
            assertFalse(grid.isShown)
            assertEquals(640, (dock.left + dock.right) / 2)
            val recent = home.allViews.filterIsInstance<HorizontalScrollView>().first()
            assertTrue(recent.top > dock.bottom)
            val card = recent.allViews.first { it.contentDescription == game.name && it.isClickable }
            assertEquals(card.width, card.height)
            shadowOf(Looper.getMainLooper()).idleFor(64,TimeUnit.MILLISECONDS)
            assertTrue(home.allViews.filterIsInstance<FixedArtworkView>().any { it.drawable is BitmapDrawable })
            capture(dashboard,"xbox-cloud-landscape")
            settle(dashboard,752,328)
            capture(dashboard,"xbox-cloud-phone-landscape")
            val carousel = home.allViews.filterIsInstance<HorizontalScrollView>().drop(1).first()
            val feature = carousel.allViews.first { it.contentDescription == game.name && it.isClickable }
            assertTrue(feature.width > card.width * 2)
            assertEquals(feature.width * 9f / 16,feature.height.toFloat(),1f)
            click(dock,"Biblioteca")
            settle(dashboard,1280,720)
            assertEquals(LibraryTab.RECENT,dashboard.activeTab)
            assertTrue(grid.isShown)
            assertEquals(1, (grid.layoutManager as androidx.recyclerview.widget.GridLayoutManager).spanCount)
            val historyButton = dashboard.allViews.filterIsInstance<TextView>().single { it.text.toString() == "Jogados recentemente" }
            assertTrue(historyButton.layout.height <= historyButton.height - historyButton.totalPaddingTop - historyButton.totalPaddingBottom)
            settle(dashboard,752,328)
            capture(dashboard,"xbox-cloud-history")
            click(dashboard,"Meus jogos")
            settle(dashboard,1280,720)
            assertEquals(LibraryTab.ALL,dashboard.activeTab)
            assertFalse(home.isShown)
            assertTrue(grid.isShown)
            assertEquals(games.size,grid.adapter!!.itemCount)
            capture(dashboard,"xbox-cloud-library")
            openFirstGame(grid)
            assertEquals(listOf(game.titleId), played.map { it.titleId })
            click(dock,"Pesquisar jogos")
            settle(dashboard,1280,720)
            assertTrue(home.isShown)
            capture(dashboard,"xbox-cloud-search")
            click(dashboard,"Pesquise jogos, pessoas e muito mais")
            assertEquals(1,openedSearch)
            dashboard.setSearch("007")
            settle(dashboard,1280,720)
            assertTrue(grid.isShown)
            assertEquals(1,grid.adapter!!.itemCount)
            dashboard.back()
            dashboard.back()
            settle(dashboard,420,720)
            assertTrue(home.isShown)
            assertTrue(home.bottom <= dock.top)
            assertEquals(720,dock.bottom)
            appearance.selectLayout(UiTheme.GREEN)
            DashboardTheme.apply(activity,appearance.read(),dashboard)
            settle(dashboard,1280,720)
            assertFalse(home.isShown)
            assertFalse(dock.isShown)
            assertTrue(grid.isShown)
        } finally {
            dashboard.close()
            appearance.save(UiTheme.GREEN)
            DashboardTheme.apply(activity,UiTheme.GREEN)
            controller.pause().stop().destroy()
        }
    }

    @Test fun backgroundStaysStaticWithMotionEnabled() {
        assertNull(BackgroundMotionPolicy.interval(BackgroundMotion.ON,ConsoleScene.XBOX_CLOUD,
            lowRam=false,largeUi=false,powerSave=false,animations=true,presented=true))
    }

    private fun click(root: View,label: String) {
        root.allViews.first { it.isShown && it.isClickable &&
            (it.contentDescription == label || (it as? TextView)?.text?.toString() == label) }
            .performClick()
    }

    private fun openFirstGame(grid: RecyclerView) {
        val item = requireNotNull(grid.findViewHolderForAdapterPosition(0))
        item.itemView.performClick()
    }

    private fun settle(view: GameDashboardView,width: Int,height: Int) {
        view.awaitCatalog()
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idle()
            view.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
            view.layout(0,0,width,height)
        }
    }

    private fun capture(view: View,name: String) {
        val bitmap = Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        File("build/reports/themes/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG,100,it)
        }
        bitmap.recycle()
    }
}
