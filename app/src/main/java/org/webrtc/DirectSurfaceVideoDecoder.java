package org.webrtc;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import java.nio.ByteBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** H.264 Surface decoder for direct output. The Java video track receives metadata only. */
public final class DirectSurfaceVideoDecoder implements VideoDecoder {
  // A dequeue wait is an upper bound, not a delay added to each frame.
  private static final long INPUT_WAIT_US = 8_000;
  private final String codecName;
  private final DirectVideoTarget target;
  private final DecoderMeasurements measurements;
  private final DirectFrameQueue queue = new DirectFrameQueue();
  private final DirectFrameQueue.Frame frame = new DirectFrameQueue.Frame();
  private final DirectFrameQueue.Frame followingFrame = new DirectFrameQueue.Frame();
  private MediaCodec codec;
  private Callback callback;
  private Thread output;
  private AsyncOutput async;
  private volatile boolean running;
  private volatile boolean failed;
  private long lastCodecPtsUs;
  private int initialWidth, initialHeight;
  private SurfaceFrame dimensions;

  DirectSurfaceVideoDecoder(String codecName, DirectVideoTarget target, DecoderMeasurements measurements) {
    this.codecName = codecName;
    this.target = target;
    this.measurements = measurements;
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
    if (encodedWidth > 0) initialWidth = encodedWidth;
    if (encodedHeight > 0) initialHeight = encodedHeight;
    dimensions = new SurfaceFrame(initialWidth, initialHeight);
    lastCodecPtsUs = 0;
    // Drivers can reject callbacks or priority/low latency hints. Each retry
    // gets a fresh codec. Never mix callback and dequeue APIs on one instance.
    boolean callbacks = target.requestAsync;
    boolean hints = true;
    while (target.available()) {
      try {
        codec = MediaCodec.createByCodecName(codecName);
        if (callbacks) {
          async = new AsyncOutput();
          codec.setCallback(async, async.handler);
        }
        MediaFormat format = MediaFormat.createVideoFormat("video/avc", initialWidth, initialHeight);
        boolean lowLatency = false;
        if (hints) {
          format.setInteger(MediaFormat.KEY_PRIORITY, 0);
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && codec.getCodecInfo()
              .getCapabilitiesForType("video/avc").isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)) {
            format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
            lowLatency = true;
          }
        }
        codec.configure(format, target.surface(), null, 0);
        running = true;
        codec.start();
        if (async == null) {
          MediaCodec decoder = codec;
          output = new Thread(() -> drain(decoder), "xCloud-DirectDecoder");
          output.start();
        }
        target.decoderStarted(queue, callbacks, hints, lowLatency);
        return VideoCodecStatus.OK;
      } catch (java.io.IOException | RuntimeException rejected) {
        if (release() != VideoCodecStatus.OK) return fail("CODEC_RELEASE");
        if (callbacks) callbacks = false;
        else if (hints) hints = false;
        else break;
      }
    }
    return fail("CODEC_INIT");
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
    String stall = queue.stallReason(SystemClock.elapsedRealtimeNanos());
    if (stall != null) return fail(stall);
    try {
      long start = measurements == null ? 0 : SystemClock.elapsedRealtimeNanos();
      int index = async == null ? codec.dequeueInputBuffer(INPUT_WAIT_US) : async.input();
      if (measurements != null) measurements.recordInputWait(SystemClock.elapsedRealtimeNanos() - start, index >= 0);
      if (index < 0) {
        queue.inputTimeout();
        // This access unit may be a reference. Ask WebRTC for recovery.
        return VideoCodecStatus.REQUEST_SLI;
      }
      ByteBuffer input = codec.getInputBuffer(index);
      ByteBuffer data = image.buffer.duplicate();
      if (input == null || input.capacity() < data.remaining()) return fail("INPUT_BUFFER");
      input.clear();
      int size = data.remaining();
      input.put(data);
      // Capture timestamps can repeat or be unavailable. Keep the original for WebRTC.
      long ptsUs = Math.max(lastCodecPtsUs + 1, TimeUnit.NANOSECONDS.toMicros(System.nanoTime()));
      lastCodecPtsUs = ptsUs;
      queue.queue(ptsUs, image.captureTimeNs, SystemClock.elapsedRealtimeNanos());
      codec.queueInputBuffer(index, 0, size, ptsUs, 0);
      return VideoCodecStatus.OK;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return fail("CODEC_INTERRUPTED");
    } catch (RuntimeException rejected) {
      return fail("CODEC_INPUT");
    }
  }

  private void formatChanged(MediaFormat format) {
    int width = croppedSize(format, MediaFormat.KEY_WIDTH, "crop-left", "crop-right");
    int height = croppedSize(format, MediaFormat.KEY_HEIGHT, "crop-top", "crop-bottom");
    if (width > 0 && height > 0) dimensions = new SurfaceFrame(width, height);
  }

  private static boolean picture(MediaCodec.BufferInfo info) {
    return (info.flags & (MediaCodec.BUFFER_FLAG_CODEC_CONFIG | MediaCodec.BUFFER_FLAG_END_OF_STREAM)) == 0;
  }

  private void present(MediaCodec decoder, int index, MediaCodec.BufferInfo info, MediaCodec.BufferInfo next) {
    if (!picture(info) || !queue.take(info.presentationTimeUs, SystemClock.elapsedRealtimeNanos(), frame)) {
      decoder.releaseOutputBuffer(index, false);
      return;
    }
    // Only synchronous mode can prove a newer decoded picture is already available.
    // Reserve its metadata before releasing either output: a slow driver may let the
    // input thread wrap the queue. Never wait for a replacement or chain two skips.
    int following = next != null && frame.checkForNewer ? decoder.dequeueOutputBuffer(next, 0) : -1;
    boolean paired = following >= 0 && picture(next)
        && queue.take(next.presentationTimeUs, SystemClock.elapsedRealtimeNanos(), followingFrame);
    boolean skip = paired && next.presentationTimeUs > info.presentationTimeUs;
    submit(decoder, index, frame, skip);
    if (following == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) formatChanged(decoder.getOutputFormat());
    if (paired) submit(decoder, following, followingFrame, false);
    else if (following >= 0) decoder.releaseOutputBuffer(following, false);
  }

  private void submit(MediaCodec decoder, int index, DirectFrameQueue.Frame picture, boolean skip) {
    Integer decodeMs = measurements == null ? null : measurements.recordDuration(picture.ageNs);
    boolean render = !skip && running && target.available();
    decoder.releaseOutputBuffer(index, render);
    if (skip) queue.superseded();
    // Delivery can be retired while releaseOutputBuffer is blocked in the driver.
    if (render && running && target.submitted(dimensions.getWidth(), dimensions.getHeight())) {
      callback.onDecodedFrame(new VideoFrame(dimensions, 0, picture.captureNs), decodeMs, null);
    }
  }

  private void drain(MediaCodec decoder) {
    MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    MediaCodec.BufferInfo next = new MediaCodec.BufferInfo();
    try {
      while (running) {
        int index = decoder.dequeueOutputBuffer(info, 20_000);
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) formatChanged(decoder.getOutputFormat());
        if (index >= 0) present(decoder, index, info, next);
      }
    } catch (RuntimeException rejected) {
      if (running) fail("CODEC_OUTPUT");
    } finally {
      close(decoder);
    }
  }

  private final class AsyncOutput extends MediaCodec.Callback {
    final HandlerThread thread = new HandlerThread("xCloud-DirectCallbacks");
    final Handler handler;
    // These are codec-owned slot indices, never encoded images or extra frame buffers.
    private final ArrayBlockingQueue<Integer> available = new ArrayBlockingQueue<>(DirectFrameQueue.CAPACITY);

    AsyncOutput() {
      thread.start();
      handler = new Handler(thread.getLooper());
    }

    int input() throws InterruptedException {
      Integer index = available.poll(INPUT_WAIT_US, TimeUnit.MICROSECONDS);
      return index == null ? -1 : index;
    }

    @Override public void onInputBufferAvailable(MediaCodec decoder, int index) {
      if (running && !available.offer(index)) fail("CODEC_INPUT_SLOTS");
    }

    @Override public void onOutputBufferAvailable(MediaCodec decoder, int index, MediaCodec.BufferInfo info) {
      if (!running) return;
      try { present(decoder, index, info, null); }
      catch (RuntimeException failure) { if (running) fail("CODEC_OUTPUT"); }
    }

    @Override public void onOutputFormatChanged(MediaCodec decoder, MediaFormat format) {
      if (!running) return;
      try { formatChanged(format); }
      catch (RuntimeException failure) { if (running) fail("CODEC_FORMAT"); }
    }

    @Override public void onError(MediaCodec decoder, MediaCodec.CodecException error) {
      if (running) fail("CODEC_ASYNC");
    }
  }

  private static void close(MediaCodec decoder) {
    try { decoder.stop(); } catch (RuntimeException ignored) {}
    try { decoder.release(); } catch (RuntimeException ignored) {}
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
    MediaCodec decoder = codec;
    if (async != null) {
      // Serialize shutdown after any in-flight callback and join before reuse.
      AsyncOutput callbacks = async;
      callbacks.handler.post(() -> {
        close(decoder);
        callbacks.thread.quitSafely();
      });
      output = callbacks.thread;
      async = null;
    } else if (decoder != null && (output == null || output.getState() == Thread.State.NEW)) {
      close(decoder); // configure/start failed before the drain thread took ownership
      output = null;
    }
    if (output != null && !ThreadUtils.joinUninterruptibly(output, 2000)) return VideoCodecStatus.TIMEOUT;
    output = null;
    codec = null;
    queue.clear();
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
