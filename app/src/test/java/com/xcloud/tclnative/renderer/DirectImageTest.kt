package com.xcloud.tclnative.renderer

import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.SurfaceView
import com.xcloud.tclnative.diagnostics.ImageFilterSample
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.webrtc.StreamMetrics
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.webrtc.DirectVideoTarget

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],shadows=[RecordingSurfaceShadow::class])
class DirectImageTest {
    @Test fun savedGradeRemainsRequestedAndOnlySubmittedDirectFramesConfirmOriginal() {
        val context = RuntimeEnvironment.getApplication()
        val owner = AiPqSurfaceRenderer(context, DevicePlatform(true,false,false))
        val texture = SurfaceTexture(0)
        val surface = object : Surface(texture) { override fun isValid() = true }
        val target = DirectVideoTarget(surface, object : DirectVideoTarget.Listener {
            override fun onSubmission(target: DirectVideoTarget, elapsedNs: Long) = Unit
            override fun onFirstSubmissionOrSize(target: DirectVideoTarget,elapsedNs: Long,width: Int,height: Int) = Unit
            override fun onFailure(target: DirectVideoTarget,reason: String) = fail(reason)
        })
        val token = ReflectionHelpers.getField<AtomicLong>(owner,"submittedToken")
        val confirmed = mutableListOf<ImageFilterSample>()
        fun observe() = owner.observeFsrPerformance(1000L, StreamMetrics(),true)
        try {
            owner.onImageApplied = { confirmed.add(it) }
            owner.prepareForSession(directOutput = true)
            ReflectionHelpers.setField(owner,"directView",SurfaceView(context))
            ReflectionHelpers.setField(owner,"directTarget",target)
            val direct = PlaybackSettings(tryDirectOutput = true)
            for (profile in listOf(ImageProfile.CINEMA_BRIGHT,ImageProfile.HDR,ImageProfile.FSR)) {
                owner.applyImageSettings(ImageProfiles.apply(direct,profile),true)
                observe()
                assertNull(owner.imageFilterSample)
                ReflectionHelpers.getField<AtomicLong>(target,"submitted").incrementAndGet()
                token.incrementAndGet()
                observe()
                observe()
                val sample = checkNotNull(owner.imageFilterSample)
                assertEquals(profile, sample.requested?.profile)
                assertEquals(ImageProfile.ORIGINAL, sample.profile)
                assertEquals(0, sample.intensity)
                assertEquals(0, sample.simpleSharpness)
                assertEquals(0, sample.labLevel)
                assertEquals(FsrMode.OFF,sample.scaling)
                assertEquals(1920, sample.width)
                assertEquals(1080, sample.height)
                assertEquals(sample, ImageFilterSample.read(JSONObject(sample.json().toString())))
            }
            assertEquals(3,confirmed.size)
            owner.applyImageSettings(ImageProfiles.apply(direct,ImageProfile.CINEMA_DARK),true)
            target.retire()
            token.incrementAndGet()
            observe()
            assertNull(owner.imageFilterSample)
        } finally {
            runBlocking { owner.release() }
            surface.release()
            texture.release()
        }
    }
}
