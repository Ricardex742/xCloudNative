package com.xcloud.tclnative.webrtc

import com.xcloud.tclnative.i18n.UiText

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.Surface
import androidx.annotation.RequiresApi
import com.xcloud.tclnative.settings.DevicePlatform
import com.xcloud.tclnative.settings.GyroMethod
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
    internal fun tilt(x: Float, y: Float, sensitivity: Int, sensitivityY: Int) =
        aim(x, .008f * sensitivity.coerceIn(25,300)) to aim(y, .008f * sensitivityY.coerceIn(25,300))

    private fun aim(axis: Float,gain: Float) =
        if(kotlin.math.abs(axis)<.025f) 0f else (axis*gain).coerceIn(-1f,1f)
}

/** Some Android drivers expose buttons and their IMU as two InputDevices. */
@RequiresApi(Build.VERSION_CODES.S)
internal fun controllerMotionNodes(devices: List<InputDevice>, controllerId: Int?): List<InputDevice> {
    val physical = devices.filterNot { it.isVirtual }
    val gamepads = physical.filter { AndroidGamepadPolicy.supportsGamepad(it.sources) }
    if (controllerId == null && gamepads.size > 1) return emptyList()
    val sensors = physical.filter { it.supportsSource(InputDevice.SOURCE_SENSOR) && it !in gamepads }
    fun sameModel(a: InputDevice, b: InputDevice) = a.vendorId == b.vendorId && a.productId == b.productId &&
        a.name.equals(b.name, ignoreCase = true)

    return gamepads.filter { controllerId == null || it.id == controllerId }.flatMap { gamepad ->
        // Two identical controllers can have indistinguishable sensor nodes. Keep their inputs separate.
        if (gamepads.count { sameModel(gamepad, it) } != 1) return@flatMap listOf(gamepad)
        val names = listOf("Motion Sensor", "Motion Sensors", "IMU", "Accelerometer", "Gyroscope", "Sensor", "Sensors")
        val companions = sensors.filter { node ->
            node.vendorId == gamepad.vendorId && node.productId == gamepad.productId &&
                (node.name.equals(gamepad.name, ignoreCase = true) || names.any { suffix ->
                    node.name.equals("${gamepad.name} $suffix", ignoreCase = true) ||
                        node.name.equals("${gamepad.name} ($suffix)", ignoreCase = true)
                })
        }
        // A controller may expose acceleration and rotation on distinct nodes.
        // Discard indistinguishable duplicates instead of picking the first by enumeration order.
        listOf(gamepad) + companions.filter { node -> companions.count { sameModel(node, it) } == 1 }
    }
}

class GyroController(context: Context,private val rotation: () -> Int,private val changed: () -> Unit): SensorEventListener {
    private data class Registration(val manager: SensorManager, val sensor: Sensor,
                                    val deviceId: Int?, val calibrationKey: String,
                                    val method: GyroMethod, val field: Sensor? = null) {
        val source get() = if (deviceId == null) GyroSource.DEVICE else GyroSource.CONTROLLER
        val key get() = Triple(deviceId, sensor.type, field != null)
    }
    private data class Request(val mode: GyroMode, val sensitivity: Int, val source: GyroSource,
                               val controllerId: Int?, val sensitivityY: Int, val invertX: Boolean, val invertY: Boolean,
                               val method: GyroMethod)

    private val television = DevicePlatform.read(context).television
    private var virtual: VirtualGyro? = null
    private var saveCenter = false
    private var inventory = ""
    var precision = false
        private set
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
    private val silentSensors = mutableSetOf<Triple<Int?, Int, Boolean>>()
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
            if (precision) changed()
        }
    }
    // Some TV drivers accept registration but stop reporting after the first events.
    // Keep one timer per active controller, never queue a timer for every sample.
    private var lastPadSample = 0L
    private val checkPad = object : Runnable {
        override fun run() {
            if (!listening) return
            val remaining = 1_200L - (SystemClock.uptimeMillis() - lastPadSample)
            if (remaining > 0) handler.postDelayed(this, remaining) else retry.run()
        }
    }
    private fun received() {
        if (!receivingSamples) handler.removeCallbacks(retry)
        if (television && request?.method == GyroMethod.AUTO && effectiveSource == GyroSource.CONTROLLER) {
            if (!receivingSamples) {
                handler.removeCallbacks(checkPad)
                handler.postDelayed(checkPad, 1_200L)
            }
            lastPadSample = SystemClock.uptimeMillis()
        }
        receivingSamples = true
        samplesReceived++
    }
    var status=UiText.text("Giroscópio: desligado")
        private set
    fun resetDiagnostics() { samplesReceived=0;motionSamples=0;lastSensorNode=null;retries=0 }
    fun diagnostics() = "$status | GYROSCOPE/SOURCE=${effectiveSource?.name ?: "n/d"}; REQUESTED=${request?.source?.name ?: "n/d"}; SAMPLES=$samplesReceived; MOTION=$motionSamples; SENSOR_NODE=${lastSensorNode ?: "n/d"}; INVERT_Y=${request?.invertY}; RETRIES=$retries; METHOD=${if (precision) GyroMethod.STICK else registration?.method}; REQUESTED_METHOD=${request?.method}; NODES=$inventory"
    val listening get() = registration!=null
    fun start(mode: GyroMode,sensitivity: Int,nativeTouch: Boolean,allowNativeTouch: Boolean=false,
              source: GyroSource=GyroSource.DEVICE,controllerId: Int?=null,invertY: Boolean=false,
              sensitivityY: Int=sensitivity,invertX: Boolean=false,method: GyroMethod=GyroMethod.AUTO) {
        val next = if (mode == GyroMode.OFF || nativeTouch && !allowNativeTouch) null
            else Request(mode, sensitivity, source, controllerId, sensitivityY, invertX, invertY, method)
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

    fun applyStick(physical: GamepadState): GamepadState {
        if (!precision || !GyroAim.active(mode,physical)) return physical
        val config = request ?: return physical
        return StickPrecision.apply(physical,config.sensitivity,config.sensitivityY,config.invertX,config.invertY)
    }

    private fun enableStick(config: Request) {
        mode = config.mode
        precision = true
        status = UiText.text("Precisão do analógico")
    }

    private fun register(request: Request) {
        attempts++
        if (request.method == GyroMethod.STICK) {
            enableStick(request)
            return
        }
        val usePad = request.source != GyroSource.DEVICE
        val useDevice = request.source == GyroSource.DEVICE || request.source == GyroSource.AUTO && !television
        val controller = if (usePad) findSensors(request, true) else emptyList()
        val device = if (useDevice) findSensors(request, false) else emptyList()
        val candidates = controller + device
        inventory = candidates.joinToString(",") { "${it.deviceId ?: "local"}/${it.sensor.type}" + if (it.field != null) "+2" else "" }
        val untried = candidates.filterNot { it.key in silentSensors }
        val allowStick = television && usePad && request.method == GyroMethod.AUTO
        val retryOrder = if (untried.isEmpty() && !allowStick) candidates else untried
        val active = retryOrder.firstOrNull { next ->
            val ok = runCatching {
                next.manager.registerListener(this, next.sensor, 10_000, handler) &&
                    (next.field == null || next.manager.registerListener(this, next.field, 20_000, handler))
            }.getOrDefault(false)
            if (!ok) runCatching { next.manager.unregisterListener(this) }
            ok
        }
        if (active == null && allowStick) {
            // Only applied if a physical pad actually supplies player one's axes.
            enableStick(request)
            return
        }
        status = when {
            active != null -> {
                mode = request.mode
                registration = active
                lastSensorNode = active.deviceId
                if (active.method == GyroMethod.PHYSICAL) measuredBias = calibrations.read(active.calibrationKey)
                else virtual = VirtualGyro(active.sensor.type, active.field != null).also { decoder ->
                    if (decoder.tilt) {
                        val orientation = if (active.source == GyroSource.CONTROLLER) Surface.ROTATION_0 else rotation()
                        calibrations.readTilt(active.calibrationKey,orientation)?.let { decoder.restoreCenter(it,orientation) }
                    }
                }
                val extra = active.field?.let { " + ${it.name}" }.orEmpty()
                UiText.join(active.method.label, " • ${active.sensor.name}$extra")
            }
            candidates.isNotEmpty() -> UiText.text("Giroscópio: registro recusado pelo Android")
            usePad && !useDevice -> UiText.text("Giroscópio: sensor do controle indisponível")
            else -> UiText.text("Giroscópio: aparelho sem sensor")
        }
        val mayAppear = usePad && Build.VERSION.SDK_INT >= 31
        val retryLimit = (candidates.size + 1).coerceIn(3, 24)
        if (attempts < retryLimit && (candidates.isNotEmpty() || mayAppear)) {
            handler.postDelayed(retry, if (attempts == 1) 500 else 1_000)
        }
    }

    fun calibrate() {
        if (!receivingSamples) return
        virtual?.let {
            it.reset()
            saveCenter = it.tilt
            receivingSamples = false
            updateAxes(0f to 0f)
            calibrationStatus = UiText.text("Centro redefinido")
            return
        }
        calibration = GyroCalibration()
        calibrationStatus = UiText.text("Calibrando… mantenha o sensor imóvel.")
        handler.removeCallbacks(calibrationTimeout)
        handler.postDelayed(calibrationTimeout, 5_000)
        updateAxes(0f to 0f)
    }

    fun apply(base: GamepadState): GamepadState {
        if(precision || !GyroAim.active(mode,base)) return base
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
        if (mode == GyroMode.OFF || event.values.size < 3) return
        val values = event.values
        if (active.field != null && event.sensor === active.field) {
            virtual?.compass(values,event.timestamp)
            return
        }
        if (event.sensor !== sensor) return
        virtual?.let { decoder ->
            val orientation = if (active.source == GyroSource.CONTROLLER) Surface.ROTATION_0 else rotation()
            val motion = decoder.read(values,event.timestamp,orientation) ?: return
            received()
            if (saveCenter) decoder.center()?.let { unit ->
                calibrations.writeTilt(active.calibrationKey,orientation,unit)
                saveCenter = false
                calibrationStatus = UiText.text("Calibração salva para este sensor.")
            }
            val next = if (decoder.tilt) GyroAim.tilt(motion.x,motion.y,config.sensitivity,config.sensitivityY)
                else GyroAim.axes(motion.x,motion.y,orientation,config.sensitivity,motion.z,active.source,config.sensitivityY)
            deliver(next)
            return
        }
        val raw = GyroReading(values[0], values[1], values[2])
        val reading = if (sensor.type == Sensor.TYPE_GYROSCOPE_UNCALIBRATED && values.size >= 6)
            raw - GyroReading(values[3], values[4], values[5]) else raw
        if (!reading.finite) return
        received()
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
        deliver(next)
    }
    private fun deliver(next: Pair<Float,Float>) {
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
        inventory = ""
        handler.removeCallbacks(retry)
        unregister()
        status=UiText.text("Giroscópio: desligado")
    }

    private fun unregister() {
        val previous = registration
        registration = null
        // Drop both halves of a compass pair, even on a method change.
        previous?.let { runCatching { it.manager.unregisterListener(this) } }
        virtual = null
        saveCenter = false
        precision = false
        handler.removeCallbacks(checkPad)
        handler.removeCallbacks(expire)
        handler.removeCallbacks(calibrationTimeout)
        receivingSamples = false
        calibration = null
        calibrationStatus = null
        mode=GyroMode.OFF
        updateAxes(0f to 0f)
    }
    private fun findSensors(config: Request, pad: Boolean): List<Registration> {
        fun find(manager: SensorManager?, device: InputDevice? = null): List<Registration> {
            if (manager == null) return emptyList()
            val descriptor = device?.descriptor ?: "device"
            fun sensor(type: Int) = runCatching { manager.getDefaultSensor(type) }.getOrNull()
            return buildList {
                fun offer(type: Int, method: GyroMethod, field: Sensor? = null) {
                    if (config.method != GyroMethod.AUTO && config.method != method) return
                    val primary = sensor(type) ?: return
                    add(Registration(manager,primary,device?.id,"$descriptor/$type/${primary.name}",method,field))
                }
                offer(Sensor.TYPE_GYROSCOPE,GyroMethod.PHYSICAL)
                offer(Sensor.TYPE_GYROSCOPE_UNCALIBRATED,GyroMethod.PHYSICAL)
                offer(Sensor.TYPE_GAME_ROTATION_VECTOR,GyroMethod.VIRTUAL)
                offer(Sensor.TYPE_ROTATION_VECTOR,GyroMethod.VIRTUAL)
                offer(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR,GyroMethod.VIRTUAL)
                if (config.method == GyroMethod.AUTO || config.method == GyroMethod.VIRTUAL) {
                    sensor(Sensor.TYPE_MAGNETIC_FIELD)?.let { field ->
                        offer(Sensor.TYPE_GRAVITY,GyroMethod.VIRTUAL,field)
                        offer(Sensor.TYPE_ACCELEROMETER,GyroMethod.VIRTUAL,field)
                    }
                }
                offer(Sensor.TYPE_GRAVITY,GyroMethod.TILT)
                offer(Sensor.TYPE_ACCELEROMETER,GyroMethod.TILT)
            }
        }
        if (!pad) return find(deviceManager)
        if (Build.VERSION.SDK_INT < 31) return emptyList()
        val devices = InputDevice.getDeviceIds().asList().mapNotNull { InputDevice.getDevice(it) }
        // USB and Bluetooth HID are both surfaced by InputReader. Prefer a real gyro
        // even when the main node has acceleration and its companion has the IMU.
        return controllerMotionNodes(devices,config.controllerId).flatMap { device ->
            runCatching { find(device.sensorManager,device) }.getOrDefault(emptyList())
        }.sortedBy { it.method.ordinal }
    }
}
