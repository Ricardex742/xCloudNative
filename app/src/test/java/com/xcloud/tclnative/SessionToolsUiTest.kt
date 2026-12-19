package com.xcloud.tclnative

import android.app.Activity
import android.graphics.*
import android.os.Looper
import android.view.*
import android.widget.*
import com.xcloud.tclnative.i18n.*
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.signaling.GameTitle
import com.xcloud.tclnative.ui.MainActivity
import com.xcloud.tclnative.ui.dashboard.*
import com.xcloud.tclnative.ui.streamingHoursPurchaseUrl
import com.xcloud.tclnative.webrtc.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.*
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],qualifiers="w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class SessionToolsUiTest {
    @Test fun cloudHoursPurchasesOpenTheOfficialXboxCheckoutInTheSelectedMarket() {
        val free = streamingHoursPurchaseUrl(Locale("pt", "BR"), "FREE").toHttpUrl()
        assertEquals("https", free.scheme)
        assertEquals("www.xbox.com", free.host)
        assertEquals("/pt-BR/external/streaming-hours", free.encodedPath)
        assertEquals("edgewater_xgpnosub", free.queryParameter("partnerid"))
        val ultimate = streamingHoursPurchaseUrl(Locale.US, "ULTIMATE").toHttpUrl()
        assertEquals("edgewater_xgpusub", ultimate.queryParameter("partnerid"))
        assertEquals(setOf("partnerid", "campaignId", "clientType", "v", "t"), ultimate.queryParameterNames)
    }

    @Test fun bothGameMenusShowADeadlineThatArrivesWhileTheyAreOpen() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        activity.setContentView(FrameLayout(activity))
        var remaining: Long? = null
        val dialog = GameMenuPanel.show(activity, emptyList(), {}, remainingSeconds = { remaining })
        val toolbar = GameShortcutBar(activity, emptyList(), GameShortcutBar.Position(), Rect(), {}, {}, remainingSeconds = { remaining })
        try {
            val main = shadowOf(Looper.getMainLooper())
            val sessionTime = all(dialog.body).filterIsInstance<SessionTimeLabel>().single()
            main.idle()
            assertEquals("Tempo da sessão não informado", sessionTime.text.toString())
            remaining = 3665
            main.idleFor(java.time.Duration.ofSeconds(1))
            assertEquals("Tempo restante na sessão: 1:01:05", sessionTime.text.toString())
            dialog.dismiss()
            toolbar.show()
            main.idle()
            val shortcutTime = all(toolbar.window!!.decorView).filterIsInstance<SessionTimeLabel>().single()
            assertEquals("Tempo restante na sessão: 1:01:05", shortcutTime.text.toString())
            remaining = 65
            main.idleFor(java.time.Duration.ofSeconds(1))
            assertEquals("Tempo restante na sessão: 1:05", shortcutTime.text.toString())
        } finally {
            toolbar.dismiss()
            dialog.dismiss()
            controller.pause().stop().destroy()
        }
    }

    @Test fun sessionStartNoticeDisplaysConfirmedTimeAndDisappearsAfterFiveSeconds() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val notice = com.xcloud.tclnative.ui.SessionStartNotice(activity)
        activity.setContentView(notice)
        layout(notice)
        try {
            notice.show(null)
            assertEquals(View.GONE, notice.getChildAt(1).visibility)
            notice.measure(View.MeasureSpec.makeMeasureSpec(165, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(280, View.MeasureSpec.AT_MOST))
            notice.layout(0, 0, notice.measuredWidth, notice.measuredHeight)
            val heading = notice.getChildAt(0) as TextView
            assertEquals(1, heading.lineCount)
            assertEquals("Sua sessão foi iniciada", heading.text.toString())
            assertEquals(heading.length(), heading.layout.getLineEnd(heading.lineCount - 1))
            assertEquals(0, heading.layout.getEllipsisCount(heading.lineCount - 1))
            assertTrue(heading.bottom < notice.height)
            for ((seconds, expected) in listOf(1800L to "30 min", 7200L to "2 h", 12000L to "3 h 20 min")) {
                notice.update(seconds)
                assertTrue(all(notice).filterIsInstance<TextView>().any { it.text.toString() == "Tempo restante na sessão: $expected" })
            }
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(4_999))
            assertEquals(View.VISIBLE, notice.visibility)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1))
            assertEquals(View.GONE, notice.visibility)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun sessionNoticeDisplaysALateXboxTimeOnceAndStopsWaitingWhenDismissed() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val notice = com.xcloud.tclnative.ui.SessionStartNotice(activity)
            activity.setContentView(notice)
            val main = shadowOf(Looper.getMainLooper())
            notice.show(null)
            main.idleFor(java.time.Duration.ofSeconds(6))
            assertEquals(View.GONE, notice.visibility)
            notice.update(1790)
            assertEquals(View.VISIBLE, notice.visibility)
            assertEquals("Tempo restante na sessão: 30 min", (notice.getChildAt(1) as TextView).text.toString())
            main.idleFor(java.time.Duration.ofSeconds(5))
            notice.update(1780)
            assertEquals(View.GONE, notice.visibility)

            notice.show(null)
            main.idleFor(java.time.Duration.ofSeconds(31))
            notice.update(1770)
            assertEquals(View.GONE, notice.visibility)

            notice.show(null)
            notice.hide()
            notice.update(1760)
            assertEquals(View.GONE, notice.visibility)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun sessionNoticeFitsTheCompleteTitleInLandscapeWithLargerSystemText() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val config = android.content.res.Configuration(activity.resources.configuration).apply { fontScale = 1.6f }
            val notice = com.xcloud.tclnative.ui.SessionStartNotice(activity.createConfigurationContext(config))
            val parent = FrameLayout(activity)
            parent.addView(notice, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                leftMargin = 84
                rightMargin = 20
                bottomMargin = 18
            })
            activity.setContentView(parent)
            notice.show(12_000)
            layout(parent, 1452, 689)
            val heading = notice.getChildAt(0) as TextView
            assertEquals(1, heading.lineCount)
            assertEquals(heading.length(), heading.layout.getLineEnd(0))
            assertEquals(0, heading.layout.getEllipsisCount(0))
            assertTrue(heading.height >= heading.layout.height)
            assertTrue(notice.left >= 84 && notice.right <= parent.width - 20)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Before fun setup() {
        val app=RuntimeEnvironment.getApplication()
        app.getSharedPreferences("stream_statistics",0).edit().clear().commit()
        UiText.apply(app,AppLanguage.PORTUGUESE);DashboardTheme.apply(app,UiTheme.GREEN)
    }
    @After fun cleanup() { ShadowDialog.getLatestDialog()?.dismiss();DashboardTheme.apply(RuntimeEnvironment.getApplication(),UiTheme.GREEN) }
    private fun all(v: View): List<View> = listOf(v)+if(v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun layout(v: View,w: Int=1280,h: Int=720) {
        repeat(3) { v.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));v.layout(0,0,w,h);shadowOf(Looper.getMainLooper()).idle() }
    }
    private fun click(d: ConsoleDialog,text: String)=all(d.panel).filterIsInstance<TextView>().single { it.isClickable && it.text.contains(text) }.performClick()
    private fun latest()=ShadowDialog.getLatestDialog() as ConsoleDialog
    private fun capture(v: View,name: String) {
        val bitmap=Bitmap.createBitmap(v.width,v.height,Bitmap.Config.ARGB_8888);v.draw(Canvas(bitmap))
        File("build/reports/dashboard/session-tools-$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) };bitmap.recycle()
    }
    private fun capture(d: ConsoleDialog,name: String) {
        val root=d.window!!.decorView;layout(root,d.window!!.attributes.width,648);capture(root,name)
    }
    @Test fun openingHudSettingsPreservesNativeTouchAndBothModeChoicesRemainAvailable() {
        val c=Robolectric.buildActivity(Activity::class.java).setup();val a=c.get();a.setContentView(FrameLayout(a));layout(a.window.decorView)
        try {
            val game=com.xcloud.tclnative.signaling.GameTitle("TOUCH-DEMO","Touch game",supportedInputTypes=setOf("NativeTouch"))
            val store=com.xcloud.tclnative.touch.GameHudStore(a);val before=store.read(game.titleId)
            var native=true
            fun panel()=GameHudPanel(a,game,store,{},{},{},{},
                activate=if(native) ({ native=false }) else null,
                nativeTouch=if(native) null else ({ native=true }),writeHud=::writeHudForTest)
            val first=panel().show();assertTrue(native)
            capture(first,"touch-mode-native")
            assertFalse(all(first.panel).filterIsInstance<TextView>().any { it.isClickable && it.text.contains("Ocultar HUD") })
            click(first,"Usar controles na tela");assertFalse(native)
            val hud=panel().show();capture(hud,"touch-mode-hud")
            click(hud,TouchMode.NATIVE.label);assertTrue(native)
            assertEquals(before,store.read(game.titleId))
        } finally { c.pause().stop().destroy() }
    }
    @Test fun waitingForNativeTouchOffersAManualHudAndQuotaDetailsShowTheSafeFailureReason() {
        val c=Robolectric.buildActivity(Activity::class.java).setup();val a=c.get();a.setContentView(FrameLayout(a));layout(a.window.decorView)
        try {
            var selected=0
            val wait=NativeTouchPanel.waiting(a) { selected++ };capture(wait,"native-touch-waiting")
            assertEquals(0,selected);click(wait,"CONTINUAR AGUARDANDO");assertEquals(0,selected)
            click(NativeTouchPanel.waiting(a) { selected++ },"USAR CONTROLES NA TELA");assertEquals(1,selected)
            val info=com.xcloud.tclnative.catalog.CloudPlaytime(failure=com.xcloud.tclnative.catalog.PlaytimeFailure.HTTP,httpStatus=401).diagnostics()
            val panel=PlaybackSettingsPanel(a,PlaybackSettingsStore(a),{},{},{},{},playtimeInformation={info})
            click(panel.showAccount(),"Detalhes do tempo restante")
            val details=latest();capture(details,"playtime-details")
            assertTrue(all(details.panel).filterIsInstance<TextView>().any { it.text.contains("HTTP 401") })
        } finally { c.pause().stop().destroy() }
    }
    @Test fun endedAllocationHasNoReconnectActionAndReturnsToTheCatalog() {
        val c=Robolectric.buildActivity(Activity::class.java).setup();val a=c.get();a.setContentView(FrameLayout(a));layout(a.window.decorView)
        try {
            var reloads=0;var exits=0
            val dialog=TransmissionRecoveryPanel.failed(a,{reloads++},{exits++},{},sessionEnded=true)
            capture(dialog,"session-ended")
            assertFalse(all(dialog.panel).filterIsInstance<TextView>().any { it.isClickable && it.text.contains("RECONECTAR",true) })
            click(dialog,"VOLTAR AO CATÁLOGO");assertEquals(1,exits);assertEquals(0,reloads)
        } finally { c.pause().stop().destroy() }
    }
    @Test fun eachIndicatorCanBeChosenWithoutLeavingTheDialogAndAtLeastOneStaysEnabled() {
        val c=Robolectric.buildActivity(Activity::class.java).setup();val a=c.get();a.setContentView(FrameLayout(a));layout(a.window.decorView)
        try {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
            val store=StatisticsSettingsStore(a);var changes=0
            val panel=StatisticsSettingsPanel(a,store,{changes++})
            val home=panel.show();capture(home,"statistics-settings")
            click(home,"Escolher indicadores");val fields=latest();capture(fields,"statistics-fields")
            click(fields,"Ping (RTT)");click(fields,"Bitrate")
            assertTrue(fields.isShowing);assertEquals(setOf(StatisticField.FPS),store.read().fields)
            val row=all(fields.panel).filterIsInstance<TextView>().single { it.isClickable && it.text.contains("FPS do vídeo") }
            row.requestFocus();row.performClick()
            assertEquals(setOf(StatisticField.FPS),store.read().fields);assertEquals("Selecione pelo menos um indicador.",ShadowToast.getTextOfLatestToast())
            assertTrue(row.hasFocus());assertEquals(2,changes)
            click(fields,"Codec recebido");assertEquals(setOf(StatisticField.FPS,StatisticField.CODEC),store.read().fields)
            click(fields,"Tempo restante de nuvem")
            assertEquals(setOf(StatisticField.FPS,StatisticField.CODEC,StatisticField.PLAYTIME),store.read().fields)
            click(fields,"VOLTAR");click(latest(),"Posição:");click(latest(),"Inferior direito")
            assertEquals(StatisticsPosition.BOTTOM_RIGHT,store.read().position)
            click(latest(),"Modo:");click(latest(),"Completo")
            assertTrue(store.read().detailed);assertTrue(latest().isShowing)
            latest().dismiss()
        } finally { c.pause().stop().destroy() }
    }
    @Test fun videoSettingsExposeStreamingControlsImmediatelyAfterTheProfile() {
        val c = Robolectric.buildActivity(Activity::class.java).setup()
        val a = c.get()
        UiText.apply(a, AppLanguage.PORTUGUESE)
        val store = PlaybackSettingsStore(a)
        val session = SessionOptionsPanel(a, SessionOptionsStore(a, "video-rows"), emptyList()) {}
        val panel = PlaybackSettingsPanel(a, store, {}, {}, {}, {}, sessionPanel = session)
        try {
            val dialog = panel.showVideo()
            val labels = all(dialog.panel).filterIsInstance<TextView>().map { it.text.toString() }
            val index = labels.indexOfFirst { it.startsWith("Perfil da transmissão:") }
            assertTrue(index >= 0)
            assertEquals(listOf("Renderizadores", "Codec", "Fluidez", "Ajuste automático da tela"),
                labels.drop(index + 1).take(4).map { it.substringBefore(':') })
            click(dialog, "Renderizadores:")
            assertTrue(all(latest().body).filterIsInstance<TextView>().any { it.text == "✓  Renderizador Nativo" })
            assertTrue(all(latest().body).filterIsInstance<TextView>().any { it.isClickable && it.text.toString().contains("Saída direta") })
            click(latest(), "VOLTAR")
            click(latest(), "Codec:")
            click(latest(), "VOLTAR")
            click(latest(), "Fluidez:")
            click(latest(), "VOLTAR")
            val before = store.read().matchDisplayMode
            click(latest(), "Ajuste automático da tela:")
            assertEquals(!before, store.read().matchDisplayMode)
            val video = all(latest().body).filterIsInstance<TextView>().map { it.text.toString() }
            for (row in listOf("Codec:", "Fluidez:", "Ajuste automático da tela:", "Resolução:")) {
                assertEquals(1, video.count { it.startsWith(row) })
            }
            assertFalse(video.any { it.contains("avançado", true) })
            latest().panel.findViewWithTag<TextView>("settings-section-image").performClick()
            val image = all(latest().body).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue(image.none { it.startsWith("Codec:") || it.startsWith("Fluidez:") || it.startsWith("Ajuste automático da tela:") })
            assertTrue(image.any { it.startsWith("Perfil de imagem:") })
            latest().dismiss()
        } finally { c.pause().stop().destroy() }
    }

    @Test fun overlayUsesTheSafeCornerAndWrapsMetricsOnlyWhenNeeded() {
        val c=Robolectric.buildActivity(Activity::class.java).setup();val a=c.get()
        try {
            UiText.apply(a,AppLanguage.PORTUGUESE)
            for((w,h) in listOf(1280 to 720, 1520 to 720, 310 to 680)) for(position in StatisticsPosition.entries) {
                val settings=StatisticsSettings(position=position,textSize=14)
                val root=FrameLayout(a).apply { setBackgroundColor(0xff18302b.toInt()) }
                val overlay=StatisticsOverlay(a)
                val cutout = if (w == 1280) Rect() else Rect(30, 12, 4, 8)
                overlay.place(settings, cutout, leftControl = if (w == 1280) 0 else 52)
                overlay.show(CustomStatistics.readouts(StreamMetrics(fps=60.0,rttMs=43.0,bitrateMbps=10.5),
                    InputMetrics(),settings.fields), "", "")
                root.addView(overlay);a.setContentView(root);layout(root,w,h)
                val measuredText = all(overlay).filterIsInstance<TextView>().filter { it.isShown }
                assertEquals(listOf("FPS do vídeo", "60", "Ping (RTT)", "43.0 ms", "Bitrate", "10.50 Mbps"),
                    measuredText.map { it.text.toString() })
                assertTrue(measuredText.none { it.isClickable || it.isFocusable })
                val rows = overlay.getChildAt(0) as ViewGroup
                assertEquals(w <= 310, rows.getChildAt(2).top > rows.getChildAt(0).top)
                val top = position in setOf(StatisticsPosition.TOP_LEFT, StatisticsPosition.TOP_RIGHT)
                val left = position in setOf(StatisticsPosition.TOP_LEFT, StatisticsPosition.BOTTOM_LEFT)
                if (top) assertEquals(8 + cutout.top, overlay.top) else assertEquals(h - 8 - cutout.bottom, overlay.bottom)
                if (left) assertEquals(8 + cutout.left + if (top && w != 1280) 52 else 0, overlay.left)
                else assertEquals(w - 8 - cutout.right, overlay.right)
                capture(root,"overlay-${w}x$h-${position.name.lowercase()}")
            }
        } finally { c.pause().stop().destroy() }
    }

    @Test fun compactTextChoicesShrinkTheLabelsValuesAndCards() {
        val c = Robolectric.buildActivity(Activity::class.java).setup()
        val a = c.get()
        val root = FrameLayout(a)
        a.setContentView(root)
        UiText.apply(a, AppLanguage.PORTUGUESE)
        val store = StatisticsSettingsStore(a)
        val overlay = StatisticsOverlay(a)
        val metrics = CustomStatistics.readouts(StreamMetrics(fps = 60.0), InputMetrics(), setOf(StatisticField.FPS))
        overlay.place(StatisticsSettings(textSize = 10), Rect())
        overlay.show(metrics, "Status", "Detalhes")
        root.addView(overlay)
        try {
            layout(root, 310, 680)
            val rows = overlay.getChildAt(0) as ViewGroup
            val originalWidth = rows.width
            val originalHeight = overlay.height
            val originalSizes = all(overlay).filterIsInstance<TextView>().map { it.textSize }
            val panel = StatisticsSettingsPanel(a, store, { overlay.place(store.read(), Rect()) })
            click(panel.show(), "Tamanho do texto:")
            val dialog = latest()
            val choices = all(dialog.body).filterIsInstance<TextView>().filter { it.isClickable }
            assertEquals((1..10).toList() + listOf(12, 14, 16, 18, 20, 24),
                choices.map { it.text.toString().substringAfterLast(' ').toInt() })
            choices.first().performClick()
            assertEquals(1, StatisticsSettingsStore(a).read().textSize)
            layout(root, 310, 680)
            assertTrue(rows.width < originalWidth)
            assertTrue(overlay.height < originalHeight)
            val reducedSizes = all(overlay).filterIsInstance<TextView>().map { it.textSize }
            assertTrue(reducedSizes.all { it > 0f })
            assertTrue(reducedSizes.zip(originalSizes).all { (smaller, original) -> smaller < original })
            latest().dismiss()
        } finally { c.pause().stop().destroy() }
    }

    @Test fun cancellingAnActiveGameImmediatelyDropsGameScopedSettingsAndCallbacks() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val state = TransmissionRecoveryState()
        try {
            val reload: (Int?) -> Unit = {}
            val recover: () -> Unit = {}
            ReflectionHelpers.setField(activity, "activeGame", GameTitle("FORZA", "Forza"))
            ReflectionHelpers.setField(activity, "transmissionReady", true)
            ReflectionHelpers.setField(activity, "sessionSettings", PlaybackSettings())
            ReflectionHelpers.setField(activity, "transmissionRecovery", state)
            ReflectionHelpers.setField(activity, "gameControllerPrefix", "previous")
            ReflectionHelpers.setField(activity, "latestMetrics", StreamMetrics(fps = 60.0))
            ReflectionHelpers.setField(activity, "reloadTransmission", reload)
            ReflectionHelpers.setField(activity, "recoverImage", recover)
            MainActivity::class.java.getDeclaredMethod("cancelPlayback").apply { isAccessible = true }.invoke(activity)
            assertFalse(ReflectionHelpers.getField<Boolean>(activity, "transmissionReady"))
            assertEquals(TransmissionRecoveryState.Phase.CLOSED, state.phase)
            for (field in listOf("activeGame", "transmissionRecovery", "reloadTransmission", "recoverImage",
                    "gameControllerPrefix", "latestMetrics", "sessionSettings")) {
                assertNull(field, ReflectionHelpers.getField<Any?>(activity, field))
            }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun lateSamplesCannotRestoreStatisticsAfterExitAndReturningToTheApp() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = c.get()
        fun call(name: String) = MainActivity::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(activity)
        val overlay = ReflectionHelpers.getField<StatisticsOverlay>(activity, "statsView")
        val catalog = ReflectionHelpers.getField<View>(activity, "controlPanel")
        val game = GameTitle("FORZA", "Forza")
        try {
            ReflectionHelpers.setField(activity, "activeGame", game)
            ReflectionHelpers.setField(activity, "gamePresentationActive", true)
            ReflectionHelpers.setField(activity, "transmissionReady", true)
            ReflectionHelpers.setField(activity, "sessionSettings", PlaybackSettings())
            ReflectionHelpers.setField(activity, "latestMetrics", StreamMetrics(fps=60.0))
            catalog.visibility = View.GONE
            call("toggleStatistics")
            assertEquals(View.VISIBLE, overlay.visibility)
            c.pause().stop()
            call("renderStatistics")
            assertEquals(View.GONE, overlay.visibility)
            c.restart().resume()
            assertEquals(View.VISIBLE, overlay.visibility)
            MainActivity::class.java.getDeclaredMethod("showCatalogReturn", GameTitle::class.java, Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(activity, game, true)
            assertEquals(View.GONE, overlay.visibility)
            catalog.visibility = View.VISIBLE
            call("renderStatistics")
            assertEquals(View.GONE, overlay.visibility)
            c.pause().stop().restart().resume()
            call("renderStatistics")
            assertEquals(View.GONE, overlay.visibility)
        } finally { c.pause().stop().destroy() }
    }
    @Test fun recoveryRequiresAnExplicitReloadAndBackNeverDisconnectsTheGame() {
        val c=Robolectric.buildActivity(Activity::class.java).setup();val a=c.get();a.setContentView(FrameLayout(a));layout(a.window.decorView)
        try {
            var repairs=0;var reloads=0;var backs=0;var exits=0
            val repair=TransmissionRecoveryPanel.show(a,{repairs++},{reloads++},{backs++});capture(repair,"recovery-options")
            click(repair,"Recuperar imagem");assertEquals(1,repairs);assertEquals(0,reloads)
            val menu=TransmissionRecoveryPanel.show(a,{repairs++},{reloads++},{backs++})
            click(menu,"Recarregar transmissão");val confirm=latest();capture(confirm,"reload-confirmation")
            assertEquals(0,reloads);assertTrue(all(confirm.panel).filterIsInstance<TextView>().any { it.text.contains("mesma sessão Xbox") })
            confirm.cancel();shadowOf(Looper.getMainLooper()).idle();assertEquals(0,reloads)
            click(latest(),"Recarregar transmissão");click(latest(),"RECARREGAR TRANSMISSÃO");assertEquals(1,reloads)
            val failure=TransmissionRecoveryPanel.failed(a,{reloads++},{exits++},{backs++});capture(failure,"retry")
            failure.cancel();shadowOf(Looper.getMainLooper()).idle();assertEquals(0,exits);assertTrue(backs>0)
            val explicit=TransmissionRecoveryPanel.failed(a,{reloads++},{exits++},{backs++})
            click(explicit,"ENCERRAR PARTIDA");assertEquals(1,exits)
        } finally { c.pause().stop().destroy() }
    }
    @Test fun gameMenuExposesCustomizationAndRecoveryAlongsideTheFastToggle() {
        val c=Robolectric.buildActivity(Activity::class.java).setup();val a=c.get();a.setContentView(FrameLayout(a));layout(a.window.decorView)
        try {
            var toggle=0;var settings=0;var repair=0
            fun menu()=GameMenuPanel.show(a,{}, {toggle++}, {}, {},statisticsOptions={settings++},recovery={repair++})
            click(menu(),"Mostrar / ocultar estatísticas");assertEquals(1,toggle)
            click(menu(),"Personalizar estatísticas");assertEquals(1,settings)
            val last=menu();capture(last,"game-menu");click(last,"Recuperar / recarregar transmissão");assertEquals(1,repair)
        } finally { c.pause().stop().destroy() }
    }
    @Test fun largeDetailedTextStaysWithinTheAvailableHeight() {
        val c=Robolectric.buildActivity(Activity::class.java).setup();val a=c.get()
        try {
            val root=FrameLayout(a)
            val overlay=StatisticsOverlay(a)
            overlay.place(StatisticsSettings(detailed=true,textSize=24,position=StatisticsPosition.BOTTOM_RIGHT), Rect())
            overlay.show(emptyList(), "Status", (1..50).joinToString("\n") { "Diagnostic line $it" })
            root.addView(overlay);a.setContentView(root);layout(root,1280,320)
            assertTrue(overlay.top>=0);assertEquals(312, overlay.bottom)
            assertTrue(overlay.getChildAt(2).bottom <= overlay.height)
        } finally { c.pause().stop().destroy() }
    }
}
