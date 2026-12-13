package com.xcloud.tclnative.ui

import com.xcloud.tclnative.R
import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.xcloud.tclnative.ui.dashboard.ConsoleDialog
import kotlinx.coroutines.*
import kotlin.math.abs

/** Local level meter. Never opens a chat channel or persists recorded samples. */
internal class MicrophoneCheck(private val activity: Activity, private val scope: CoroutineScope) {
    private var dialog: ConsoleDialog? = null
    fun close() { dialog?.dismiss() }
    fun start() {
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2207)
            return
        }
        close()
        val page = ConsoleDialog(activity, "Teste local do microfone")
        dialog = page
        val label = page.text("Fale por até 5 segundos.",22)
        page.body.addView(label)
        page.addAction("Fechar") {}
        page.show()
        val job = scope.launch(Dispatchers.IO) {
            val rate = 16000
            val channel = AudioFormat.CHANNEL_IN_MONO
            val format = AudioFormat.ENCODING_PCM_16BIT
            try {
                val size = AudioRecord.getMinBufferSize(rate,channel,format)
                require(size > 0)
                val mic = AudioRecord(MediaRecorder.AudioSource.MIC,rate,channel,format,maxOf(size,6400))
                try {
                    ensureActive()
                    mic.startRecording()
                    check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    val buffer = ShortArray(1600)
                    var peak = 0
                    repeat(50) {
                        ensureActive()
                        val count = mic.read(buffer,0,buffer.size)
                        check(count > 0)
                        var level = 0
                        for (index in 0 until count) level = maxOf(level,abs(buffer[index].toInt()))
                        peak = maxOf(peak, level)
                        val progress = activity.getString(R.string.mic_peak, level * 100 / 32768, peak * 100 / 32768)
                        withContext(Dispatchers.Main) { label.text = progress }
                    }
                    withContext(Dispatchers.Main) { label.text = activity.getString(R.string.mic_done, peak * 100 / 32768) }
                } finally {
                    runCatching { mic.stop() }
                    mic.release()
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                withContext(Dispatchers.Main) { label.setText(R.string.mic_unavailable) }
            }
        }
        page.addCleanup { job.cancel(); dialog = null }
    }
}
