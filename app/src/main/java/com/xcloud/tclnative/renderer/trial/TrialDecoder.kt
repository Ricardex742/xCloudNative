package com.xcloud.tclnative.renderer.trial

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Process
import android.view.Surface
import com.xcloud.tclnative.R
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.locks.LockSupport
import kotlin.math.roundToInt

/** The decoder, bitstream and input clock are identical across all three presentations. */
internal class TrialDecoder(private val context: Context) : AutoCloseable {
    val queuedNs = AtomicLongArray(240)
    var codecName = ""
        private set
    var cpuMsPerSecond = Double.NaN
        private set
    private var codec: MediaCodec? = null

    suspend fun play(target: Surface) {
        val extractor = MediaExtractor()
        try {
            context.resources.openRawResourceFd(R.raw.renderer_trial).use {
                extractor.setDataSource(it.fileDescriptor, it.startOffset, it.length)
            }
            extractor.selectTrack(0)
            val format = extractor.getTrackFormat(0)
            codecName = requireNotNull(MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format))
            format.setInteger(MediaFormat.KEY_PRIORITY, 0)
            val decoder = MediaCodec.createByCodecName(codecName).also { codec = it }
            decoder.configure(format, target, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var cpuStart = 0L
            var wallStart = 0L
            var inputs = 0
            val epoch = System.nanoTime()
            while (true) {
                currentCoroutineContext().ensureActive()
                check(System.nanoTime() - epoch < 20_000_000_000L) { "Decoder timeout" }
                val pts = if (inputDone) -1 else extractor.sampleTime
                if (!inputDone && (pts < 0 || System.nanoTime() >= epoch + pts * 1000)) {
                    val index = decoder.dequeueInputBuffer(0)
                    if (index >= 0) {
                        if (pts < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val frame = (pts * 60.0 / 1_000_000).roundToInt()
                            check(frame == inputs && frame in 0 until queuedNs.length()) { "Unexpected clip timestamp" }
                            val buffer = checkNotNull(decoder.getInputBuffer(index))
                            buffer.clear()
                            val size = extractor.readSampleData(buffer, 0)
                            check(size > 0)
                            val now = System.nanoTime()
                            if (frame == 25) {
                                cpuStart = Process.getElapsedCpuTime()
                                wallStart = now
                            }
                            if (frame == 105) {
                                cpuMsPerSecond = (Process.getElapsedCpuTime() - cpuStart) * 1e9 / (now - wallStart)
                            }
                            queuedNs.set(frame, now)
                            decoder.queueInputBuffer(index, 0, size, pts, 0)
                            inputs++
                            extractor.advance()
                        }
                    }
                }
                val output = decoder.dequeueOutputBuffer(info, 1000)
                if (output >= 0) {
                    decoder.releaseOutputBuffer(output, info.size > 0)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (!inputDone && pts > 0) {
                    LockSupport.parkNanos((epoch + pts * 1000 - System.nanoTime()).coerceIn(0, 2_000_000))
                }
            }
            check(inputs == queuedNs.length())
        } finally {
            extractor.release()
        }
    }

    override fun close() {
        codec?.let { try { it.stop() } finally { it.release() } }
        codec = null
    }
}
