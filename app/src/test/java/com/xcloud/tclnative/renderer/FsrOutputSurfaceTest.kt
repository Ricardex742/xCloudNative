package com.xcloud.tclnative.renderer

import android.app.Activity
import android.graphics.SurfaceTexture
import android.view.SurfaceHolder
import android.view.Surface
import android.view.SurfaceView
import android.view.View
import com.xcloud.tclnative.settings.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import com.xcloud.tclnative.webrtc.StreamMetrics
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSurfaceView
import org.robolectric.Shadows.shadowOf
import org.webrtc.SurfaceEglRenderer
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Implementation

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],shadows=[RecordingSurfaceShadow::class])
class FsrOutputSurfaceTest {
    @Test fun tvRendererScalingCanStillReduceOnlyTheVideoSurface() = checkProfiles(false)
    @Test fun nativeTvRetainsFullHdAndManualSharpnessAcrossSlowWindows() = checkProfiles(true)

    private fun checkProfiles(native: Boolean) {
        val c = Robolectric.buildActivity(Activity::class.java).setup()
        val owner = AiPqSurfaceRenderer(c.get(), DevicePlatform(true,false,false))
        val drawer = AspectVideoDrawer(false)
        val view = OutputSurfaceViewRenderer(c.get())
        owner.layout(0,0,1920,1080)
        ReflectionHelpers.setField(owner,"aspectDrawer",drawer)
        ReflectionHelpers.setField(owner,"renderer",view)
        owner.nativeUpscaling = native
        val draws = ReflectionHelpers.getField<AtomicLong>(owner,"allDraws")
        val submitted = ReflectionHelpers.getField<AtomicLong>(owner,"eglSubmissions")
        val source = StreamMetrics(receivedVideoBytes=500000,packetLossPercent=0.0,intervalSeconds=1.0,
            receivedFrames=60,decodedFrames=43)
        fun apply(value: PlaybackSettings) {
            val image = ImageProfiles.forRendering(value)
            owner.setImageAdjustments(image.sharpness,image.saturation,image.brightness,image.contrast)
            owner.setImageTreatment(image.imageTreatment)
            owner.setImageLab(image.imageLab)
            owner.setFsr(image.fsr,image.fsrSharpness,image.fsrOutput)
        }
        fun sample(rate: Long, count: Int) = repeat(count) {
            draws.addAndGet(rate)
            submitted.addAndGet(rate)
            owner.observeFsrPerformance(android.os.SystemClock.elapsedRealtime(),source,true)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        }
        try {
            val dimensions = owner.displayDimensions()
            for (profile in ImageProfile.entries.filter { it.adjustable }) {
                val selected = ImageProfiles.apply(PlaybackSettings(), profile)
                val intensity = if (native) 100 else 1
                val adjusted = ImageProfiles.withIntensity(selected,intensity)
                apply(if (native) adjusted.copy(imageTreatment=adjusted.imageTreatment.copy(simpleSharpness=100)) else adjusted)
                sample(43,if (native) 22 else 5)
                sample(60,3)
                val filter = checkNotNull(owner.imageFilterSample)
                assertEquals(profile, filter.profile)
                assertEquals(intensity,filter.intensity)
                assertEquals(native,filter.fixed1080p)
                assertEquals(!native,filter.reduced)
                if (native) assertEquals(100,filter.simpleSharpness)
                assertEquals(if (native) 1920 else 1600,filter.width)
                assertEquals(if (native) 1080 else 900,filter.height)
                assertEquals(dimensions,owner.displayDimensions())
                assertEquals(.25f to .5f,owner.touchCoordinates(480f,540f))
                apply(ImageProfiles.withIntensity(selected,0))
                sample(43,7)
                assertFalse(checkNotNull(owner.imageFilterSample).reduced)
                assertEquals(1080,checkNotNull(owner.imageFilterSample).height)
            }
            apply(PlaybackSettings(imageTreatment=ImageTreatmentSettings(simpleSharpness=80)))
            sample(43,6)
            assertEquals(80,owner.imageFilterSample?.simpleSharpness)
            assertEquals(if (native) 1080 else 900,owner.imageFilterSample?.height)
            apply(PlaybackSettings(imageTreatment=ImageTreatmentSettings(autoProtect=false,simpleSharpness=80)))
            sample(43,10)
            assertEquals(1080,owner.imageFilterSample?.height)
            if (native) {
                owner.layout(0,0,3840,2160)
                sample(60,2)
                assertTrue(checkNotNull(owner.imageFilterSample).fixed1080p)
                assertEquals(1920,owner.imageFilterSample?.width)
                owner.setFsr(true,80,FsrOutput.QHD_1440)
                sample(60,1)
                assertFalse(checkNotNull(owner.imageFilterSample).fixed1080p)
                owner.setFsr(true,80,FsrOutput.AUTO)
                sample(60,1)
                assertTrue(checkNotNull(owner.imageFilterSample).fixed1080p)
                ReflectionHelpers.callInstanceMethod<Unit>(owner,"handleOutputBufferFailure",
                    ReflectionHelpers.ClassParameter.from(String::class.java,"rejected"))
                sample(60,1)
                assertFalse(checkNotNull(owner.imageFilterSample).fixed1080p)
                assertTrue(drawer.fsrEnabled)
            }
        } finally {
            runBlocking { owner.release() }
            c.pause().stop().destroy()
        }
    }

    @Test fun waitingForHigherRefreshNeverShrinksFullHdAndRetainsAutomaticSharpness() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val owner = AiPqSurfaceRenderer(activity.get(), DevicePlatform(true,false,false))
        val drawer = AspectVideoDrawer(false)
        val submitted = ReflectionHelpers.getField<AtomicLong>(owner, "eglSubmissions")
        val source = StreamMetrics(receivedVideoBytes=500000, packetLossPercent=0.0, intervalSeconds=1.0,
            receivedFrames=36, decodedFrames=36, droppedFrames=24, decodeMs=9.0, jitterMs=2.0)
        try {
            owner.layout(0,0,1920,1080)
            ReflectionHelpers.setField(owner, "renderer", OutputSurfaceViewRenderer(activity.get()))
            ReflectionHelpers.setField(owner, "aspectDrawer", drawer)
            val scheduler = object : FramePacingScheduler {
                override fun nowNs() = 0L
                override fun post(task: Runnable, delayMs: Long) = task.run()
                override fun remove(task: Runnable) {}
                override fun close() {}
            }
            val sink = MotionFrameSink({}, { error("60 Hz requires no generation") }, scheduler,
                sourceFps = 60, initialTargetFps = 60)
            ReflectionHelpers.setField(owner, "frameInterpolation", sink)
            ReflectionHelpers.setField(owner, "interpolationMode", ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY)
            ReflectionHelpers.setField(owner, "interpolationSession", true)
            owner.nativeUpscaling = true
            for (profile in listOf(ImageProfile.HDR, ImageProfile.CINEMA_BRIGHT, ImageProfile.CINEMA_DARK)) {
                val value = ImageProfiles.withIntensity(ImageProfiles.apply(PlaybackSettings(), profile), 100)
                owner.setAutomaticFilters(value)
                owner.setImageTreatment(value.imageTreatment)
                repeat(26) {
                    ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
                    submitted.addAndGet(36)
                    owner.observeFsrPerformance(android.os.SystemClock.elapsedRealtime(),source,true)
                    val filter = checkNotNull(owner.imageFilterSample)
                    assertTrue(filter.fixed1080p)
                    assertFalse(filter.reduced)
                    assertEquals(1080, filter.height)
                    assertEquals(100, filter.intensity)
                    assertTrue(drawer.sharpness > 0)
                }
                assertTrue(drawer.economyFinish)
                assertEquals(0, drawer.automaticFilter)
            }
        } finally {
            runBlocking { owner.release() }
            activity.pause().stop().destroy()
        }
    }

    @Test fun sustainedLocalDeficitPausesExtrasButKeepsFullHdAndManualStrength() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val owner = AiPqSurfaceRenderer(activity.get(),DevicePlatform(true,false,false))
        val drawer = AspectVideoDrawer(false)
        val input = StreamMetrics(receivedVideoBytes=500000,packetLossPercent=0.0,intervalSeconds=1.0,
            receivedFrames=60,decodedFrames=60,decodeMs=7.0,jitterMs=1.0)
        val submitted = ReflectionHelpers.getField<AtomicLong>(owner,"eglSubmissions")
        fun sample(rate: Long, metrics: StreamMetrics = input) {
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            submitted.addAndGet(rate)
            owner.observeFsrPerformance(android.os.SystemClock.elapsedRealtime(),metrics,true)
        }
        try {
            owner.layout(0,0,1920,1080)
            ReflectionHelpers.setField(owner,"renderer",OutputSurfaceViewRenderer(activity.get()))
            ReflectionHelpers.setField(owner,"aspectDrawer",drawer)
            ReflectionHelpers.setField(owner,"devicePolicy",DevicePerformancePolicy(false))
            owner.nativeUpscaling=true
            val preset = ImageProfiles.apply(PlaybackSettings(),ImageProfile.CINEMA_DARK)
            val full = preset.copy(imageTreatment=preset.imageTreatment.copy(simpleSharpness=100,toneIntensity=100))
            owner.setAutomaticFilters(full)
            owner.setImageTreatment(full.imageTreatment)
            repeat(7) { sample(37,input.copy(receivedFrames=37,decodedFrames=37)) }
            repeat(6) { sample(36,input.copy(packetLossPercent=4.0)) }
            sample(38)
            sample(36)
            assertTrue(drawer.automaticFilter>0)
            assertFalse(drawer.economyFinish)
            repeat(4) { sample(if (it%2==0) 34 else 39) }
            assertEquals(0,drawer.automaticFilter)
            assertTrue(drawer.economyFinish)
            assertEquals(100,drawer.treatment.simpleSharpness)
            assertEquals(100,drawer.treatment.toneIntensity)
            assertTrue(checkNotNull(owner.imageFilterSample).fixed1080p)
            repeat(12) { sample(60) }
            assertFalse(drawer.temporalUpscale)
            assertFalse(drawer.toneDetail)
            owner.setImageTreatment(preset.imageTreatment.copy(autoProtect=false))
            owner.setAutomaticFilters(preset)
            repeat(8) { sample(35) }
            assertTrue(drawer.automaticFilter>0)
            assertTrue(drawer.sharpness>0)
            assertFalse(drawer.economyFinish)
        } finally {
            runBlocking { owner.release() }
            activity.pause().stop().destroy()
        }
    }

    @Test fun toneSelectionReachesTheNativeDrawerAndReportsTheActualComparison() {
        val c = Robolectric.buildActivity(Activity::class.java).setup()
        val owner = AiPqSurfaceRenderer(c.get())
        val drawer = AspectVideoDrawer(false)
        ReflectionHelpers.setField(owner, "aspectDrawer", drawer)
        try {
            for (tone in SdrTone.entries.filter { it != SdrTone.OFF }) {
                owner.setImageTreatment(ImageTreatmentSettings(tone=tone, toneIntensity=50))
                assertEquals(tone, drawer.treatment.tone)
                assertEquals(50, drawer.treatment.toneIntensity)
                assertTrue(owner.liveImageStatus().contains(ImageProfiles.toneProfile(tone).label))
                assertTrue(owner.diagnostics().contains("sdr_tone=${tone}/50%"))
                owner.setImageComparison(ImageComparison.ORIGINAL)
                assertFalse(owner.liveImageStatus().contains(ImageProfiles.toneProfile(tone).label))
                assertFalse(owner.diagnostics().contains("SDR_TONE/detail"))
                owner.setImageComparison(ImageComparison.SPLIT)
                assertEquals(ImageComparison.SPLIT.ordinal, drawer.globalImageComparison)
                assertTrue(owner.diagnostics().contains("SDR_TONE/detail"))
                owner.setImageComparison(ImageComparison.PROCESSED)
            }
        } finally {
            runBlocking { owner.release() }
            c.pause().stop().destroy()
        }
    }

    @Test fun automaticResolveProtectsFullStrengthCinemaAndBacksOffBeforeTheGrade() {
        val activity=Robolectric.buildActivity(Activity::class.java).setup()
        val owner=AiPqSurfaceRenderer(activity.get(),DevicePlatform(false,false,false))
        val drawer=AspectVideoDrawer(false)
        val draws=ReflectionHelpers.getField<AtomicLong>(owner,"allDraws")
        val submits=ReflectionHelpers.getField<AtomicLong>(owner,"eglSubmissions")
        val good=StreamMetrics(receivedVideoBytes=500000,packetLossPercent=0.0,intervalSeconds=1.0,
            receivedFrames=60,decodedFrames=60,decodeMs=7.0)
        fun sample(n:Int,rate:Long)=repeat(n) {
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            val now=android.os.SystemClock.elapsedRealtime()
            ReflectionHelpers.setField(owner,"lastToneMemoryCheck",now)
            ReflectionHelpers.setField(owner,"toneCapacity",ToneLabController.Capacity(512,true))
            draws.addAndGet(rate)
            submits.addAndGet(rate)
            owner.observeFsrPerformance(now,good,true)
        }
        try {
            owner.layout(0,0,1920,1080)
            ReflectionHelpers.setField(owner,"aspectDrawer",drawer)
            ReflectionHelpers.setField(owner,"renderer",OutputSurfaceViewRenderer(activity.get()))
            ReflectionHelpers.setField(owner,"devicePolicy",DevicePerformancePolicy(false))
            owner.setImageTreatment(ImageTreatmentSettings(tone=SdrTone.CINEMA_BRIGHT,
                toneIntensity=100,simpleSharpness=100))
            sample(17,60)
            assertFalse(drawer.temporalUpscale)
            sample(10,60)
            assertTrue(drawer.temporalUpscale)
            sample(2,40)
            assertFalse(drawer.temporalUpscale)
            assertEquals(100,drawer.treatment.toneIntensity)
            assertEquals(100,drawer.treatment.simpleSharpness)
            assertTrue(drawer.imageLab.hasImageEffects)
            sample(15,60)
            assertFalse(drawer.temporalUpscale)
        } finally {
            runBlocking { owner.release() }
            activity.pause().stop().destroy()
        }
    }

    @Test fun automaticLabChangesTheNativeDrawerAndRestoresSavedOptions() {
        val c = Robolectric.buildActivity(Activity::class.java).setup()
        val owner = AiPqSurfaceRenderer(c.get())
        val drawer = AspectVideoDrawer(false)
        val saved = ImageLabSettings(enabled=true, restoration=75, protection=HudProtection.CORNERS)
        ReflectionHelpers.setField(owner, "aspectDrawer", drawer)
        ReflectionHelpers.setField(owner, "devicePolicy", DevicePerformancePolicy(false))
        val source = StreamMetrics(receivedVideoBytes=500000,packetLossPercent=0.0,intervalSeconds=1.0,receivedFrames=30)
        val submissions = ReflectionHelpers.getField<AtomicLong>(owner,"eglSubmissions")
        val draws = ReflectionHelpers.getField<AtomicLong>(owner,"allDraws")
        fun sample(count: Int, frames: Long) {
            repeat(count) {
                val now = android.os.SystemClock.elapsedRealtime()
                ReflectionHelpers.setField(owner,"lastToneMemoryCheck",now)
                ReflectionHelpers.setField(owner,"toneCapacity",ToneLabController.Capacity(512,true))
                draws.addAndGet(frames)
                submissions.addAndGet(frames)
                owner.observeFsrPerformance(now,source,true)
                ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            }
        }
        try {
            owner.layout(0,0,1920,1080)
            owner.setImageLab(saved)
            owner.setImageTreatment(ImageTreatmentSettings(tone=SdrTone.HDR))
            assertEquals(0,drawer.imageLabLevel)
            assertFalse(drawer.toneDetail)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            sample(17,30)
            assertEquals(1,drawer.imageLabLevel)
            assertTrue(drawer.toneDetail)
            assertEquals(27,drawer.imageLab.restoration)
            assertEquals(HudProtection.AUTO,drawer.imageLab.protection)
            assertTrue(owner.diagnostics().contains("SDR_LAB/AUTO tier=RESTORE"))
            owner.setImageLab(saved.copy(comparison=ImageComparison.ORIGINAL))
            owner.setImageComparison(ImageComparison.ORIGINAL)
            assertFalse(owner.diagnostics().contains("SDR_LAB/AUTO"))
            owner.setImageLab(saved)
            owner.setImageComparison(ImageComparison.PROCESSED)
            assertEquals(27,drawer.imageLab.restoration)
            sample(5,21)
            assertEquals(0,drawer.imageLabLevel)
            assertTrue(drawer.toneDetail)
            owner.setImageLab(saved.copy(autoToneLab=false))
            assertEquals(75,drawer.imageLab.restoration)
            assertEquals(HudProtection.CORNERS,drawer.imageLab.protection)
            assertFalse(owner.diagnostics().contains("SDR_LAB/AUTO"))
            owner.setImageLab(saved)
            owner.setImageTreatment(ImageTreatmentSettings(tone=SdrTone.HDR,toneIntensity=0))
            assertEquals(saved,drawer.imageLab)
        } finally {
            runBlocking { owner.release() }
            c.pause().stop().destroy()
        }
    }

    @Test fun retiredSurfaceBlocksFramesAndDefersTheReplacementUntilEglAcknowledges() {
        val view = SurfaceView(org.robolectric.RuntimeEnvironment.getApplication())
        val texture = SurfaceTexture(0)
        val surface = object : Surface(texture) { override fun isValid() = true }
        lateinit var lifecycle: SurfaceHolder.Callback
        val original = object : SurfaceHolder by view.holder {
            override fun addCallback(callback: SurfaceHolder.Callback) { lifecycle = callback }
            override fun getSurface() = surface
        }
        val work = mutableListOf<Runnable>()
        var delayed = 0
        var attachments = 0
        lateinit var acknowledge: Runnable
        val egl = object : SurfaceEglRenderer("test") {
            override fun surfaceCreated(holder: SurfaceHolder) { attachments++ }
            override fun releaseEglSurface(completion: Runnable) { acknowledge = completion }
        }
        val holder = OutputSurfaceHolder(original, releaseDelayed = { delayed++ }, destroyWaitMs = 0,
            releaseOnWorker = { work += it }) { fail("Unexpected buffer failure") }
        try {
            holder.addCallback(egl)
            lifecycle.surfaceCreated(original)
            assertTrue(holder.acceptsFrames)
            lifecycle.surfaceDestroyed(original)
            lifecycle.surfaceCreated(original)
            assertEquals(1, delayed)
            assertEquals(1, attachments)
            assertFalse(holder.acceptsFrames)
            work.single().run()
            acknowledge.run()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(2, attachments)
            assertTrue(holder.acceptsFrames)
        } finally {
            surface.release()
            texture.release()
        }
    }

    @Test fun pinnedWebRtcRegistersTheEglSurfaceCallbackBeforeTheViewIsAttached() {
        val view = OutputSurfaceViewRenderer(org.robolectric.RuntimeEnvironment.getApplication())
        var submitted = false
        view.addFrameSubmissionListener { submitted = true }
        view.onFirstFrameRendered()
        assertFalse(submitted)
    }

    @Test fun endingANativeSessionRetiresItsSurfaceBeforeChoosingAnotherUpscaler() = runBlocking {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        val owner=AiPqSurfaceRenderer(controller.get());controller.get().setContentView(owner)
        val uiThread = Thread.currentThread()
        val surface=object: OutputSurfaceViewRenderer(controller.get()) {
            var releases=0
            override fun release() {
                assertNotSame(uiThread, Thread.currentThread())
                assertNull(parent)
                releases++
            }
        }
        owner.addView(surface)
        ReflectionHelpers.setField(owner,"renderer",surface)
        assertEquals(false,ReflectionHelpers.getField<Boolean>(owner,"fsrRequested"))
        try {
            owner.clearSession()
            assertEquals(1,surface.releases);assertNull(surface.parent)
            assertNull(ReflectionHelpers.getField<OutputSurfaceViewRenderer?>(owner,"renderer"))
            for(mode in FsrMode.entries) for(output in FsrOutput.entries) owner.setFsr(mode,50,output)
            assertEquals(1,surface.releases)
            assertNull(ReflectionHelpers.getField<OutputSurfaceViewRenderer?>(owner,"renderer"))
            owner.clearSession();assertEquals(1,surface.releases)
        } finally { owner.release();controller.pause().stop().destroy() }
        Unit
    }
    @Test fun actualWebRtcLayoutAndFrameCallbacksRetain4kBufferInside1080UiAndRestoreNativeScaling() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        val view=OutputSurfaceViewRenderer(controller.get())
        fun requested(): VideoViewport?=Shadow.extract<RecordingSurfaceShadow>(view).lastSize
        view.setOutputBuffer(VideoViewport(3840,2160))
        view.setEnableHardwareScaler(false)
        view.measure(View.MeasureSpec.makeMeasureSpec(1920,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(1080,View.MeasureSpec.EXACTLY))
        view.layout(0,0,1920,1080)
        view.onFrameResolutionChanged(1920,1080,0)
        assertEquals(1920,view.width);assertEquals(1080,view.height)
        assertEquals(VideoViewport(3840,2160),requested())
        view.onFrameResolutionChanged(1280,720,0)
        view.surfaceCreated(view.holder)
        assertEquals(VideoViewport(3840,2160),requested())
        view.setOutputBuffer(null);view.setEnableHardwareScaler(true)
        assertEquals(VideoViewport(1280,720),requested())
        view.setEnableHardwareScaler(false)
        assertNull(requested())
        controller.pause().stop().destroy()
    }

    @Test @Config(sdk=[28,34])
    fun returningFromPictureInPictureResizesTheVideoInTheFirstFullScreenLayout() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val owner = AiPqSurfaceRenderer(activity.get())
        val video = OutputSurfaceViewRenderer(activity.get())
        owner.addView(video, android.widget.FrameLayout.LayoutParams(572, 264, android.view.Gravity.CENTER))
        ReflectionHelpers.setField(owner, "renderer", video)
        fun layout(width: Int, height: Int) {
            owner.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            owner.layout(0, 0, width, height)
        }
        try {
            for (aspect in listOf(VideoAspect.STRETCH, VideoAspect.ORIGINAL)) {
                owner.aspect = aspect
                layout(572, 264)
                layout(572, 264)

                // The window expands while the decoded video keeps its original dimensions.
                layout(2048, 944)

                val expected = VideoScalingPolicy.viewport(2048, 944, 1920, 1080, aspect)
                assertEquals(expected.width, video.width)
                assertEquals(expected.height, video.height)
                assertEquals((2048 - expected.width) / 2, video.left)
                assertEquals((944 - expected.height) / 2, video.top)
            }
        } finally {
            activity.pause().stop().destroy()
        }
    }
    private class Holder(base: SurfaceHolder): SurfaceHolder by base {
        val sizes=mutableListOf<VideoViewport>();var layouts=0;var rejects=false
        override fun setFixedSize(w: Int,h: Int) { if(rejects) throw IllegalArgumentException("driver body");sizes.add(VideoViewport(w,h)) }
        override fun setSizeFromLayout() { layouts++ }
    }
    @Test fun holderDoesNotReallocateOnEveryFrameAndReturnsToLayoutAfterFailure() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        val raw=Holder(SurfaceView(controller.get()).holder);var failed=0
        val holder=OutputSurfaceHolder(raw) { failed++ }
        holder.setOutput(VideoViewport(2560,1440))
        repeat(20) { holder.setSizeFromLayout();holder.setFixedSize(1920,1080) }
        assertEquals(listOf(VideoViewport(2560,1440)),raw.sizes);assertEquals(0,raw.layouts)
        raw.rejects=true
        holder.setOutput(VideoViewport(3840,2160))
        assertEquals(1,failed);assertEquals(1,raw.layouts)
        repeat(20) { holder.setSizeFromLayout() }
        assertEquals(1,raw.layouts)
        holder.setOutput(null)
        assertEquals(1,raw.layouts)
        controller.pause().stop().destroy()
    }
    @Test fun outputPreferencePersistsAndUnknownOrMissingValuesUseAutomaticWithoutEnablingFsr() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup();val context=controller.get()
        val prefs=context.getSharedPreferences("stream_preferences",0);prefs.edit().clear().commit()
        val store=PlaybackSettingsStore(context)
        assertEquals(FsrOutput.AUTO,store.read().fsrOutput)
        FsrOutput.entries.forEach { output ->
            store.save(PlaybackSettings(fsrOutput=output))
            assertEquals(output,PlaybackSettingsStore(context).read().fsrOutput);assertEquals(FsrMode.OFF,store.read().fsr)
        }
        prefs.edit().putString("fsr_output","future-option").commit()
        assertEquals(FsrOutput.AUTO,PlaybackSettingsStore(context).read().fsrOutput)
        controller.pause().stop().destroy()
    }
    @Test @Config(qualifiers="w3840dp-h2160dp-land-mdpi")
    fun slowFsrProtectionProgressivelyRestoresTheRealHolderWithoutChangingTheUiOrInputSpace() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        Shadow.extract<org.robolectric.shadows.ShadowUIModeManager>(controller.get().getSystemService(android.content.Context.UI_MODE_SERVICE))
            .setCurrentModeType(android.content.res.Configuration.UI_MODE_TYPE_TELEVISION)
        val owner=AiPqSurfaceRenderer(controller.get());owner.layout(0,0,1920,1080)
        controller.get().setContentView(owner)
        owner.setFsr(true,50,FsrOutput.UHD_4K)
        owner.setReconstruction(ReconstructionSettings(strength=50))
        val dimensions=owner.displayDimensions()
        val view=OutputSurfaceViewRenderer(controller.get())
        view.measure(View.MeasureSpec.makeMeasureSpec(1920,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(1080,View.MeasureSpec.EXACTLY))
        view.layout(0,0,1920,1080);view.onFrameResolutionChanged(1920,1080,0)
        // The EGL/Surface boundary is simulated; run the real owner/guard/fallback/stock sizing.
        ReflectionHelpers.setField(owner,"renderer",view)
        ReflectionHelpers.setField(owner,"requestedBuffer",VideoViewport(3840,2160))
        view.setOutputBuffer(VideoViewport(3840,2160))
        val draws=ReflectionHelpers.getField<AtomicLong>(owner,"allDraws")
        val observedSizes=mutableListOf<VideoViewport?>()
        repeat(28) { second ->
            draws.set((second+1L)*13)
            val now=android.os.SystemClock.elapsedRealtime()
            owner.observeFsrPerformance(now,StreamMetrics(receivedVideoBytes=500000,packetLossPercent=0.0,intervalSeconds=1.0,receivedFrames=60),true)
            observedSizes+=Shadow.extract<RecordingSurfaceShadow>(view).lastSize
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        }
        assertEquals(VideoViewport(1920,1080),Shadow.extract<RecordingSurfaceShadow>(view).lastSize)
        assertTrue(observedSizes.contains(VideoViewport(2560,1440)))
        assertTrue(owner.diagnostics().contains("FSR detail level 0 (13.0 draws/s), output 1440p"))
        assertTrue(owner.diagnostics().contains("output 1440p (13.0 draws/s)"))
        assertTrue(owner.diagnostics().contains("output native (13.0 draws/s)"))
        assertTrue(owner.diagnostics().contains("scaling off (13.0 draws/s)"))
        assertTrue(owner.diagnostics().contains("buffer solicitado: escala padrão"))
        assertEquals(FsrOutput.UHD_4K,ReflectionHelpers.getField<FsrOutput>(owner,"fsrOutput"))
        assertEquals(dimensions,owner.displayDimensions());assertEquals(.25f to .5f,owner.touchCoordinates(480f,540f))
        runBlocking { owner.release() }
        controller.pause().stop().destroy()
    }
    @Test fun rendererUsesTheSelectedThirtyFpsCapWhenJudgingSixtyFpsInput() = runBlocking {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val owner = AiPqSurfaceRenderer(activity.get()).apply {
            layout(0,0,1920,1080)
            presentationFps = 30
            setFsr(true,50)
        }
        val source = StreamMetrics(receivedVideoBytes = 500000, packetLossPercent = 0.0, intervalSeconds = 1.0,
            receivedFrames = 60, videoStreamId = "fixture")
        val draws = ReflectionHelpers.getField<AtomicLong>(owner,"allDraws")
        try {
            repeat(12) { second ->
                draws.set((second+1L)*30)
                owner.observeFsrPerformance(android.os.SystemClock.elapsedRealtime(),source,true)
                ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            }
            val diagnostics = owner.diagnostics()
            assertTrue(diagnostics.contains("Apresentação: até 30 FPS"))
            assertTrue(diagnostics.contains("30.0 desenhos/s"))
            assertFalse(diagnostics.contains("scaling off"))
        } finally {
            owner.release()
            activity.pause().stop().destroy()
        }
        Unit
    }

    @Test fun slowFsrCutsTemporalHistoryBeforeDetailRestoration() = runBlocking {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        val owner=AiPqSurfaceRenderer(controller.get())
        try {
            owner.setFsr(true,25)
            owner.setReconstruction(ReconstructionSettings(strength=50))
            owner.setImageTreatment(ImageTreatmentSettings(temporal=25))
            val draws=ReflectionHelpers.getField<AtomicLong>(owner,"allDraws")
            val sample=StreamMetrics(receivedVideoBytes=500000,packetLossPercent=0.0,intervalSeconds=1.0,receivedFrames=60)
            repeat(8) { second ->
                draws.set((second+1L)*13)
                owner.observeFsrPerformance(android.os.SystemClock.elapsedRealtime(),sample,true)
                ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            }
            assertTrue(owner.diagnostics().contains("Cuts: temporal (13.0 draws/s)"))
            assertTrue(owner.diagnostics().contains("applied level=1"))
        } finally { owner.release();controller.pause().stop().destroy() }
        Unit
    }
    @Test fun nativeBypassPausesTheGuardAndFilteringResumesWithANewWarmup() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        val owner=AiPqSurfaceRenderer(controller.get());owner.layout(0,0,1920,1080);owner.setFsr(true,0,FsrOutput.AUTO)
        var bypass=true
        val noOp=object: org.webrtc.RendererCommon.GlDrawer {
            override fun drawOes(t: Int,m: FloatArray,fw: Int,fh: Int,x: Int,y: Int,w: Int,h: Int) {}
            override fun drawRgb(t: Int,m: FloatArray,fw: Int,fh: Int,x: Int,y: Int,w: Int,h: Int) {}
            override fun drawYuv(t: IntArray,m: FloatArray,fw: Int,fh: Int,x: Int,y: Int,w: Int,h: Int) {}
            override fun release() {}
        }
        val fsr=object: org.webrtc.FsrUpscaler {
            override fun configure(w: Int,h: Int,s: Int,c: Int) {}
            override fun drawOes(t: Int,m: FloatArray,fw: Int,fh: Int,x: Int,y: Int,w: Int,h: Int)=!bypass
            override fun drawRgb(t: Int,m: FloatArray,fw: Int,fh: Int,x: Int,y: Int,w: Int,h: Int)=!bypass
            override fun drawYuv(t: IntArray,m: FloatArray,fw: Int,fh: Int,x: Int,y: Int,w: Int,h: Int)=!bypass
            override fun isBypassed()=bypass
            override fun diagnostics()="simulated GPU boundary"
            override fun release() {}
        }
        val drawer=AspectVideoDrawer(false,{fsr},noOp).apply { fsrEnabled=true }
        drawer.drawRgb(1,FloatArray(16),1920,1080,0,0,1920,1080)
        ReflectionHelpers.setField(owner,"aspectDrawer",drawer)
        val draws=ReflectionHelpers.getField<AtomicLong>(owner,"allDraws").apply { set(120) }
        val metrics=StreamMetrics(receivedVideoBytes=500000,packetLossPercent=0.0,intervalSeconds=1.0)
        repeat(10) {
            owner.observeFsrPerformance(android.os.SystemClock.elapsedRealtime(),metrics,true)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        }
        assertFalse(owner.diagnostics().contains("scaling off"))
        bypass=false
        repeat(7) {
            draws.addAndGet(13)
            owner.observeFsrPerformance(android.os.SystemClock.elapsedRealtime(),metrics,true)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        }
        assertTrue(owner.diagnostics().contains("scaling off (13.0 draws/s)"))
        runBlocking { owner.release() }
        controller.pause().stop().destroy()
    }
    @Test fun slowFsrQhdFallsBackToAutomaticOutputWithoutChangingTheUserChoice() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val owner = AiPqSurfaceRenderer(activity.get())
        owner.setFsr(FsrMode.FSR1, 100, FsrOutput.QHD_1440)
        val drawer = AspectVideoDrawer(false)
        ReflectionHelpers.setField(owner, "aspectDrawer", drawer)
        ReflectionHelpers.setField(owner, "requestedBuffer", VideoViewport(2560, 1440))
        val draws = ReflectionHelpers.getField<AtomicLong>(owner, "allDraws")
        val metrics = StreamMetrics(receivedVideoBytes = 500000, receivedFrames = 60,
            packetLossPercent = 0.0, intervalSeconds = 1.0)
        fun observe(seconds: Int) = repeat(seconds) {
            draws.addAndGet(32)
            owner.observeFsrPerformance(android.os.SystemClock.elapsedRealtime(), metrics, true)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        }
        assertEquals(FsrOutput.QHD_1440, ReflectionHelpers.getField<TreatmentBudget>(owner, "treatmentBudget").output)
        observe(8)
        assertEquals(FsrOutput.AUTO, ReflectionHelpers.getField<TreatmentBudget>(owner, "treatmentBudget").output)
        assertEquals(FsrOutput.QHD_1440, ReflectionHelpers.getField<FsrOutput>(owner, "fsrOutput"))
        activity.pause().stop().destroy()
    }
    @Test fun changingFsrOutputKeepsTheActualVideoViewTouchSpaceAndClientMetadataInUiPixels() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        val view=AiPqSurfaceRenderer(controller.get())
        view.layout(0,0,1920,1080)
        val dimensions=view.displayDimensions()
        for(output in FsrOutput.entries) {
            view.setFsr(true,50,output)
            assertEquals(.25f to .5f,view.touchCoordinates(480f,540f))
            assertEquals(dimensions,view.displayDimensions())
            assertEquals(1920,view.width);assertEquals(1080,view.height)
        }
        controller.pause().stop().destroy()
    }
}

/** Robolectric's stock holder ignores size requests. Record that platform boundary, not WebRTC. */
@Implements(SurfaceView::class)
class RecordingSurfaceShadow: ShadowSurfaceView() {
    var lastSize: VideoViewport?=null
    private lateinit var recordingHolder: SurfaceHolder
    @Implementation
    override fun getHolder(): SurfaceHolder {
        if(!::recordingHolder.isInitialized) recordingHolder=object: SurfaceHolder by super.getHolder() {
            override fun setFixedSize(w: Int,h: Int) { lastSize=VideoViewport(w,h) }
            override fun setSizeFromLayout() { lastSize=null }
            override fun getSurfaceFrame()=android.graphics.Rect(0,0,lastSize?.width ?: 1920,lastSize?.height ?: 1080)
        }
        return recordingHolder
    }
}
