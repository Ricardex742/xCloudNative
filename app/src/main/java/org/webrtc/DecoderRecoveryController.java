package org.webrtc;

import java.util.concurrent.atomic.AtomicReference;

/** Cross-thread request only: the actual reset runs on WebRTC's decoder thread, at an IDR. */
public final class DecoderRecoveryController {
  public interface ResetRequest { void request(); }
  private final AtomicReference<ResetRequest> active = new AtomicReference<>();
  private volatile String event = "NONE";
  // One writer per clock. Never poll JNI, allocate or take the input lock on
  // either decoder thread. Output progress also disarms the network watchdog.
  private volatile long inputNs, outputNs;
  void submitted() { inputNs = System.nanoTime(); }
  void delivered() { outputNs = System.nanoTime(); }
  public long lastVideoMs() {
    return active.get() == null ? 0 : Math.max(inputNs, outputNs) / 1_000_000L;
  }
  void attach(ResetRequest request) {
    inputNs = outputNs = 0;
    active.set(request);
  }
  void detach(ResetRequest request) { active.compareAndSet(request, null); }
  public boolean requestReset() {
    ResetRequest request = active.get();
    if (request == null) return false;
    request.request();
    event = "AWAITING_KEYFRAME";
    return true;
  }

  void record(String status) { event = status; }
  public String diagnostics() { return "DECODER_RECOVERY/" + event; }
}
