package org.webrtc;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.os.SystemClock;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.concurrent.TimeUnit;

/** H.264 Surface decoder for the opt-in TV pilot. The Java video track receives metadata only. */
public final class DirectSurfaceVideoDecoder implements VideoDecoder {
  private static final int WAITING_FOR_OUTPUT_MS = 1800;
  private final String codecName;
  private final DirectVideoTarget target;
  private boolean requestLowLatency = true;
  private final DecoderMeasurements.Inputs measurement;
  private final LinkedHashMap<Long, Long> timestamps = new LinkedHashMap<>();
  private MediaCodec codec;
  private Callback callback;
  private Thread output;
  private volatile boolean running;
  private volatile boolean failed;
  private volatile long lastOutputMs;
  private long firstInputMs;
  private long lastCodecPtsUs;
  private int initialWidth;
  private int initialHeight;

  DirectSurfaceVideoDecoder(String codecName, DirectVideoTarget target, DecoderMeasurements measurements) {
    this.codecName = codecName;
    this.target = target;
    this.measurement = new DecoderMeasurements.Inputs(measurements);
  }

  public static boolean isSurfaceFrame(VideoFrame frame) { return frame.getBuffer() instanceof SurfaceFrame; }

  @Override public VideoCodecStatus initDecode(Settings settings, Callback callback) {
    if (!target.available()) return fail("SURFACE_UNAVAILABLE");
    this.callback = callback;
    initialWidth = settings.width;
    initialHeight = settings.height;
    return VideoCodecStatus.OK;
  }

  private VideoCodecStatus start(int encodedWidth, int encodedHeight) {
    initialWidth = encodedWidth > 0 ? encodedWidth : initialWidth;
    initialHeight = encodedHeight > 0 ? encodedHeight : initialHeight;
    try {
      try {
        codec = openCodec(requestLowLatency);
      } catch (RuntimeException rejectedHints) {
        if (!requestLowLatency) throw rejectedHints;
        requestLowLatency = false;
        codec = openCodec(false);
      }
      firstInputMs = 0;
      lastCodecPtsUs = 0;
      lastOutputMs = 0;
      failed = false;
      running = true;
      MediaCodec decoder = codec;
      output = new Thread(() -> drain(decoder, callback), "xCloud-DirectDecoder");
      output.start();
      return VideoCodecStatus.OK;
    } catch (java.io.IOException | RuntimeException rejected) {
      if (codec != null) {
        try { codec.release(); } catch (RuntimeException ignored) {}
        codec = null;
      }
      return fail("CODEC_INIT");
    }
  }

  private MediaCodec openCodec(boolean lowLatency) throws java.io.IOException {
    MediaCodec decoder = MediaCodec.createByCodecName(codecName);
    try {
      MediaFormat format = MediaFormat.createVideoFormat("video/avc", initialWidth, initialHeight);
      if (lowLatency) {
        format.setInteger(MediaFormat.KEY_PRIORITY, 0);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && decoder.getCodecInfo()
            .getCapabilitiesForType("video/avc").isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)) {
          format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        }
      }
      decoder.configure(format, target.surface(), null, 0);
      decoder.start();
      return decoder;
    } catch (RuntimeException failure) {
      try { decoder.release(); } catch (RuntimeException ignored) {}
      throw failure;
    }
  }

  @Override public VideoCodecStatus decode(EncodedImage image, DecodeInfo info) {
    if (!target.available() || failed) return fail("DIRECT_UNAVAILABLE");
    // Direct display has no Java texture transform for a rotated source.
    if (image.rotation != 0) return fail("VIDEO_ROTATED");
    if (codec != null && (image.encodedWidth > initialWidth || image.encodedHeight > initialHeight)) {
      if (image.frameType != EncodedImage.FrameType.VideoFrameKey) return VideoCodecStatus.REQUEST_SLI;
      if (release() != VideoCodecStatus.OK) return fail("CODEC_RELEASE");
    }
    if (codec == null) {
      if (image.frameType != EncodedImage.FrameType.VideoFrameKey) return VideoCodecStatus.NO_OUTPUT;
      VideoCodecStatus started = start(image.encodedWidth, image.encodedHeight);
      if (started != VideoCodecStatus.OK) return started;
    }
    long now = SystemClock.elapsedRealtime();
    if (firstInputMs == 0) firstInputMs = now;
    if (now - Math.max(lastOutputMs, firstInputMs) >= WAITING_FOR_OUTPUT_MS) return fail("NO_CODEC_OUTPUT");
    try {
      int index = codec.dequeueInputBuffer(8_000);
      if (index < 0) return VideoCodecStatus.NO_OUTPUT;
      ByteBuffer input = codec.getInputBuffer(index);
      ByteBuffer data = image.buffer.duplicate();
      if (input == null || input.capacity() < data.remaining()) return fail("INPUT_BUFFER");
      input.clear();
      int size = data.remaining();
      input.put(data);
      // Capture timestamps can repeat or be unavailable. Keep the original for WebRTC,
      // but give MediaCodec a unique timestamp in the local presentation clock.
      long ptsUs = Math.max(lastCodecPtsUs + 1, TimeUnit.NANOSECONDS.toMicros(System.nanoTime()));
      lastCodecPtsUs = ptsUs;
      synchronized (timestamps) {
        if (timestamps.size() >= 128) timestamps.remove(timestamps.keySet().iterator().next());
        timestamps.put(ptsUs, image.captureTimeNs);
      }
      measurement.queue(ptsUs);
      codec.queueInputBuffer(index, 0, size, ptsUs, 0);
      return VideoCodecStatus.OK;
    } catch (RuntimeException rejected) {
      return fail("CODEC_INPUT");
    }
  }

  private void drain(MediaCodec decoder, Callback callback) {
    MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    SurfaceFrame dimensions = new SurfaceFrame(initialWidth, initialHeight);
    try {
      while (running) {
        int index = decoder.dequeueOutputBuffer(info, 20_000);
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
          MediaFormat format = decoder.getOutputFormat();
          int width = croppedSize(format, MediaFormat.KEY_WIDTH, "crop-left", "crop-right");
          int height = croppedSize(format, MediaFormat.KEY_HEIGHT, "crop-top", "crop-bottom");
          if (width > 0 && height > 0) dimensions = new SurfaceFrame(width, height);
        }
        if (index < 0) continue;
        if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
          decoder.releaseOutputBuffer(index, false);
          continue;
        }
        Long timestamp;
        synchronized (timestamps) { timestamp = timestamps.remove(info.presentationTimeUs); }
        Integer decodeMs = measurement.output(info.presentationTimeUs);
        boolean render = timestamp != null && running && target.available();
        decoder.releaseOutputBuffer(index, render);
        if (render) {
          lastOutputMs = SystemClock.elapsedRealtime();
          target.submitted(dimensions.getWidth(), dimensions.getHeight());
          callback.onDecodedFrame(new VideoFrame(dimensions, 0, timestamp), decodeMs, null);
        }
      }
    } catch (RuntimeException rejected) {
      if (running) fail("CODEC_OUTPUT");
    } finally {
      try { decoder.stop(); } catch (RuntimeException ignored) {}
      try { decoder.release(); } catch (RuntimeException ignored) {}
    }
  }

  private static int croppedSize(MediaFormat format, String size, String start, String end) {
    return format.containsKey(start) && format.containsKey(end)
        ? format.getInteger(end) - format.getInteger(start) + 1 : format.getInteger(size);
  }

  private VideoCodecStatus fail(String reason) {
    failed = true;
    target.fail(reason);
    return VideoCodecStatus.ERROR;
  }

  @Override public VideoCodecStatus release() {
    running = false;
    if (output != null && !ThreadUtils.joinUninterruptibly(output, 2000)) return VideoCodecStatus.TIMEOUT;
    output = null;
    codec = null;
    synchronized (timestamps) { timestamps.clear(); }
    measurement.clear();
    return VideoCodecStatus.OK;
  }

  @Override public String getImplementationName() { return codecName; }

  // WebRTC's Android JNI preserves native Java buffers on the track. The only app sink
  // discards this buffer before capture, pacing or EGL. It has no pixel representation.
  private static final class SurfaceFrame implements VideoFrame.Buffer {
    private final int width;
    private final int height;

    SurfaceFrame(int width, int height) { this.width = width; this.height = height; }
    @Override public int getWidth() { return width; }
    @Override public int getHeight() { return height; }
    @Override public VideoFrame.I420Buffer toI420() { return null; }
    @Override public VideoFrame.Buffer cropAndScale(int x, int y, int w, int h, int outW, int outH) {
      return new SurfaceFrame(outW, outH);
    }
    // This immutable object owns no image memory or native resource.
    @Override public void retain() {}
    @Override public void release() {}
  }
}
