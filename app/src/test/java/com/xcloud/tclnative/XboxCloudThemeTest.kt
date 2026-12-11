package com.xcloud.tclnative

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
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
            GameTitle("xbox-cloud-$index",name,posterUrl=artwork("poster-$index.png",240,360),
                heroUrl=if(index==0) artwork("hero-0.jpg",1024,512) else null)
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
            settle(dashboard,1280,720)
            assertEquals(UiTheme.XBOX_CLOUD, appearance.read())
            val home = dashboard.allViews.filterIsInstance<XboxCloudHome>().single()
            val dock = dashboard.allViews.filterIsInstance<XboxCloudDock>().single()
            val grid = dashboard.allViews.filterIsInstance<RecyclerView>().single()
            assertTrue(home.isShown)
            assertTrue(dock.isShown)
            assertFalse(grid.isShown)
            assertEquals(0, dock.left)
            assertTrue(home.left >= dock.right)
            click(dashboard,"Jogar na nuvem")
            assertEquals(listOf(game), played)
            click(dashboard,"Pesquisar jogos")
            assertEquals(1, openedSearch)
            shadowOf(Looper.getMainLooper()).idleFor(64,TimeUnit.MILLISECONDS)
            assertTrue(home.allViews.filterIsInstance<FixedArtworkView>().any { it.drawable is BitmapDrawable })
            capture(dashboard,"xbox-cloud-landscape")
            click(dock,"Biblioteca")
            settle(dashboard,1280,720)
            assertEquals(LibraryTab.ALL,dashboard.activeTab)
            assertFalse(home.isShown)
            assertTrue(grid.isShown)
            assertEquals(games.size,grid.adapter!!.itemCount)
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
        root.allViews.filterIsInstance<TextView>().first { it.isShown && it.isClickable && it.text.toString() == label }
            .performClick()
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
