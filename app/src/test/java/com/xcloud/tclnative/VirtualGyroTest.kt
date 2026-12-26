package com.xcloud.tclnative

import android.app.Activity
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Looper
import android.view.InputDevice
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.ui.dashboard.ConsoleDialog
import com.xcloud.tclnative.ui.dashboard.PlaybackSettingsPanel
import com.xcloud.tclnative.webrtc.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowInputDevice
import org.robolectric.shadows.ShadowSensor
import org.robolectric.shadows.ShadowSensorManager
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.TimeUnit
import kotlin.math.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[29])
class VirtualGyroTest {
    private val flat = floatArrayOf(0f,0f,9.81f)

    @Test fun angularRateUsesTimeNotFrameCountAndIgnoresQuaternionSignAndHeadingWrap() {
        fun turn(angle: Double, sign: Float = 1f) =
            floatArrayOf(0f,0f,sign*sin(angle/2).toFloat(),sign*cos(angle/2).toFloat())
        for (period in listOf(10,20,40)) {
            val sensor = VirtualGyro(Sensor.TYPE_ROTATION_VECTOR, false)
            val t = 500_000_000L
            val step = period * 1_000_000L
            assertNull(sensor.read(turn(PI-.005),t,0))
            val current = turn(PI-.005 + period*.001,-1f)
            val rate = sensor.read(current,t+step,0)!!
            assertEquals(1f,rate.z,.005f)
            assertEquals(0f,rate.x,0f)
            assertNull(sensor.read(current,t+step,0))
            assertNull(sensor.read(turn(1.0),t+1_000_000_000,0))
            assertEquals(GyroReading.ZERO, sensor.read(turn(1.0),t+1_000_000_000+step,0))
        }
    }

    @Test fun badVectorsDoNotProduceTurns() {
        val sensor = VirtualGyro(Sensor.TYPE_GAME_ROTATION_VECTOR,false)
        assertNull(sensor.read(floatArrayOf(0f,0f),1,0))
        assertNull(sensor.read(floatArrayOf(Float.NaN,0f,0f),2,0))
        assertNull(sensor.read(floatArrayOf(0f,0f,0f,1f),3,0))
        assertEquals(GyroReading.ZERO,sensor.read(floatArrayOf(0f,1f,0f,0f),30_000_003,0))
    }

    @Test fun compassNeedsFreshPlausibleDataAndAValidGravityReference() {
        val sensor = VirtualGyro(Sensor.TYPE_ACCELEROMETER,true)
        assertNull(sensor.read(flat,10_000_000L,0))
        sensor.compass(floatArrayOf(0f,44f,0f),20_000_000L)
        assertNull(sensor.read(flat,20_000_000L,0))
        sensor.compass(floatArrayOf(1f,44f,0f),40_000_000L)
        val yaw = sensor.read(flat,40_000_000L,0)!!
        assertTrue(yaw.z in .2f..1.5f)
        sensor.compass(floatArrayOf(0f,300f,0f),50_000_000L)
        assertNull(sensor.read(flat,60_000_000L,0))
        sensor.compass(floatArrayOf(0f,44f,0f),80_000_000L)
        assertNull(sensor.read(flat,500_000_000L,0))
    }

    @Test fun tiltRecentersAndRejectsShakesAndPortraitToLandscapeChanges() {
        val tilt = VirtualGyro(Sensor.TYPE_GRAVITY,false)
        assertEquals(GyroReading.ZERO,tilt.read(flat,1,0))
        assertNull(tilt.read(floatArrayOf(8f,10f,14f),2,0))
        assertEquals(GyroReading.ZERO,tilt.read(floatArrayOf(.16f,.23f,9.8f),3,0))
        val leaned = floatArrayOf(-2f,0f,9.6f)
        assertTrue(tilt.read(leaned,4,0)!!.x>.3f)
        assertEquals(GyroReading.ZERO,tilt.read(flat,5,0))
        assertEquals(GyroReading.ZERO,tilt.read(leaned,6,Surface.ROTATION_90))
        tilt.reset()
        assertEquals(GyroReading.ZERO,tilt.read(leaned,7,0))
    }

    @Test fun phoneFailsOverFromSilentGyroToTiltAndStopsOnDismissal() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val context = activity.get()
        val manager = context.getSystemService(SensorManager::class.java)
        val accel = ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER)
        val physical = ShadowSensor.newInstance(Sensor.TYPE_GYROSCOPE)
        shadowOf(manager).addSensor(physical)
        shadowOf(manager).addSensor(accel)
        val gyro = GyroController(context,{0},{})
        try {
            gyro.start(GyroMode.LT,100,false)
            assertTrue(gyro.diagnostics().contains("METHOD=PHYSICAL"))
            shadowOf(Looper.getMainLooper()).idleFor(501,TimeUnit.MILLISECONDS)
            assertTrue(gyro.diagnostics().contains("METHOD=TILT"))
            fun update(x: Float, time: Long) {
                gyro.onSensorChanged(ShadowSensorManager.createSensorEvent(3).apply {
                    sensor=accel; timestamp=time; values[0]=x;values[2]=9.6f
                })
            }
            update(0f,10_000_000L)
            update(-3f,70_000_000L)
            assertEquals(GamepadState(),gyro.apply(GamepadState()))
            val aim = GamepadState(leftTrigger = .7f)
            assertTrue(gyro.apply(aim).rightX>.2f)
            gyro.calibrate()
            update(-3f,110_000_000L)
            assertEquals(aim,gyro.apply(aim))
            update(0f,160_000_000L)
            assertTrue(gyro.apply(aim).rightX < 0f)
            shadowOf(Looper.getMainLooper()).idleFor(110,TimeUnit.MILLISECONDS)
            assertEquals(aim,gyro.apply(aim))
            gyro.stop()
            assertFalse(shadowOf(manager).hasListener(gyro))
            update(-3f,220_000_000L)
            assertEquals(aim,gyro.apply(aim))
            gyro.start(GyroMode.LT,100,false,method=GyroMethod.TILT)
            update(0f,230_000_000L)
            assertTrue(gyro.apply(aim).rightX < 0f) // restored the sensor's saved tilted centre
        } finally { gyro.stop();activity.pause().stop().destroy() }
    }

    @Test fun tvWithOnlyXinputUsesPlayerOneStickWithoutPhoneAndHonorsMode() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val ctx = activity.get()
        shadowOf(ctx.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK,true)
        val gyro = GyroController(ctx,{0},{})
        try {
            assertEquals(GyroSource.AUTO,PlaybackSettingsStore(ctx).read().gyroSource)
            val packet = ByteArray(20).apply { this[1]=20; this[3]=0x10;this[4]=90;this[11]=32 }
            val raw=UsbXInputParser.parse(packet)!!
            gyro.start(GyroMode.LT,100,false,source=GyroSource.AUTO,controllerId=-1)
            assertTrue(gyro.precision)
            assertFalse(gyro.listening)
            assertEquals(0L,gyro.samplesReceived)
            val out=gyro.applyStick(raw)
            assertTrue(out.rightX in .1f.. .24f)
            assertEquals(raw,out.copy(rightX=raw.rightX))
            assertEquals(raw,gyro.apply(raw)) // The merged input must never be shaped twice.
            val up=raw.copy(leftTrigger=0f)
            assertEquals(up,gyro.applyStick(up))
            gyro.start(GyroMode.LB,100,false,method=GyroMethod.STICK,invertX=true)
            assertEquals(up,gyro.applyStick(up))
            assertTrue(gyro.applyStick(up.copy(buttons=4096)).rightX<0)
            gyro.stop()
            assertEquals(raw,gyro.applyStick(raw))
            gyro.start(GyroMode.ALWAYS,100,false,source=GyroSource.CONTROLLER,method=GyroMethod.PHYSICAL)
            assertFalse(gyro.precision)
        } finally { gyro.stop();activity.pause().stop().destroy() }
    }

    @Test fun stickCurveIsMonotoneSymmetricAndDoesNotQueueReleases() {
        for (sensitivity in 25..300 step 25) {
            var previous=0f
            for (p in 0..1000) {
                val v=p/1000f
                val pad=GamepadState(rightX=v,leftX=-.72f,buttons=0x320, rightTrigger=.78f)
                val shaped=StickPrecision.apply(pad,sensitivity,100,false,false)
                assertEquals(pad,shaped.copy(rightX=v))
                assertTrue(shaped.rightX in previous..1f)
                assertEquals(-shaped.rightX,StickPrecision.apply(pad.copy(rightX=-v),sensitivity,100,false,false).rightX,0f)
                previous=shaped.rightX
            }
            assertEquals(1f,previous,0f)
            assertEquals(GamepadState(),StickPrecision.apply(GamepadState(),sensitivity,100,false,false))
        }
    }

    @Test @Config(sdk=[34]) fun genericMotionNodeIsMatchedByIdAndNeverSharedBetweenIdenticalPads() {
        fun device(id: Int, name: String, sources: Int) = ShadowInputDevice.makeInputDeviceNamed(name).also {
            ReflectionHelpers.setField(it,"mId",id)
            ReflectionHelpers.setField(it,"mVendorId",0x1234)
            ReflectionHelpers.setField(it,"mProductId",0xabcd)
            ReflectionHelpers.setField(it,"mSources",sources)
        }
        for (name in listOf("USB Gamepad","Bluetooth Gamepad")) {
            val pad = device(11,name,InputDevice.SOURCE_JOYSTICK)
            val sensor = device(12,"$name Accelerometer",InputDevice.SOURCE_SENSOR)
            val other = device(13,name,InputDevice.SOURCE_GAMEPAD)
            val rotation = device(14,"$name Gyroscope",InputDevice.SOURCE_SENSOR)
            assertEquals(listOf(pad,sensor,rotation),controllerMotionNodes(listOf(sensor,pad,rotation),11))
            val duplicate = device(15,"$name Gyroscope",InputDevice.SOURCE_SENSOR)
            assertEquals(listOf(pad,sensor),controllerMotionNodes(listOf(sensor,pad,rotation,duplicate),11))
            for (suffix in listOf(" (IMU)", " Motion Sensors", " IMU")) {
                val imu = device(16,name + suffix,InputDevice.SOURCE_SENSOR)
                assertEquals(listOf(pad,imu),controllerMotionNodes(listOf(imu,pad),11))
                assertEquals(listOf(pad),controllerMotionNodes(listOf(pad,other,imu),11))
            }
            assertEquals(listOf(pad,sensor),controllerMotionNodes(listOf(sensor,pad),11))
            assertEquals(listOf(pad),controllerMotionNodes(listOf(pad,other,sensor),11))
            assertTrue(controllerMotionNodes(listOf(pad,sensor),13).isEmpty())
            assertTrue(controllerMotionNodes(listOf(pad,other,sensor),null).isEmpty())
        }
    }

    @Test @Config(sdk=[31], shadows=[SparseInputManagerShadow::class])
    fun androidPadCanSupplyTiltFromAnIndependentImuAndReleasesItAfterDisconnect() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val ctx = activity.get()
        shadowOf(ctx.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK,true)
        val gyro = GyroController(ctx,{ Surface.ROTATION_90 },{})
        val manager = ReflectionHelpers.callStaticMethod<android.hardware.input.InputManager>(
            android.hardware.input.InputManager::class.java,"getInstance")
        val devices = android.util.SparseArray<InputDevice>()
        fun input(id: Int,name: String,source: Int) = ShadowInputDevice.makeInputDeviceNamed(name).also {
            ReflectionHelpers.setField(it,"mId",id)
            ReflectionHelpers.setField(it,"mVendorId",0x1234)
            ReflectionHelpers.setField(it,"mProductId",0x5678)
            ReflectionHelpers.setField(it,"mSources",source)
            devices.put(id,it)
        }
        input(3,"Generic",InputDevice.SOURCE_GAMEPAD)
        val node = input(6,"Generic (IMU)",InputDevice.SOURCE_SENSOR)
        val sensors = ctx.getSystemService(SensorManager::class.java)
        val accel = ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER)
        shadowOf(sensors).addSensor(accel)
        ReflectionHelpers.setField(node,"mMotionRanges", arrayListOf<InputDevice.MotionRange>())
        ReflectionHelpers.setField(node,"mSensorManager",sensors)
        ReflectionHelpers.setField(node,"mHasSensor",true)
        ReflectionHelpers.setField(manager,"mInputDevices",devices)
        try {
            gyro.start(GyroMode.ALWAYS,100,false,source=GyroSource.CONTROLLER,controllerId=3)
            assertTrue(gyro.diagnostics(),gyro.listening)
            assertFalse(gyro.receivingSamples)
            fun move(t: Long, x: Float) {
                gyro.onSensorChanged(ShadowSensorManager.createSensorEvent(3).apply {
                    sensor = accel;timestamp = t; values[0]=x; values[2]=9.7f
                })
            }
            move(10_000_000,0f)
            move(35_000_000,-2f)
            assertTrue(gyro.diagnostics(),gyro.diagnostics().contains("SENSOR_NODE=6"))
            assertEquals(GyroSource.CONTROLLER,gyro.effectiveSource)
            assertTrue(gyro.apply(GamepadState()).rightX>.05f)
            shadowOf(Looper.getMainLooper()).idleFor(700,TimeUnit.MILLISECONDS)
            move(730_000_000,-2f)
            shadowOf(Looper.getMainLooper()).idleFor(600,TimeUnit.MILLISECONDS)
            assertTrue(gyro.listening)
            assertFalse(gyro.precision)
            shadowOf(Looper.getMainLooper()).idleFor(620,TimeUnit.MILLISECONDS)
            assertTrue(gyro.precision)
            assertFalse(gyro.listening)
            assertFalse(shadowOf(sensors).hasListener(gyro))
            devices.clear()
            gyro.stop()
            gyro.start(GyroMode.ALWAYS,100,false,source=GyroSource.CONTROLLER,controllerId=3)
            move(60_000_000,-3f)
            assertFalse(gyro.listening)
            assertEquals(GamepadState(),gyro.apply(GamepadState()))
            assertFalse(shadowOf(sensors).hasListener(gyro))
        } finally { gyro.stop();activity.pause().stop().destroy() }
    }

    @Test fun menusPersistIndependentActivationAndMethodAndDoNotAskForBluetoothPermissions() {
        val activity=Robolectric.buildActivity(Activity::class.java).setup()
        val ctx=activity.get()
        ctx.setContentView(FrameLayout(ctx))
        val store=PlaybackSettingsStore(ctx)
        val panel=PlaybackSettingsPanel(ctx,store,{},{},{},{})
        fun views(view: View): List<View> = listOf(view)+if(view is ViewGroup)
            (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
        fun choose(dialog: ConsoleDialog, text: String) = views(dialog.body).filterIsInstance<TextView>()
            .single { it.isClickable && it.text.contains(text) }.performClick()
        try {
            choose(panel.showGyro(),"Método")
            choose(ShadowDialog.getLatestDialog() as ConsoleDialog,"Precisão do analógico")
            val loaded=PlaybackSettingsStore(ctx).read()
            assertEquals(GyroMode.OFF,loaded.gyroMode)
            assertEquals(GyroMethod.STICK,loaded.gyroMethod)
            assertNull(shadowOf(ctx).lastRequestedPermission)
        } finally { ShadowDialog.getLatestDialog()?.dismiss();activity.pause().stop().destroy() }
    }
}
