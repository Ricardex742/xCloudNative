package com.xcloud.tclnative.webrtc

import com.xcloud.tclnative.i18n.UiText

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.view.InputDevice
import android.view.Surface
import androidx.annotation.RequiresApi
import com.xcloud.tclnative.settings.GyroMode
import com.xcloud.tclnative.settings.GyroSource
import kotlin.math.hypot

object GyroAim {
    fun active(mode: GyroMode,base: GamepadState)=when(mode) {
        GyroMode.OFF -> false;GyroMode.ALWAYS -> true;GyroMode.LT -> base.leftTrigger>.1f;GyroMode.LB -> base.buttons and 4096!=0
    }
    fun axes(x: Float,y: Float,rotation: Int,sensitivity: Int,z: Float=0f,
             source: GyroSource=GyroSource.DEVICE,sensitivityY: Int=sensitivity): Pair<Float,Float> {
        if(!x.isFinite() || !y.isFinite() || !z.isFinite()) return 0f to 0f
        val gain=.80f * sensitivity.coerceIn(25,300)/100f
        val yaw=if(source==GyroSource.CONTROLLER) -z-y*.65f else when(rotation) {
            Surface.ROTATION_90 -> -x-z*.65f
            Surface.ROTATION_270 -> x-z*.65f
            Surface.ROTATION_180 -> y-z*.65f
            else -> -y-z*.65f
        }
        val pitch=if(source==GyroSource.CONTROLLER) x else when(rotation) {
            Surface.ROTATION_90 -> -y
            Surface.ROTATION_270 -> y
            Surface.ROTATION_180 -> x
            else -> -x
        }
        return aim(yaw,gain) to aim(pitch,.80f * sensitivityY.coerceIn(25,300)/100f)
    }
    private fun aim(axis: Float,gain: Float) =
        if(kotlin.math.abs(axis)<.025f) 0f else (axis*gain).coerceIn(-1f,1f)
}

/** Some Android drivers expose buttons and their IMU as two InputDevices. */
@RequiresApi(Build.VERSION_CODES.S)
internal fun controllerMotionNodes(devices: List<InputDevice>, controllerId: Int?): List<InputDevice> {
    val physical = devices.filterNot { it.isVirtual }
    val gamepads = physical.filter { AndroidGamepadPolicy.supportsGamepad(it.sources) }
    val sensors = physical.filter { it.supportsSource(InputDevice.SOURCE_SENSOR) && it !in gamepads }
    fun sameModel(a: InputDevice, b: InputDevice) = a.vendorId == b.vendorId && a.productId == b.productId &&
        a.name.equals(b.name, ignoreCase = true)

    return gamepads.filter { controllerId == null || it.id == controllerId }.flatMap { gamepad ->
        // Two identical controllers can have indistinguishable sensor nodes. Keep their inputs separate.
        val companion = if (gamepads.count { sameModel(gamepad, it) } == 1) sensors.singleOrNull {
            it.vendorId == gamepad.vendorId && it.productId == gamepad.productId &&
                listOf("", " Motion Sensor", " Motion Sensors", " IMU").any { suffix ->
                    it.name.equals(gamepad.name + suffix, ignoreCase = true)
                }
        } else null
        listOfNotNull(gamepad, companion)
    }
}

class GyroController(context: Context,private val rotation: () -> Int,private val changed: () -> Unit): SensorEventListener {
    private data class Registration(val manager: SensorManager, val sensor: Sensor,
                                    val deviceId: Int?, val calibrationKey: String) {
        val source get() = if (deviceId == null) GyroSource.DEVICE else GyroSource.CONTROLLER
        val key get() = deviceId to sensor.type
    }
    private data class Request(val mode: GyroMode, val sensitivity: Int, val source: GyroSource,
                               val controllerId: Int?, val sensitivityY: Int, val invertX: Boolean, val invertY: Boolean)

    private val calibrations = GyroCalibrationStore(context)
    private var measuredBias = GyroReading.ZERO
    private var calibration: GyroCalibration? = null
    private val calibrationTimeout = Runnable {
        calibration = null
        calibrationStatus = UiText.text("Calibração incompleta. Mantenha o sensor imóvel e tente novamente.")
    }
    var calibrationStatus: String? = null
        private set
    val effectiveSource get() = registration?.source
    var receivingSamples = false
        private set

    private val deviceManager=context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private var registration: Registration? = null
    private var request: Request? = null
    private var attempts = 0
    private val silentSensors = mutableSetOf<Pair<Int?, Int>>()
    private var retries = 0L
    private var mode=GyroMode.OFF
    private var axes=0f to 0f
    var samplesReceived=0L
        private set
    private var motionSamples=0L
    private var lastSensorNode: Int?=null
    private val handler=android.os.Handler(android.os.Looper.getMainLooper())
    private val expire=Runnable { if(listening) updateAxes(0f to 0f) }
    private val retry = Runnable {
        request?.let {
            retries++
            registration?.let { previous -> silentSensors.add(previous.key) }
            unregister()
            register(it)
        }
    }
    var status=UiText.text("Giroscópio: desligado")
        private set
    fun resetDiagnostics() { samplesReceived=0;motionSamples=0;lastSensorNode=null;retries=0 }
    fun diagnostics() = "$status | GYROSCOPE/SOURCE=${effectiveSource?.name ?: "n/d"}; REQUESTED=${request?.source?.name ?: "n/d"}; SAMPLES=$samplesReceived; MOTION=$motionSamples; SENSOR_NODE=${lastSensorNode ?: "n/d"}; INVERT_Y=${request?.invertY}; RETRIES=$retries"
    val listening get() = registration!=null
    fun start(mode: GyroMode,sensitivity: Int,nativeTouch: Boolean,allowNativeTouch: Boolean=false,
              source: GyroSource=GyroSource.DEVICE,controllerId: Int?=null,invertY: Boolean=false,
              sensitivityY: Int=sensitivity,invertX: Boolean=false) {
        val next = if (mode == GyroMode.OFF || nativeTouch && !allowNativeTouch) null
            else Request(mode, sensitivity, source, controllerId, sensitivityY, invertX, invertY)
        if (next != null && request?.copy(invertX = invertX, invertY = invertY) == next) {
            request = next
            return
        }
        stop()
        if(mode==GyroMode.OFF) return
        if(nativeTouch && !allowNativeTouch) { status=UiText.text("Giroscópio: teste com toque nativo desativado");return }
        request = next
        register(checkNotNull(next))
    }

    private fun register(request: Request) {
        attempts++
        val controller = if (request.source != GyroSource.DEVICE) findSensors(GyroSource.CONTROLLER, request.controllerId) else emptyList()
        val device = if (request.source != GyroSource.CONTROLLER) findSensors(GyroSource.DEVICE, null) else emptyList()
        val candidates = controller + device
        val untried = candidates.filterNot { it.key in silentSensors }
        val retryOrder = if (untried.isEmpty()) candidates else untried
        val active = retryOrder.firstOrNull { next ->
            runCatching { next.manager.registerListener(this, next.sensor, 10_000, handler) }.getOrDefault(false)
        }
        status = when {
            active != null -> {
                mode = request.mode
                registration = active
                lastSensorNode = active.deviceId
                measuredBias = calibrations.read(active.calibrationKey)
                UiText.join(UiText.text("Giroscópio: {0}", UiText.nested(mode.label)), " • ${active.sensor.name}")
            }
            candidates.isNotEmpty() -> UiText.text("Giroscópio: registro recusado pelo Android")
            request.source == GyroSource.CONTROLLER -> UiText.text("Giroscópio: sensor do controle indisponível")
            else -> UiText.text("Giroscópio: aparelho sem sensor")
        }
        // Some drivers register a listener successfully before they deliver their first event.
        val mayAppear = request.source != GyroSource.DEVICE && Build.VERSION.SDK_INT >= 31
        val retryLimit = (candidates.size + 1).coerceIn(3, 8)
        if (attempts < retryLimit && (candidates.isNotEmpty() || mayAppear)) {
            handler.postDelayed(retry, if (attempts == 1) 500 else 1_000)
        }
    }

    fun calibrate() {
        if (!receivingSamples) return
        calibration = GyroCalibration()
        calibrationStatus = UiText.text("Calibrando… mantenha o sensor imóvel.")
        handler.removeCallbacks(calibrationTimeout)
        handler.postDelayed(calibrationTimeout, 5_000)
        updateAxes(0f to 0f)
    }

    fun apply(base: GamepadState): GamepadState {
        if(!GyroAim.active(mode,base)) return base
        val magnitude=hypot(axes.first,axes.second).coerceAtMost(1f)
        if(magnitude==0f) return base
        // Counter a small in-game stick dead zone without adding movement at rest.
        val scale=1f + .08f * (1f - magnitude) / magnitude
        val yaw = if (request?.invertX == true) -axes.first else axes.first
        val pitch = if (request?.invertY == true) -axes.second else axes.second
        return base.copy(rightX=(base.rightX+yaw*scale).coerceIn(-1f,1f),
            rightY=(base.rightY+pitch*scale).coerceIn(-1f,1f))
    }
    override fun onSensorChanged(event: SensorEvent) {
        val active = registration ?: return
        val config = request ?: return
        val sensor = active.sensor
        if (mode == GyroMode.OFF || event.sensor !== sensor || event.values.size < 3) return
        val values = event.values
        val raw = GyroReading(values[0], values[1], values[2])
        val reading = if (sensor.type == Sensor.TYPE_GYROSCOPE_UNCALIBRATED && values.size >= 6)
            raw - GyroReading(values[3], values[4], values[5]) else raw
        if (!reading.finite) return
        handler.removeCallbacks(retry)
        receivingSamples = true
        samplesReceived++
        calibration?.let { capture ->
            val bias = capture.add(reading, event.timestamp) ?: return
            calibrations.write(active.calibrationKey, bias)
            measuredBias = bias
            calibration = null
            handler.removeCallbacks(calibrationTimeout)
            calibrationStatus = UiText.text("Calibração salva para este sensor.")
        }
        val motion = reading - measuredBias
        val next = GyroAim.axes(motion.x, motion.y, rotation(), config.sensitivity, motion.z, active.source, config.sensitivityY)
        if(next.first!=0f || next.second!=0f) motionSamples++
        fun smooth(last: Float, value: Float) = if(last * value <= 0f) value else last + (value - last) * .4f
        updateAxes(smooth(axes.first,next.first) to smooth(axes.second,next.second))
        handler.removeCallbacks(expire)
        if(axes.first!=0f || axes.second!=0f) handler.postDelayed(expire,100)
    }
    private fun updateAxes(next: Pair<Float,Float>) {
        if(axes==next) return
        axes=next
        changed()
    }
    override fun onAccuracyChanged(sensor: Sensor?,accuracy: Int) { }
    fun stop() {
        request = null
        attempts = 0
        silentSensors.clear()
        handler.removeCallbacks(retry)
        unregister()
        status=UiText.text("Giroscópio: desligado")
    }

    private fun unregister() {
        val previous = registration
        registration = null
        previous?.let { runCatching { it.manager.unregisterListener(this, it.sensor) } }
        handler.removeCallbacks(expire)
        handler.removeCallbacks(calibrationTimeout)
        receivingSamples = false
        calibration = null
        calibrationStatus = null
        mode=GyroMode.OFF
        updateAxes(0f to 0f)
    }
    private fun findSensors(source: GyroSource, controllerId: Int?): List<Registration> {
        fun find(manager: SensorManager?, device: InputDevice? = null): List<Registration> {
            if (manager == null) return emptyList()
            val descriptor = device?.descriptor ?: "device"
            return listOf(Sensor.TYPE_GYROSCOPE, Sensor.TYPE_GYROSCOPE_UNCALIBRATED).mapNotNull { type ->
                manager.getDefaultSensor(type)?.let { sensor ->
                    Registration(manager, sensor, device?.id, "$descriptor/${sensor.type}/${sensor.name}")
                }
            }
        }
        if(source==GyroSource.DEVICE) return find(deviceManager)
        if(Build.VERSION.SDK_INT<31) return emptyList()
        val devices=InputDevice.getDeviceIds().asSequence().mapNotNull(InputDevice::getDevice).toList()
        return controllerMotionNodes(devices,controllerId).flatMap { device ->
            runCatching { find(device.sensorManager, device) }.getOrDefault(emptyList())
        }
    }
}
