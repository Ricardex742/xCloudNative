package org.webrtc;

import android.os.SystemClock;
import android.view.Surface;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** One Surface and one transport. A failed target must be replaced before decoding resumes. */
public final class DirectVideoTarget {
  public interface Listener {
    void onSubmission(DirectVideoTarget target, long elapsedNs);
    void onFirstSubmissionOrSize(DirectVideoTarget target, long elapsedNs, int width, int height);
    void onFailure(DirectVideoTarget target, String reason);
  }

  /** Optional session counters. All times are monotonic, in elapsedRealtime nanoseconds. */
  public interface Measurements {
    void input(long atNs);
    void started(String route);
    void output(long atNs, long ageNs, long releaseNs, boolean superseded);
    void rendered(long atNs);
    default void feedback(long atNs, long deliveryNs, long releaseToRenderNs, long intervening) {
      rendered(atNs);
    }
    default void adjusted(long atNs, long leadNs) {}
    void inputTimeout(long atNs);
  }

  final Measurements measurements;
  final boolean requestAsync;
  volatile long refreshPeriodNs;
  volatile long lastInputNs, lastButtonNs, lastRapidInputNs;

  /** One-way hint only. Input never acquires the display clock or waits for video. */
  public void noteInput() { noteInput(false); }

  public void noteInput(boolean action) {
    long period = refreshPeriodNs;
    if (period == 0) return;
    long now = System.nanoTime();
    if (action) {
      if (DirectDisplayClock.recentButton(now, lastButtonNs)) lastRapidInputNs = now;
      lastButtonNs = now;
    } else {
      // Repeated axis updates are a sustained interaction, not button edges.
      // The display clock must still be able to distinguish the two.
      long previous = lastInputNs;
      if (previous > 0 && now >= previous && now - previous <= 2 * period) lastRapidInputNs = now;
    }
    lastInputNs = now;
  }


  /** Only a 60 Hz television with a 60 fps session is eligible. */
  public void setTvRefreshRate(float hz) {
    refreshPeriodNs = hz >= 59f && hz <= 61f ? Math.round(1_000_000_000.0 / hz) : 0;
  }
  private volatile DirectFrameQueue currentQueue;
  private volatile String mode = "WAITING";
  private volatile String activeRoute = "DIRECT";
  private final Surface surface;
  private final Listener listener;
  private final AtomicReference<String> failure = new AtomicReference<>();
  private final AtomicLong submitted = new AtomicLong();
  private volatile int width;
  private volatile int height;

  public DirectVideoTarget(Surface surface, Listener listener) {
    this(surface, false, listener);
  }

  public DirectVideoTarget(Surface surface, boolean requestAsync, Listener listener) {
    this(surface, requestAsync, null, listener);
  }

  public DirectVideoTarget(Surface surface, boolean requestAsync, Measurements measurements, Listener listener) {
    this.measurements = measurements;
    this.requestAsync = requestAsync;
    this.surface = surface;
    this.listener = listener;
  }

  void decoderStarted(DirectFrameQueue queue, boolean async, boolean hints, boolean lowLatency) {
    String actual = async ? "ASYNC" : requestAsync ? "SYNC_FALLBACK" : "SYNC";
    activeRoute = "DIRECT_" + actual;
    mode = actual + " priority_requested=" + hints + " low_latency_requested=" + lowLatency;
    currentQueue = queue;
    if (measurements != null) measurements.started(activeRoute);
  }

  public String activeRoute() { return activeRoute; }

  public String diagnostics() {
    DirectFrameQueue queue = currentQueue;
    return "DIRECT_CODEC_QUEUE/" + mode + (queue == null ? "" : " " + queue.diagnostics());
  }

  Surface surface() { return surface; }
  public boolean available() { return failure.get() == null && surface.isValid(); }
  public boolean hasSubmitted() { return submitted.get() > 0; }
  public boolean active() { return available() && hasSubmitted(); }
  boolean acceptsRenderTiming() { return failure.get() == null && hasSubmitted(); }
  public String state() {
    String reason = failure.get();
    return reason != null ? "DIRECT/" + reason : active() ? "DIRECT" : "DIRECT/WAITING";
  }

  public void fail(String reason) {
    if (failure.compareAndSet(null, reason)) listener.onFailure(this, reason);
  }

  public void retire() { failure.compareAndSet(null, "RETIRED"); }

  boolean submitted(int width, int height) {
    if (!available()) return false;
    long count = submitted.incrementAndGet();
    long now = SystemClock.elapsedRealtimeNanos();
    listener.onSubmission(this, now);
    if (count == 1 || width != this.width || height != this.height) {
      this.width = width;
      this.height = height;
      listener.onFirstSubmissionOrSize(this, now, width, height);
    }
    return failure.get() == null;
  }
}
