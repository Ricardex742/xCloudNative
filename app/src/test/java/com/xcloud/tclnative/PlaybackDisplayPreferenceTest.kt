package com.xcloud.tclnative

import android.app.Activity
import android.os.Build
import android.os.PowerManager
import android.content.res.Configuration
import android.view.Display
import android.view.View
import com.xcloud.tclnative.renderer.*
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.signaling.GameTitle
import com.xcloud.tclnative.ui.MainActivity
import com.xcloud.tclnative.ui.dashboard.ConsoleDialog
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PlaybackDisplayPreferenceTest {
    private val phone90 = OutputMode(1, 1080, 2340, 90f)
    private val phone60 = phone90.copy(id = 2, hz = 60f)
    private val phone120 = phone90.copy(id = 3, hz = 120f)

    @Test @Config(sdk = [29])
    fun androidThermalStatusOnlyPausesAnInstalledSessionAndClearsAfterCooling() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val power = shadowOf(activity.getSystemService(PowerManager::class.java))
        val renderer = AiPqSurfaceRenderer(activity)
        activity.setContentView(renderer)
        val mode = ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY
        renderer.setImageLab(ImageLabSettings(enabled = true, frameGeneration = mode))
        val scheduler = object : FramePacingScheduler {
            override fun nowNs() = 0L
            override fun post(task: Runnable, delayMs: Long) = task.run()
            override fun remove(task: Runnable) {}
            override fun close() {}
        }
        val sink = MotionFrameSink({}, { error("GPU should stay idle") }, scheduler,
            sourceFps = 60, initialTargetFps = 60)
        fun windowVisibility(value: Int) {
            // Legacy Robolectric leaves the Activity window GONE without a compositor.
            val info = ReflectionHelpers.getField<Any>(renderer, "mAttachInfo")
            ReflectionHelpers.setField(info, "mWindowVisibility", value)
            renderer.dispatchWindowVisibilityChanged(value)
        }
        try {
            power.setCurrentThermalStatus(PowerManager.THERMAL_STATUS_MODERATE)
            assertFalse(renderer.frameGenerationSummary().orEmpty().contains(FrameGenerationPhase.THERMAL.label))
            ReflectionHelpers.setField(renderer, "interpolationMode", mode)
            ReflectionHelpers.setField(renderer, "frameInterpolation", sink)
            windowVisibility(View.VISIBLE)
            assertEquals(FrameGenerationPhase.WAITING_DISPLAY, renderer.generationSample()?.phase)
            assertEquals(2, renderer.generationSample()?.thermalStatus)
            power.setCurrentThermalStatus(PowerManager.THERMAL_STATUS_SEVERE)
            windowVisibility(View.VISIBLE)
            assertEquals(FrameGenerationPhase.THERMAL, renderer.generationSample()?.phase)
            assertEquals(3, renderer.generationSample()?.thermalStatus)
            val lab = ImageLabSettings(enabled=true, frameGeneration=mode)
            renderer.setImageLab(lab.copy(generationThermalProtection=false))
            // The test window is limited to 60 Hz. Turning off the guard
            // clears the thermal pause without inventing a faster display.
            assertEquals(FrameGenerationPhase.WAITING_DISPLAY, renderer.generationSample()?.phase)
            assertEquals(3, renderer.generationSample()?.thermalStatus)
            renderer.setImageLab(lab)
            assertEquals(FrameGenerationPhase.THERMAL, renderer.generationSample()?.phase)
            power.setCurrentThermalStatus(PowerManager.THERMAL_STATUS_LIGHT)
            windowVisibility(View.VISIBLE)
            assertEquals(FrameGenerationPhase.WAITING_DISPLAY, renderer.generationSample()?.phase)
            assertTrue(sink.acceptingGeneration)
            renderer.setImageLab(ImageLabSettings(enabled = true,
                frameGeneration = ExperimentalFrameGeneration.AUTO_30_TO_60))
            assertTrue(renderer.frameGenerationSummary().orEmpty().contains(FrameGenerationPhase.NEXT_SESSION.label))
        } finally {
            power.setCurrentThermalStatus(PowerManager.THERMAL_STATUS_NONE)
            kotlinx.coroutines.runBlocking { renderer.release() }
            controller.pause().stop().destroy()
        }
    }

    @Test fun disablingTheThermalGuardOnlyRemovesEarlyIntervention() {
        for (mode in ExperimentalFrameGeneration.entries - ExperimentalFrameGeneration.OFF) {
            fun target(status: Int?, hz: Float=120f, ready: Boolean=true, power: Boolean=false) =
                GenerationTarget.select(mode,hz,ready,power,status,thermalProtection=false)
            for (status in PowerManager.THERMAL_STATUS_MODERATE..PowerManager.THERMAL_STATUS_SEVERE) {
                assertEquals(GenerationTarget(mode.targetFps(120f)), target(status))
                assertEquals(FrameGenerationPhase.POWER_SAVE, target(status,power=true).pause)
                assertEquals(FrameGenerationPhase.WAITING_DISPLAY, target(status,ready=false).pause)
                if (mode.detectsSource) assertNull(target(status,60f).pause)
                else if (mode.sourceFps==60) assertEquals(FrameGenerationPhase.WAITING_DISPLAY,target(status,60f).pause)
                if (mode==ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY) assertEquals(GenerationTarget(90),target(status,90f))
            }
            for (status in PowerManager.THERMAL_STATUS_CRITICAL..PowerManager.THERMAL_STATUS_SHUTDOWN) {
                assertEquals(GenerationTarget(mode.sourceFps,FrameGenerationPhase.THERMAL),target(status))
            }
            assertEquals(target(null),target(PowerManager.THERMAL_STATUS_NONE))
        }
    }

    @Test fun moderateThermalStatusOnlyReducesExtraFramesInDisplayLimitMode() {
        val auto = ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY
        val moderate = PowerManager.THERMAL_STATUS_MODERATE
        fun target(hz: Float, status: Int?) = GenerationTarget.select(auto, hz, true, false, status)
        assertEquals(GenerationTarget(75), target(90f, moderate))
        assertEquals(GenerationTarget(90), target(120f, moderate))
        assertEquals(GenerationTarget(90), target(144f, moderate))
        assertEquals(GenerationTarget(120), target(120f, null))
        assertEquals(GenerationTarget(120), target(120f, PowerManager.THERMAL_STATUS_LIGHT))
        assertEquals(FrameGenerationPhase.WAITING_DISPLAY, target(60f, moderate).pause)
        assertEquals(FrameGenerationPhase.POWER_SAVE, GenerationTarget.select(auto, 120f, true, true, moderate).pause)
        for (mode in ExperimentalFrameGeneration.entries - auto - ExperimentalFrameGeneration.OFF) {
            val target = GenerationTarget.select(mode, 120f, true, false, moderate)
            if (mode.detectsSource) assertEquals(GenerationTarget(90), target)
            else assertEquals(FrameGenerationPhase.THERMAL, target.pause)
        }
    }

    @Test fun synthesisUsesBothAppAndPanelLimitsWhileTheModeRequestIsPending() {
        val auto = ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY
        fun target(app: Float, panel: Float) = GenerationTarget.select(auto,
            GenerationTarget.effectiveHz(app, panel), true, false, null)
        assertEquals(FrameGenerationPhase.WAITING_DISPLAY, target(60f, 120f).pause)
        assertEquals(FrameGenerationPhase.WAITING_DISPLAY, target(90f, 60f).pause)
        assertEquals(FrameGenerationPhase.WAITING_DISPLAY, target(Float.NaN, 90f).pause)
        assertEquals(90, target(90f, 120f).fps)
        assertEquals(90, target(120f, 89.95f).fps)
        assertEquals(120, target(144f, 144f).fps)
        assertEquals(FrameGenerationPhase.WAITING_DISPLAY, GenerationTarget.select(
            ExperimentalFrameGeneration.TRIAL_60_TO_120, 90f, true, false, null).pause)
        assertEquals(FrameGenerationPhase.WAITING_DISPLAY, GenerationTarget.select(
            ExperimentalFrameGeneration.AUTO_30_TO_60, 50f, true, false, null).pause)
        assertEquals(60, GenerationTarget.select(
            ExperimentalFrameGeneration.AUTO_30_TO_60, 59.94f, true, false, null).fps)
    }

    @Test fun displayGenerationRequestsTheHighestUsefulRateAtTheCurrentResolution() {
        val auto = ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY
        val fixed = ExperimentalFrameGeneration.TRIAL_60_TO_120
        val modes = listOf(phone60, phone90, phone120.copy(id = 4, width = 720))
        assertEquals(phone90.id, DisplayModePolicy.playbackMode(phone60, modes, 60, false, auto))
        assertEquals(phone90.id, DisplayModePolicy.playbackMode(phone90, modes, 60, false, auto))
        assertEquals(phone120.id, DisplayModePolicy.playbackMode(phone60,
            modes + phone120 + phone120.copy(id = 5, hz = 144f), 60, false, auto))
        assertNull(DisplayModePolicy.playbackMode(phone60, modes + phone90.copy(hz = 80f), 60, false, auto))
        assertEquals(60, fixed.targetFps(90f))
        assertEquals(120, fixed.targetFps(119.88f))
        assertEquals(60, auto.targetFps(Float.NaN))
        assertEquals(60, auto.targetFps(59.94f))
        assertEquals(90, auto.targetFps(89.95f))
        assertEquals(120, auto.targetFps(144f))
    }

    @Test fun onlyAutomaticNativePlaybackRequestsHighRefresh() {
        val mode = ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY
        val settings = PlaybackSettings(imageLab = ImageLabSettings(enabled = true, frameGeneration = mode))
        assertEquals(mode, settings.highRefreshGeneration)
        assertEquals(mode, settings.copy(imageLab=settings.imageLab.copy(enabled=false)).highRefreshGeneration)
        listOf(settings.copy(tryDirectOutput = true).forSession(), settings.copy(presentationRate = PresentationRate.FPS_60),
            settings.copy(videoMode = VideoMode.COMPATIBILITY), settings.copy(imageComparison = ImageComparison.SPLIT),
            settings.copy(imageLab = settings.imageLab.copy(destination = com.xcloud.tclnative.settings.GenerationDestination.FPS_60))).forEach {
            assertEquals(ExperimentalFrameGeneration.OFF, it.highRefreshGeneration)
        }
    }

    @Test fun sixtyFpsChoosesSixtyInsteadOfNinetyWithoutChangingResolution() {
        val otherSize = OutputMode(4, 720, 1560, 60f)
        assertEquals(2, DisplayModePolicy.preferredCadence(phone90, listOf(otherSize, phone120, phone60), 60))
        assertNull(DisplayModePolicy.preferredCadence(phone90, listOf(otherSize), 60))
    }

    @Test fun matchingMultiplesAndFractionalRefreshRatesArePreserved() {
        for (hz in listOf(59.94f, 60f, 119.88f, 120f)) {
            val current = phone90.copy(hz = hz)
            assertEquals(current.id, DisplayModePolicy.preferredCadence(current, listOf(phone60), 60))
        }
        assertEquals(1, DisplayModePolicy.preferredCadence(phone90, listOf(phone60), 30))
    }

    @Test fun unsupportedOrInvalidCadencesDoNotInventAMode() {
        assertNull(DisplayModePolicy.preferredCadence(phone90, listOf(phone60.copy(hz = 48f)), 60))
        assertNull(DisplayModePolicy.preferredCadence(phone90, listOf(phone60.copy(hz = Float.NaN)), 60))
        assertNull(DisplayModePolicy.preferredCadence(phone90, listOf(phone60), 0))
    }

    @Test fun televisionModesRequireAConsistentAdvertisementAndAllowFractionalHdmiCadence() {
        val hd = OutputMode(1, 1920, 1080, 50f)
        val hd60 = hd.copy(id = 2, hz = 59.94f)
        val uhd = OutputMode(3, 3840, 2160, 59.94f)
        assertEquals(3, DisplayModePolicy.playbackMode(hd, listOf(hd, hd60, uhd), 60, tv4k = true))
        assertEquals(2, DisplayModePolicy.playbackMode(hd, listOf(hd, hd60, uhd), 60, tv4k = false))
        assertNull(DisplayModePolicy.playbackMode(hd, listOf(hd60, uhd), 60, tv4k = true))
        assertNull(DisplayModePolicy.playbackMode(hd, listOf(hd, hd60, uhd.copy(id = 2)), 60, tv4k = true))
        assertNull(DisplayModePolicy.playbackMode(hd, listOf(hd, uhd.copy(id = 0), uhd.copy(hz = Float.NaN)), 60, tv4k = true))
    }

    @Test fun disappearingOutputRetiresTheCurrentRequestAndAllowsASecondPlayback() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val window = controller.get().window
            val display = window.decorView.display
            val originalRate = display.mode.refreshRate
            window.attributes = window.attributes.apply { preferredDisplayModeId = 0; preferredRefreshRate = originalRate }
            val preference = PlaybackDisplayPreference(window)
            repeat(2) {
                val mode = OutputMode(42,display.mode.physicalWidth,display.mode.physicalHeight,59.94f)
                preference.request(mode)
                assertEquals(mode.id, window.attributes.preferredDisplayModeId)
                val diagnostics = preference.diagnostics(display)
                assertTrue(diagnostics,diagnostics.contains("DISPLAY_MODE/REQUESTED") && diagnostics.contains("matched=false"))
                preference.validate(null)
                assertEquals(0, window.attributes.preferredDisplayModeId)
                assertEquals(originalRate, window.attributes.preferredRefreshRate, 0f)
                assertTrue(preference.diagnostics(display).contains("DISPLAY_MODE/MODE_RETIRED"))
            }
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun replacementAndReleaseRestoreBothOriginalPreferencesAndKeepOtherWindowChanges() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val window = controller.get().window
            val original = window.decorView.display.mode
            window.attributes = window.attributes.apply { preferredDisplayModeId = original.modeId; preferredRefreshRate = original.refreshRate }
            val preference = PlaybackDisplayPreference(window)
            preference.request(2)
            assertEquals(2, window.attributes.preferredDisplayModeId)
            assertEquals(0f, window.attributes.preferredRefreshRate, 0f)
            preference.request(3)
            window.attributes = window.attributes.apply { screenBrightness = 0.4f }
            preference.restore()
            preference.restore()
            assertEquals(original.modeId, window.attributes.preferredDisplayModeId)
            assertEquals(original.refreshRate, window.attributes.preferredRefreshRate, 0f)
            assertEquals(0.4f, window.attributes.screenBrightness, 0f)
            preference.request(2)
            preference.request(null)
            assertEquals(original.modeId, window.attributes.preferredDisplayModeId)
            assertEquals(original.refreshRate, window.attributes.preferredRefreshRate, 0f)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun hdmiModeIdsThatAreReusedWithNewGeometryAreNotRestored() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val window = controller.get().window
            val display = window.decorView.display
            val previous = display.mode
            val playback = OutputMode(42, 1920, 1080, 59.94f)
            ShadowDisplayManager.setSupportedModes(display.displayId, previous, platformMode(playback))
            window.attributes = window.attributes.apply {
                preferredDisplayModeId = previous.modeId
                preferredRefreshRate = previous.refreshRate
            }
            val preference = PlaybackDisplayPreference(window)
            preference.request(playback)
            assertTrue(preference.validate(display))

            ShadowDisplayManager.setSupportedModes(display.displayId,
                platformMode(OutputMode(previous.modeId, 3840, 2160, 24f)),
                platformMode(playback.copy(width = 3840, height = 2160, hz = 30f)))
            assertFalse(preference.validate(display))
            assertEquals(0, window.attributes.preferredDisplayModeId)
            assertEquals(0f, window.attributes.preferredRefreshRate, 0f)
            assertTrue(preference.diagnostics(display).contains("DISPLAY_MODE/MODE_RETIRED"))
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(sdk = [24, 29, 34], qualifiers = "sw600dp-w1024dp-h768dp-land-mdpi")
    fun splitScreenUpdatesTheVideoWindowAndTheAlreadyOpenPlaybackPanel() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val display = activity.window.decorView.display
        val preferred = display.mode
        val settings = PlaybackSettings(matchDisplayMode = true)
        ReflectionHelpers.setField(activity, "playbackSettings", settings)
        ReflectionHelpers.setField(activity, "sessionSettings", settings)
        ReflectionHelpers.setField(activity, "activeGame", GameTitle("fixture", "Fixture"))
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "refreshPlayingDisplay")
        val dialog = ConsoleDialog(activity, "Fixture").apply { show() }
        fun enterWindowMode(enabled: Boolean) {
            shadowOf(activity).setInMultiWindowMode(enabled)
            if (Build.VERSION.SDK_INT >= 26) {
                activity.onMultiWindowModeChanged(enabled, Configuration(activity.resources.configuration))
            } else {
                @Suppress("DEPRECATION")
                activity.onMultiWindowModeChanged(enabled)
            }
        }
        try {
            assertEquals(preferred.modeId, activity.window.attributes.preferredDisplayModeId)
            assertEquals(preferred.modeId, dialog.window!!.attributes.preferredDisplayModeId)
            enterWindowMode(true)
            assertTrue(dialog.isShowing)
            assertEquals(0, activity.window.attributes.preferredDisplayModeId)
            assertEquals(0, dialog.window!!.attributes.preferredDisplayModeId)
            enterWindowMode(false)
            assertEquals(preferred.modeId, activity.window.attributes.preferredDisplayModeId)
            assertEquals(preferred.modeId, dialog.window!!.attributes.preferredDisplayModeId)
        } finally {
            dialog.dismiss()
            controller.pause().stop().destroy()
        }
    }

    private fun platformMode(mode: OutputMode): Display.Mode = ReflectionHelpers.callConstructor(Display.Mode::class.java,
        ClassParameter.from(Int::class.javaPrimitiveType, mode.id),
        ClassParameter.from(Int::class.javaPrimitiveType, mode.width),
        ClassParameter.from(Int::class.javaPrimitiveType, mode.height),
        ClassParameter.from(Float::class.javaPrimitiveType, mode.hz))
    @Test fun hdrCapabilitiesDescribeOnlyTheTypesAdvertisedByAndroid() {
        assertEquals("n/d", PlaybackDisplayPreference.hdrTypes(null))
        assertEquals("NONE", PlaybackDisplayPreference.hdrTypes(intArrayOf()))
        assertEquals("HDR10,DOLBY_VISION", PlaybackDisplayPreference.hdrTypes(intArrayOf(
            Display.HdrCapabilities.HDR_TYPE_HDR10, Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION,
            Display.HdrCapabilities.HDR_TYPE_HDR10)))
    }

    @Test fun diagnosticsDistinguishTheWindowRequestFromTheUnchangedPhysicalModeAndListAvailableModes() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val window=controller.get().window
            val display=window.decorView.display
            val actual=display.mode.modeId
            val preference=PlaybackDisplayPreference(window)
            preference.request(12345)
            val report=preference.diagnostics(display)
            assertTrue(report,report.contains("pedido: #12345 não anunciado"))
            assertTrue(report,report.contains("físico atual: #$actual "))
            assertTrue(report,report.contains("taxa informada ao app:"))
            assertTrue(report,report.contains("Modos anunciados: #$actual "))
            assertEquals(actual,display.mode.modeId)
            assertEquals("Modo de tela: n/d",preference.diagnostics(null))
        } finally { controller.pause().stop().destroy() }
    }
}
