package com.xcloud.tclnative

import com.xcloud.tclnative.renderer.AutomaticImageQuality
import com.xcloud.tclnative.renderer.AutomaticImageQuality.Tier
import com.xcloud.tclnative.webrtc.StreamMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import com.xcloud.tclnative.renderer.VideoViewport
import org.junit.Test

class AutomaticImageQualityTest {
    private val quality = AutomaticImageQuality()
    private val clean = StreamMetrics(intervalSeconds = 1.0, receivedVideoBytes = 500_000,
        packetLossPercent = 0.0, receivedFrames = 30, decodedFrames = 30, decodeMs = 12.0)
    private var now = 0L
    private var submissions = 0L

    private fun sample(seconds: Int, frames: Int = 30, stats: StreamMetrics = clean,
                       eligible: Boolean = true, targetFps: Int = 60) {
        repeat(seconds) {
            now += 1000
            submissions += frames
            quality.observe(now, submissions, stats, eligible, targetFps)
        }
    }

    @Test fun driverOrMemoryCapsRemoveDuplicateStepsWithoutClearingPriorRefusals() {
        val hd = VideoViewport(1920, 1080)
        val qhd = VideoViewport(2560, 1440)
        val base = VideoViewport(1280, 720)
        assertEquals(hd, quality.selectBuffer(hd, hd, hd, true))
        assertEquals(Tier.LIGHT, quality.ceiling)
        assertEquals(base, quality.selectBuffer(base, hd, qhd, false))
        assertEquals(Tier.LIGHT, quality.ceiling)
        assertEquals(base, quality.selectBuffer(base, hd, qhd, true))
        sample(10)
        assertEquals(hd, quality.selectBuffer(base, hd, qhd, true))
        sample(13)
        assertEquals(qhd, quality.selectBuffer(base, hd, qhd, true))
        assertTrue(quality.reduce("refused"))
        assertEquals(hd, quality.selectBuffer(base, hd, qhd, true))
        assertEquals(Tier.HD, quality.ceiling)
        assertEquals(base, quality.selectBuffer(base, hd, null, false))
        assertEquals(base, quality.selectBuffer(base, hd, qhd, true))
        assertEquals(Tier.HD, quality.ceiling)
    }

    @Test fun testsHigherBuffersAtStable30Fps() {
        quality.setAvailable(Tier.entries)
        sample(9)
        assertEquals(Tier.LIGHT, quality.output)
        sample(1)
        assertEquals(Tier.HD, quality.output)
        sample(13)
        assertEquals(Tier.QHD, quality.output)
        sample(21)
        assertEquals(Tier.QHD, quality.output)
    }

    @Test fun rollsBackWhenEglDropsFramesWhileTheStreamStillReceivesThem() {
        quality.setAvailable(listOf(Tier.LIGHT, Tier.QHD))
        sample(13)
        assertEquals(Tier.QHD, quality.output)
        sample(5, frames = 22, stats = clean.copy(decodedFrames = 22))
        assertEquals(Tier.LIGHT, quality.output)
        quality.setAvailable(Tier.entries)
        sample(60)
        assertEquals(Tier.LIGHT, quality.output)
        assertEquals(Tier.LIGHT, quality.ceiling)
    }

    @Test fun requiresForegroundAndHeadroomAndRespectsThePresentationLimit() {
        quality.setAvailable(listOf(Tier.LIGHT, Tier.HD))
        val source60 = clean.copy(receivedFrames = 60)
        sample(30, stats = source60, eligible = false, targetFps = 30)
        sample(30, stats = source60.copy(packetLossPercent = 2.0), targetFps = 30)
        sample(30, stats = source60.copy(decodeMs = 16.0), targetFps = 30)
        assertEquals(Tier.LIGHT, quality.output)
        sample(10, stats = source60, targetFps = 30)
        assertEquals(Tier.HD, quality.output)
        sample(8, frames = 22, stats = source60.copy(packetLossPercent = 3.0), targetFps = 30)
        assertEquals(Tier.HD, quality.output)
    }

    @Test fun bufferRejectionKeepsThePreviousUsableTierUntilTheProfileResets() {
        quality.setAvailable(Tier.entries)
        sample(23)
        assertEquals(Tier.QHD, quality.output)
        assertTrue(quality.reduce("Surface rejected output"))
        assertEquals(Tier.HD, quality.output)
        sample(30)
        assertEquals(Tier.HD, quality.ceiling)
        assertTrue(quality.reduce("thermal limit", toBase = true))
        assertFalse(quality.reduce("thermal limit", toBase = true))
        quality.reset()
        quality.setAvailable(Tier.entries)
        sample(10)
        assertEquals(Tier.HD, quality.output)
    }

    @Test fun changedGeometryCanRemoveAnOutputWithoutRetestingItImmediately() {
        quality.setAvailable(listOf(Tier.LIGHT, Tier.QHD))
        sample(13)
        quality.setAvailable(listOf(Tier.LIGHT))
        assertEquals(Tier.LIGHT, quality.output)
        quality.setAvailable(listOf(Tier.LIGHT, Tier.QHD))
        sample(12)
        assertEquals(Tier.LIGHT, quality.output)
    }
}
