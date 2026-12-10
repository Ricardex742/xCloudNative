package org.webrtc;

import android.os.SystemClock;
import android.view.Surface;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** One Surface and one transport. Falling back is permanent for this transport. */
public final class DirectVideoTarget {
  public interface Listener {
    void onSubmission(DirectVideoTarget target, long elapsedNs);
    void onFirstSubmissionOrSize(DirectVideoTarget target, long elapsedNs, int width, int height);
    void onFallback(DirectVideoTarget target);
  }

  private final Surface surface;
  private final Listener listener;
  private final AtomicReference<String> fallback = new AtomicReference<>();
  private final AtomicLong submitted = new AtomicLong();
  private volatile int width;
  private volatile int height;

  public DirectVideoTarget(Surface surface, Listener listener) {
    this.surface = surface;
    this.listener = listener;
  }

  Surface surface() { return surface; }
  public boolean available() { return fallback.get() == null && surface.isValid(); }
  public boolean hasSubmitted() { return submitted.get() > 0; }
  public boolean active() { return available() && hasSubmitted(); }
  public String state() {
    String reason = fallback.get();
    return reason != null ? "EGL/" + reason : active() ? "DIRECT" : "WAITING";
  }

  public void fallback(String reason) {
    if (fallback.compareAndSet(null, reason)) listener.onFallback(this);
  }

  void submitted(int width, int height) {
    if (!available()) return;
    long count = submitted.incrementAndGet();
    long now = SystemClock.elapsedRealtimeNanos();
    listener.onSubmission(this, now);
    if (count == 1 || width != this.width || height != this.height) {
      this.width = width;
      this.height = height;
      listener.onFirstSubmissionOrSize(this, now, width, height);
    }
  }
}
