package com.xcloud.tclnative

import android.app.Activity
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.*
import android.widget.*
import com.xcloud.tclnative.auth.CloudRegion
import com.xcloud.tclnative.diagnostics.NanoCloudConnectTest
import com.xcloud.tclnative.i18n.*
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.signaling.GameTitle
import com.xcloud.tclnative.ui.GameTouchView
import com.xcloud.tclnative.ui.dashboard.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.*
import org.robolectric.shadows.ShadowDialog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],qualifiers="w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class QuickSettingsNavigationTest {
    private lateinit var controller: org.robolectric.android.controller.ActivityController<Activity>
    private lateinit var activity: Activity
    @Before fun setup() {
        controller=Robolectric.buildActivity(Activity::class.java).setup();activity=controller.get()
        activity.setContentView(FrameLayout(activity));layout(activity.window.decorView,1280,720)
        UiText.apply(activity,AppLanguage.PORTUGUESE);DashboardTheme.apply(activity,UiTheme.GREEN)
    }
    @After fun cleanup() { ShadowDialog.getLatestDialog()?.dismiss();controller.pause().stop().destroy();DashboardTheme.apply(activity,UiTheme.GREEN) }
    private fun all(view: View): List<View> = listOf(view)+if(view is ViewGroup) (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()
    private fun layout(view: View,w: Int,h: Int) { repeat(2) {
        view.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));view.layout(0,0,w,h)
        shadowOf(Looper.getMainLooper()).idle()
    } }
    private fun latest()=ShadowDialog.getLatestDialog() as ConsoleDialog
    private fun click(dialog: ConsoleDialog,label: String) = all(dialog.panel).filterIsInstance<TextView>().single { it.isClickable && it.text.toString().contains(label) }.performClick()
    private fun close(dialog: ConsoleDialog)=all(dialog.panel).single { it.tag=="close-settings" }.performClick()
    private fun capture(dialog: ConsoleDialog,name: String) {
        val root=dialog.window!!.decorView
        layout(root,dialog.window!!.attributes.width,(activity.window.decorView.height*.9).toInt())
        val image=Bitmap.createBitmap(root.width,root.height,Bitmap.Config.ARGB_8888);root.draw(Canvas(image))
        File("build/reports/navigation/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) };image.recycle()
    }
    @Test fun shortcutsAreDirectAndOnlyExplicitConfirmationEndsTheGame() {
        var toggles=0;var stats=0;var video=0;var audio=0;var xbox=0;var ends=0
        fun menu()=GameMenuPanel.show(activity,{video++}, {stats++}, {}, {ends++},hudToggle={toggles++},hudVisible=true,
            audio={audio++},xbox={xbox++})
        val first=menu();capture(first,"quick-actions-tv")
        click(first,"Ocultar controle virtual");click(menu(),"Mostrar / ocultar estatísticas")
        click(menu(),"Imagem e tela");click(menu(),"Áudio e microfone");click(menu(),"Botão Xbox")
        assertEquals(listOf(1,1,1,1,1),listOf(toggles,stats,video,audio,xbox))
        click(menu(),"ENCERRAR PARTIDA");assertEquals(0,ends)
        close(latest());assertEquals(0,ends)
        click(menu(),"ENCERRAR PARTIDA");click(latest(),"ENCERRAR PARTIDA");assertEquals(1,ends)
    }
    @Test fun televisionMarkerIsSharedByDiagnosticsAndGameMenuAndSurvivesLayoutReset() {
        shadowOf(activity.packageManager).setSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK, true)
        val store = StatisticsSettingsStore(activity)
        var changes = 0
        val menu = PlaybackSettingsPanel(activity, PlaybackSettingsStore(activity), {}, {}, {}, {},
            statisticsChanged = { changes++ })
        click(menu.showDiagnostics(), "Marcador de atraso")
        click(latest(), "Primeiro botão")
        assertFalse(all(latest().body).filterIsInstance<TextView>().any { it.text.endsWith("R3") })
        click(latest(), "LB")
        click(latest(), "Segundo botão")
        click(latest(), "RB")
        click(latest(), "Ativado")
        val disabled = MarkerShortcut(false, MarkerButton.LB, MarkerButton.RB)
        assertEquals(3, changes)
        assertEquals(disabled, StatisticsSettingsStore(activity).readMarker())
        close(latest())
        store.save(StatisticsSettings())
        click(StatisticsSettingsPanel(activity, store, { changes++ }).show(), "Marcador de atraso")
        click(latest(), "Desativado")
        assertEquals(disabled.copy(enabled = true), store.readMarker())
        click(latest(), "Primeiro botão")
        latest().cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(4, changes)
        click(latest(), "Restaurar padrão")
        assertEquals(MarkerShortcut(), store.readMarker())
        assertEquals(5, changes)
    }
    @Test fun closeLeavesAllSettingsWhileBackReturnsOneLevelAndRestoresCategoryFocus() {
        val store=PlaybackSettingsStore(activity);val before=store.read();var changes=0;var returned=0
        val panel=PlaybackSettingsPanel(activity,store,{changes++},{},{},{},back={returned++})
        val settings=panel.show()
        val controls=settings.panel.findViewWithTag<TextView>("settings-section-controls")
        controls.requestFocus();controls.performClick()
        assertSame(settings,latest());assertTrue(controls.isSelected)
        click(settings,"Giroscópio");latest().cancel();shadowOf(Looper.getMainLooper()).idle()
        assertTrue(latest().panel.findViewWithTag<TextView>("settings-section-controls").isSelected)
        latest().panel.findViewWithTag<TextView>("settings-section-video").performClick()
        click(latest(),"Resolução:")
        close(latest());shadowOf(Looper.getMainLooper()).idle()
        assertFalse(latest().isShowing);assertEquals(0,returned);assertEquals(0,changes);assertEquals(before,store.read())
        val root=panel.show();root.cancel();shadowOf(Looper.getMainLooper()).idle();assertEquals(1,returned)
    }
    @Test fun liveBitrateChangesOnlyTheCurrentTransportAfterConfirmation() {
        var back=0
        val requests=mutableListOf<Int>()
        fun open()=SessionOptionsPanel.liveBitrate(activity,0,{ back++ }) { requests+=it }
        click(open(),"Automático")
        assertEquals(1,back)
        assertTrue(requests.isEmpty())
        click(open(),"  8.0 Mbps")
        assertTrue(requests.isEmpty())
        assertTrue(all(latest().body).filterIsInstance<TextView>().any { it.text.toString().contains("recarrega a transmissão da partida atual") })
        latest().cancel();shadowOf(Looper.getMainLooper()).idle()
        click(latest(),"  6.0 Mbps")
        click(latest(),"RECARREGAR TRANSMISSÃO")
        assertEquals(listOf(6000),requests)
    }
    @Test fun closeAlsoDismissesAParentKeptOpenByAPreviewWithoutCallingBack() {
        var backs=0
        val parent=ConsoleDialogs.menu(activity,"Parent",emptyList(),onBack={backs++})
        val child=ConsoleDialog(activity,"Preview").apply { setOnCancelListener { backs++ };show() }
        close(child);shadowOf(Looper.getMainLooper()).idle()
        assertFalse(child.isShowing);assertFalse(parent.isShowing);assertEquals(0,backs)
    }
    @Test fun unifiedVideoKeepsScopeVisibleAndChineseSelectionSurvivesOtherEdits() {
        val session=SessionOptionsStore(activity,"navigation-scopes")
        val scoped=SessionOptionsPanel(activity,session,listOf(CloudRegion("BrazilSouth","https://example.test")),"game","Demo") {}
        val panel=PlaybackSettingsPanel(activity,PlaybackSettingsStore(activity),{},{},{},{},sessionPanel=scoped)
        val video=panel.showVideo();capture(video,"unified-video");video.panel.findViewWithTag<TextView>("settings-section-network").performClick();capture(latest(),"game-session-scope")
        assertTrue(all(latest().body).filterIsInstance<TextView>().any { it.text.toString()=="Este jogo: Demo" })
        click(latest(),"Idioma do jogo:");click(latest(),"简体中文")
        click(latest(),"Idioma do jogo:");capture(latest(),"game-language-chinese")
        assertTrue(all(latest().body).filterIsInstance<TextView>().any { it.text.contains("✓") && it.text.contains("简体中文") })
        latest().cancel();shadowOf(Looper.getMainLooper()).idle()
        assertFalse(all(latest().body).filterIsInstance<TextView>().any { it.text.startsWith("Bitrate máximo:") })
        click(latest(),"Perfil da transmissão:")
        click(latest(),"Personalizado")
        click(latest(),"Bitrate máximo")
        latest().body.findViewWithTag<android.widget.SeekBar>("transmission-bitrate").progress = 14
        click(latest(),"Salvar")
        latest().cancel();shadowOf(Looper.getMainLooper()).idle()
        click(latest(),"Região:");click(latest(),"BrazilSouth")
        assertEquals(SessionOptions(15000,"zh-CN","BrazilSouth"),session.read("game"))
        close(latest());assertEquals("zh-CN",SessionOptionsStore(activity,"navigation-scopes").read("game").locale)
        val reopen=panel.showNetwork();click(reopen,"Padrão das partidas")
        click(latest(),"Idioma do jogo:");click(latest(),"English (US)")
        assertEquals("en-US",session.read().locale);assertEquals("zh-CN",session.read("game").locale)
        capture(latest(),"global-session-scope")
    }
    @Test @Config(sdk = [24, 28, 29])
    fun rendererSelectionUsesTheExistingPreferenceOnAndroidPhones() {
        val store = PlaybackSettingsStore(activity)
        val original = store.read()
        assertFalse(original.tryDirectOutput)
        val panel = PlaybackSettingsPanel(activity, store, {}, {}, {}, {})
        click(panel.showVideo(), "Renderizadores: Renderizador Nativo")
        assertEquals(original, store.read())
        click(latest(), "Saída direta")

        assertEquals(original.copy(tryDirectOutput = true), store.read())
        assertTrue(activity.getSharedPreferences("stream_preferences", 0)
            .getBoolean("try_direct_tv_renderer", false))
        val directSession = store.read().copy(videoMode = VideoMode.COMPATIBILITY).forSession()
        assertTrue(directSession.tryDirectOutput)
        assertEquals(VideoMode.LOW_LATENCY, directSession.videoMode)

        assertFalse(store.read().tryAsyncDirectDecoder)
        click(latest(), "MediaCodec assíncrono:")
        assertEquals(original.copy(tryDirectOutput = true, tryAsyncDirectDecoder = true), PlaybackSettingsStore(activity).read())
        click(latest(), "MediaCodec assíncrono:")
        click(latest(), "Renderizadores: Saída direta")
        assertTrue(all(latest().body).filterIsInstance<TextView>().any { it.text == "✓  Saída direta — experimental" })
        click(latest(), "Renderizador Nativo")
        assertEquals(original, store.read())
        val rows = all(latest().body).filterIsInstance<TextView>()
        assertTrue(rows.any { it.text.startsWith("Decoder H.264 alternativo:") })
        assertTrue(rows.any { it.text.startsWith("Sincronização por fence:") })
        assertFalse(rows.any { it.text.toString().contains("Saída direta") })
    }

    @Test fun eachPerformanceOptionHasOneHomeAndChangesOnlyItsPreference() {
        val store = PlaybackSettingsStore(activity)
        val original = store.read()
        val panel = PlaybackSettingsPanel(activity, store, {}, {}, {}, {})
        val cadence = "Cadência reduzida no controle neutro"
        val decoder = "Decoder H.264 alternativo"
        val fence = "Sincronização por fence"
        val audio = "Pular análise de áudio"
        val video = panel.showVideo()
        fun labels() = all(latest().body).filterIsInstance<TextView>().filter { it.isClickable }.map { it.text.toString() }
        assertTrue(labels().none { it.startsWith(cadence) || it.startsWith(audio) || "avançado" in it })
        click(video, decoder)
        assertEquals(original.copy(tryAlternateDecoder = !original.tryAlternateDecoder), store.read())
        click(latest(), decoder)
        click(latest(), fence)
        assertEquals(original.copy(tryMotionFence = !original.tryMotionFence), store.read())
        click(latest(), fence)
        latest().panel.findViewWithTag<TextView>("settings-section-controls").performClick()
        click(latest(), cadence)
        assertEquals(original.copy(tryIdleGamepadCadence = !original.tryIdleGamepadCadence), store.read())
        assertTrue(latest().panel.findViewWithTag<TextView>("settings-section-controls").isSelected)
        click(latest(), cadence)
        latest().panel.findViewWithTag<TextView>("settings-section-audio").performClick()
        assertTrue(labels().none { it.startsWith(cadence) || it.startsWith(fence) || it.startsWith(decoder) })
        click(latest(), audio)
        assertEquals(original.copy(trySkipAudioSamples = !original.trySkipAudioSamples), store.read())
        assertTrue(latest().panel.findViewWithTag<TextView>("settings-section-audio").isSelected)
        click(latest(), audio)
        assertEquals(original, store.read())
    }

    @Test fun imageTabOpensLabFiltersAndMethodDirectlyAndReturnsToTheRightList() {
        val store = PlaybackSettingsStore(activity)
        val before = store.read()
        val panel = PlaybackSettingsPanel(activity,store,{},{},{},{})
        val dialog = panel.show()
        capture(dialog,"settings-home")
        fun assertImage() {
            assertTrue(latest().panel.findViewWithTag<TextView>("settings-section-image").isSelected)
            assertFalse(all(latest().body).filterIsInstance<TextView>().any { it.text.contains("avançado", true) })
        }
        dialog.panel.findViewWithTag<TextView>("settings-section-image").performClick()
        assertSame(dialog,latest())
        assertImage()
        capture(dialog,"settings-image")
        for (field in listOf("Perfil de imagem:", "Cores da imagem", "Comparação:", "Upscaling nativo:",
                "Método:", "Filtros adicionais:", "Laboratório de imagem:", "Proteção de desempenho:")) {
            click(latest(), field)
            latest().cancel()
            shadowOf(Looper.getMainLooper()).idle()
            assertImage()
            assertEquals(before, store.read())
        }
        click(latest(), "Método:")
        click(latest(), "AMD FSR 1.0.2")
        assertImage()
        val labels = all(latest().body).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(labels.any { it.startsWith("Saída do escalador:") })
        assertTrue(labels.none { it.startsWith("Upscaling nativo:") || it.startsWith("Nitidez:") })
        assertEquals(1,labels.count { it.startsWith("Intensidade:") })
        click(latest(), "Qualidade do processamento:")
        latest().cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertImage()
    }

    @Test fun settingsTabsStayFixedDuringScrollAndRowsDoNotTakeTouchFocus() {
        val panel=PlaybackSettingsPanel(activity,PlaybackSettingsStore(activity),{},{},{},{})
        val settings=panel.showVideo()
        layout(settings.panel,820,360)
        val video=settings.panel.findViewWithTag<TextView>("settings-section-video")
        val tabs=all(settings.panel).filterIsInstance<TextView>().filter { it.tag?.toString()?.startsWith("settings-section-")==true }
        assertEquals(6,tabs.size)
        assertTrue(tabs.all { it.compoundDrawablesRelative[1] != null && it.height >= it.compoundPaddingTop + it.lineHeight })
        val scroll=settings.body.parent as ScrollView
        val tabY=IntArray(2).apply(video::getLocationInWindow)[1]
        assertTrue(settings.body.height>scroll.height)
        scroll.scrollTo(0,scroll.height)
        assertTrue(scroll.scrollY>0)
        assertEquals(tabY,IntArray(2).apply(video::getLocationInWindow)[1])
        assertTrue(all(settings.body).filterIsInstance<TextView>().filter { it.isClickable }.all {
            it.isFocusable && !it.isFocusableInTouchMode && it.compoundDrawablesRelative[0] != null
        })
        settings.panel.findViewWithTag<TextView>("settings-section-controls").performClick()
        assertSame(settings,latest())
        assertEquals(0,scroll.scrollY)
        assertTrue(all(settings.body).any { it is TextView && it.text.startsWith("Jogar com toque") })
        capture(settings,"settings-fixed-categories")
    }
    @Test fun nanoTestRecordsThePlayersObservationAndFlagsLocalControllers() {
        var test: NanoCloudConnectTest? = null
        var catalogReturns = 0
        fun open(back: () -> Unit) {
            NanoCloudConnectPanel(activity, openGuide = {},
                arm = { test = NanoCloudConnectTest(); open(back) },
                reset = { test = null; open(back) },
                catalog = { catalogReturns++ }, back = back).show(test)
        }
        val settings = PlaybackSettingsPanel(activity, PlaybackSettingsStore(activity), {}, {}, {}, {},
            nanoCloudConnect = ::open)
        click(settings.showControls(), "Teste do Xbox Nano")
        capture(latest(), "nano-cloud-connect-setup")
        click(latest(), UiText.uppercase("Testar na próxima partida"))
        val attempt = requireNotNull(test)
        assertTrue(attempt.armed)
        click(latest(), UiText.uppercase("Voltar ao catálogo"))
        assertEquals(1, catalogReturns)

        attempt.begin(7, localController = false)
        assertTrue(attempt.running(7))
        assertFalse(attempt.running(8))
        attempt.recordResponse(true)
        assertNull(attempt.responseObserved)
        attempt.noteVideo()
        attempt.noteLocalController()
        attempt.finish()
        assertFalse(attempt.running(7))

        click(settings.showControls(), "Teste do Xbox Nano")
        assertTrue(all(latest().body).filterIsInstance<TextView>().any { "inconclusivo" in it.text })
        click(latest(), "O jogo respondeu")
        click(latest(), UiText.uppercase("Copiar detalhes"))
        val clipboard = activity.getSystemService(ClipboardManager::class.java)
        assertEquals("CLOUD_CONNECT_TEST/XBOX_NANO; VIDEO_PRESENTED=true; LOCAL_CONTROLLER_SEEN=true; USER_OBSERVED_RESPONSE=true",
            clipboard.primaryClip?.getItemAt(0)?.text.toString())
        click(latest(), "Novo teste")
        assertNull(test)
    }
    @Test fun imageAppearanceAndSessionOptionsHaveIconsOnTheirRowsAndChoices() {
        val session = SessionOptionsStore(activity,"settings-icons")
        val scoped = SessionOptionsPanel(activity,session,emptyList(),"game","Demo") {}
        val panel = PlaybackSettingsPanel(activity,PlaybackSettingsStore(activity),{},{},{},{},sessionPanel=scoped)
        fun check(dialog: ConsoleDialog, preview: String) {
            val rows = all(dialog.body).filterIsInstance<TextView>().filter { it.isClickable }
            assertTrue(rows.isNotEmpty())
            assertTrue(rows.all { it.compoundDrawablesRelative[0] != null })
            capture(dialog,preview)
        }
        check(panel.showImage(),"image-settings-icons")
        click(latest(),"Laboratório de imagem:")
        check(latest(),"image-lab-icons")
        click(latest(),"VOLTAR")
        click(panel.showVideo(),"Codec:")
        check(latest(),"codec-settings-icons")
        click(panel.showAppearance(),"Tema do aplicativo:")
        check(latest(),"theme-settings-icons")
        check(scoped.show(),"session-settings-icons")
        click(latest(),"Região:")
        check(latest(),"region-settings-icons")
    }
    @Test fun longStatisticsShortcutOpensCustomizationWithoutTogglingAndMediaVolumeIsExplicit() {
        var customizations=0;var toggles=0;var updates=0
        val menu=GameMenuPanel.show(activity,{}, {toggles++}, {}, {},statisticsOptions={customizations++})
        val stats=all(menu.body).filterIsInstance<TextView>().single { it.text.contains("Mostrar / ocultar estatísticas") }
        assertTrue(stats.performLongClick());assertEquals(1,customizations);assertEquals(0,toggles)
        val audio=activity.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        val panel=PlaybackSettingsPanel(activity,PlaybackSettingsStore(activity),{},{},{},{},statisticsChanged={updates++})
        click(panel.showAudio(),"Volume de mídia:")
        all(latest().body).filterIsInstance<TextView>().single { it.text.toString().replace("✓", "").replace("○", "").trim()=="0" }.performClick()
        assertEquals(0,audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC))
        close(latest());click(panel.showDiagnostics(),"Estatísticas durante a partida")
        click(latest(),"Escolher indicadores");click(latest(),"Tempo restante de nuvem")
        assertEquals(1,updates)
    }
    @Test fun sessionControlsUseTheActiveVideoModeAndShowOnlyLiveSettings() {
        val store=PlaybackSettingsStore(activity)
        store.save(store.read().copy(videoMode=VideoMode.COMPATIBILITY,imageLab=ImageLabSettings(enabled=true)))
        val panel=PlaybackSettingsPanel(activity,store,{},{},{},{},
            microphone={},liveVideoMode=VideoMode.ADAPTIVE)
        fun labels(dialog: ConsoleDialog)=all(dialog.body).filterIsInstance<TextView>()
            .filter { it.isClickable }.map { it.text.toString() }
        val image=panel.showUpscaling()
        assertTrue(labels(image).any { it.startsWith("Proporção:") })
        assertTrue(labels(image).any { it=="Cores da imagem" })
        assertFalse(labels(image).any { it.startsWith("Modo de vídeo:") || it.startsWith("Resolução:") })
        assertFalse(labels(image).any { it.contains("avançado", true) })
        assertFalse(labels(latest()).any { it.startsWith("Upscaling nativo:") })
        click(latest(),"Laboratório de imagem:")
        assertFalse(labels(latest()).any { it.startsWith("Geração de quadros:") })
        latest().cancel()
        shadowOf(Looper.getMainLooper()).idle()
        for (option in listOf("Método:", "Cores da imagem", "Filtros adicionais:")) {
            click(latest(), option)
            latest().cancel()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(labels(latest()).any { it.startsWith("Proporção:") })
            assertNull(latest().panel.findViewWithTag<TextView>("settings-section-image"))
        }
        latest().dismiss()
        val audio=panel.showAudio()
        assertTrue(labels(audio).any { it.startsWith("Ganho de áudio:") })
        assertTrue("Ativar microfone" in labels(audio))
        assertFalse(labels(audio).any { it.startsWith("Perfil de áudio:") || it.startsWith("Microfone nas próximas partidas:") || it.startsWith("Pular análise de áudio") })
        audio.dismiss()
        val catalogAudio=PlaybackSettingsPanel(activity,store,{},{},{},{}).showAudio()
        assertTrue(labels(catalogAudio).any { it.startsWith("Perfil de áudio:") })
    }
    @Test fun controllerLongXClearsTheSearchWithoutSubmittingTheDraftOrLeaving() {
        var searches=0
        var cleared = 0
        val search=ConsoleDialogs.search(activity,"Genshin", onClearApplied = { cleared++ }) { searches++ }
        val field=all(search.body).filterIsInstance<EditText>().single()
        search.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_BUTTON_X))
        assertEquals("Genshin",field.text.toString())
        shadowOf(Looper.getMainLooper()).idleFor(android.view.ViewConfiguration.getLongPressTimeout().toLong(),
            java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("", field.text.toString())
        assertEquals(1, cleared)
        assertEquals(0, searches)
        assertTrue(search.isShowing)
        search.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_X))
        assertEquals(1, cleared)
        close(search)
        assertEquals(0, searches)
    }
    @Test fun menuIsAnAccessibleNativeButtonAndRemainsAvailableWithNativeTouchOrHiddenHud() {
        var menus=0;var pointers=0
        val view=GameTouchView(activity,{},{pointers+=it.size},{x,y->x to y},{menus++})
        activity.setContentView(view);layout(view,780,360)
        for(mode in listOf(TouchMode.NATIVE,TouchMode.VIRTUAL)) {
            view.configure(mode,GameTitle("demo","Demo"),com.xcloud.tclnative.touch.HudSettings(autoHide=com.xcloud.tclnative.touch.HudAutoHide.PHYSICAL));view.onWindowFocusChanged(true)
            if(mode==TouchMode.VIRTUAL) { view.physicalInput(com.xcloud.tclnative.webrtc.GamepadState(buttons=16));assertFalse(view.controlsVisible) }
            layout(view,780,360)
            val button=all(view).filterIsInstance<TextView>().single { it.contentDescription=="Atalhos da partida" }
            assertTrue(button.isShown);assertTrue(button.width>=48*activity.resources.displayMetrics.density)
            assertTrue(button.height>=48*activity.resources.displayMetrics.density)
            val now=android.os.SystemClock.uptimeMillis()
            for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) MotionEvent.obtain(now,now,action,
                button.left+button.width/2f,button.top+button.height/2f,0).let { assertTrue(view.dispatchTouchEvent(it));it.recycle() }
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(2,menus);assertEquals(0,pointers)
    }
    @Test fun phoneAndConsoleThemesHaveReachableCloseAndTouchTargets() {
        for((w,h) in listOf(780 to 360,360 to 780,1280 to 720)) for(theme in listOf(UiTheme.GREEN,UiTheme.XBOX_360,UiTheme.XBOX_SERIES)) {
            layout(activity.window.decorView,w,h);DashboardTheme.apply(activity,theme)
            val dialog=GameMenuPanel.show(activity,{},{},{},{},hudToggle={},audio={},nativeTouch={},xbox={})
            capture(dialog,"quick-${w}x${h}-${theme.name.lowercase()}")
            val close=all(dialog.panel).single { it.tag=="close-settings" }
            assertTrue(close.width>=48);assertTrue(close.height>=48)
            assertTrue(close.left>=0 && close.right<=dialog.panel.width)
            val buttons=all(dialog.body).filterIsInstance<TextView>().filter { it.isClickable }
            assertTrue(buttons.all { it.height>=48 })
            if(w==780) buttons.forEach { button ->
                // Compare hit bounds rather than TextView's internally scrolled text rectangle.
                val viewport=dialog.body.parent as ScrollView
                viewport.scrollTo(0,maxOf(0,button.bottom-viewport.height))
                val origin=IntArray(2);viewport.getLocationOnScreen(origin)
                val frame=android.graphics.Rect(origin[0],origin[1],origin[0]+viewport.width,origin[1]+viewport.height)
                button.getLocationOnScreen(origin)
                val target=android.graphics.Rect(origin[0],origin[1],origin[0]+button.width,origin[1]+button.height)
                assertTrue("$theme $w x $h: ${button.text}; viewport=$frame, target=$target",frame.contains(target))
            }
            close(dialog)
        }
    }
    @Test fun accountActionsCannotReplaceTheCatalogOrLogOutDuringAGame() {
        val panel=PlaybackSettingsPanel(activity,PlaybackSettingsStore(activity),{},{},{},{},allowAccountChanges=false)
        val labels=all(panel.showAccount().body).filterIsInstance<TextView>().filter { it.isClickable }.map { it.text.toString() }
        assertFalse(labels.any { it=="Trocar conta" || it=="Atualizar catálogo" })
    }
    @Test fun playStationQuickMenusKeepResumeCloseAndExplicitEndConfirmation() {
        for(theme in listOf(UiTheme.PS4,UiTheme.PS5,UiTheme.PS4_NIGHT,UiTheme.PS5_NIGHT)) {
            DashboardTheme.apply(activity,theme);var ends=0;var toggles=0
            fun menu()=GameMenuPanel.show(activity,{},{},{},{ends++},hudToggle={toggles++},audio={})
            val first=menu();capture(first,"${theme.name.lowercase()}-quick-menu")
            all(first.panel).filterIsInstance<TextView>().filter { it.isClickable && it.text.toString() in listOf("RETOMAR PARTIDA","ENCERRAR PARTIDA") }.forEach { action ->
                assertTrue("$theme action text is clipped",action.layout.getLineBottom(action.layout.lineCount-1)<=action.height-action.paddingTop-action.paddingBottom)
            }
            click(first,"Mostrar controle virtual");assertEquals(1,toggles);assertEquals(0,ends)
            close(menu());assertEquals(0,ends)
            click(menu(),"ENCERRAR PARTIDA");assertEquals(0,ends)
            close(latest());assertEquals(0,ends)
            click(menu(),"ENCERRAR PARTIDA");click(latest(),"ENCERRAR PARTIDA");assertEquals(1,ends)
        }
    }
}
