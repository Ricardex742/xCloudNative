package com.xcloud.tclnative.webrtc

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import org.webrtc.audio.JavaAudioDeviceModule

object MicrophonePolicy {
    fun canCapture(enabled: Boolean,supported: Boolean,negotiated: Boolean,foreground: Boolean,permission: Boolean): Boolean =
        enabled && supported && negotiated && foreground && permission
}

internal enum class MicrophoneCapture(val label: String) {
    AUTO("Automático"), SYSTEM("Padrão do Android"), SOFTWARE("Compatível · efeitos por software");

    fun usesSoftware(sdk: Int = Build.VERSION.SDK_INT, brand: String = Build.BRAND,
                     manufacturer: String = Build.MANUFACTURER): Boolean =
        this == SOFTWARE || (this == AUTO && sdk >= 36 &&
            (brand.equals("realme", true) || manufacturer.equals("realme", true)))

    fun configure(builder: JavaAudioDeviceModule.Builder, software: Boolean) = builder.apply {
        if (software) {
            // Keep the recorder in WebRTC. Avoid the vendor's voice-call DSP path.
            setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            setUseHardwareAcousticEchoCanceler(false)
            setUseHardwareNoiseSuppressor(false)
        }
    }

    fun save(context: Context) {
        context.getSharedPreferences("sound", Context.MODE_PRIVATE).edit().putString("capture", name).apply()
    }

    companion object {
        fun read(context: Context): MicrophoneCapture {
            val saved = context.getSharedPreferences("sound", Context.MODE_PRIVATE).getString("capture", null)
            return entries.firstOrNull { it.name == saved } ?: AUTO
        }
    }
}
