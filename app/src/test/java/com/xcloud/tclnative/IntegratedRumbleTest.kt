package com.xcloud.tclnative
import android.content.Context
import android.hardware.input.InputManager
import android.util.SparseArray
import android.view.InputDevice
import android.os.Looper
import android.os.Vibrator
import com.xcloud.tclnative.webrtc.*
import com.xcloud.tclnative.settings.RumbleOutput
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.shadows.ShadowInputDevice
import org.robolectric.shadows.ShadowBuild

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
@LooperMode(LooperMode.Mode.PAUSED)
class IntegratedRumbleTest {
    @Test fun handheldCanDriveItsMotorWithoutTouchAndExternalPadsRemainIndependent() {
        val app=RuntimeEnvironment.getApplication()
        val motor=app.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        shadowOf(motor).setHasVibrator(true)
        val manager=ReflectionHelpers.callStaticMethod<InputManager>(InputManager::class.java,"getInstance")
        val gamepad=ShadowInputDevice.makeInputDeviceNamed("Integrated gamepad").apply {
            ReflectionHelpers.setField(this,"mId",0)
            ReflectionHelpers.setField(this,"mMotionRanges",ArrayList<InputDevice.MotionRange>())
            ReflectionHelpers.setField(this,"mSources",InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK)
        }
        ReflectionHelpers.setField(manager,"mInputDevices",SparseArray<InputDevice>().apply { put(0,gamepad) })
        val rumble=ControllerRumble({0}).apply { systemMotor={motor} }
        val cmd=RumbleCommand(0,90,30,0,0,200,0,0)
        fun assertPulse(expected:Boolean, player:Int=0) {
            rumble.play(cmd.copy(player=player))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(rumble.diagnostics(), expected, shadowOf(motor).isVibrating)
            rumble.stop()
            assertFalse(shadowOf(motor).isVibrating)
        }
        ShadowBuild.setManufacturer("AYN")
        assertPulse(true)
        assertPulse(false,1)
        rumble.output=RumbleOutput.PAD
        assertPulse(false)
        ShadowBuild.setManufacturer("Example")
        rumble.output=RumbleOutput.AUTO
        assertPulse(false)
        rumble.output=RumbleOutput.DEVICE
        assertPulse(true)
    }
}
