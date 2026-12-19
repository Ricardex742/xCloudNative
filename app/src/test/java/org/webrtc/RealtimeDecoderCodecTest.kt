package org.webrtc

import android.media.MediaFormat
import java.time.Duration
import org.robolectric.shadows.ShadowSystemClock
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class RealtimeDecoderCodecTest {
    private class Driver {
        var configured: MediaFormat? = null
        var configureFailure: RuntimeException? = null
        var startFailure: RuntimeException? = null
        val codec = Proxy.newProxyInstance(MediaCodecWrapper::class.java.classLoader,
            arrayOf(MediaCodecWrapper::class.java)) { _, method, args ->
            when (method.name) {
                "configure" -> {
                    configured = args[0] as MediaFormat
                    configureFailure?.let { throw it }
                }
                "start" -> startFailure?.let { throw it }
            }
            null
        } as MediaCodecWrapper
    }

    private fun format() = MediaFormat.createVideoFormat("video/avc", 2080, 992)

    @Test fun hevcUsesTheSamePublicRealtimeHintsWithoutBeingRewrittenToAvcOrTenBit() {
        val driver=Driver()
        val format=MediaFormat.createVideoFormat("video/hevc",1920,1080)
        RealtimeDecoderCodec(driver.codec,false) {}.configure(format,null,null,0)
        assertEquals("video/hevc",driver.configured!!.getString(MediaFormat.KEY_MIME))
        assertEquals(0,driver.configured!!.getInteger(MediaFormat.KEY_PRIORITY))
        assertFalse(driver.configured!!.containsKey(MediaFormat.KEY_PROFILE))
        assertFalse(driver.configured!!.containsKey(MediaFormat.KEY_LOW_LATENCY))
    }

    @Test fun realtimePriorityDoesNotRequireLowLatencySupportOrChangeTheVideoFormat() {
        val driver = Driver(); val status = mutableListOf<String>()
        val codec = RealtimeDecoderCodec(driver.codec, false, status::add)
        codec.configure(format(), null, null, 0)
        codec.start()
        val actual = driver.configured!!
        assertEquals(0, actual.getInteger(MediaFormat.KEY_PRIORITY))
        assertFalse(actual.containsKey(MediaFormat.KEY_LOW_LATENCY))
        assertFalse(actual.containsKey(MediaFormat.KEY_OPERATING_RATE))
        assertEquals("video/avc", actual.getString(MediaFormat.KEY_MIME))
        assertEquals(2080, actual.getInteger(MediaFormat.KEY_WIDTH))
        assertEquals(992, actual.getInteger(MediaFormat.KEY_HEIGHT))
        assertTrue(status.single().contains("prioridade de tempo real solicitada"))
        assertTrue(status.single().contains("LL: não solicitado"))
    }

    @Test fun declaredLowLatencySupportAddsThePublicHintOnAndroid11() {
        val driver = Driver(); val status = mutableListOf<String>()
        val codec = RealtimeDecoderCodec(driver.codec, true, status::add)
        codec.configure(format(), null, null, 0)
        assertTrue(status.isEmpty()) // Configuration alone does not mean playback started.
        codec.start()
        assertEquals(1, driver.configured!!.getInteger(MediaFormat.KEY_LOW_LATENCY))
        assertTrue(status.single().contains("LL: solicitado"))
    }

    @Test @Config(sdk = [24])
    fun android7RequestsPriorityWithoutUsingTheAndroid11Key() {
        val driver = Driver()
        RealtimeDecoderCodec(driver.codec, true) {}.configure(format(), null, null, 0)
        assertEquals(0, driver.configured!!.getInteger(MediaFormat.KEY_PRIORITY))
        assertFalse(driver.configured!!.containsKey("low-latency"))
    }

    @Test fun codecLatencyUsesTheMatchedTimestampAfterTheDecoderDropsAnOlderInput() {
        val measurements = DecoderMeasurements()
        val inputs = DecoderMeasurements.Inputs(measurements)
        inputs.queue(100)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(9))
        inputs.queue(200)
        ShadowSystemClock.advanceBy(Duration.ofMillis(8))
        assertEquals(8, inputs.output(200))
        assertNull(inputs.output(200))
        assertNull(inputs.output(100))
        assertEquals(1L, measurements.snapshot().frames)
        assertEquals(8_000_000L, measurements.snapshot().totalNs)
        assertEquals(1L, measurements.snapshot().staleFrames)
    }

    @Test fun inputWaitIsIndependentOfDecodeAndIncludesNoSlotReturns() {
        val stats = DecoderMeasurements()
        var calls = 0
        val driver = Proxy.newProxyInstance(MediaCodecWrapper::class.java.classLoader,
            arrayOf(MediaCodecWrapper::class.java)) { _, method, args ->
            when (method.name) {
                "dequeueInputBuffer" -> {
                    assertEquals(8_000L, args[0])
                    ShadowSystemClock.advanceBy(Duration.ofMillis(if (calls++ == 0) 8 else 2))
                    if (calls == 1) -1 else 0
                }
                else -> null
            }
        } as MediaCodecWrapper
        val codec = RealtimeDecoderCodec(driver, true, false, {}, stats)
        assertEquals("", stats.inputDiagnostics())
        assertEquals(-1, codec.dequeueInputBuffer(8_000))
        assertEquals(0, codec.dequeueInputBuffer(8_000))
        assertEquals("\nCODEC_INPUT_WAIT/samples=2 mean_us=5000 max_us=8000 no_slot=1", stats.inputDiagnostics())
        assertEquals(0L, stats.snapshot().frames)
    }

    @Test fun measuredCodecForgetsRejectedAndFlushedInputsAndOutputTimes() {
        val stats = DecoderMeasurements()
        var reject = false
        val driver = Proxy.newProxyInstance(MediaCodecWrapper::class.java.classLoader,
            arrayOf(MediaCodecWrapper::class.java)) { _, method, args ->
            when (method.name) {
                "dequeueOutputBuffer" -> 0
                "queueInputBuffer" -> if (reject) error("decoder stopped") else null
                else -> null
            }
        } as MediaCodecWrapper
        val codec = RealtimeDecoderCodec(driver, true, false, {}, stats)
        fun queue(pts: Long) = codec.queueInputBuffer(0, 0, 4, pts, 0)
        fun output(pts: Long) {
            val info = android.media.MediaCodec.BufferInfo().apply { set(0, 4, pts, 0) }
            codec.dequeueOutputBuffer(info, 0)
        }
        queue(1)
        queue(2)
        ShadowSystemClock.advanceBy(Duration.ofMillis(7))
        output(2)
        codec.flush()
        output(1)
        assertNull(codec.frameDecodeMs(1_000))
        assertNull(codec.frameDecodeMs(2_000))
        reject = true
        assertThrows(IllegalStateException::class.java) { queue(3) }
        output(3)
        assertNull(codec.frameDecodeMs(3_000))
        reject = false
        queue(3)
        ShadowSystemClock.advanceBy(Duration.ofMillis(4))
        output(3)
        assertEquals(4, codec.frameDecodeMs(3_000))
        assertNull(codec.frameDecodeMs(3_000))
        assertEquals(2L, stats.snapshot().frames)
    }

    @Test fun rejectedConfigurationUsesTheFailurePathCaughtByThePinnedWebRtcDecoder() {
        val driver = Driver().apply { configureFailure = UnsupportedOperationException("driver") }
        val status = mutableListOf<String>()
        try {
            RealtimeDecoderCodec(driver.codec, true, status::add).configure(format(), null, null, 0)
            fail("The decoder must fall back instead of claiming success")
        } catch (e: IllegalStateException) {
            assertSame(driver.configureFailure, e.cause)
        }
        assertTrue(status.single().contains("rejeitadas"))
    }

    @Test fun rejectedStartDoesNotReportRealtimePlaybackAsActive() {
        val driver = Driver().apply { startFailure = IllegalArgumentException("start") }
        val status = mutableListOf<String>()
        val codec = RealtimeDecoderCodec(driver.codec, true, status::add)
        codec.configure(format(), null, null, 0)
        try { codec.start(); fail("Start must fail") }
        catch (e: IllegalStateException) { assertSame(driver.startFailure, e.cause) }
        assertTrue(status.single().contains("rejeitado"))
    }
}
