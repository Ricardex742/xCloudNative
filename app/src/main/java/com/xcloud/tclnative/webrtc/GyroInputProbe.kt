package com.xcloud.tclnative.webrtc

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.view.InputDevice

/** Read-only inventory for the test screen. A HID interface does not imply an IMU.
 * InputDevice does not publicly distinguish every Bluetooth pad from USB.
 * Never open, detach or write to the controller just to identify its transport. */
internal object GyroInputProbe {
    fun describe(context: Context, controllerId: Int?, direct: Boolean): String {
        if (direct) return "USB · XInput"
        val pads = InputDevice.getDeviceIds().asSequence().mapNotNull { InputDevice.getDevice(it) }
            .filter { !it.isVirtual && AndroidGamepadPolicy.supportsGamepad(it.sources) }.toList()
        val pad = pads.firstOrNull { controllerId == null || controllerId == it.id } ?: return ""
        val usb = runCatching {
            val manager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
            val candidates = manager?.deviceList?.values.orEmpty()
            val mapped = UsbXInputProtocol.inputDeviceId(pad.vendorId,pad.productId,
                candidates.map { it.vendorId to it.productId }, pads.map { Triple(it.id,it.vendorId,it.productId) })
            val match = candidates.singleOrNull {
                mapped == pad.id && it.vendorId == pad.vendorId && it.productId == pad.productId
            }
            match?.let {
                val interfaces = (0 until it.interfaceCount).map(it::getInterface)
                when {
                    interfaces.any { f -> f.interfaceClass == UsbConstants.USB_CLASS_HID } -> "USB HID"
                    interfaces.any { f -> f.interfaceClass == 0xff && f.interfaceSubclass == 0x5d && f.interfaceProtocol == 1 } -> "USB · XInput"
                    else -> "USB"
                }
            }
        }.getOrNull()
        return "${pad.name} · ${usb ?: "Android (USB / Bluetooth)"}"
    }
}
