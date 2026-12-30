package com.xcloud.tclnative.webrtc

import kotlin.math.abs

/** Slots remain stable until a device disconnects; input from different players is never merged. */
class ControllerRouter {
    private val identities = mutableMapOf<ControllerSource, String>()
    private val previousSlots = mutableMapOf<String, Int>()

    fun makePrimary(source: ControllerSource): Boolean {
        if (reserveTouch) return false
        val oldSlot = existingSlot(source)
        if (oldSlot == 0) return true
        val replacement = oldSlot ?: (1..3).firstOrNull { coOp && devices[it] == null }
        if (replacement != null) devices[replacement] = devices[0]
        devices[0] = source
        reset()
        return true
    }
    // Keep the four slots authoritative. Motion and button dispatch can look
    // up either direction without allocating a map iterator or a source key.
    private val devices = arrayOfNulls<ControllerSource>(4)
    private val states=Array(4) { GamepadState() }
    private val androidKeys = Array(4) { mutableMapOf<Pair<Int, Int>, Int>() }
    private val androidKeyMasks = IntArray(4)
    private val androidHatMasks = IntArray(4)
    private val androidTriggers = Array(4) { AndroidTriggerState() }
    var coOp=false
        private set
    private var virtual=GamepadState()
    private var xboxButtonPressed = false
    private var reserveTouch=false
    val reservesPlayerOne get()=reserveTouch
    fun beginSession(enabled: Boolean, touchPlayerOne: Boolean = false) { devices.fill(null); identities.clear(); previousSlots.clear(); coOp=enabled; reserveTouch=enabled && touchPlayerOne; reset() }
    fun slot(deviceId: Int, descriptor: String? = null): Int? {
        val source = ControllerSource.Android(deviceId)
        if (!descriptor.isNullOrBlank()) {
            identities[source] = descriptor
            val preferred = previousSlots.remove(descriptor)
            if (preferred != null && devices[preferred] == null && source !in devices) {
                devices[preferred] = source
                resetSlot(preferred)
            }
        }
        return slot(source)
    }
    fun slot(source: ControllerSource): Int? = existingSlot(source) ?: ((if(reserveTouch) 1 else 0) until (if(coOp) 4 else 1))
        .firstOrNull { devices[it] == null }?.also {
            devices[it]=source
            // An unassigned slot may contain fallback directional input from a remote.
            resetSlot(it)
        }
    fun sourceFor(slot: Int): ControllerSource? = devices.getOrNull(slot)
    fun existingSlot(source: ControllerSource): Int? = devices.indexOf(source).takeIf { it >= 0 }
    internal fun androidSlot(deviceId: Int): Int? {
        for (slot in devices.indices) {
            val source = devices[slot]
            if (source is ControllerSource.Android && source.deviceId == deviceId) return slot
        }
        return null
    }
    fun deviceFor(slot: Int): Int? = (sourceFor(slot) as? ControllerSource.Android)?.deviceId
    fun remove(deviceId: Int): Int? = remove(ControllerSource.Android(deviceId))
    fun remove(source: ControllerSource): Int? {
        val identity = identities.remove(source)
        val slot = existingSlot(source) ?: return null
        devices[slot] = null
        if (identity != null) previousSlots[identity] = slot
        resetSlot(slot)
        return slot
    }
    fun attachUsb(source: ControllerSource.Usb,androidId: Int?,aliases: Set<Int> = emptySet()): Int? {
        val existing=existingSlot(source)
        val previous=(aliases+listOfNotNull(androidId)).mapNotNull { remove(it) }
        val target=existing ?: previous.minOrNull()
        if(target!=null) { devices[target]=source;return target }
        return slot(source)
    }
    fun physical(slot: Int) = states[slot]
    fun update(slot: Int, state: GamepadState) { states[slot]=state }
    fun updateAndroidKey(slot: Int, deviceId: Int, keyCode: Int, mask: Int, down: Boolean): Boolean {
        val keys = androidKeys[slot]
        val key = deviceId to keyCode
        val changed = if (down) keys.put(key, mask) != mask else keys.remove(key) != null
        if (!changed) return false
        val previous = androidButtons(slot)
        androidKeyMasks[slot] = keys.values.fold(0, Int::or)
        states[slot] = states[slot].copy(buttons = (states[slot].buttons and previous.inv()) or androidButtons(slot))
        return true
    }
    fun updateAndroidMotion(slot: Int, axes: GamepadState) {
        val previous = androidButtons(slot)
        androidHatMasks[slot] = axes.buttons
        val triggers = androidTriggers[slot]
        triggers.motion(axes.leftTrigger, axes.rightTrigger)
        val buttons = (states[slot].buttons and previous.inv()) or androidButtons(slot)
        states[slot] = if (axes.buttons == buttons && axes.leftTrigger == triggers.leftValue &&
            axes.rightTrigger == triggers.rightValue) axes else axes.copy(
            buttons = buttons,
            leftTrigger = triggers.leftValue, rightTrigger = triggers.rightValue
        )
    }
    internal fun updateAndroidTrigger(slot: Int, deviceId: Int, side: TriggerSide, down: Boolean): Boolean {
        if (androidSlot(deviceId) != slot) return false
        val triggers = androidTriggers[slot]
        if (!triggers.key(side, down)) return false
        states[slot] = states[slot].copy(leftTrigger = triggers.leftValue, rightTrigger = triggers.rightValue)
        return true
    }
    private fun androidButtons(slot: Int) = androidKeyMasks[slot] or androidHatMasks[slot]
    fun virtual(state: GamepadState) { virtual=state }
    fun xboxButton(pressed: Boolean) { xboxButtonPressed = pressed }
    fun combined(slot: Int, physicalOverride: GamepadState? = null): GamepadState {
        val physical = physicalOverride ?: states[slot]
        if (slot != 0) return physical
        val merged = merge(physical, virtual)
        return if (xboxButtonPressed) merged.copy(buttons = merged.buttons or XBOX_BUTTON) else merged
    }
    private fun resetSlot(slot: Int) {
        states[slot] = GamepadState()
        androidKeys[slot].clear()
        androidKeyMasks[slot] = 0
        androidHatMasks[slot] = 0
        androidTriggers[slot] = AndroidTriggerState()
    }
    fun reset() {
        states.indices.forEach(::resetSlot)
        virtual = GamepadState()
        xboxButtonPressed = false
    }
    companion object {
        const val XBOX_BUTTON = 2
        private val neutral = GamepadState()
        fun merge(physical: GamepadState, virtual: GamepadState): GamepadState {
            if (virtual == neutral && physical.leftTrigger >= 0f && physical.rightTrigger >= 0f) return physical
            fun axis(a: Float,b: Float) = if(abs(b)>abs(a)) b else a
            return physical.copy(buttons=physical.buttons or virtual.buttons,
                leftX=axis(physical.leftX,virtual.leftX),leftY=axis(physical.leftY,virtual.leftY),
                rightX=axis(physical.rightX,virtual.rightX),rightY=axis(physical.rightY,virtual.rightY),
                leftTrigger=maxOf(physical.leftTrigger,virtual.leftTrigger),rightTrigger=maxOf(physical.rightTrigger,virtual.rightTrigger))
        }
    }
}
