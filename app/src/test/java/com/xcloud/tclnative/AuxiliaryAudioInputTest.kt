package com.xcloud.tclnative

import com.xcloud.tclnative.settings.GyroMode
import com.xcloud.tclnative.webrtc.*
import org.junit.Assert.*
import org.junit.Test

class AuxiliaryAudioInputTest {
    @Test fun skippingPlaybackSamplesKeepsPeakProtectionForSessionsStartingWithAmplification() {
        assertTrue(AudioSamplePolicy.keepPeakCallback(false, 100))
        assertTrue(AudioSamplePolicy.keepPeakCallback(true, 125))
        assertFalse(AudioSamplePolicy.keepPeakCallback(true, 100))
        assertFalse(AudioSamplePolicy.keepPeakCallback(true, 50))
        assertEquals(100, AudioSamplePolicy.liveGain(false, 175))
        assertEquals(75, AudioSamplePolicy.liveGain(false, 75))
        assertEquals(175, AudioSamplePolicy.liveGain(true, 175))
    }

    @Test fun microphoneRequiresEveryConsentSessionAndForegroundCondition() {
        for(mask in 0..31) assertEquals(mask==31,MicrophonePolicy.canCapture(mask and 1!=0,mask and 2!=0,mask and 4!=0,mask and 8!=0,mask and 16!=0))
    }
    @Test fun audioAmplificationRampsUpDropsOnClippingAndHonorsMuteAndUnsupportedFormats() {
        val guard=AudioPeakGuard();guard.set(300)
        assertEquals(1.0,guard.effective,0.0)
        val quiet=byteArrayOf(0,1,0,-1)
        repeat(70) { guard.observe(quiet,2,(it+1)*100L) }
        assertEquals(3.0,guard.effective,.00001)
        guard.observe(byteArrayOf(-1,127,0,-128),2,7100)
        assertTrue(guard.effective<=1.0)
        guard.set(0);assertEquals(0.0,guard.effective,0.0)
        guard.set(200);guard.observe(quiet,4,7200)
        assertFalse(guard.measured);assertEquals(1.0,guard.effective,0.0)
    }
    @Test fun gyroHasExplicitActivationAndLandscapeRotationWithBoundedFiniteAxes() {
        assertFalse(GyroAim.active(GyroMode.OFF,GamepadState(leftTrigger=1f)))
        assertFalse(GyroAim.active(GyroMode.LT,GamepadState()))
        assertTrue(GyroAim.active(GyroMode.LT,GamepadState(leftTrigger=1f)))
        assertTrue(GyroAim.active(GyroMode.LB,GamepadState(buttons=4096)))
        val landscape=GyroAim.axes(1f,2f,1,100)
        assertTrue(landscape.first<0);assertTrue(landscape.second<0)
        assertEquals(0f to 0f,GyroAim.axes(Float.NaN,0f,0,100))
        assertEquals(-1f,GyroAim.axes(100f,0f,1,300).first,0f)
        assertTrue(GyroAim.axes(0f,0f,1,100,z=1f).first<0)
        assertEquals(0f to 0f,GyroAim.axes(.002f,.002f,1,100,z=.001f))
    }
    @Test fun ipv6PreferenceReordersWithoutChangingPrioritiesOrDroppingIpv4() {
        val four=org.webrtc.IceCandidate("0",0,"candidate:1 1 UDP 100 192.0.2.1 1234 typ host")
        val six=org.webrtc.IceCandidate("0",0,"candidate:2 1 UDP 99 2001:db8::1 1234 typ host")
        val input=listOf(four,six)
        assertSame(input,IceFamilyPolicy.ordered(input,false))
        assertEquals(listOf(six,four),IceFamilyPolicy.ordered(input,true))
        assertSame(four,IceFamilyPolicy.ordered(input,true)[1])
        assertEquals(listOf(four),IceFamilyPolicy.ordered(listOf(four),true))
    }

    @Test fun gainTasksStayBoundedUseLatestValueAndRetryAfterRejectedPost() {
        val queue = mutableListOf<Runnable>()
        var gain = 0
        var accept = false
        val applied = mutableListOf<Int>()
        val changes = AudioGainUpdates({ accept && queue.add(it) }) { applied.add(gain) }
        changes.schedule()
        assertTrue(queue.isEmpty())
        accept = true
        repeat(80) { gain++; changes.schedule() }
        assertEquals(1, queue.size)
        queue.removeAt(0).run()
        gain = 0
        changes.schedule()
        queue.removeAt(0).run()
        assertEquals(listOf(80, 0), applied)
    }

    @Test fun silentPlayoutCannotDriveTheAmplifierToItsLimit() {
        val guard = AudioPeakGuard()
        guard.set(300)
        val muted = ByteArray(1920)
        repeat(600) { guard.observe(muted, 2, (it + 1) * 10L) }
        assertTrue(guard.effective in 1.0..1.04)
        assertTrue(guard.observe(byteArrayOf(0, 1, 0, -1), 2, 6100))
        assertEquals(1.08, guard.effective, .0001)
    }

    @Test fun firstClippedPcmBlockCutsBoostBeforeTheNextGainWindow() {
        for (delay in listOf(1L, 10L, 50L, 99L)) {
            val guard = AudioPeakGuard()
            guard.set(250)
            repeat(50) { guard.observe(byteArrayOf(0, 1), 2, (it + 1) * 100L) }
            assertEquals(2.5, guard.effective, .0001)
            assertTrue(guard.observe(byteArrayOf(0, 1, 0, -128), 2, 5000 + delay))
            assertEquals(1.0, guard.effective, 0.0)
            assertFalse(guard.observe(byteArrayOf(-1, 127), 2, 5001 + delay))
        }
    }

    @Test fun changingPcmFormatDoesNotCarryAPreviousClippingPeak() {
        val guard = AudioPeakGuard()
        guard.set(200)
        guard.observe(byteArrayOf(0, -128), 2, 50)
        guard.observe(byteArrayOf(0, 0), 4, 60)
        assertEquals(1.0, guard.effective, 0.0)
        guard.observe(byteArrayOf(0, 0), 2, 100)
        assertEquals(1.04, guard.effective, 0.0001)
    }
}
