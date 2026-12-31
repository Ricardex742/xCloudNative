package com.xcloud.tclnative.webrtc

import com.xcloud.tclnative.i18n.UiText

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal object AudioSamplePolicy {
    fun keepPeakCallback(trial: Boolean, initialGain: Int) = !trial || initialGain > 100
    fun liveGain(hasPeakCallback: Boolean, requested: Int) = requested.coerceIn(0, if (hasPeakCallback) 300 else 100)
}

/** Keep only one main-thread update queued. The task reads the live gain when executed. */
internal class AudioGainUpdates(private val post: (Runnable) -> Boolean, applyLatest: () -> Unit) {
    private val pending = AtomicBoolean()
    private val task = Runnable {
        pending.set(false)
        applyLatest()
    }

    fun schedule() {
        if (pending.compareAndSet(false, true) && !post(task)) pending.set(false)
    }
}

/** Slow gain increase and fast reduction based on rendered PCM peaks; never buffers audio. */
class AudioPeakGuard {
    @Volatile var requested=100
        private set
    @Volatile var effective=1.0
        private set
    private var peak=0
    private var silentWindow=false
    private var lastUpdate=0L
    @Volatile var measured=true
        private set
    @Synchronized fun set(percent: Int) {
        requested=percent.coerceIn(0,300)
        effective=if(requested<=100) requested/100.0 else effective.coerceIn(1.0,requested/100.0)
        peak=0
        silentWindow=false
    }
    @Synchronized fun observe(bytes: ByteArray,format: Int,nowMs: Long): Boolean {
        if(requested<=100) return false
        if (format != 2) {
            peak = 0
            silentWindow = false
            measured = false
            val changed = effective != 1.0
            effective = 1.0
            return changed
        }
        measured=true
        var value = peak
        var index = 0
        while (index + 1 < bytes.size) {
            val sample = (bytes[index].toInt() and 255) or (bytes[index + 1].toInt() shl 8)
            value = max(value, abs(sample))
            if (value >= CLIP) break
            index += 2
        }
        // A saturating block already determines the reduction. Drop the
        // boost immediately, without adding a frame or posting every block.
        if (nowMs - lastUpdate < 100 && (value < CLIP || effective <= 1.0)) {
            peak = value
            return false
        }
        lastUpdate = nowMs
        val previous = effective
        val normalized = value / 32768.0
        effective = when {
            value >= CLIP -> min(1.0, effective * .5)
            normalized > .94 -> max(.1, effective * .92 / normalized)
            // Repeated all-zero PCM windows do not establish headroom.
            // Hold the current gain until actual samples return.
            value == 0 && silentWindow -> previous
            else -> min(requested / 100.0, effective + .04)
        }
        silentWindow = value == 0
        peak = 0
        return abs(previous-effective)>.001
    }
    private companion object {
        const val CLIP = 32736 // first absolute PCM16 value above 99.9% of full scale
    }

    fun diagnostics()=UiText.text("Ganho solicitado: {0}% • aplicado: {1}% • redução adaptativa de picos: {2}",UiText.nested(requested),UiText.nested((effective*100).toInt()),UiText.nested(if(measured) UiText.text("disponível") else UiText.text("formato indisponível; limitado a 100%")))
}
