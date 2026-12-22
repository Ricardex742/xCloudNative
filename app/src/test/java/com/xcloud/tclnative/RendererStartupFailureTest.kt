package com.xcloud.tclnative

import android.os.Looper
import android.content.pm.PackageManager
import android.hardware.input.InputManager
import android.util.SparseArray
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.xcloud.tclnative.auth.XCloudSession
import com.xcloud.tclnative.diagnostics.PlaybackOrigin
import com.xcloud.tclnative.signaling.RemoteConsole
import com.xcloud.tclnative.renderer.AiPqSurfaceRenderer
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.signaling.GameTitle
import com.xcloud.tclnative.signaling.XCloudSignalingClient
import com.xcloud.tclnative.ui.MainActivity
import com.xcloud.tclnative.ui.PlaybackCoordinator
import com.xcloud.tclnative.ui.dashboard.ConsoleDialog
import com.xcloud.tclnative.ui.dashboard.GameLoadingView
import com.xcloud.tclnative.webrtc.AndroidGamepadPolicy
import com.xcloud.tclnative.webrtc.ControllerRouter
import com.xcloud.tclnative.webrtc.GamepadState
import com.xcloud.tclnative.webrtc.StreamResolution
import com.xcloud.tclnative.webrtc.TransmissionRecoveryState
import com.xcloud.tclnative.webrtc.XCloudWebRtcClient
import kotlinx.coroutines.*
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowInputDevice
import org.robolectric.shadows.ShadowKeyEvent
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.TimeUnit

class RejectingRendererActivity: MainActivity() {
    val strengths = mutableListOf<Int>()
    val attempted=mutableListOf<FsrMode>()
    override fun prepareSessionRenderer(settings: PlaybackSettings): org.webrtc.EglBase {
        attempted+=settings.fsr
        strengths += settings.fsrSharpness
        throw IllegalStateException("synthetic renderer rejection")
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],qualifiers="w1280dp-h720dp-land-television-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class RendererStartupFailureTest {
    private fun all(view: View): List<View> = listOf(view)+if(view is ViewGroup)
        (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()
    private fun playback(activity: MainActivity) =
        ReflectionHelpers.getField<PlaybackCoordinator<XCloudWebRtcClient, XCloudSignalingClient>>(activity, "playback")
    private val launch = MainActivity::class.java.getDeclaredMethod("launchCloudGame", XCloudSignalingClient::class.java,
        GameTitle::class.java, TouchMode::class.java, Boolean::class.javaPrimitiveType).apply { isAccessible = true }

    @Test @Config(shadows=[SparseInputManagerShadow::class])
    fun tvShortcutKeepsRemoteUsableUntilGamepadInputEvenWithAnIdleJoystickDevice() = firstPad(true)

    @Test @Config(shadows=[SparseInputManagerShadow::class])
    fun directCatalogDoesNotReserveAnIdlePreferredJoystick() = firstPad(false)

    private fun firstPad(shortcut: Boolean) {
        val inputManager=ReflectionHelpers.callStaticMethod<InputManager>(InputManager::class.java,"getInstance")
        val previousDevices=ReflectionHelpers.getField<SparseArray<InputDevice>?>(inputManager,"mInputDevices")
        val remoteSource=InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_DPAD
        val gamepadSource=InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK
        fun device(id: Int, name: String, sources: Int) = ShadowInputDevice.makeInputDeviceNamed(name).also { device ->
            ReflectionHelpers.setField(device,"mId",id)
            ReflectionHelpers.setField(device,"mSources",sources)
            ReflectionHelpers.setField(device,"mMotionRanges",ArrayList<InputDevice.MotionRange>())
            if(sources==gamepadSource) listOf(MotionEvent.AXIS_X, MotionEvent.AXIS_Y).forEach { axis ->
                ReflectionHelpers.callInstanceMethod<Unit>(InputDevice::class.java,device,"addMotionRange",
                    ClassParameter.from(Int::class.javaPrimitiveType,axis),
                    ClassParameter.from(Int::class.javaPrimitiveType,InputDevice.SOURCE_JOYSTICK),
                    ClassParameter.from(Float::class.javaPrimitiveType,-1f),ClassParameter.from(Float::class.javaPrimitiveType,1f),
                    ClassParameter.from(Float::class.javaPrimitiveType,0f),ClassParameter.from(Float::class.javaPrimitiveType,0f),
                    ClassParameter.from(Float::class.javaPrimitiveType,0f))
            }
        }
        val installed=SparseArray<InputDevice>().apply {
            put(1,device(1,"Idle internal joystick fixture",gamepadSource))
            put(2,device(2,"TV remote fixture",remoteSource))
            put(8,device(8,"Gamepad fixture",gamepadSource))
        }
        ReflectionHelpers.setField(inputManager,"mInputDevices",installed)
        val c=Robolectric.buildActivity(RejectingRendererActivity::class.java).setup()
        val activity=c.get()
        shadowOf(activity.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK,true)
        val router=ReflectionHelpers.getField<ControllerRouter>(activity,"controllers")
        val route=MainActivity::class.java.getDeclaredMethod("controllerSlot",Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,Boolean::class.javaPrimitiveType,Boolean::class.javaPrimitiveType)
            .apply { isAccessible=true }
        fun key(id: Int, source: Int, code: Int) = KeyEvent(0,0,KeyEvent.ACTION_DOWN,code,0,0,id,0,0,source).also {
            Shadow.extract<ShadowKeyEvent>(it).setDevice(installed.get(id))
        }
        fun slot(event: KeyEvent, register: Boolean = true) =
            route.invoke(activity,event.deviceId,event.source,AndroidGamepadPolicy.confirmsGamepad(event),register)
        try {
            val signaling=XCloudSignalingClient(XCloudSession("test-token","https://example.test","demo"))
            if (!shortcut) {
                ReflectionHelpers.setField(activity,"playbackSettings",PlaybackSettings(tryDirectOutput = true))
                ReflectionHelpers.setField(activity,"preferredControllerId",1)
            }
            launch.invoke(activity,signaling,GameTitle("demo","Demo",posterUrl="",tileUrl=""),TouchMode.OFF,shortcut)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1,activity.attempted.size)
            assertNull(router.deviceFor(0))
            val down = key(2,remoteSource,KeyEvent.KEYCODE_DPAD_DOWN)
            assertEquals(0,slot(down))
            assertEquals(0,slot(key(1,gamepadSource,KeyEvent.KEYCODE_DPAD_DOWN)))
            assertEquals(0,slot(key(2,remoteSource,KeyEvent.KEYCODE_DPAD_CENTER)))
            assertNull(router.deviceFor(0))
            assertFalse(AndroidGamepadPolicy.confirmsJoystick(GamepadState(leftX=.02f)))
            assertTrue(AndroidGamepadPolicy.confirmsJoystick(GamepadState(leftX=.6f)))

            router.update(0,GamepadState(buttons=512))
            val gamepadButton=key(8,gamepadSource,KeyEvent.KEYCODE_BUTTON_A)
            slot(gamepadButton,register=false)
            assertNull(router.deviceFor(0))
            assertEquals(0,slot(gamepadButton))
            assertEquals(8,router.deviceFor(0))
            assertEquals(GamepadState(),router.physical(0))
            assertNull(slot(down))
            assertEquals(0,slot(key(8,InputDevice.SOURCE_DPAD,KeyEvent.KEYCODE_DPAD_LEFT)))
            ReflectionHelpers.setField(activity, "sessionSettings", PlaybackSettings(tryDirectOutput = true))
            val otherPad = key(1, gamepadSource, KeyEvent.KEYCODE_BUTTON_X)
            assertNull(slot(otherPad))
            assertEquals(8, router.deviceFor(0))
            installed.remove(8) // disconnect notification was lost
            assertNull(slot(down))
            assertNull(slot(otherPad, register = false))
            assertEquals(0, slot(otherPad))
            assertEquals(1, router.deviceFor(0))
            // Losing focus with the controller present never reassigns player one.
            ReflectionHelpers.setField(activity, "activityVisible", true)
            c.windowFocusChanged(true)
            ReflectionHelpers.callInstanceMethod<Unit>(activity,"reconcileDirectController")
            assertEquals(1,router.deviceFor(0))
            installed.remove(1)
            // On TV the menu dismissal and focus callbacks may arrive in either order.
            val menu = android.app.Dialog(activity).apply { show() }
            ReflectionHelpers.setField(activity,"gameMenuDialog",menu)
            ReflectionHelpers.callInstanceMethod<Unit>(activity,"reconcileDirectController")
            assertEquals(1,router.deviceFor(0))
            menu.dismiss()
            ReflectionHelpers.setField(activity,"gameMenuDialog",null)
            c.windowFocusChanged(true)
            ReflectionHelpers.callInstanceMethod<Unit>(activity,"reconcileDirectController")
            assertNull(router.deviceFor(0))
            assertEquals(0,slot(down))
        } finally {
            ReflectionHelpers.setField(inputManager,"mInputDevices",previousDevices)
            (ShadowDialog.getLatestDialog() as? ConsoleDialog)?.dismiss()
            c.pause().stop().destroy()
        }
    }

    @Test fun resumingWithNewResolutionRetriesOnlyTheExistingPlayback() {
        val lifecycle = Robolectric.buildActivity(RejectingRendererActivity::class.java).setup()
        val activity = lifecycle.get()
        val previous = PlaybackSettingsStore(activity).read()
        val recovery = TransmissionRecoveryState().apply {
            interrupted(epoch, java.io.IOException("synthetic transport loss"))
        }
        var reloads = 0
        val existing = playback(activity)
        val generation = existing.generation
        try {
            ReflectionHelpers.setField(activity, "sessionSaved", true)
            ReflectionHelpers.setField(activity, "activeGame", GameTitle("existing", "Existing"))
            ReflectionHelpers.setField(activity, "sessionSettings", PlaybackSettings(resolution = StreamResolution.HD_1080))
            ReflectionHelpers.setField(activity, "transmissionRecovery", recovery)
            ReflectionHelpers.setField(activity, "reloadTransmission", { _: Int? -> reloads++; Unit })
            PlaybackSettingsStore(activity).save(previous.copy(resolution = StreamResolution.HD_720,
                nativeUpscaling = false, fsr = FsrMode.FSR1))
            ReflectionHelpers.callInstanceMethod<Unit>(activity, "resumeSavedSession")
            assertFalse(ReflectionHelpers.getField<Boolean>(activity, "sessionSaved"))
            assertEquals(generation, existing.generation)
            assertEquals(1, reloads)
            assertEquals(StreamResolution.HD_720,
                ReflectionHelpers.getField<StreamResolution>(activity, "pendingResumeResolution"))
            val renderer = ReflectionHelpers.getField<AiPqSurfaceRenderer>(activity, "surfaceRenderer")
            assertFalse(renderer.nativeUpscaling)
        } finally {
            PlaybackSettingsStore(activity).save(previous)
            lifecycle.pause().stop().destroy()
        }
    }

    @Test fun cancellingAQueuedLaunchDoesNotBypassAnEarlierCleanup() {
        MockWebServer().use { server ->
            val controller = Robolectric.buildActivity(RejectingRendererActivity::class.java).setup()
            val activity = controller.get()
            val signaling = XCloudSignalingClient(XCloudSession("test-token", server.url("/").toString(), "demo"))
            val cleanup = CompletableDeferred<Unit>()
            val playback = playback(activity)
            playback.start(allocation = signaling, prepare = {}) {
                try { awaitCancellation() } finally { withContext(NonCancellable) { cleanup.await() } }
            }
            shadowOf(Looper.getMainLooper()).idle()
            val closing = checkNotNull(playback.job)
            try {
                launch.invoke(activity, signaling, GameTitle("second", "Second"), TouchMode.OFF, false)
                launch.invoke(activity, signaling, GameTitle("third", "Third"), TouchMode.OFF, false)
                val latest = checkNotNull(playback.job)
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue(closing.isCancelled)
                assertFalse(latest.isCompleted)
                assertTrue(activity.attempted.isEmpty())

                cleanup.complete(Unit)
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (!latest.isCompleted && System.nanoTime() < deadline) {
                    shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(5)
                }
                assertTrue(latest.isCompleted)
                assertEquals(1, activity.attempted.size)
            } finally {
                cleanup.complete(Unit)
                (ShadowDialog.getLatestDialog() as? ConsoleDialog)?.dismiss()
                controller.pause().stop().destroy()
            }
        }
    }

    @Test fun rendererReceivesRemoteGameAndCloudDefaultsOnConsecutiveLaunches() {
        val server = MockWebServer().apply { start() }
        val controller = Robolectric.buildActivity(RejectingRendererActivity::class.java).setup()
        val activity = controller.get()
        val session = XCloudSession("test-token", server.url("/").toString(), "demo")
        val signaling = XCloudSignalingClient(session)
        val cloud = PlaybackSettingsStore(activity)
        val remote = RemoteImageSettings(activity, cloud)
        val game = GameImageSettings(activity, session.libraryAccountId, "demo", cloud)
        val console = RemoteConsole.parse("""{"results":[{"serverId":"console","powerState":"On"}]}""").single()
        val launchSession = MainActivity::class.java.getDeclaredMethod("launchPlayback",
            XCloudSignalingClient::class.java, GameTitle::class.java, PlaybackOrigin::class.java, TouchMode::class.java,
            RemoteConsole::class.java, RemotePlayProfileStore::class.java).apply { isAccessible = true }
        fun attempt(id: String, target: RemoteConsole? = null) {
            (ShadowDialog.getLatestDialog() as? ConsoleDialog)?.dismiss()
            val origin = if (target == null) PlaybackOrigin.CATALOG else PlaybackOrigin.REMOTE_PLAY
            ReflectionHelpers.setField(activity, "currentSession", session)
            launchSession.invoke(activity, signaling, GameTitle(id, id), origin, TouchMode.OFF, target, null)
            // The launch plan is resolved. Do not start a catalog refresh after the injected failure.
            ReflectionHelpers.setField(activity, "currentSession", null)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            do {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            } while (playback(activity).job?.isCompleted == false && System.nanoTime() < deadline)
            assertTrue(playback(activity).job?.isCompleted == true)
        }
        try {
            cloud.save(PlaybackSettings(fsr = FsrMode.FSR1))
            ReflectionHelpers.setField(activity, "playbackSettings", cloud.read())
            game.useGame(true)
            game.update(game.read(), game.read().copy(fsr = FsrMode.FSR1, fsrSharpness = 25))
            remote.update(remote.read(), remote.read().copy(fsr = FsrMode.FSR1, fsrSharpness = 75))
            attempt("remote-play", console)
            attempt("demo")
            attempt("other")
            attempt("remote-play", console)
            assertEquals(List(4) { FsrMode.FSR1 }, activity.attempted)
            assertEquals(listOf(75, 25, 50, 75), activity.strengths)
            assertEquals(0, server.requestCount)
        } finally {
            (ShadowDialog.getLatestDialog() as? ConsoleDialog)?.dismiss()
            controller.pause().stop().destroy()
            server.shutdown()
        }
    }

    @Test fun changingUpscalerAcrossAttemptsNeverLeavesLoadingOpenWhenRendererPreparationThrows() {
        val server=MockWebServer();server.start()
        val controller=Robolectric.buildActivity(RejectingRendererActivity::class.java).setup()
        val activity=controller.get()
        val signaling=XCloudSignalingClient(XCloudSession("test-token",server.url("/").toString(),"demo"))
        val game=GameTitle("demo-title","Demo game",posterUrl="",tileUrl="")
        try {
            for(mode in FsrMode.entries) {
                (ShadowDialog.getLatestDialog() as? ConsoleDialog)?.dismiss()
                ReflectionHelpers.setField(activity,"playbackSettings",PlaybackSettings(fsr=mode,touchMode=TouchMode.OFF))
                launch.invoke(activity,signaling,game,TouchMode.OFF,false)
                val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
                do {
                    shadowOf(Looper.getMainLooper()).idle();Thread.sleep(5)
                    val job=playback(activity).job
                } while(job?.isCompleted==false && System.nanoTime()<deadline)
                val job=playback(activity).job
                assertTrue("Renderer preparation must finish via the session error path",job?.isCompleted==true)
                val queue=ReflectionHelpers.getField<GameLoadingView>(activity,"queuePanel")
                assertEquals(View.GONE,queue.visibility)
                val dialog=ShadowDialog.getLatestDialog() as ConsoleDialog
                val text=all(dialog.panel).filterIsInstance<TextView>().joinToString("\n") { it.text }
                assertTrue(text,text.contains("RENDERER/RENDERER"))
                assertTrue(text,text.contains("Nenhuma etapa concluída"))
                assertTrue(text,text.contains("Catálogo"))
                val buttons = all(dialog.panel).filterIsInstance<TextView>()
                buttons.single { it.text.toString().equals("Copiar diagnóstico", ignoreCase = true) }.performClick()
                val clip = activity.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!
                val payload = clip.getItemAt(0).text.toString()
                assertTrue(payload.contains("RENDERER"))
                assertFalse(payload.contains("synthetic renderer rejection"))
                assertFalse(payload.contains("test-token"))
                val saved=com.xcloud.tclnative.diagnostics.StartupDiagnosticsStore(activity).read()!!
                assertEquals(game.name,saved.game)
                assertTrue(saved.text,saved.text.contains("STARTUP/NO_VIDEO"))
                assertTrue(saved.text,saved.text.contains("failure=RENDERER/"))
                assertTrue(saved.text,saved.text.contains("REQUESTED_PROFILE/"))
                assertFalse(saved.text.contains("test-token"))
                val timeline = checkNotNull(saved.timeline)
                assertEquals(com.xcloud.tclnative.diagnostics.PlaybackOrigin.CATALOG, timeline.origin)
                assertTrue(timeline.transports.single().stages.isEmpty())
                assertNull(ReflectionHelpers.getField<AiPqSurfaceRenderer>(activity,"surfaceRenderer")
                    .let { ReflectionHelpers.getField<Any?>(it,"renderer") })
            }
            assertEquals(FsrMode.entries.toList(),activity.attempted)
            assertEquals(0,server.requestCount)
        } finally {
            (ShadowDialog.getLatestDialog() as? ConsoleDialog)?.dismiss()
            controller.pause().stop().destroy();server.shutdown()
        }
    }
}
