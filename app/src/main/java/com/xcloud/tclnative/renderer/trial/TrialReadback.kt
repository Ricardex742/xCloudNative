package com.xcloud.tclnative.renderer.trial

import android.graphics.Bitmap
import android.os.Handler
import android.view.PixelCopy
import android.view.SurfaceView
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.ceil
import kotlin.math.log10

internal suspend fun copySurface(view: SurfaceView, bitmap: Bitmap, owner: Handler): Boolean =
    suspendCancellableCoroutine { continuation ->
        // PixelCopy owns the destination until its callback, even if the trial is cancelled.
        PixelCopy.request(view, bitmap, { status ->
            if (continuation.isActive) continuation.resume(status == PixelCopy.SUCCESS)
        }, owner)
    }

internal fun marker(frame: Bitmap, fromBottom: Boolean = false): Int? {
    val margin = frame.height / 32
    val row = if (fromBottom) frame.height - 1 - margin else margin
    fun value(cell: Int): Int? {
        val pixel = frame.getPixel((2*cell+1)*frame.width/20, row)
        return when ((pixel shr 8) and 255) {
            in 0..64 -> 0
            in 192..255 -> 1
            else -> null
        }
    }
    if (value(0) != 0 || value(9) != 1) return null
    var id = 0
    for (bit in 0..7) id = id or ((value(bit+1) ?: return null) shl bit)
    return id.takeIf { it < 240 }
}

internal fun percentile95(samples: List<Double>): Double? =
    if (samples.isEmpty()) null else samples.sorted()[ceil(samples.size * .95).toInt()-1]

internal fun surfacePsnr(frame: Bitmap, reference: Bitmap): Double {
    val w = frame.width
    require(w == reference.width && frame.height == reference.height)
    val a = IntArray(w)
    val b = IntArray(w)
    var squared = 0L
    val margin = frame.height / 12 // Keep the same region even when a surface inverts the marker.
    for (y in margin until frame.height - margin) {
        frame.getPixels(a, 0, w, 0, y, w, 1)
        reference.getPixels(b, 0, w, 0, y, w, 1)
        for (x in a.indices) {
            val r = ((a[x] shr 16) and 255) - ((b[x] shr 16) and 255)
            val g = ((a[x] shr 8) and 255) - ((b[x] shr 8) and 255)
            val blue = (a[x] and 255) - (b[x] and 255)
            squared += r*r + g*g + blue*blue
        }
    }
    check(squared > 0) { "Unexpected lossless readback" }
    return 10 * log10(255.0*255*w*(frame.height-2*margin)*3/squared)
}

// Only a reproducible inversion specific to FSR qualifies. Require the
// same decoder and a correctly oriented control in both trial orders.
internal fun proposedReversal(rows: List<org.json.JSONObject>): Boolean? {
    val pairs = rows.groupBy { it.optString("path") }
    if (rows.size != 2 * TrialPath.entries.size || rows.any { it.has("error") } ||
        rows.map { it.optString("decoder") }.distinct().size != 1 ||
        rows.first().optString("decoder").isEmpty()) return null
    for (path in TrialPath.entries) {
        val pair = pairs[path.name] ?: return null
        if (pair.size != 2 || pair.any { path.rejection(it) != null ||
                !it.has("verticallyInverted") || it.optBoolean("verticallyInverted") != (path == TrialPath.FSR1)
            }) return null
    }
    val fsr = pairs.getValue(TrialPath.FSR1.name)
    if (fsr.any { !it.has("reversedRows") } || fsr[0].getBoolean("reversedRows") != fsr[1].getBoolean("reversedRows")) return null
    return !fsr.first().getBoolean("reversedRows")
}

internal fun confirmsOrientation(row: org.json.JSONObject, proposed: Boolean, decoder: String): Boolean =
    row.optString("path") == TrialPath.FSR1.name && row.optString("decoder") == decoder &&
        !row.has("error") && TrialPath.FSR1.rejection(row) == null &&
        !row.optBoolean("verticallyInverted", true) && row.optBoolean("reversedRows", !proposed) == proposed &&
        row.optDouble("surfacePsnr") >= 20.0
