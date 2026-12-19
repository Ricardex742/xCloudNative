package org.webrtc

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Handler
import android.os.SystemClock
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import android.view.Surface
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodec
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class DirectSurfaceVideoDecoderTest {
    private fun codec(name: String, hardware: Boolean, mime: String = "video/avc"): MediaCodecInfo {
        val caps = MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
            .setMediaFormat(MediaFormat.createVideoFormat(mime, 1280, 720))
            .setColorFormats(intArrayOf(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface))
            .build()
        return MediaCodecInfoBuilder.newBuilder().setName(name).setIsEncoder(false)
            .setIsHardwareAccelerated(hardware).setIsSoftwareOnly(!hardware).setCapabilities(caps).build()
    }

    @Test @Config(sdk = [24, 28])
    fun legacyClassificationRequiresAvcAndExcludesKnownSoftware() {
        assertTrue(HardwareCodecSupport.directAvcCandidate(codec("OMX.qcom.video.decoder.avc", true)))
        for (name in listOf("OMX.google.h264.decoder", "c2.android.avc.decoder", "OMX.vendor.sw.avc", "OMX.ffmpeg.avc")) {
            assertFalse(name, HardwareCodecSupport.directAvcCandidate(codec(name, false)))
        }
        assertFalse(HardwareCodecSupport.directAvcCandidate(codec("OMX.qcom.video.decoder.hevc", true, "video/hevc")))
    }

    @Test @Config(sdk = [29, 34])
    fun modernAndroidUsesReportedCapabilitiesOverTheName() {
        assertTrue(HardwareCodecSupport.directAvcCandidate(codec("vendor.avc", true)))
        assertFalse(HardwareCodecSupport.directAvcCandidate(codec("vendor.avc", false)))
    }

    @Test fun synchronousSurfacePreservesWebRtcTimestamps() = submit(false)
    @Test fun asynchronousSurfacePreservesWebRtcTimestamps() = submit(true)

    @Test @Config(shadows = [RejectCallbacks::class])
    fun rejectedCallbacksRetryWithFreshSynchronousCodec() = submit(true, "SYNC_FALLBACK")

    @Implements(MediaCodec::class)
    class RejectCallbacks : ShadowMediaCodec() {
        @Implementation
        protected fun setCallback(callback: MediaCodec.Callback?, handler: Handler?) {
            throw IllegalStateException("Callback mode unavailable")
        }
    }

    @Implements(MediaCodec::class)
    class OutputDriver : ShadowMediaCodec() {
        var nextPts: Long? = null
        var onRelease: (Int) -> Unit = {}
        val released = mutableListOf<Pair<Int, Boolean>>()
        @Implementation
        protected fun dequeueOutputBuffer(info: MediaCodec.BufferInfo, timeoutUs: Long): Int {
            check(timeoutUs == 0L)
            val pts = nextPts ?: return MediaCodec.INFO_TRY_AGAIN_LATER
            info.set(0, 8, pts, 0)
            nextPts = null
            return 2
        }
        @Implementation
        public override fun releaseOutputBuffer(index: Int, render: Boolean) {
            released.add(index to render)
            onRelease(index)
        }
    }

    private fun presentPair(nextPts: Long?, callbackMode: Boolean = false,
                            onRelease: (DirectFrameQueue, DirectVideoTarget) -> Unit = { _, _ -> }):
            Pair<List<Pair<Int, Boolean>>, List<Long>> {
        val texture = SurfaceTexture(0)
        val surface = object : Surface(texture) { override fun isValid() = true }
        val target = DirectVideoTarget(surface, callbackMode, object : DirectVideoTarget.Listener {
            override fun onSubmission(target: DirectVideoTarget, elapsedNs: Long) = Unit
            override fun onFirstSubmissionOrSize(target: DirectVideoTarget, elapsedNs: Long,
                                                width: Int, height: Int) = Unit
            override fun onFailure(target: DirectVideoTarget, reason: String) = fail(reason)
        })
        val name = "OMX.test.avc"
        val codec = MediaCodec.createByCodecName(name)
        val driver = Shadow.extract<OutputDriver>(codec)
        val decoder = DirectSurfaceVideoDecoder(name, target, null)
        val delivered = mutableListOf<Long>()
        try {
            decoder.initDecode(VideoDecoder.Settings(2, 1920, 1080)) { frame, _, _ -> delivered += frame.timestampNs }
            ReflectionHelpers.setField(decoder, "running", true)
            ReflectionHelpers.callInstanceMethod<Unit>(decoder, "formatChanged",
                ReflectionHelpers.ClassParameter.from(MediaFormat::class.java,
                    MediaFormat.createVideoFormat("video/avc",1920,1080)))
            val queue = ReflectionHelpers.getField<DirectFrameQueue>(decoder, "queue")
            val now = SystemClock.elapsedRealtimeNanos()
            if (nextPts == 5L) queue.queue(5, 50, now - 80_000_000)
            queue.queue(10, 100, now - 60_000_000)
            queue.queue(20, 200, now - 40_000_000)
            driver.nextPts = nextPts
            driver.onRelease = { if (it == 1) onRelease(queue, target) }
            val info = MediaCodec.BufferInfo().apply { set(0, 8, 10, 0) }
            ReflectionHelpers.callInstanceMethod<Unit>(decoder, "present",
                ReflectionHelpers.ClassParameter.from(MediaCodec::class.java, codec),
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 1),
                ReflectionHelpers.ClassParameter.from(MediaCodec.BufferInfo::class.java, info),
                ReflectionHelpers.ClassParameter.from(MediaCodec.BufferInfo::class.java,
                    if (callbackMode) null else MediaCodec.BufferInfo()))
            return driver.released to delivered
        } finally {
            codec.release()
            surface.release()
            texture.release()
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun confirmedReplacementSurvivesProducerProgressDuringRelease() {
        val (released, delivered) = presentPair(20) { queue, _ ->
            repeat(DirectFrameQueue.CAPACITY) { queue.queue(30L + it, 300L + it, 0) }
        }
        assertEquals(listOf(1 to false, 2 to true), released)
        assertEquals(listOf(200L), delivered)
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun retiredDuringReleaseDoesNotReportAFrameToWebRtc() {
        for (callback in listOf(true, false)) {
            val (released, delivered) = presentPair(null, callback) { _, target -> target.retire() }
            assertEquals(listOf(1 to true), released)
            assertTrue(delivered.isEmpty())
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun directLookaheadOnlyReplacesForKnownNewerDecodedOutput() {
        assertEquals(listOf(1 to true) to listOf(100L), presentPair(null))
        assertEquals(listOf(1 to true, 2 to false) to listOf(100L), presentPair(99))
        assertEquals(listOf(1 to true, 2 to true) to listOf(100L, 50L), presentPair(5))
        assertEquals(listOf(1 to true) to listOf(100L), presentPair(20, callbackMode = true))
        assertEquals(listOf(1 to false, 2 to true) to listOf(200L), presentPair(20))
    }

    private fun submit(async: Boolean, expectedMode: String = if (async) "ASYNC" else "SYNC") {
        val texture = SurfaceTexture(0)
        val surface = object : Surface(texture) {
            override fun isValid() = true
        }
        val results = LinkedBlockingQueue<Long>()
        val failures = LinkedBlockingQueue<String>()
        val target = DirectVideoTarget(surface, async, object : DirectVideoTarget.Listener {
            override fun onSubmission(target: DirectVideoTarget, elapsedNs: Long) = Unit
            override fun onFirstSubmissionOrSize(target: DirectVideoTarget, elapsedNs: Long, width: Int, height: Int) = Unit
            override fun onFailure(target: DirectVideoTarget, reason: String) { failures.add(reason) }
        })
        val name = "OMX.test.avc"
        ShadowMediaCodec.addDecoder(name, ShadowMediaCodec.CodecConfig(128, 128) { input, output -> output.put(input) })
        val measurements = DecoderMeasurements()
        val decoder = DirectSurfaceVideoDecoder(name, target, measurements)
        try {
            assertEquals(VideoCodecStatus.OK, decoder.initDecode(VideoDecoder.Settings(2, 1280, 720)) { frame, _, _ ->
                if (DirectSurfaceVideoDecoder.isSurfaceFrame(frame)) results.add(frame.timestampNs)
            })
            for (timestamp in listOf(0L, 42L, 42L)) {
                val data = ByteBuffer.allocateDirect(4)
                val image = EncodedImage.builder().setBuffer(data, null).setEncodedWidth(1280).setEncodedHeight(720)
                    .setCaptureTimeNs(timestamp).setFrameType(EncodedImage.FrameType.VideoFrameKey).createEncodedImage()
                try {
                    val status = decoder.decode(image, VideoDecoder.DecodeInfo(false, 0))
                    assertEquals(target.state() + target.diagnostics(), VideoCodecStatus.OK, status)
                    val received = results.poll(2, TimeUnit.SECONDS)
                    assertEquals(target.state() + target.diagnostics(), timestamp, received)
                    assertEquals(0, data.position())
                } finally { image.release() }
            }
            assertTrue(failures.isEmpty())
            assertEquals("DIRECT", target.state())
            assertEquals("DIRECT_$expectedMode", target.activeRoute())
            assertTrue(target.diagnostics(), target.diagnostics().contains("/$expectedMode "))
            assertEquals(3L, measurements.snapshot().frames)
            assertTrue(measurements.inputDiagnostics().contains("CODEC_INPUT_WAIT/samples=3 "))
            assertTrue(measurements.inputDiagnostics().endsWith(" no_slot=0"))
        } finally {
            val status = decoder.release()
            surface.release()
            texture.release()
            ShadowMediaCodec.clearCodecs()
            assertEquals(VideoCodecStatus.OK, status)
        }
    }
}
