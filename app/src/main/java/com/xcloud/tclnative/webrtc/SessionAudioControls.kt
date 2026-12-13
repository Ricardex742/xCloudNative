package com.xcloud.tclnative.webrtc

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioTrack
import android.media.audiofx.AudioEffect
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.os.Build
import org.webrtc.audio.JavaAudioDeviceModule

internal data class Tone(val bass: Int = 0, val middle: Int = 0, val treble: Int = 0, val night: Boolean = false) {
    fun level(hz: Int) = when {
        hz < 300 -> bass
        hz < 4000 -> middle
        else -> treble
    }.coerceIn(-6, 6)
    fun save(context: Context) {
        context.getSharedPreferences("sound", Context.MODE_PRIVATE).edit()
            .putInt("low", bass).putInt("mid", middle).putInt("high", treble).putBoolean("night", night).apply()
    }

    companion object {
        fun read(context: Context) = context.getSharedPreferences("sound", Context.MODE_PRIVATE).let {
            Tone(it.getInt("low",0),it.getInt("mid",0),it.getInt("high",0),it.getBoolean("night",false))
        }
    }
}

/** WebRTC M137 only exposes a preferred input. Resolve its playback track once per start.
 * Only the game's own audio session may receive effects. */
internal class SessionAudioControls(private val context: Context) {
    private var module: JavaAudioDeviceModule? = null
    private var track: AudioTrack? = null
    private val effects = mutableListOf<AudioEffect>()
    @Volatile var effectStatus = "Original"
        private set

    @Synchronized fun started(audio: JavaAudioDeviceModule) {
        module = audio
        track = runCatching {
            val output = audio.javaClass.getField("audioOutput").get(audio)
            output.javaClass.getDeclaredField("audioTrack").apply { isAccessible = true }.get(output) as? AudioTrack
        }.getOrNull()
        applyTone(Tone.read(context))
    }

    @Synchronized fun route(input: Boolean, device: AudioDeviceInfo?): Boolean = runCatching {
        if (input) {
            checkNotNull(module).setPreferredInputDevice(device)
            true
        } else track?.setPreferredDevice(device) == true
    }.getOrDefault(false)

    @Synchronized fun output() = runCatching { track?.routedDevice?.let(::deviceLabel) }.getOrNull()

    @Synchronized fun applyTone(tone: Tone) {
        clearEffects()
        effectStatus = "Original"
        if (tone == Tone()) return
        val session = track?.audioSessionId ?: 0
        if (session <= 0) {
            effectStatus = "Sessão de áudio indisponível"
            return
        }
        val active = mutableListOf<String>()
        if (tone.bass != 0 || tone.middle != 0 || tone.treble != 0) {
            runCatching {
                val eq = Equalizer(0,session)
                effects.add(eq)
                val limits = eq.bandLevelRange
                for (index in 0 until eq.numberOfBands.toInt()) {
                    val band = index.toShort()
                    val level = tone.level(eq.getCenterFreq(band) / 1000) * 100
                    eq.setBandLevel(band, level.coerceIn(limits[0].toInt(),limits[1].toInt()).toShort())
                }
                eq.enabled = true
                check(eq.enabled)
            }.onSuccess { active.add("Equalizador ativo") }.onFailure { active.add("Equalizador indisponível") }
        }
        if (tone.night && Build.VERSION.SDK_INT >= 28) {
            runCatching {
                val config = DynamicsProcessing.Config.Builder(DynamicsProcessing.VARIANT_FAVOR_TIME_RESOLUTION,
                    2,false,0,false,0,false,0,true)
                    .setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true,true,0,3f,120f,5f,-15f,4f)).build()
                val limiter = DynamicsProcessing(0,session,config)
                effects.add(limiter)
                limiter.enabled = true
                check(limiter.enabled)
            }.onSuccess { active.add("Modo noite ativo") }.onFailure { active.add("Modo noite indisponível") }
        }
        effectStatus = active.joinToString(" · ")
    }

    private fun clearEffects() {
        effects.forEach { runCatching { it.release() } }
        effects.clear()
    }
    @Synchronized fun close() {
        clearEffects()
        track = null
        module = null
    }

    companion object {
        fun deviceLabel(device: AudioDeviceInfo): String {
            val type = when (device.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth"
                AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC -> "HDMI"
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Alto-falante"
                AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Microfone"
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Fone"
                AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB"
                else -> "Áudio"
            }
            return "$type · ${device.productName}"
        }
    }
}
