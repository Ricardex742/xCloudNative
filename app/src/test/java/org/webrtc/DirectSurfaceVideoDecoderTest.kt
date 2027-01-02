package org.webrtc

import android.graphics.SurfaceTexture
import com.xcloud.tclnative.webrtc.GamepadState
import com.xcloud.tclnative.webrtc.noteGamepadInput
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
    @Test fun burstOnlyBorrowsTimeLeftInThePreviousDecodeCycle() {
        val start = 1_000_000_000L
        fun wait(ns: Long) = DirectSurfaceVideoDecoder.inputWaitUs(start,start+ns)
        assertEquals(8000L,DirectSurfaceVideoDecoder.inputWaitUs(0L,1L))
        assertEquals(8000L,wait(-1L))
        assertEquals(8000L,wait(16_666_667L))
        assertEquals(8000L,wait(8_000_000L))
        assertEquals(11000L,wait(5_000_000L))
        assertEquals(10999L,wait(5_000_001L))
        assertEquals(16000L,wait(0L))
    }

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

    @Test @Config(sdk = [34], shadows = [MissingCodecInfo::class])
    fun unavailableLowLatencyCapabilityKeepsAsyncMode() = submit(true)

    @Implements(MediaCodec::class)
    class MissingCodecInfo : ShadowMediaCodec() {
        @Implementation
        protected fun getCodecInfo(): MediaCodecInfo = throw IllegalStateException("Incomplete codec list")
    }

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
        val ready = ArrayDeque<Int>()
        var polls = 0
        var nextPts: Long? = null
        var onRelease: (Int) -> Unit = {}
        val released = mutableListOf<Pair<Int, Boolean>>()
        @Implementation
        protected fun dequeueOutputBuffer(info: MediaCodec.BufferInfo, timeoutUs: Long): Int {
            check(timeoutUs == 0L)
            polls++
            if (ready.isNotEmpty()) {
                val index = ready.removeFirst()
                info.set(0, 8, index.toLong(), 0)
                return index
            }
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

    // A single callback turn can contain multiple outputs after the TV stalls.
    private fun burst(async: Boolean, agesMs: List<Int>, availableCount: Int = agesMs.size,
                      order: List<Int> = (1..availableCount).toList(), interactive: Boolean = false,
                      expectedPacked: Int? = null, idleTv: Boolean = false,
                      action: Boolean = false, releaseCostMs: Long = 0L, repeatedInput: Boolean = false,
                      stallAt: Int? = null, leadingAction: Boolean = action,
                      releaseCostAt: ((Int) -> Long)? = null,
                      capture: (Int) -> Long = { it.toLong() }): List<Int> {
        val texture = SurfaceTexture(0)
        val surface = object : Surface(texture) { override fun isValid() = true }
        val target = DirectVideoTarget(surface, async, object : DirectVideoTarget.Listener {
            override fun onSubmission(target: DirectVideoTarget, elapsedNs: Long) = Unit
            override fun onFirstSubmissionOrSize(target: DirectVideoTarget, elapsedNs: Long,
                                                 width: Int, height: Int) = Unit
            override fun onFailure(target: DirectVideoTarget, reason: String) = fail(reason)
        })
        val codec = MediaCodec.createByCodecName("OMX.test.avc")
        val driver = Shadow.extract<OutputDriver>(codec)
        val decoder = DirectSurfaceVideoDecoder("OMX.test.avc", target, null)
        val delivered = mutableListOf<Int>()
        try {
            decoder.initDecode(VideoDecoder.Settings(2, 1920, 1080)) { video, _, _ -> delivered += agesMs.indices.first { capture(it+1)==video.timestampNs } + 1 }
            ReflectionHelpers.setField(decoder, "codec", codec)
            ReflectionHelpers.setField(decoder, "running", true)
            ReflectionHelpers.callInstanceMethod<Unit>(decoder, "formatChanged",
                ReflectionHelpers.ClassParameter.from(MediaFormat::class.java,
                    MediaFormat.createVideoFormat("video/avc",1920,1080)))
            val queue = ReflectionHelpers.getField<DirectFrameQueue>(decoder, "queue")
            val now = SystemClock.elapsedRealtimeNanos()
            if (interactive || idleTv) target.setTvRefreshRate(60f)
            if (repeatedInput) target.noteInput(leadingAction)
            if (interactive) target.noteInput(action)
            if (releaseCostMs > 0 || releaseCostAt != null) driver.onRelease = { index ->
                if (stallAt == null || stallAt == index) {
                    val cost = releaseCostAt?.invoke(index) ?: releaseCostMs
                    org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(cost))
                }
            }
            agesMs.forEachIndexed { i, age -> queue.queue(i+1L, capture(i+1), now-age*1_000_000L) }
            fun info(i: Int) = MediaCodec.BufferInfo().apply { set(0, 8, i.toLong(), 0) }
            if (async) {
                val constructor = decoder.javaClass.declaredClasses.single { it.simpleName == "AsyncOutput" }
                    .getDeclaredConstructor(decoder.javaClass).apply { isAccessible = true }
                val callbacks = constructor.newInstance(decoder) as MediaCodec.Callback
                ReflectionHelpers.setField(decoder, "async", callbacks)
                val handler = ReflectionHelpers.getField<Handler>(callbacks, "handler")
                val drained = java.util.concurrent.CountDownLatch(1)
                handler.post {
                    order.forEach { i -> handler.post { callbacks.onOutputBufferAvailable(codec, i, info(i)) } }
                    // A single pending slot must also be flushed without a further picture.
                    handler.post { handler.post { drained.countDown() } }
                }
                assertTrue(drained.await(3, TimeUnit.SECONDS))
                assertEquals(0, driver.polls)
            } else {
                driver.ready.addAll(order)
                while (driver.ready.isNotEmpty()) {
                    val i = driver.ready.removeFirst()
                    ReflectionHelpers.callInstanceMethod<Unit>(decoder, "present",
                        ReflectionHelpers.ClassParameter.from(MediaCodec::class.java, codec),
                        ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, i),
                        ReflectionHelpers.ClassParameter.from(MediaCodec.BufferInfo::class.java, info(i)),
                        ReflectionHelpers.ClassParameter.from(MediaCodec.BufferInfo::class.java, MediaCodec.BufferInfo()))
                }
                if (!interactive && agesMs.all { it < 50 }) assertEquals(0, driver.polls)
            }
            assertEquals(order, driver.released.map { it.first })
            assertEquals(driver.released.filter { it.second }.map { it.first }, delivered)
            if (expectedPacked != null) assertTrue(queue.diagnostics(),
                queue.diagnostics().contains(" packed_skips=$expectedPacked "))
            return delivered
        } finally {
            assertEquals(VideoCodecStatus.OK, decoder.release())
            surface.release()
            texture.release()
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun activeTvPadCatchesUpOnlyWithReadySuccessorsInBothModes() {
        for (async in listOf(false, true)) {
            assertEquals(listOf(3), burst(async, listOf(45,28,11), interactive = true))
            assertEquals(listOf(1), burst(async, listOf(45,28,11), 1, interactive = true))
            assertEquals(listOf(1,2), burst(async, listOf(19,2), interactive = true))
            assertEquals(listOf(2,1), burst(async, listOf(45,28,11), order = listOf(2,1), interactive = true))
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun tvBurstsRejectOnlyConfirmedCaptureInversions() {
        for (async in listOf(false,true)) {
            val order=listOf(2,1,3)
            assertEquals(listOf(2,3), burst(async,listOf(45,28,11),order=order,interactive=true) { it*16_666_667L })
            assertEquals(order, burst(async,listOf(45,28,11),order=order,interactive=true) {
                (order.indexOf(it)+1)*16_666_667L
            })
            assertEquals(order, burst(async,listOf(45,28,11),order=order,interactive=true) { it*500_000_000L })
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun deepStallSkipsOnlyAlreadyAvailablePicturesAndBoundsRecovery() {
        for (async in listOf(false, true)) {
            val stalled = List(60) { 1000 - it * 16 }
            assertEquals(listOf(12), burst(async, stalled, 12))
            assertEquals(listOf(1), burst(async, stalled, 1))
            assertEquals(listOf(12,24,36,48,60), burst(async, stalled))
            assertEquals(listOf(2), burst(async, stalled, 2, interactive = true))
            assertEquals(listOf(1,2,3), burst(async, listOf(17,16,15)))
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun boundedCatchUpPreservesNormalFramesAndLastKnownPicture() {
        for (async in listOf(false, true)) {
            assertEquals(listOf(1,2,3), burst(async, listOf(45,28,11)))
            assertEquals(listOf(1), burst(async, listOf(95,78,61), 1))
            assertEquals(listOf(2,1), burst(async, listOf(95,78,61), order = listOf(2,1)))
            assertEquals(listOf(3,4), burst(async, listOf(82,65,48,31)))
            assertEquals(listOf(4), burst(async, listOf(107,90,73,56)))
            assertEquals(listOf(4,6), burst(async, listOf(148,131,114,97,80,63)))
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun compressedArrivalsCatchUpWithReadyVideoWithoutWaitingForNetwork() {
        val period = 16_666_667L
        for (async in listOf(false,true)) {
            // Six frames captured over 83ms, submitted to the codec over 10ms.
            val packed = listOf(14,12,10,8,6,4)
            assertEquals(listOf(6), burst(async,packed,interactive=true,expectedPacked=5) { it*period })
            assertEquals(listOf(2), burst(async,packed,2,interactive=true) { it*period })
            assertEquals(listOf(1), burst(async,packed,1,interactive=true,expectedPacked=0) { it*period })
            assertEquals(listOf(1,2), burst(async,listOf(19,2),interactive=true) { it*period })
            assertEquals(listOf(1,2), burst(async,listOf(14,12),interactive=true) { it*500_000_000L })
            assertEquals(listOf(1,2), burst(async,listOf(14,12),interactive=true) { (3-it)*period })
            assertEquals(listOf(1,2), burst(async,listOf(14,12),interactive=true) { it.toLong() })
            assertEquals(listOf(1,2), burst(async,listOf(14,12)) { it*period })
            assertEquals(listOf(1,2), burst(async,listOf(14,12),idleTv=true) { it*period })
            // The adjacent input is newer but the actual output has an older capture.
            assertEquals(listOf(1,3), burst(async,listOf(14,12,10),order=listOf(1,3),interactive=true) {
                if (it == 3) period else (it+1)*period
            })
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun catchesPartiallyDrainedPairsAndStopsWhenCadenceResumes() {
        val p = 16_666_667L
        for (async in listOf(false,true)) {
            // A fresh output arriving ahead of a ready successor by 9–12 ms.
            for(gap in 9..12) {
                val pair=listOf(19,19-gap)
                assertEquals(listOf(2),burst(async,pair,interactive=true,expectedPacked=1) { it*p })
                assertEquals(listOf(1),burst(async,pair,1,interactive=true) { it*p })
                assertEquals(listOf(1,2),burst(async,pair,idleTv=true) { it*p })
            }
            for(pair in listOf(listOf(12,3), listOf(19,6), listOf(19,3))) {
                assertEquals(listOf(1,2),burst(async,pair,interactive=true,expectedPacked=0) { it*p })
            }
            val train=List(11) { 16-it }
            assertEquals(listOf(11),burst(async,train,interactive=true,expectedPacked=10) { it*p })
            assertEquals(listOf(11,15),burst(async,List(15){ 16-it },interactive=true,expectedPacked=13) { it*p })
            assertEquals(listOf(4,5),burst(async,listOf(24,22,20,18,2),interactive=true) { it*p })
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun maturePairsNeedActualOverlapAndAnAlreadyDecodedSuccessor() {
        val period = 16_666_667L
        for (async in listOf(false,true)) {
            for (gap in 9..12) {
                val pair = listOf(13,13-gap)
                assertEquals(listOf(2),burst(async,pair,interactive=true,expectedPacked=1) { it*period })
                assertEquals(listOf(1),burst(async,pair,1,interactive=true) { it*period })
                assertEquals(listOf(1,2),burst(async,pair,idleTv=true) { it*period })
                assertEquals(listOf(1,2),burst(async,pair,interactive=true) { it*2*period })
            }
            // Newer codec PTS alone must not evict the most recent useful capture.
            assertEquals(listOf(1,2),burst(async,listOf(55,38),interactive=true) { (3-it)*period })
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun freshActionsFavorAReadySuccessorButDoNotPredictIt() {
        val p = 16_666_667L
        for (async in listOf(false,true)) {
            for (gap in 9..12) {
                val pair = listOf(gap+1,1)
                assertEquals(listOf(2),burst(async,pair,interactive=true,action=true) { it*p })
                assertEquals(listOf(1),burst(async,pair,1,interactive=true,action=true) { it*p })
                assertEquals(listOf(1,2),burst(async,pair,interactive=true,action=true) { it*p*2 })
                assertEquals(listOf(1,2),burst(async,pair,interactive=true,action=true) { (3-it)*p })
            }
            // Normal cadence and a different actual successor must preserve both outputs.
            assertEquals(listOf(1,2),burst(async,listOf(18,2),interactive=true,action=true) { it*p })
            assertEquals(listOf(1,3),burst(async,listOf(12,2,1),order=listOf(1,3),interactive=true,action=true) { it*p })
            assertEquals(listOf(2,3),burst(async,listOf(20,10,1),interactive=true,action=true) {
                if (it==3) 4*p else it*p
            })
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun actionDrainsReadyPicturesAfterOutputPreemptionWithoutChangingNormalPacing() {
        val p = 16_666_667L
        val late = listOf(107,90,73,56,39,22,5)
        for (async in listOf(false,true)) {
            fun run(ages: List<Int>, ready: Int = ages.size, cost: Long = 0L) =
                burst(async,ages,ready,interactive=true,action=true,releaseCostMs=cost) { it*p }
            assertEquals(listOf(7),run(late))
            assertEquals(listOf(3),run(listOf(36,19,2)))
            assertEquals(listOf(2,3),run(listOf(33,16,1)))
            assertEquals(listOf(5),run(late,5))
            assertEquals(listOf(1),run(late,1))
            assertEquals(listOf(4,7),run(late,cost=1L))
            assertEquals(listOf(7),burst(async,late,interactive=true) { it*p })
            assertEquals(listOf(4,7),burst(async,late,interactive=true,releaseCostMs=1) { it*p })
            assertEquals(listOf(1),burst(async,late,1,interactive=true) { it*p })
            assertEquals(listOf(4,5),burst(async,late,order=listOf(1,2,3,4,5),
                interactive=true,action=true) { if(it==5) 6*p else it*p })
            assertEquals(listOf(4,6),burst(async,late,order=listOf(1,2,3,4,6),
                interactive=true,action=true) { it*p })
            assertEquals(listOf(2), run(listOf(19,6)))
            assertEquals(listOf(1,2),run(listOf(16,3)))
            for (gap in 14..18) assertEquals(listOf(1,2),run(listOf(20,20-gap)))
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun rapidActionsUseOnlyReadyContractedPairsOnTv() {
        val p = 16_666_667L
        for (async in listOf(false,true)) {
            fun pair(gap: Int, ready: Int = 2, cadence: Long = p) =
                burst(async,listOf(16,16-gap),ready,interactive=true,action=true,repeatedInput=true) { it*cadence }
            assertEquals(listOf(2),pair(13))
            assertEquals(listOf(1),pair(13,1))
            assertEquals(listOf(1,2),pair(14))
            assertEquals(listOf(1,2),pair(13,cadence=2*p))
            assertEquals(listOf(1,2),pair(13,cadence=p-1_000_000))
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun stickAndButtonCombinationsRecognizeBothOrdersAndAllowMinorCaptureJitter() {
        for (async in listOf(false, true)) for (action in listOf(false, true)) {
            fun pair(gap: Int, cadence: Long = 16_000_000L, count: Int = 2, combo: Boolean = true) =
                burst(async, listOf(16, 16 - gap), count, interactive = true, action = action,
                    repeatedInput = combo, leadingAction = !action) { it * cadence }

            assertEquals(listOf(2), pair(13, 16_666_667L))
            assertEquals(listOf(2), pair(13))
            assertEquals(listOf(2), pair(12, 15_000_000L))
            assertEquals(listOf(1), pair(13, count = 1))
            assertEquals(listOf(1, 2), pair(13, combo = false))
            assertEquals(listOf(1, 2), pair(13, 15_000_000L))
            assertEquals(listOf(1, 2), pair(13, 33_333_333L))
            assertEquals(listOf(1, 2), pair(14, 18_000_000L))
        }
    }

    @Test fun singleReportRecognizesOnlyFreshCombinationsAtTheTvRefreshRate() {
        val texture = SurfaceTexture(0)
        val surface = Surface(texture)
        try {
            val idle = GamepadState()
            val button = GamepadState(buttons = 16)
            val combined = button.copy(rightTrigger = .7f)
            fun rapid(next: GamepadState, prior: GamepadState? = idle, hz: Float = 60f): Boolean {
                val target = DirectVideoTarget(surface, false, object : DirectVideoTarget.Listener {
                    override fun onSubmission(target: DirectVideoTarget, elapsedNs: Long) = Unit
                    override fun onFirstSubmissionOrSize(target: DirectVideoTarget, elapsedNs: Long,
                                                         width: Int, height: Int) = Unit
                    override fun onFailure(target: DirectVideoTarget, reason: String) = fail(reason)
                })
                target.setTvRefreshRate(hz)
                target.noteGamepadInput(prior, next)
                assertEquals(target.lastTightNs, target.lastRapidInputNs)
                return target.lastRapidInputNs != 0L
            }
            assertTrue(rapid(combined))
            assertTrue(rapid(button.copy(buttons = 48)))
            assertTrue(rapid(button.copy(leftX = -.4f), hz = 59.94f))
            assertTrue(rapid(GamepadState(leftTrigger = .3f, rightY = .5f)))
            assertFalse(rapid(button))
            assertFalse(rapid(button.copy(rightY = .04f)))
            assertFalse(rapid(combined, button))
            assertFalse(rapid(idle, combined))
            assertFalse(rapid(combined, null))
            assertFalse(rapid(combined, hz = 120f))
            assertFalse(rapid(GamepadState(buttons = 4, leftX = 1f)))
        } finally {
            surface.release()
            texture.release()
        }
    }

    @Test fun buttonWindowCoversBothInputOrdersButDoesNotPromoteSlowStickSamples() {
        val texture = SurfaceTexture(0)
        val surface = Surface(texture)
        try {
            val target = DirectVideoTarget(surface, false, object : DirectVideoTarget.Listener {
                override fun onSubmission(target: DirectVideoTarget, elapsedNs: Long) = Unit
                override fun onFirstSubmissionOrSize(target: DirectVideoTarget, elapsedNs: Long,
                                                     width: Int, height: Int) = Unit
                override fun onFailure(target: DirectVideoTarget, reason: String) = fail(reason)
            })
            val p = 16_666_667L
            fun pair(start: Long, gap: Long, first: Boolean, second: Boolean): Boolean {
                target.recordInput(first, start, p)
                target.recordInput(second, start + gap, p)
                return target.lastRapidInputNs == start + gap
            }
            assertTrue(pair(1_000_000_000L, 65_000_000L, false, true))
            assertTrue(pair(2_000_000_000L, 100_000_000L, true, false))
            assertFalse(pair(3_000_000_000L, 100_000_001L, false, true))
            assertFalse(pair(4_000_000_000L, 65_000_000L, false, false))
            assertEquals(3_100_000_001L, target.lastButtonNs)
            assertEquals(0L, target.lastTightNs)
            assertTrue(pair(5_000_000_000L, 2 * p, false, true))
            assertEquals(5_000_000_000L + 2 * p, target.lastTightNs)
        } finally {
            surface.release()
            texture.release()
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun aMatureContractedPairNeedsAnActualReadyOutputInBothModes() {
        for (async in listOf(false, true)) {
            fun run(age: Int, gap: Int, ready: Int = 2, rapid: Boolean = true) =
                burst(async, listOf(age, age - gap), ready, interactive = true, action = true,
                    leadingAction = false, repeatedInput = rapid) { it * 15_500_000L }
            assertEquals(listOf(2), run(17, 13))
            assertEquals(listOf(1), run(17, 13, 1))
            assertEquals(listOf(1, 2), run(16, 13))
            assertEquals(listOf(1, 2), run(18, 14))
            assertEquals(listOf(1, 2), run(17, 13, rapid = false))
        }
    }

    // Robolectric rounds advances to whole milliseconds. Simulate a
    // sub-millisecond driver on both the caller and the callback thread.
    @Implements(SystemClock::class)
    class ReleaseClock : org.robolectric.shadows.ShadowPausedSystemClock() {
        companion object {
            @Volatile var now = 1_000_000_000L
            @Implementation(methodName = "elapsedRealtimeNanos") @JvmStatic fun releaseTime(): Long = now
        }
    }

    @Test @Config(shadows = [OutputDriver::class, ReleaseClock::class])
    fun deepCompactBurstsUseOnlyStableSubMillisecondReleases() {
        for (async in listOf(false, true)) {
            fun run(ready: Int, us: Long, spike: Boolean = false) =
                burst(async, List(21) { 43 - it * 2 }, ready, interactive = true, action = true,
                    leadingAction = false, repeatedInput = true, releaseCostAt = { index ->
                        ReleaseClock.now += (if (spike && index == 4) 600 else us) * 1000L
                        0L
                    }) { it * 16_666_667L }
            assertEquals(listOf(21), run(21, 200))
            assertEquals(listOf(13), run(13, 300))
            assertEquals(listOf(11, 13), run(13, 500))
            assertEquals(listOf(11, 13), run(13, 200, spike = true))
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun completingTheEighthPictureWithinHalfARefreshRequiresSteadyDriverCosts() {
        val packed = List(10) { 16 - it }
        for (async in listOf(false, true)) for (action in listOf(false, true)) {
            fun run(ready: Int, cost: (Int) -> Long) =
                burst(async, packed, ready, interactive = true, action = action, repeatedInput = true,
                    releaseCostAt = cost) { it * 16_666_667L }

            assertEquals(listOf(8), run(8) { 1L })
            assertEquals(listOf(8, 9), run(9) { 1L })
            assertEquals(listOf(7), run(7) { 1L })
            assertEquals(listOf(4, 8), run(8) { 2L })
            // Cheap initial slots must not conceal a driver slowing down.
            assertEquals(listOf(9, 10), run(10) { if (it <= 2) 0L else 1L })
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun sustainedMovementUsesOnlyReadyPicturesAndKeepsOrdinaryPairs() {
        val p = 16_666_667L
        for (async in listOf(false, true)) {
            fun pan(ages: List<Int>, count: Int = ages.size, cadence: Long = p) =
                burst(async, ages, count, interactive = true, repeatedInput = true) { it * cadence }
            assertEquals(listOf(2), pan(listOf(16, 3)))
            assertEquals(listOf(1), pan(listOf(16, 3), 1))
            assertEquals(listOf(1, 2), pan(listOf(16, 3), cadence = 2 * p))
            assertEquals(listOf(1, 2), pan(listOf(16, 2)))
            assertEquals(listOf(1, 2), burst(async, listOf(16, 3), interactive = true) { it * p })
            // A compressed start can have normally spaced pictures still waiting.
            val mixed = listOf(85, 80, 62, 55, 40, 33, 16, 8, 3)
            assertEquals(listOf(9), pan(mixed))
            assertEquals(listOf(4), pan(mixed, 4))
            assertEquals(listOf(9), burst(async, mixed, interactive = true) { it * p })
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun rapidCatchUpRequiresReadyFramesAndStopsAfterAnExpensiveDiscard() {
        val late = listOf(107, 90, 73, 56, 39, 22, 5)
        val packed = List(7) { 16 - it }
        for (async in listOf(false, true)) for (action in listOf(false, true)) {
            fun run(ages: List<Int>, ready: Int = ages.size, cost: Long = 1, stall: Int? = null) =
                burst(async, ages, ready, interactive = true, action = action, repeatedInput = true,
                    releaseCostMs = cost, stallAt = stall) { it * 16_666_667L }

            assertEquals(listOf(7), run(late))
            assertEquals(listOf(7), run(packed))
            assertEquals(listOf(5), run(late, ready = 5))
            assertEquals(listOf(4, 7), run(packed, cost = 2))
            // The first discard alone consumed the original time budget.
            // Subsequent zero-cost releases must not mask this stall.
            assertEquals(listOf(4, 7), run(late, cost = 3, stall = 1))
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun rapidBurstRevalidatesDriverTimeAndActualCadenceBeyondFifteenSkips() {
        val p = 16_666_667L
        val packed = List(24) { 24 - it }
        for (async in listOf(false, true)) for (action in listOf(false, true)) {
            fun run(order: List<Int>, stall: Int? = null) =
                burst(async, packed, order = order, interactive = true, action = action,
                    repeatedInput = true, releaseCostMs = 2, stallAt = stall ?: -1) { it * p }
            assertEquals(listOf(21, 24), run((1..24).toList()))
            assertEquals(listOf(16, 24), run((1..24).toList(), 15))
            assertEquals(listOf(16, 18), run((1..16).toList() + 18))
            assertEquals(listOf(13), run((1..13).toList()))
        }
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun actionBurstStopsAtTheTimeBudgetEvenWithMoreReadyOutputs() {
        val p = 16_666_667L
        val series = List(18) { 18-it }
        for (async in listOf(false,true)) {
            assertEquals(listOf(16,18),burst(async,series,interactive=true,action=true) { it*p })
            assertEquals(listOf(5),burst(async,series,5,interactive=true,action=true) { it*p })
            val slow = burst(async,series,interactive=true,action=true,releaseCostMs=2) { it*p }
            assertEquals(4,slow.first())
            assertEquals(18,slow.last())
        }
        val at = 1_000_000_000L
        assertTrue(DirectDisplayClock.recentButton(at,at-100_000_000L))
        assertFalse(DirectDisplayClock.recentButton(at,at-100_000_001L))
        assertFalse(DirectDisplayClock.recentButton(at,at+1L))
        assertFalse(DirectDisplayClock.recentButton(at,0))
    }

    @Test @Config(shadows = [OutputDriver::class])
    fun packedPairsRespectCadenceOutsideTheBurst() {
        for (async in listOf(false,true)) {
            val ages = listOf(19,16,3,1)
            assertEquals(listOf(2,4),burst(async,ages,interactive=true) { it*16_666_667L })
            assertEquals(listOf(1,2,3,4),burst(async,ages,interactive=true))
        }
    }

    private fun submit(async: Boolean, expectedMode: String = if (async) "ASYNC" else "SYNC") {
        val texture = SurfaceTexture(0)
        val surface = object : Surface(texture) {
            override fun isValid() = true
        }
        val results = LinkedBlockingQueue<Long>()
        val failures = LinkedBlockingQueue<String>()
        val timing = com.xcloud.tclnative.diagnostics.DirectPerformance().apply { begin(0) }
        val target = DirectVideoTarget(surface, async, timing, object : DirectVideoTarget.Listener {
            override fun onSubmission(target: DirectVideoTarget, elapsedNs: Long) = Unit
            override fun onFirstSubmissionOrSize(target: DirectVideoTarget, elapsedNs: Long, width: Int, height: Int) = Unit
            override fun onFailure(target: DirectVideoTarget, reason: String) { failures.add(reason) }
        })
        target.setTvRefreshRate(120f)
        assertEquals(0L,target.refreshPeriodNs)
        target.noteInput()
        assertEquals(0L, target.lastInputNs)
        target.setTvRefreshRate(60f)
        assertEquals(16_666_667L,target.refreshPeriodNs)
        val beforeInput = System.nanoTime()
        target.noteInput()
        assertTrue(target.lastInputNs in beforeInput..System.nanoTime())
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
            val rows = timing.finish()
            assertEquals(3,rows.sumOf { it.submitted.count })
            assertEquals(0,rows.sumOf { it.feedback?.adjusted ?: 0 })
            assertEquals("DIRECT_$expectedMode",rows.single().route.name)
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
