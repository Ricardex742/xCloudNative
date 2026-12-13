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

  private final Surface surface;
  private final Listener listener;
  private final AtomicReference<String> failure = new AtomicReference<>();
  private final AtomicLong submitted = new AtomicLong();
  private volatile int width;
  private volatile int height;

  public DirectVideoTarget(Surface surface, Listener listener) {
    this.surface = surface;
    this.listener = listener;
  }

  Surface surface() { return surface; }
  public boolean available() { return failure.get() == null && surface.isValid(); }
  public boolean hasSubmitted() { return submitted.get() > 0; }
  public boolean active() { return available() && hasSubmitted(); }
  public String state() {
    String reason = failure.get();
    return reason != null ? "DIRECT/" + reason : active() ? "DIRECT" : "DIRECT/WAITING";
  }

  public void fail(String reason) {
    if (failure.compareAndSet(null, reason)) listener.onFailure(this, reason);
  }

  public void retire() { failure.compareAndSet(null, "RETIRED"); }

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
