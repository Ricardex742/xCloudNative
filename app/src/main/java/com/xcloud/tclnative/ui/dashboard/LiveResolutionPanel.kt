package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import com.xcloud.tclnative.i18n.FeatureStatus
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.PlaybackSettings
import com.xcloud.tclnative.settings.VideoCodecMode
import com.xcloud.tclnative.settings.VideoMode
import com.xcloud.tclnative.webrtc.StreamResolution

internal object LiveResolutionPanel {
    fun show(context: Context, current: PlaybackSettings, remote: Boolean, active: () -> Boolean,
             receivedResolution: () -> String, back: () -> Unit,
             renegotiate: () -> Unit = {}, canRenegotiate: () -> Boolean = { false },
             select: (StreamResolution) -> Unit): ConsoleDialog {
        val dialog = ConsoleDialog(context, UiText.text("Resolução da transmissão"))
        val requested = UiText.text("Solicitado: {0}", UiText.nested(current.resolution.label))
        dialog.body.addView(dialog.text(requested, 18, true))
        val status = dialog.text(receivedResolution(), 18)
        dialog.body.addView(status)
        val retry = dialog.addMenuItem(UiText.text("Reconectar à mesma sessão com esta resolução")) {
            if (active() && canRenegotiate()) renegotiate()
        }
        retry.visibility = android.view.View.GONE
        val refresh = object : Runnable {
            override fun run() {
                if (!active()) { dialog.dismiss(); return }
                status.text = receivedResolution()
                retry.visibility = if (canRenegotiate()) android.view.View.VISIBLE else android.view.View.GONE
                status.postDelayed(this, 1000)
            }
        }
        val limited = current.videoMode == VideoMode.COMPATIBILITY || current.videoCodec == VideoCodecMode.H264_BASELINE
        if (limited) {
            val mode = if (current.videoMode == VideoMode.COMPATIBILITY) current.videoMode.label else current.videoCodec.label
            dialog.body.addView(dialog.text("$mode · 720p", 16))
        }
        for (option in StreamResolution.entries) {
            if (remote && option == StreamResolution.HD_1080_HQ) continue
            val mark = if (option == current.resolution) "✓ " else ""
            val label = if (remote && option == StreamResolution.QHD_1440)
                FeatureStatus.REVIEW.label(option.label) else option.label
            val row = dialog.addMenuItem(mark + label) {
                if (active()) {
                    select(option)
                }
            }
            row.isEnabled = !limited || option == StreamResolution.HD_720
            row.isFocusable = row.isEnabled
            if (!row.isEnabled) row.alpha = 0.5f
            if (option == current.resolution) dialog.focusFirst(row)
        }
        dialog.addAction(UiText.text("Voltar"), back)
        dialog.setOnCancelListener { back() }
        dialog.addCleanup {
            status.removeCallbacks(refresh)
        }
        dialog.show()
        status.post(refresh)
        return dialog
    }
}
