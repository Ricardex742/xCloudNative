package com.xcloud.tclnative.capture

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.GLES20
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import org.webrtc.EglBase
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.audio.JavaAudioDeviceModule.AudioSamples
import java.io.File
import java.nio.ByteBuffer

/** Callbacks hand off bounded work without waiting for the encoder or writing files. */
internal class GameRecording(
    private val file: File,
    context: EglBase.Context,
    source: CaptureSize,
    offerAudio: Boolean,
    private val completed: (Result<RecordingResult>) -> Unit
) : VideoSink {
    private val gate = Any()
    private var clock = RecordingClock(SystemClock.elapsedRealtimeNanos())
    @Volatile private var ready = false
    private val thread = HandlerThread("xCloud recording", android.os.Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
    private val worker = Handler(thread.looper)
    private var accepting = true
    private var queuedVideo = false
    private var queuedAudio = 0
    private var nextVideoNs: Long? = null
    private var dropped = 0
    @Volatile private var audioOffered = offerAudio
    private var writer: RecordingWriter? = null
    private var finished = false

    init {
        worker.post {
            if (!synchronized(gate) { accepting }) return@post
            try {
                writer = RecordingWriter(file, context, source, audioOffered)
                clock = RecordingClock(SystemClock.elapsedRealtimeNanos())
                ready = true
            } catch (error: Exception) {
                finish(error)
            }
        }
    }

    override fun onFrame(frame: VideoFrame) {
        if (!ready) return
        val now = SystemClock.elapsedRealtimeNanos()
        synchronized(gate) {
            val due = nextVideoNs ?: now
            if (!accepting || now + 1_500_000L < due) return
            if (queuedVideo) {
                dropped++
                return
            }
            queuedVideo = true
            nextVideoNs = maxOf(now - 1_500_000L, due) + FRAME_INTERVAL_NS
            frame.retain()
            val scheduled = worker.post {
                try {
                    val target = writer.takeUnless { finished }
                    try {
                        target?.drawFrame(frame)
                    } finally {
                        frame.release()
                    }
                    target?.submitFrame(clock.elapsedUs(now))
                    if (target?.acceptsAudio == false) audioOffered = false
                } catch (error: Exception) {
                    finish(error)
                } finally {
                    synchronized(gate) { queuedVideo = false }
                }
            }
            if (!scheduled) {
                frame.release()
                queuedVideo = false
            }
        }
    }

    fun audio(samples: AudioSamples) {
        if (!ready || !audioOffered || samples.audioFormat != AudioFormat.ENCODING_PCM_16BIT ||
            samples.sampleRate !in 8000..48000 || samples.channelCount !in 1..2 || samples.data.isEmpty()) return
        val now = SystemClock.elapsedRealtimeNanos()
        synchronized(gate) {
            if (!accepting || queuedAudio >= MAX_AUDIO_BLOCKS) return
            queuedAudio++
            val scheduled = worker.post {
                try {
                    if (!finished && audioOffered) writer?.let { target ->
                        target.audio(samples, now, clock)
                        if (!target.acceptsAudio) audioOffered = false
                    }
                } catch (error: Exception) {
                    finish(error)
                } finally {
                    synchronized(gate) { queuedAudio-- }
                }
            }
            if (!scheduled) queuedAudio--
        }
    }

    fun stop() {
        synchronized(gate) {
            if (!accepting) return
            accepting = false
            worker.post { finish(null) }
        }
    }

    private fun finish(error: Exception?) {
        if (finished) return
        finished = true
        ready = false
        val droppedFrames = synchronized(gate) {
            accepting = false
            dropped
        }
        val target = writer
        val result = runCatching {
            if (error != null) throw error
            checkNotNull(target) { "RECORD_NO_VIDEO" }.finish(clock.audioEndUs(), droppedFrames)
        }
        target?.close()
        writer = null
        if (result.isFailure) {
            file.delete()
            Log.w("xCloudCapture", "RECORD/${result.exceptionOrNull()?.javaClass?.simpleName}")
        } else {
            val stats = result.getOrThrow()
            Log.i("xCloudCapture", "RECORD/${stats.width}x${stats.height}; frames=${stats.videoFrames}; " +
                "encoderBusy=${stats.droppedFrames}; renderUs=${stats.meanRenderUs}; audio=${stats.audio}")
        }
        thread.quitSafely()
        completed(result)
    }

    companion object {
        const val FPS = 30
        private const val FRAME_INTERVAL_NS = 1_000_000_000L / FPS
        private const val MAX_AUDIO_BLOCKS = 12
    }
}

internal data class RecordingResult(val file: File, val audio: Boolean, val width: Int, val height: Int,
                                    val videoFrames: Int, val droppedFrames: Int, val meanRenderUs: Long)

private class RecordingWriter(private val file: File, sharedContext: EglBase.Context, source: CaptureSize,
                              includeAudio: Boolean) : AutoCloseable {
    private class Track(val codec: MediaCodec) {
        var index = -1
        var ended = false
        var eosQueued = false
    }

    private data class Packet(val track: Int, val data: ByteBuffer, val timeUs: Long, val flags: Int)

    private lateinit var video: Track
    private var audio: Track? = null
    private var audioFormat: Pair<Int, Int>? = null
    private var surface: Surface? = null
    private var draw: CaptureVideoDrawer? = null
    private var encoderDisplay = EGL14.EGL_NO_DISPLAY
    private var encoderSurface = EGL14.EGL_NO_SURFACE
    private lateinit var muxer: MediaMuxer
    private val output: CaptureSize
    private val pending = ArrayDeque<Packet>()
    private var running = false
    private var videoFrames = 0
    private var audioPackets = 0
    private var renderUs = 0L
    private var rendered = 0
    var acceptsAudio = includeAudio
        private set

    init {
        val (codecName, size, profile) = findEncoder(source.width, source.height)
        output = size
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.width, size.height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, GameRecording.FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_PROFILE, profile)
            }
            video = Track(MediaCodec.createByCodecName(codecName))
            video.codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val input = video.codec.createInputSurface()
            surface = input
            video.codec.start()
            muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val egl = EglBase.create(sharedContext, EglBase.CONFIG_RECORDABLE)
            try {
                egl.createSurface(input)
                egl.makeCurrent()
                encoderDisplay = EGL14.eglGetCurrentDisplay()
                encoderSurface = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
                draw = CaptureVideoDrawer(egl)
            } catch (error: Exception) {
                egl.release()
                throw error
            }
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    fun drawFrame(frame: VideoFrame) {
        val started = SystemClock.elapsedRealtimeNanos()
        checkNotNull(draw).draw(frame, output)
        // The decoder can supply its next texture as soon as this GPU read completes.
        GLES20.glFinish()
        renderUs += (SystemClock.elapsedRealtimeNanos() - started) / 1000L
        rendered++
    }

    fun submitFrame(ptsUs: Long) {
        // This surface belongs to the recorder. An encoder swap can wait for a free
        // buffer, so it must not take WebRTC's shared lock for the playback surface.
        check(EGLExt.eglPresentationTimeANDROID(encoderDisplay, encoderSurface, ptsUs * 1000L) &&
            EGL14.eglSwapBuffers(encoderDisplay, encoderSurface)) { "RECORD_SURFACE" }
        drain(video)
        audio?.let(::drain)
        startIfReady(force = ptsUs >= AUDIO_WAIT_US || pending.size >= MAX_PENDING_PACKETS)
    }

    fun audio(samples: AudioSamples, nowNs: Long, clock: RecordingClock) {
        val rate = samples.sampleRate
        val channels = samples.channelCount
        val format = rate to channels
        val target = audio ?: try {
            val settings = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, if (channels == 1) 96_000 else 128_000)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            try {
                codec.configure(settings, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()
            } catch (error: Exception) {
                releaseCodec(codec)
                throw error
            }
            Track(codec).also { audio = it; audioFormat = format }
        } catch (_: Exception) {
            acceptsAudio = false
            startIfReady()
            return
        }
        if (format != audioFormat) return
        drain(target)
        val index = target.codec.dequeueInputBuffer(0)
        if (index < 0) return
        val buffer = checkNotNull(target.codec.getInputBuffer(index))
        buffer.clear()
        val frameBytes = channels * 2
        val frames = minOf(samples.data.size, buffer.remaining()) / frameBytes
        val bytes = frames * frameBytes
        val sampleStart = nowNs - samples.data.size.toLong() / frameBytes * 1_000_000_000L / rate
        val ptsUs = clock.audioTime(sampleStart, frames, rate)
        buffer.put(samples.data, 0, bytes)
        target.codec.queueInputBuffer(index, 0, bytes, ptsUs, 0)
        drain(target)
        startIfReady()
    }

    private fun drain(track: Track) {
        if (track.ended) return
        val info = MediaCodec.BufferInfo()
        repeat(16) {
            when (val index = track.codec.dequeueOutputBuffer(info, 0)) {
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> if (track.index < 0 && !running) {
                    track.index = muxer.addTrack(track.codec.outputFormat)
                }
                MediaCodec.INFO_TRY_AGAIN_LATER -> return
                else -> if (index >= 0) {
                    try {
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (!config && info.size > 0 && track.index >= 0) {
                            val data = checkNotNull(track.codec.getOutputBuffer(index))
                            data.position(info.offset)
                            data.limit(info.offset + info.size)
                            if (running) write(track.index, data.slice(), info.presentationTimeUs, info.flags)
                            else if (pending.size < MAX_PENDING_PACKETS) {
                                val copy = ByteBuffer.allocateDirect(info.size)
                                copy.put(data)
                                copy.flip()
                                pending.addLast(Packet(track.index, copy, info.presentationTimeUs, info.flags))
                            }
                        }
                        track.ended = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    } finally {
                        track.codec.releaseOutputBuffer(index, false)
                    }
                    if (track.ended) return
                }
            }
        }
    }

    private fun startIfReady(force: Boolean = false) {
        if (running || video.index < 0) return
        if (acceptsAudio && audio?.index?.let { it >= 0 } != true) {
            if (!force) return
            acceptsAudio = false
            audio?.let { releaseCodec(it.codec) }
            audio = null
        }
        muxer.start()
        running = true
        while (pending.isNotEmpty()) {
            val sample = pending.removeFirst()
            write(sample.track, sample.data, sample.timeUs, sample.flags)
        }
    }

    private fun write(track: Int, data: ByteBuffer, ptsUs: Long, flags: Int) {
        val sample = MediaCodec.BufferInfo().apply { set(0, data.remaining(), ptsUs, flags) }
        muxer.writeSampleData(track, data, sample)
        if (track == video.index) videoFrames++ else audioPackets++
    }

    fun finish(audioEndUs: Long, dropped: Int): RecordingResult {
        video.codec.signalEndOfInputStream()
        val deadline = SystemClock.elapsedRealtime() + 1600L
        do {
            audio?.let { track ->
                if (!track.eosQueued) {
                    val index = track.codec.dequeueInputBuffer(0)
                    if (index >= 0) {
                        track.codec.queueInputBuffer(index, 0, 0, audioEndUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        track.eosQueued = true
                    }
                }
                drain(track)
            }
            drain(video)
            startIfReady()
            if (video.ended && (audio == null || audio?.ended == true)) break
            Thread.sleep(5)
        } while (SystemClock.elapsedRealtime() < deadline)
        startIfReady(force = true)
        check(running && videoFrames > 0) { "RECORD_NO_VIDEO" }
        running = false
        muxer.stop()
        return RecordingResult(file, audioPackets > 0, output.width, output.height, videoFrames, dropped,
            renderUs / rendered.coerceAtLeast(1))
    }

    override fun close() {
        runCatching { draw?.close() }
        runCatching { surface?.release() }
        if (::video.isInitialized) releaseCodec(video.codec)
        audio?.let { releaseCodec(it.codec) }
        if (::muxer.isInitialized) {
            if (running) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
        pending.clear()
    }

    companion object {
        private const val MAX_PENDING_PACKETS = 90
        private const val AUDIO_WAIT_US = 1_000_000L

        private fun releaseCodec(codec: MediaCodec) {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }

        private data class Encoder(val name: String, val size: CaptureSize, val profile: Int)

        private fun findEncoder(width: Int, height: Int): Encoder {
            val mime = MediaFormat.MIMETYPE_VIDEO_AVC
            val baseline = MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline
            val profiles = if (Build.VERSION.SDK_INT >= 27)
                listOf(baseline, MediaCodecInfo.CodecProfileLevel.AVCProfileConstrainedBaseline) else listOf(baseline)
            val candidates = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { codec ->
                codec.isEncoder && mime in codec.supportedTypes && if (Build.VERSION.SDK_INT >= 29) codec.isHardwareAccelerated
                    else !codec.name.startsWith("OMX.google.") && !codec.name.startsWith("c2.android.")
            }
            for ((long, short) in listOf(1280 to 720, 960 to 540, 640 to 360)) {
                val limits = if (width >= height) long to short else short to long
                for (codec in candidates) {
                    val caps = codec.getCapabilitiesForType(mime)
                    if (MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface !in caps.colorFormats) continue
                    val profile = profiles.firstOrNull { candidate ->
                        caps.profileLevels.any { it.profile == candidate }
                    } ?: continue
                    val video = caps.videoCapabilities
                    val alignment = maxOf(2, video.widthAlignment, video.heightAlignment)
                    val size = CaptureSize.fit(width, height, limits.first, limits.second, alignment)
                    if (video.areSizeAndRateSupported(size.width, size.height, GameRecording.FPS.toDouble())) {
                        return Encoder(codec.name, size, profile)
                    }
                }
            }
            error("RECORD_NO_HARDWARE_ENCODER")
        }
    }
}
