package com.xcloud.tclnative

import android.content.Context
import android.os.Looper
import android.os.Vibrator
import com.xcloud.tclnative.webrtc.ControllerRumble
import com.xcloud.tclnative.webrtc.RumbleCommand
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
class TouchRumbleTest {
    @Test fun phoneRumbleIsOptInForTouchPlayerZeroAndStopsWithTheSession() {
        val context=RuntimeEnvironment.getApplication();val vibrator=context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        shadowOf(vibrator).setHasVibrator(true)
        val rumble=ControllerRumble({null},phoneVibrator={vibrator})
        val command=RumbleCommand(0,60,20,0,0,250,0,0)
        rumble.play(command);shadowOf(Looper.getMainLooper()).idle()
        assertFalse(shadowOf(vibrator).isVibrating)
        rumble.touchRumble=true;rumble.play(command);shadowOf(Looper.getMainLooper()).idle()
        assertTrue(shadowOf(vibrator).isVibrating)
        rumble.stop();assertFalse(shadowOf(vibrator).isVibrating)
        rumble.play(command.copy(player=1));shadowOf(Looper.getMainLooper()).idle()
        assertFalse(shadowOf(vibrator).isVibrating)
        rumble.enabled=false;rumble.play(command);shadowOf(Looper.getMainLooper()).idle()
        assertFalse(shadowOf(vibrator).isVibrating)
    }

    @Test fun intensityIsPersistentAndScalesAllChannelsWithoutChangingStopsOrTiming() {
        val store=com.xcloud.tclnative.settings.PlaybackSettingsStore(RuntimeEnvironment.getApplication())
        val original=store.read()
        val target=com.xcloud.tclnative.settings.RumbleOutput.DEVICE
        store.save(original.copy(rumbleStrength=25,rumbleOutput=target))
        try {
            assertEquals(25,store.read().rumbleStrength)
            assertEquals(target,store.read().rumbleOutput)
            val command=RumbleCommand(0,100,40,1,0,350,20,3)
            val sent=mutableListOf<RumbleCommand>()
            val rumble=ControllerRumble({null}).apply {
                strength=store.read().rumbleStrength
                directRumble={sent.add(it)}
            }
            rumble.play(command)
            rumble.play(command.copy(strong=0,weak=0,leftTrigger=0,durationMs=0))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(command.copy(strong=25,weak=10),sent.first())
            assertEquals(0,sent.last().intensity)
            assertEquals(0,sent.last().durationMs)
            rumble.stop()
        } finally { store.save(original) }
    }
}
