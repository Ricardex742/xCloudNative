package com.xcloud.tclnative

import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.*
import android.os.Looper
import android.view.*
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.xcloud.tclnative.catalog.*
import com.xcloud.tclnative.i18n.*
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.signaling.GameTitle
import com.xcloud.tclnative.signaling.QueueEstimate
import com.xcloud.tclnative.ui.dashboard.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.*
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],qualifiers="w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class DashboardNavigationRegressionTest {
    @Before fun reset() {
        val app=RuntimeEnvironment.getApplication();UiText.apply(app,AppLanguage.PORTUGUESE)
        app.getSharedPreferences("app_appearance",0).edit().clear().commit()
        AppearanceSettingsStore(app).saveMotion(BackgroundMotion.OFF);DashboardTheme.apply(app,UiTheme.GREEN)
    }
    @After fun cleanup() { reset() }
    private fun all(v: View): List<View> = listOf(v)+if(v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun layout(v: GameDashboardView,w: Int=1280,h: Int=720) {
        v.awaitCatalog()
        repeat(5) {
            v.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY))
            v.layout(0,0,w,h);shadowOf(Looper.getMainLooper()).idle()
        }
    }
    private fun games()=(0 until 32).map { GameTitle("NAV-$it","Game %02d — Long title for the dashboard".format(it),"PRODUCT-$it",seriesOptimized=true) }
    private fun grid(v: View)=all(v).filterIsInstance<RecyclerView>().single()
    private fun selected(v: GameDashboardView,index: Int) {
        assertEquals("NAV-$index",v.selectedGame?.titleId)
        val card=grid(v).findViewHolderForAdapterPosition(index)!!.itemView
        assertSame("Focus must remain on the game",card,v.findFocus())
        assertTrue("Selected game clipped on the left",card.left>=grid(v).paddingLeft)
        assertTrue("Selected game clipped on the right",card.right<=grid(v).width-grid(v).paddingRight)
    }
    private fun capture(v: View,name: String) {
        val b=Bitmap.createBitmap(v.width,v.height,Bitmap.Config.ARGB_8888);v.draw(Canvas(b))
        File("build/reports/themes/regression-$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { b.compress(Bitmap.CompressFormat.PNG,100,it) };b.recycle()
    }
    @Test fun onlyTheSelectedCoverShowsAFreshQueueEstimate() {
        val lifecycle = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = lifecycle.get()
        DashboardTheme.apply(activity, UiTheme.XBOX_SERIES)
        val calls = mutableListOf<String>()
        val late = CompletableDeferred<Unit>()
        val view = GameDashboardView(activity, GameLibrary(activity, "queue-tiles"), {}, {}, {}, {}, onEstimate = {
            calls += it.titleId
            when (it.titleId) {
                "NAV-0" -> withContext(NonCancellable) { late.await(); QueueEstimate(50) }
                "NAV-1" -> QueueEstimate(17)
                else -> null
            }
        })
        try {
            activity.setContentView(view)
            lifecycle.windowFocusChanged(true)
            view.setGames(games())
            view.selectTab(LibraryTab.ALL)
            layout(view)
            val main = shadowOf(Looper.getMainLooper())
            fun estimates() = all(view).filterIsInstance<TextView>().filter { it.tag == "catalog-wait-estimate" && it.isShown }
            fun focus(index: Int) {
                val cover = checkNotNull(grid(view).findViewHolderForAdapterPosition(index)).itemView
                assertTrue(cover.requestFocus())
                main.idleFor(java.time.Duration.ofMillis(450))
            }
            focus(0)
            assertTrue(estimates().isEmpty())
            focus(1)
            assertEquals(listOf("NAV-0", "NAV-1"), calls)
            assertEquals("17s", estimates().single().text.toString())
            assertTrue(estimates().single().compoundDrawables[0] is ConsoleIconDrawable)
            assertNull(estimates().single().compoundDrawables[2])
            assertEquals("Estimativa do Xbox: cerca de 17s.", estimates().single().contentDescription.toString())
            assertTrue(estimates().none { it.isFocusable || it.isClickable })
            late.complete(Unit)
            main.idle()
            assertEquals("17s", estimates().single().text.toString())
            layout(view)
            capture(view,"catalog-queue-estimate")
            view.pauseArtwork()
            assertTrue(estimates().isEmpty())
        } finally {
            late.complete(Unit)
            view.close()
            lifecycle.pause().stop().destroy()
        }
    }

    @Test fun onePhoneTapActivatesAnUnfocusedSettingsRowAndGameCover() {
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        instrumentation.setInTouchMode(true)
        val lifecycle = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = lifecycle.get()
        DashboardTheme.apply(activity, UiTheme.XBOX_SERIES)
        val played = mutableListOf<String>()
        val view = GameDashboardView(activity, GameLibrary(activity, "first-tap"), { played += it.titleId }, {}, {}, {})
        try {
            activity.setContentView(view)
            view.setGames(games())
            view.selectTab(LibraryTab.ALL)
            layout(view)
            fun tap(target: View, finish: Int = MotionEvent.ACTION_UP) {
                val now = android.os.SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, finish)) {
                    val event = MotionEvent.obtain(now, now + 16, action, target.width / 2f, target.height / 2f, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    try { assertTrue(target.dispatchTouchEvent(event)) } finally { event.recycle() }
                }
                shadowOf(Looper.getMainLooper()).idleFor(100, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            val cover = grid(view).findViewHolderForAdapterPosition(1)!!.itemView
            assertTrue(cover.isInTouchMode)
            assertFalse(cover.isFocused)
            tap(cover, MotionEvent.ACTION_CANCEL)
            assertTrue(played.isEmpty())
            tap(cover)
            assertEquals(listOf("NAV-1"), played)
            assertTrue(cover.isFocusableInTouchMode)

            var opened = 0
            val dialog = ConsoleDialogs.menu(activity, "Configurações", listOf(
                ConsoleAction("Vídeo e conexão") {}, ConsoleAction("Controles e toque") { opened++ }
            ))
            shadowOf(Looper.getMainLooper()).idle()
            val row = all(dialog.body).filterIsInstance<TextView>().single { it.text == "Controles e toque" }
            assertTrue(row.isInTouchMode)
            assertFalse(row.isFocused)
            tap(row)
            assertEquals(1, opened)
            assertFalse(dialog.isShowing)
        } finally {
            view.close()
            lifecycle.pause().stop().destroy()
            instrumentation.setInTouchMode(false)
        }
    }
    @Test fun liveResolutionOffersAllFourCloudRequestsAndIgnoresAnExpiredSession() {
        val lifecycle = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = lifecycle.get()
        val sent = mutableListOf<com.xcloud.tclnative.webrtc.StreamResolution>()
        val options = com.xcloud.tclnative.webrtc.StreamResolution.entries
        var active = true
        fun open() = LiveResolutionPanel.show(activity, PlaybackSettings(), false, { active },
            { "1280×720" }, {}) { sent.add(it) }
        try {
            for (option in options) {
                val dialog = open()
                all(dialog.body).filterIsInstance<TextView>().single { it.text.toString().removePrefix("✓ ") == option.label }.performClick()
            }
            val stale = open()
            active = false
            all(stale.body).filterIsInstance<TextView>().single { it.text == options.first().label }.performClick()
            assertEquals(options.toList(), sent)
        } finally {
            lifecycle.pause().stop().destroy()
        }
    }

    @Test fun tvCatalogEntryHasNoPlayLastButtonEvenWithRecentGames() {
        val lifecycle = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = lifecycle.get()
        shadowOf(activity.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        DashboardTheme.apply(activity, UiTheme.XBOX_SERIES)
        val library = GameLibrary(activity, "recent-entry")
        library.recordPlayed("NAV-3", 1000)
        library.recordPlayed("NAV-6", 2000)
        library.saveCloudRecent(listOf("NAV-6", "NAV-3"))
        val view = GameDashboardView(activity, library, {}, {}, {}, {})
        try {
            activity.setContentView(view)
            view.setGames(games())
            layout(view)
            assertFalse(all(view).filterIsInstance<TextView>().any { it.text == "Jogar o último" })
            assertFalse(view.focusSavedSession())
            view.restoreFocus(refreshCatalog = false)
            layout(view)
            assertEquals("NAV-6", view.selectedGame?.titleId)
            assertTrue(grid(view).hasFocus())
        } finally {
            view.close()
            lifecycle.pause().stop().destroy()
        }
    }

    @Test fun savedSessionActionKeepsCatalogUsableAndReturnsFocusToTheSession() {
        val lifecycle = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = lifecycle.get()
        DashboardTheme.apply(activity, UiTheme.PS5)
        var resumed = 0
        val view = GameDashboardView(activity, GameLibrary(activity, "saved-session"), {}, {}, {}, {})
        try {
            activity.setContentView(view)
            view.setGames(games())
            view.selectTab(LibraryTab.ALL)
            layout(view)
            val button = all(view).filterIsInstance<TextView>().single { it.text == "Retomar sessão" }
            assertEquals(View.GONE, button.visibility)
            view.setSavedSession { resumed++ }
            layout(view)
            assertTrue(button.isShown)
            assertTrue(button.right <= view.width && button.bottom <= view.height)
            assertTrue(grid(view).isShown)
            view.focusSavedSession()
            assertSame(button, view.findFocus())
            assertTrue(view.handleKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A)))
            assertEquals(1, resumed)
            view.setSavedSession(null)
            assertEquals(View.GONE, button.visibility)
            assertEquals(LibraryTab.ALL, view.activeTab)
        } finally {
            view.close()
            lifecycle.pause().stop().destroy()
        }
    }
    @Test fun shortcutActionsUseTheCurrentSelectionAndRecycledCoverWithoutLaunchingTheGame() {
        val c=Robolectric.buildActivity(Activity::class.java).setup();val a=c.get()
        var shortcut: String?=null;var plays=0
        val v=GameDashboardView(a,GameLibrary(a,"shortcuts"),{plays++},{},{},{},onGameShortcut={shortcut=it.titleId})
        try {
            a.setContentView(v);v.setGames(games());v.selectTab(LibraryTab.ALL);layout(v);v.restoreFocus();layout(v)
            assertTrue(v.handleKey(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_BUTTON_SELECT)))
            assertEquals("NAV-0",shortcut);assertEquals(0,plays)
            repeat(8) { v.handleKey(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_RIGHT)) }
            layout(v);shortcut=null
            val card=grid(v).findViewHolderForAdapterPosition(8)!!.itemView
            assertTrue(card.performLongClick());assertNull(shortcut);assertEquals(0,plays)
            currentGameDetails().panel.findViewWithTag<View>("game-details-shortcut").performClick()
            assertEquals("NAV-8",shortcut);assertEquals(0,plays)
        } finally { v.close();c.pause().stop().destroy() }
    }
    @Test fun downReachesTheThirdRowAndKeepsTheTabWhenCoversAreOffScreen() {
        for (theme in listOf(UiTheme.GREEN, UiTheme.XBOX_ONE, UiTheme.XBOX_360_METRO)) {
            DashboardTheme.apply(RuntimeEnvironment.getApplication(), theme)
            val controller = Robolectric.buildActivity(Activity::class.java).setup()
            val activity = controller.get()
            val view = GameDashboardView(activity, GameLibrary(activity, "vertical-${theme.name}"), {}, {}, {}, {})
            try {
                val games = games().mapIndexed { index, game -> game.copy(productId = "P%011d".format(index)) }
                val gallery = OfficialGallery(OfficialGalleryKind.PURCHASED,
                    games.map { GalleryProduct(it.productId!!, it.name) })
                activity.setContentView(view)
                view.setGames(games)
                view.setOfficialGallery(gallery.kind, gallery)
                for (tab in listOf(LibraryTab.PURCHASED, LibraryTab.ALL)) {
                    view.selectTab(tab)
                    layout(view)
                    view.restoreFocus()
                    layout(view)
                    selected(view, 0)
                    repeat(2) { assertTrue(view.handleKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))) }
                    layout(view)
                    val third = when(theme) { UiTheme.GREEN -> 12; UiTheme.XBOX_ONE -> 6; else -> 5 }
                    selected(view, third)
                    assertEquals(tab, view.activeTab)
                }
            } finally { view.close(); controller.pause().stop().destroy() }
        }
    }
    @Test fun searchShortcutOpensOnShortPressAndClearsTheAppliedQueryWhenHeld() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        var searches = 0
        val view = GameDashboardView(activity, GameLibrary(activity, "search-press"), {}, { searches++ }, {}, {})
        try {
            activity.setContentView(view)
            view.setGames(games())
            view.setSearch("Game 20")
            layout(view)
            val x = KeyEvent.KEYCODE_BUTTON_X
            assertTrue(view.handleKey(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, x, 0)))
            assertEquals(0, searches)
            assertTrue(view.handleKey(KeyEvent(0, 50, KeyEvent.ACTION_UP, x, 0)))
            assertEquals(1, searches)
            view.handleKey(KeyEvent(1000, 1000, KeyEvent.ACTION_DOWN, x, 0))
            shadowOf(Looper.getMainLooper()).idleFor(ViewConfiguration.getLongPressTimeout().toLong(),
                java.util.concurrent.TimeUnit.MILLISECONDS)
            assertEquals("", view.searchQuery)
            view.handleKey(KeyEvent(1000, 2000, KeyEvent.ACTION_UP, x, 0))
            assertEquals(1, searches)
        } finally { view.close(); controller.pause().stop().destroy() }
    }
    @Test fun horizontalDpadReachesEveryGameInBothDirectionsIncludingKeyRepeatsAndSpatialSearch() {
        for(theme in listOf(UiTheme.XBOX_360_NXE,UiTheme.XBOX_SERIES)) {
            DashboardTheme.apply(RuntimeEnvironment.getApplication(),theme)
            val c=Robolectric.buildActivity(Activity::class.java).setup();val a=c.get();val played=mutableListOf<String>()
            val v=GameDashboardView(a,GameLibrary(a,"navigation-${theme.name}"),{played+=it.titleId},{},{},{})
            try {
                a.setContentView(v);v.setGames(games());v.selectTab(LibraryTab.ALL);layout(v);v.restoreFocus();layout(v);selected(v,0)
                for(i in 1..31) {
                    // Alternate the Activity's direct route and Android's view key dispatch.
                    val event=KeyEvent(0,0,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_RIGHT,i%4)
                    assertTrue(if(i%2==0) v.handleKey(event) else v.dispatchKeyEvent(event))
                    layout(v);selected(v,i)
                }
                repeat(3) { v.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_RIGHT));layout(v);selected(v,31) }
                v.handleKey(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_BUTTON_A));confirmGameDetailsPlay();assertEquals(listOf("NAV-31"),played)
                for(i in 30 downTo 0) { v.handleKey(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_LEFT));layout(v);selected(v,i) }
                // Joystick/Android focus searches must use the same ordered path.
                grid(v).focusSearch(v.findFocus(),View.FOCUS_RIGHT);layout(v);selected(v,1)
                // Several events can arrive before a frame is laid out.
                repeat(8) { v.handleKey(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_RIGHT)) }
                layout(v);selected(v,9)
                capture(v,"carousel-${theme.name.lowercase()}")
                val up=v.findFocus()!!.nextFocusUpId
                assertFalse(v.handleKey(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_UP)))
                assertTrue(v.findViewById<View>(up).requestFocus());layout(v)
                assertFalse("Explicit vertical exit stays outside the carousel",grid(v).hasFocus())
                v.restoreFocus();layout(v)
                repeat(15) { v.handleKey(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_RIGHT)) }
                v.back();layout(v)
                assertFalse("Back must cancel pending off-screen movement",grid(v).hasFocus())
            } finally { v.close();c.pause().stop().destroy() }
        }
    }
    @Test fun seriesDpadMovesBetweenVisibleCardsWhileNewArtworkIsPending() {
        DashboardTheme.apply(RuntimeEnvironment.getApplication(),UiTheme.XBOX_SERIES)
        val c=Robolectric.buildActivity(Activity::class.java).setup();val a=c.get()
        val v=GameDashboardView(a,GameLibrary(a,"series-pending-art"),{},{},{},{})
        try {
            val games=games()
            a.setContentView(v);v.setGames(games);v.selectTab(LibraryTab.ALL);layout(v);v.restoreFocus();layout(v);selected(v,0)
            v.updateMetadata(games.map { it.copy(seriesOptimized=false) })
            assertTrue(v.isCatalogUpdating)
            assertTrue(v.handleKey(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_RIGHT)))
            assertEquals("NAV-1",v.selectedGame?.titleId)
            assertTrue(v.isCatalogUpdating)
            layout(v);selected(v,1)
        } finally { v.close();c.pause().stop().destroy() }
    }
    @Test fun recycledCaptionsLosePreviousThemeGradientsAndSeriesOverlayStaysInsideItsCover() {
        val c=Robolectric.buildActivity(Activity::class.java).setup();val a=c.get()
        val library=GameLibrary(a,"caption-regression");library.toggleFavorite("NAV-0")
        val v=GameDashboardView(a,library,{},{},{},{})
        try {
            a.setContentView(v);v.setGames(games());v.selectTab(LibraryTab.ALL);layout(v);v.restoreFocus();layout(v)
            val themes=listOf(UiTheme.XBOX_SERIES,UiTheme.XBOX_360,UiTheme.XBOX_360_METRO,UiTheme.XBOX_360,UiTheme.XBOX_360_NXE,UiTheme.XBOX_360,UiTheme.XBOX_SERIES,UiTheme.XBOX_ORIGINAL,UiTheme.XBOX_ONE,UiTheme.GREEN,UiTheme.XBOX_360)
            for(theme in themes) {
                DashboardTheme.apply(a,theme,a.findViewById(android.R.id.content));layout(v)
                val g=grid(v)
                repeat(g.childCount) { i ->
                    val card=g.getChildAt(i)
                    val caption=all(card).filterIsInstance<TextView>().singleOrNull { it.text.startsWith("Game ") } ?: return@repeat
                    val cover=all(card).filterIsInstance<FixedArtworkView>().single().parent as ViewGroup
                    when(theme.scene) {
                        ConsoleScene.XBOX_360,ConsoleScene.XBOX_ORIGINAL,ConsoleScene.XBOX_ONE -> { assertNull("$theme retained an overlay",caption.background);assertEquals(0,caption.paddingLeft);assertSame(card,caption.parent) }
                        ConsoleScene.XBOX_SERIES,ConsoleScene.XBOX_360_METRO -> {
                            assertSame("Gradient must be clipped by the actual cover",cover,caption.parent)
                            if(caption.visibility==View.VISIBLE) { assertEquals(cover.width,caption.width);assertEquals(cover.height,caption.bottom) };assertTrue(cover.clipToOutline)
                        }
                        else -> Unit
                    }
                }
                capture(v,"captions-${theme.name.lowercase()}")
            }
        } finally { v.close();c.pause().stop().destroy() }
    }
    @Test fun favoriteMarkerHasDistinctScalableArtworkForEveryConsoleIdentity() {
        val c = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = c.get()
        val view = CoverMarkerView(activity)
        val layoutSignatures = mutableSetOf<Int>()
        val measure = View.MeasureSpec.makeMeasureSpec(96, View.MeasureSpec.EXACTLY)
        try {
            for (theme in UiTheme.entries.filter { it.scene != ConsoleScene.NONE }) {
                DashboardTheme.apply(activity, theme)
                view.refresh()
                view.measure(measure, measure)
                view.layout(0, 0, 96, 96)
                val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                if (theme == theme.layout) {
                    val colors = IntArray(96 * 96)
                    bitmap.getPixels(colors, 0, 96, 0, 0, 96, 96)
                    layoutSignatures += colors.contentHashCode()
                }
                val center = bitmap.getPixel(48, 48)
                assertTrue(Color.alpha(center) > 240)
                if (theme.scene == ConsoleScene.XBOX_SERIES) {
                    val expected = if (theme == theme.layout) 0xff9bf00b.toInt() else theme.accent
                    assertEquals(theme.name, expected, center)
                }
                bitmap.recycle()
                capture(view, "favorite-${theme.name.lowercase()}")
                assertFalse(view.isFocusable)
                assertFalse(view.isClickable)
            }
            assertEquals(ConsoleScene.entries.count { it != ConsoleScene.NONE }, layoutSignatures.size)
        } finally {
            c.pause().stop().destroy()
        }
    }
}
