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
  // The first input callback can still be starting on a cold HandlerThread.
  // Poll returns on arrival. Only the first keyframe gets this larger upper bound.
  private static final long FIRST_CALLBACK_US = 64_000;
  // Never starve the Surface under sustained load. Only supersede late pictures
  // when a later decoded output (not just another input) has been reserved.
  private static final int MAX_SKIPS = 3;
  private long lastEnqueueNs;

  // An RTX burst can arrive before the previous decode slot is recycled.
  // Borrow only the unused part of a 16 ms cycle. A free buffer never waits.
  static long inputWaitUs(long previousNs, long nowNs) {
    long elapsed = nowNs - previousNs;
    if (previousNs == 0 || elapsed < 0 || elapsed >= INPUT_WAIT_US * 1000) return INPUT_WAIT_US;
    return 2 * INPUT_WAIT_US - (elapsed + 999) / 1000;
  }


  // Bound catch-up even when the producer is still feeding the decoder.
  private static final int STALL_SKIPS = 11;
  private static final int PAN_SKIPS = 8;
  private static final int PACKED_SKIPS = 10;
  // A button edge or confirmed backlog merits up to a quarter second
  // of already decoded video. Only a sustained interaction with very
  // tightly spaced arrivals can extend this under a stricter time budget.
  private static final int ACTION_SKIPS = 15;
  private static final int RAPID_SKIPS = 2 * PACKED_SKIPS;
  private int burstLimit(DirectFrameQueue.Frame first) {
    shortestReleaseNs = Long.MAX_VALUE;
    longestReleaseNs = 0;
    if (first.ageNs >= 160_000_000L) return STALL_SKIPS;
    long period = target.refreshPeriodNs;
    if (period <= 0 || !first.hasLater) return MAX_SKIPS;
    long now = System.nanoTime();
    if (!DirectDisplayClock.recentInput(now, target.lastInputNs)) return MAX_SKIPS;
    boolean action = DirectDisplayClock.recentButton(now, target.lastButtonNs);
    // A continuous pan can outlast the button window. Permit a short
    // catch-up after preemption even when only the sticks are still moving.
    boolean rapid = DirectDisplayClock.recentButton(now, target.lastRapidInputNs);
    if (first.packed(period, first.nextCaptureNs, first.nextQueuedNs, action || rapid) ||
        (rapid && first.contracted(period, first.nextCaptureNs, first.nextQueuedNs))) {
      if (rapid) return RAPID_SKIPS;
      // A compressed run may transition back to regular arrivals before its
      // decoded backlog clears. Retain the stricter time budget for that tail.
      return action || first.ageNs >= 2 * period ? ACTION_SKIPS : PACKED_SKIPS;
    }
    if (first.ageNs >= period + 4_000_000L &&
        first.delayedRun(period, first.nextCaptureNs, first.nextQueuedNs))
      return action ? ACTION_SKIPS : PAN_SKIPS;
    return MAX_SKIPS;
  }

  // Include driver release cost, including any time spent waiting for the
  // callback thread. An output that isn't already ready is never awaited.
  private boolean canContinue(int skipped, int limit, long started, DirectFrameQueue.Frame current) {
    if (skipped >= limit) return false;
    if (skipped < MAX_SKIPS || limit == STALL_SKIPS) return true;
    return current.hasLater && extendBurst(current, current.nextCaptureNs, current.nextQueuedNs,
        limit, skipped, started);
  }

  private boolean extendBurst(DirectFrameQueue.Frame current, long capture, long queued,
      int limit, int skipped, long started) {
    long period = target.refreshPeriodNs;
    if (period <= 0) return false;
    long now = SystemClock.elapsedRealtimeNanos();
    long elapsed = now - started;
    if (skipped >= ACTION_SKIPS) {
      // Recheck the actual output as well as the predicted next PTS.
      if (queued - current.queuedNs >= period / 2 ||
          !current.packed(period, capture, queued, false)) return false;
      return elapsed < period / 16 || cheapRun(current, period, now, elapsed, skipped);
    }
    boolean compact = compressed(current, period, capture, queued, limit);
    if (!compact && (limit == PACKED_SKIPS || !current.delayedRun(period, capture, queued))) return false;
    long budget = compact && skipped < PACKED_SKIPS ? period / 4 : period / 8;
    if (elapsed < budget) return true;
    // Keep enough headroom for BOTH the obsolete slot and its replacement.
    // Use the slower of the last step and the running average so a single
    // slow callback cannot hide behind a batch of cheap earlier releases.
    if (skipped >= PACKED_SKIPS) {
      return limit == RAPID_SKIPS && compact && queued - current.queuedNs < period / 2 &&
          cheapRun(current, period, now, elapsed, skipped);
    }
    if (elapsed >= period / 2 || now < slowReleaseUntilNs) return false;
    // When nearing the half-cycle boundary, only a long run of
    // consistently cheap discards can justify completing another pair.
    if (elapsed >= period / 3 && (elapsed > skipped * period / 16 || longestReleaseNs > period / 16 ||
        longestReleaseNs - shortestReleaseNs >= period / 32)) return false;
    long step = Math.max(now - (current.queuedNs + current.ageNs), elapsed / skipped);
    return fitsRapidBudget(elapsed + 2 * step, period, period / 2);
  }

  // A compact burst can be much cheaper than the fixed count suggests.
  // Budget both the obsolete buffer and the replacement at the slowest
  // observed release cost. Permit only a stable run within 1/3 of a cycle.
  private boolean cheapRun(DirectFrameQueue.Frame current, long period, long now,
      long elapsed, int skipped) {
    if (now < slowReleaseUntilNs || longestReleaseNs - shortestReleaseNs > period / 64) return false;
    long step = Math.max(longestReleaseNs, Math.max(now - (current.queuedNs + current.ageNs), elapsed / skipped));
    return fitsRapidBudget(elapsed + 2 * step, period, period / 3);
  }

  // A stick and a button farther apart can still form a combo. Give those
  // extra skips a tighter deadline than a sustained burst of rapid input.
  private boolean fitsRapidBudget(long predicted, long period, long budget) {
    if (predicted >= budget) return false;
    long now = System.nanoTime();
    return DirectDisplayClock.recentButton(now, target.lastRapidInputNs) &&
        (predicted < period * 3 / 10 || DirectDisplayClock.recentButton(now, target.lastTightNs));
  }

  private final String codecName;
  private final DirectVideoTarget target;
  private final DecoderMeasurements measurements;
  private final DirectFrameQueue queue = new DirectFrameQueue();
  private final DirectFrameQueue.Frame frame = new DirectFrameQueue.Frame();
  private final DirectFrameQueue.Frame followingFrame = new DirectFrameQueue.Frame();
  private volatile MediaCodec codec;
  private HandlerThread notifications;
  private volatile DirectDisplayClock displayClock;
  private Callback callback;
  private Thread output;
  private AsyncOutput async;
  private volatile boolean running;
  private volatile boolean failed;
  private long lastCodecPtsUs;
  // Output thread only. Both clocks must agree before rejecting stale video.
  private long submittedPtsUs, submittedCaptureNs;
  private long slowReleaseUntilNs, longestReleaseNs, shortestReleaseNs;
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
    lastCodecPtsUs = submittedPtsUs = submittedCaptureNs = slowReleaseUntilNs = 0;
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
          lowLatency = requestLowLatency(codec, format);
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
        if (target.measurements != null) observeRendering(codec);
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

  private static boolean requestLowLatency(MediaCodec decoder, MediaFormat format) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false;
    try {
      if (!decoder.getCodecInfo().getCapabilitiesForType("video/avc")
          .isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)) return false;
    } catch (RuntimeException unavailable) {
      // An incomplete codec list only rules out this optional hint, not callback mode.
      return false;
    }
    format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
    return true;
  }

  private void observeRendering(MediaCodec decoder) {
    // Do not run a batch of render notifications on the UI/input thread or
    // interleave them with the async decoder's availability callbacks.
    DirectDisplayClock clock = new DirectDisplayClock();
    try {
      notifications = new HandlerThread("xCloud-DirectRender");
      notifications.start();
      decoder.setOnFrameRenderedListener((source, pts, nanoTime) -> {
        if (!running || codec != source || !target.acceptsRenderTiming()) return;
        long delay = System.nanoTime() - nanoTime;
        if (nanoTime <= 0 || delay < 0) return;
        long at = SystemClock.elapsedRealtimeNanos() - delay;
        long elapsed = clock.observe(pts, nanoTime, target.refreshPeriodNs);
        if (running && codec == source && target.acceptsRenderTiming()) {
          target.measurements.feedback(at, delay, elapsed, clock.intervening);
        }
      }, new Handler(notifications.getLooper()));
      displayClock = clock;
    } catch (RuntimeException unsupported) {
      stopNotifications();
    }
  }

  private void stopNotifications() {
    if (notifications != null && notifications.isAlive()) notifications.quit();
    notifications = null;
    displayClock = null;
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
      long start = SystemClock.elapsedRealtimeNanos();
      if (target.measurements != null) target.measurements.input(start);
      long timeoutUs = inputWaitUs(lastEnqueueNs, start);
      lastEnqueueNs = 0;
      int index = async == null ? codec.dequeueInputBuffer(timeoutUs) : async.input(timeoutUs);
      if (measurements != null) measurements.recordInputWait(SystemClock.elapsedRealtimeNanos() - start, index >= 0);
      if (index < 0) {
        queue.inputTimeout();
        if (target.measurements != null) target.measurements.inputTimeout(SystemClock.elapsedRealtimeNanos());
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
      long queued = SystemClock.elapsedRealtimeNanos();
      queue.queue(ptsUs, image.captureTimeNs, queued);
      codec.queueInputBuffer(index, 0, size, ptsUs, 0);
      lastEnqueueNs = queued;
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

  // The TV may deliver multiple outputs together after preemption. During input
  // look for a *ready* successor after a late decode or a compressed input pair.
  // Outside the interaction window retain the normal 50 ms catch-up policy.
  private boolean lookAhead(DirectFrameQueue.Frame picture, int limit, int skipped) {
    if (picture.checkForNewer) return true;
    long period = target.refreshPeriodNs;
    if (!picture.hasLater || period == 0) return false;
    return eligible(picture, picture.nextCaptureNs, picture.nextQueuedNs, limit, skipped) &&
        DirectDisplayClock.recentInput(System.nanoTime(), target.lastInputNs);
  }

  private boolean compressed(DirectFrameQueue.Frame current, long period, long capture,
      long queued, int limit) {
    return current.packed(period, capture, queued, limit >= ACTION_SKIPS) ||
        (current.contracted(period, capture, queued) &&
            DirectDisplayClock.recentButton(System.nanoTime(), target.lastRapidInputNs));
  }

  private boolean eligible(DirectFrameQueue.Frame current, long capture, long queued, int limit, int skipped) {
    long period = target.refreshPeriodNs;
    // Only lower the age threshold for a confirmed backlog or rapid input.
    // A normally spaced pair alone is never evidence of a burst.
    return current.ageNs >= period + 4_000_000L ||
        compressed(current, period, capture, queued, limit) ||
        (skipped > 0 && (limit == PAN_SKIPS || limit >= ACTION_SKIPS) &&
            current.delayedRun(period, capture, queued));
  }

  private boolean replaces(DirectFrameQueue.Frame current, DirectFrameQueue.Frame candidate,
      int limit, int skipped, long started) {
    if (candidate.ptsUs <= current.ptsUs) return false;
    long period = target.refreshPeriodNs;
    // PTS is a local sequence. Never throw away the first usable picture
    // for a newer sequence that belongs to an older capture.
    if (regresses(period, current.captureNs, candidate.captureNs)) return false;
    // Check what the driver actually returned. A reordered output or
    // delayed callback can invalidate the prediction made by canContinue.
    if (skipped >= MAX_SKIPS && limit != STALL_SKIPS) {
      return extendBurst(current, candidate.captureNs, candidate.queuedNs, limit, skipped, started);
    }
    // Keep the existing late-frame policy. For a fresh pair, the codec
    // may have returned a different successor from the one in the queue.
    return current.checkForNewer || (period > 0 &&
        eligible(current, candidate.captureNs, candidate.queuedNs, limit, skipped));
  }

  private void present(MediaCodec decoder, int index, MediaCodec.BufferInfo info, MediaCodec.BufferInfo next) {
    if (!picture(info) || !queue.take(info.presentationTimeUs, SystemClock.elapsedRealtimeNanos(), frame)) {
      decoder.releaseOutputBuffer(index, false);
      return;
    }
    DirectFrameQueue.Frame current = frame;
    int limit = burstLimit(current);
    long started = current.queuedNs + current.ageNs;
    for (int skipped = 0; next != null && running &&
        canContinue(skipped, limit, started, current) && lookAhead(current, limit, skipped); skipped++) {
      int following = decoder.dequeueOutputBuffer(next, 0);
      if (following < 0) {
        submit(decoder, index, current, false);
        if (following == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) formatChanged(decoder.getOutputFormat());
        return;
      }
      // Reserve before release: the input producer can wrap the queue during a driver call.
      DirectFrameQueue.Frame candidate = current == frame ? followingFrame : frame;
      if (!picture(next) || !queue.take(next.presentationTimeUs, SystemClock.elapsedRealtimeNanos(), candidate)) {
        submit(decoder, index, current, false);
        decoder.releaseOutputBuffer(following, false);
        return;
      }
      boolean newer = replaces(current, candidate, limit, skipped, started);
      submit(decoder, index, current, newer);
      current = candidate;
      index = following;
      if (!newer) break;
    }
    submit(decoder, index, current, false);
  }

  private static boolean regresses(long period, long previous, long current) {
    if (period <= 0 || current <= 0 || previous <= current) return false;
    long backwards = previous - current;
    return backwards >= period / 2 && backwards <= 8 * period;
  }

  private void submit(MediaCodec decoder, int index, DirectFrameQueue.Frame picture, boolean skip) {
    Integer decodeMs = measurements == null ? null : measurements.recordDuration(picture.ageNs);
    // A burst can include an older output after a fresh one. Sending both
    // can replace the fresh picture on the Surface and reverse motion.
    // Preserve legitimate codec reordering when capture time advances,
    // is unavailable, or appears to have restarted on a new timeline.
    long period = target.refreshPeriodNs;
    boolean packed = skip && !picture.checkForNewer && picture.ageNs < period + 4_000_000L;
    if (!skip && picture.ptsUs < submittedPtsUs &&
        regresses(period, submittedCaptureNs, picture.captureNs)) skip = true;
    boolean render = !skip && running && target.available();
    boolean measure = target.measurements != null || (skip && period > 0);
    long before = measure ? SystemClock.elapsedRealtimeNanos() : 0;
    DirectDisplayClock clock = displayClock;
    long now = render && clock != null ? System.nanoTime() : 0;
    long deadline = render && clock != null
        ? clock.target(now, picture.ptsUs, picture.ageNs, target.refreshPeriodNs, target.lastInputNs, target.lastButtonNs) : 0;
    if (deadline != 0) decoder.releaseOutputBuffer(index, deadline);
    else decoder.releaseOutputBuffer(index, render);
    long after = measure ? SystemClock.elapsedRealtimeNanos() : 0;
    if (skip) {
      // A single expensive discard invalidates optimistic estimates for
      // the rest of this burst and the next few refreshes.
      shortestReleaseNs = Math.min(shortestReleaseNs, after - before);
      longestReleaseNs = Math.max(longestReleaseNs, after - before);
      if (period > 0 && after - before >= period / 12) slowReleaseUntilNs = after + 6 * period;
      queue.superseded(packed);
    }
    // Delivery can be retired while releaseOutputBuffer is blocked in the driver.
    if (render && running && target.submitted(dimensions.getWidth(), dimensions.getHeight())) {
      submittedPtsUs = picture.ptsUs;
      submittedCaptureNs = picture.captureNs;
      if (target.measurements != null) {
        target.measurements.output(after, picture.ageNs, after - before, false);
        if (deadline != 0) target.measurements.adjusted(after, deadline - now);
      }
      callback.onDecodedFrame(new VideoFrame(dimensions, 0, picture.captureNs), decodeMs, null);
    } else if (skip && running && target.measurements != null) {
      target.measurements.output(after, picture.ageNs, after - before, true);
    }
  }

  // Give video delivery the same scheduling class as the TV input worker.
  // Never change the priority of WebRTC, the UI, or render notifications.
  private void prioritizeOutput() {
    if (target.refreshPeriodNs == 0) return;
    try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY); }
    catch (SecurityException | IllegalArgumentException ignored) { /* Device policy. */ }
  }

  private void drain(MediaCodec decoder) {
    prioritizeOutput();
    MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    MediaCodec.BufferInfo next = new MediaCodec.BufferInfo();
    try {
      while (running) {
        int index = decoder.dequeueOutputBuffer(info, 20_000);
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) formatChanged(decoder.getOutputFormat());
        if (index >= 0) present(decoder, index, info, next);
        else if (index == MediaCodec.INFO_TRY_AGAIN_LATER) queue.awaitInputIfEmpty();
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      if (running) fail("CODEC_INTERRUPTED");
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
      handler.post(DirectSurfaceVideoDecoder.this::prioritizeOutput);
    }

    private boolean firstInput = true;
    int input(long timeoutUs) throws InterruptedException {
      long timeout = firstInput ? FIRST_CALLBACK_US : timeoutUs;
      firstInput = false;
      Integer index = available.poll(timeout, TimeUnit.MICROSECONDS);
      return index == null ? -1 : index;
    }

    @Override public void onInputBufferAvailable(MediaCodec decoder, int index) {
      if (running && !available.offer(index)) fail("CODEC_INPUT_SLOTS");
    }

    // Callback mode forbids dequeueOutputBuffer. If the looper already has work,
    // keep at most one late slot until the end of this burst. No timer or extra pixel copy.
    private int heldIndex = -1, skipped, limit;
    private long burstStarted;
    private DirectFrameQueue.Frame held;
    private boolean flushPosted;
    private final Runnable flush = () -> {
      flushPosted = false;
      if (running) {
        try { finishHeld(codec, false); }
        catch (RuntimeException failure) { if (running) fail("CODEC_OUTPUT"); }
      }
    };

    private void finishHeld(MediaCodec decoder, boolean superseded) {
      int index = heldIndex;
      if (index < 0) return;
      heldIndex = -1;
      submit(decoder, index, held, superseded);
    }

    @Override public void onOutputBufferAvailable(MediaCodec decoder, int index, MediaCodec.BufferInfo info) {
      if (!running) return;
      try {
        DirectFrameQueue.Frame current = heldIndex >= 0 && held == frame ? followingFrame : frame;
        if (!picture(info) || !queue.take(info.presentationTimeUs, SystemClock.elapsedRealtimeNanos(), current)) {
          finishHeld(decoder, false);
          decoder.releaseOutputBuffer(index, false);
          return;
        }
        if (heldIndex >= 0) {
          boolean newer = replaces(held, current, limit, skipped, burstStarted);
          finishHeld(decoder, newer);
          if (!newer || !canContinue(++skipped, limit, burstStarted, current)) {
            submit(decoder, index, current, false);
            return;
          }
        } else {
          skipped = 0;
          limit = burstLimit(current);
          burstStarted = current.queuedNs + current.ageNs;
        }
        if (running && lookAhead(current, limit, skipped) && (flushPosted || !handler.getLooper().getQueue().isIdle())) {
          if (!flushPosted) flushPosted = handler.post(flush);
          if (flushPosted) {
            heldIndex = index;
            held = current;
            return;
          }
        }
        submit(decoder, index, current, false);
      } catch (RuntimeException failure) { if (running) fail("CODEC_OUTPUT"); }
    }

    @Override public void onOutputFormatChanged(MediaCodec decoder, MediaFormat format) {
      if (!running) return;
      try {
        finishHeld(decoder, false);
        formatChanged(format);
      } catch (RuntimeException failure) { if (running) fail("CODEC_FORMAT"); }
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
    lastEnqueueNs = 0;
    running = false;
    queue.stopWaiting();
    stopNotifications();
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
