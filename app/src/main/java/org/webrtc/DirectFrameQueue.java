package org.webrtc;

/**
 * Correlates MediaCodec timestamps with WebRTC timestamps. This holds metadata only,
 * never pixels. One decode producer, one output consumer, occasional diagnostic reads.
 */
final class DirectFrameQueue {
  static final int CAPACITY = 128;
  private static final long GAP_NS = 250_000_000L;
  private static final long STALL_NS = 1_800_000_000L;
  private static final long LATE_NS = 50_000_000L;

  static final class Frame {
    long captureNs, ptsUs;
    long ageNs, queuedNs;
    long nextCaptureNs, nextQueuedNs;

    private boolean consecutive(long period, long capture, long queued) {
      if (period <= 0 || captureNs <= 0 || capture <= captureNs || queued < queuedNs) return false;
      long cadence = capture - captureNs;
      return cadence >= period * 3 / 4 && cadence <= period * 5 / 4;
    }

    // A preempted output thread may return several ready pictures together
    // even though the input timestamps themselves are evenly spaced.
    boolean delayedRun(long period, long capture, long queued) {
      return ageNs >= period && consecutive(period, capture, queued) &&
          queued - queuedNs <= period * 5 / 4;
    }

    // During rapid transitions a second decoded frame may already be ready
    // even before the first has spent a full refresh in the decoder.
    // Allow a little capture jitter (16 ms captured, 13 ms queued),
    // keeping near-normal 14–18 ms TV arrivals out of this fast path.
    boolean contracted(long period, long capture, long queued) {
      if (!consecutive(period, capture, queued)) return false;
      long gap = queued - queuedNs;
      // When this output has already lost a full cycle and the
      // successor overlaps by several milliseconds, require less
      // contraction. Timestamp jitter should not conceal the pair.
      long minimum = ageNs >= period && ageNs - gap >= period / 5 ? period / 8 : period / 6;
      return gap >= period / 2 && gap < period * 5 / 6 &&
          ageNs - gap >= 1_000_000L && capture - captureNs - gap >= minimum;
    }

    // A catch-up burst released upstream can have almost zero codec age.
    // Compare deltas within each clock, never the two clock origins.
    boolean packed(long period, long capture, long queued, boolean action) {
      if (!consecutive(period, capture, queued)) return false;
      long cadence = capture - captureNs;
      long gap = queued - queuedNs;
      if (gap < period / 2) return true;
      // A partially drained burst can still compress 16.7 ms into 9–12 ms.
      if (gap >= period * 3 / 4) {
        // A milder contraction needs both a full cycle of age and a
        // measurable gain. Ordinary near-refresh arrivals still pass through.
        return action && ageNs >= period && gap < period * 5 / 6 && cadence - gap >= period / 5;
      }
      // A button/trigger edge favors the latest capture of an already
      // decoded pair. Require a real contraction even with clock jitter.
      if (action && ageNs >= gap && cadence - gap >= period / 5) return true;
      if (cadence - gap < period / 4) return false;
      if (ageNs + cadence - gap >= period + 4_000_000L) return true;
      // A mature first picture can overlap an already decoded successor
      // even with less than 4 ms of slack. Both output paths still have
      // to reserve the actual successor without waiting.
      return ageNs >= period * 3 / 4 && ageNs - gap >= 1_000_000L;
    }
    boolean checkForNewer, hasLater;
  }

  private final long[] pts = new long[CAPACITY];
  private final long[] capture = new long[CAPACITY];
  private final long[] queued = new long[CAPACITY];
  private int head, count, peak;
  private boolean waitingForInput, stopping;
  private long lastAttemptNs = -1, waitingSinceNs = -1, noSlotSinceNs = -1;
  private long outputs, totalNs, maxNs, superseded, packedSkips, noInput, evicted, unmatched;

  // No wall-clock timeout while the network is quiet. Also catch a codec which
  // stops returning input slots after accepting the first access units.
  synchronized String stallReason(long nowNs) {
    if (lastAttemptNs < 0 || nowNs - lastAttemptNs > GAP_NS) waitingSinceNs = noSlotSinceNs = -1;
    lastAttemptNs = nowNs;
    if (noSlotSinceNs >= 0 && nowNs - noSlotSinceNs >= STALL_NS) return "NO_CODEC_INPUT";
    if (count == 0) return null;
    if (waitingSinceNs < 0) waitingSinceNs = nowNs;
    return nowNs - waitingSinceNs >= STALL_NS ? "NO_CODEC_OUTPUT" : null;
  }

  synchronized void queue(long ptsUs, long captureNs, long nowNs) {
    if (count == CAPACITY) {
      head = (head + 1) % CAPACITY;
      count--;
      evicted++;
    }
    int slot = (head + count) % CAPACITY;
    pts[slot] = ptsUs;
    capture[slot] = captureNs;
    queued[slot] = nowNs;
    noSlotSinceNs = -1;
    if (waitingSinceNs < 0) waitingSinceNs = nowNs;
    peak = Math.max(peak, ++count);
    if (waitingForInput) notifyAll();
  }

  synchronized boolean take(long ptsUs, long nowNs, Frame frame) {
    if (count == 0) {
      unmatched++;
      return false;
    }
    // Keep the normal FIFO path constant regardless of queue depth.
    if (pts[head] == ptsUs) {
      read(head, nowNs, count > 1, frame);
      head = (head + 1) % CAPACITY;
    } else if (!takeReordered(ptsUs, nowNs, frame)) {
      unmatched++;
      return false;
    }
    count--;
    waitingSinceNs = -1;
    outputs++;
    totalNs += frame.ageNs;
    maxNs = Math.max(maxNs, frame.ageNs);
    return true;
  }

  private void read(int slot, long nowNs, boolean hasLater, Frame frame) {
    frame.ptsUs = pts[slot];
    frame.captureNs = capture[slot];
    frame.queuedNs = queued[slot];
    frame.ageNs = nowNs - frame.queuedNs;
    if (hasLater) {
      int next = (slot + 1) % CAPACITY;
      frame.nextCaptureNs = capture[next];
      frame.nextQueuedNs = queued[next];
    }
    frame.hasLater = hasLater;
    frame.checkForNewer = frame.ageNs >= LATE_NS && hasLater;
  }

  private boolean takeReordered(long ptsUs, long nowNs, Frame frame) {
    // Codec PTS are unique. Start at the recent end: some inputs never get an
    // output. Keep earlier entries for reordering and move only the shorter side.
    for (int offset = count - 1; offset > 0; offset--) {
      int slot = (head + offset) % CAPACITY;
      if (pts[slot] != ptsUs) continue;
      read(slot, nowNs, offset + 1 < count, frame);
      if (offset < count / 2) {
        for (int i = offset; i > 0; i--) copy(i - 1, i);
        head = (head + 1) % CAPACITY;
      } else {
        for (int i = offset; i < count - 1; i++) copy(i + 1, i);
      }
      return true;
    }
    return false;
  }

  private void copy(int from, int to) {
    int src = (head + from) % CAPACITY;
    int dst = (head + to) % CAPACITY;
    pts[dst] = pts[src];
    capture[dst] = capture[src];
    queued[dst] = queued[src];
  }

  synchronized void superseded(boolean packed) {
    superseded++;
    if (packed) packedSkips++;
  }
  synchronized void inputTimeout() {
    if (noSlotSinceNs < 0) noSlotSinceNs = lastAttemptNs;
    noInput++;
  }

  // Only called after a codec timeout. Never delay the first dequeue or
  // wait on the input producer while an output could still be pending.
  synchronized void awaitInputIfEmpty() throws InterruptedException {
    if (count != 0 || stopping) return;
    waitingForInput = true;
    try {
      while (count == 0 && !stopping) wait();
    } finally {
      waitingForInput = false;
    }
  }

  synchronized void stopWaiting() {
    stopping = true;
    notifyAll();
  }

  synchronized void clear() {
    stopping = false;
    head = count = 0;
    lastAttemptNs = waitingSinceNs = noSlotSinceNs = -1;
  }

  synchronized String diagnostics() {
    return "pending=" + count + " peak=" + peak + " outputs=" + outputs
        + " mean_us=" + (outputs == 0 ? "n/d" : totalNs / outputs / 1000)
        + " max_us=" + (outputs == 0 ? "n/d" : maxNs / 1000)
        + " superseded=" + superseded + " packed_skips=" + packedSkips + " input_timeouts=" + noInput
        + " evicted=" + evicted + " unmatched=" + unmatched;
  }
}
