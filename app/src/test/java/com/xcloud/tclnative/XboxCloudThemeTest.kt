package com.xcloud.tclnative

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.widget.HorizontalScrollView
import android.widget.EditText
import android.widget.Switch
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.core.view.allViews
import androidx.recyclerview.widget.RecyclerView
import com.xcloud.tclnative.catalog.GameLibrary
import com.xcloud.tclnative.catalog.LibraryTab
import com.xcloud.tclnative.catalog.Ownership
import com.xcloud.tclnative.i18n.AppLanguage
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.AppearanceSettingsStore
import com.xcloud.tclnative.settings.BackgroundMotion
import com.xcloud.tclnative.settings.ConsoleScene
import com.xcloud.tclnative.settings.UiTheme
import com.xcloud.tclnative.settings.PlaybackSettingsStore
import com.xcloud.tclnative.settings.StatisticsVisibility
import com.xcloud.tclnative.settings.XboxCloudPreferences
import com.xcloud.tclnative.signaling.GameTitle
import com.xcloud.tclnative.ui.dashboard.ArtworkBackend
import com.xcloud.tclnative.ui.dashboard.ArtworkRequest
import com.xcloud.tclnative.ui.dashboard.BackgroundMotionPolicy
import com.xcloud.tclnative.ui.dashboard.DashboardTheme
import com.xcloud.tclnative.ui.dashboard.FixedArtworkView
import com.xcloud.tclnative.ui.dashboard.GameDashboardView
import com.xcloud.tclnative.ui.dashboard.XboxCloudDock
import com.xcloud.tclnative.ui.dashboard.XboxCloudHome
import com.xcloud.tclnative.ui.dashboard.XboxCloudSettingsPanel
import com.xcloud.tclnative.ui.dashboard.XboxCloudSection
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
        library.saveCloudRecent(games.take(4).map { it.titleId })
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
            assertTrue("The desktop dock is beside the content", dock.right < home.left)
            val recent = home.allViews.filterIsInstance<HorizontalScrollView>().first()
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
            dashboard.updateOwnership(mapOf(games.last().productId!! to Ownership.OWNED))
            click(dashboard,"Meus jogos")
            settle(dashboard,1280,720)
            assertEquals(LibraryTab.ALL,dashboard.activeTab)
            assertFalse(home.isShown)
            assertTrue(grid.isShown)
            assertEquals(5,grid.adapter!!.itemCount)
            capture(dashboard,"xbox-cloud-library")
            openFirstGame(grid)
            assertEquals(listOf(game.titleId), played.map { it.titleId })
            val field = dashboard.allViews.filterIsInstance<EditText>().single { it.isShown }
            field.requestFocus()
            field.setText("007")
            settle(dashboard,1280,720)
            assertTrue(grid.isShown)
            assertEquals(1,grid.adapter!!.itemCount)
            assertTrue(field.isFocused)
            assertEquals(0,openedSearch)
            capture(dashboard,"xbox-cloud-search")
            click(dashboard, "Limpar pesquisa")
            settle(dashboard,1280,720)
            assertTrue(home.isShown)
            settle(dashboard,752,328)
            click(dock,"Biblioteca")
            settle(dashboard,752,328)
            click(dock,"Pesquisar jogos")
            settle(dashboard,752,328)
            assertTrue(field.isShown)
            field.setText("Immortals")
            settle(dashboard,752,328)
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

    @Test fun streamingControlsAreBoundToTheirRealPreferences() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        UiText.apply(activity, AppLanguage.PORTUGUESE)
        val prefs = XboxCloudPreferences(activity)
        var network = false
        var closes = 0
        val panel = XboxCloudSettingsPanel(activity, PlaybackSettingsStore(activity), {},
            "Player", "ULTIMATE", { network }, { network = it }, {},
            openLink = {}, openNative = { _, _ -> fail("Expected a native Xbox Cloud section") },
            selectTheme = {}, switchAccount = null, pairController = {}, openAccessibility = {}, back = { closes++ })
        val dialog = panel.show(XboxCloudSection.STREAMING)
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val decor = requireNotNull(dialog.window).decorView
            decor.measure(View.MeasureSpec.makeMeasureSpec(1180, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, 1180, 720)
            assertEquals(8, XboxCloudSection.entries.count { section ->
                decor.allViews.any { it is TextView && it.isShown && it.isClickable && it.text == section.label }
            })
            val streaming = decor.allViews.filterIsInstance<Switch>().single { it.text == "Sobreposição de estatísticas de streaming" }
            assertFalse(streaming.isChecked)
            streaming.performClick()
            assertTrue(prefs.streamingStatistics)
            val overlay = StatisticsVisibility()
            overlay.beginSession(prefs.streamingStatistics)
            assertEquals(1, overlay.mode)
            click(decor, "Indicador de qualidade de rede")
            assertTrue(network)
            capture(decor, "xbox-cloud-settings")
            click(decor, "Idioma e região")
            assertTrue(decor.allViews.filterIsInstance<TextView>().any { it.text == "Todos os idiomas" && it.isShown })
            click(decor, "Fechar")
            assertFalse(dialog.isShowing)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, closes)
        } finally {
            dialog.dismiss()
            prefs.streamingStatistics = false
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
