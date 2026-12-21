package org.webrtc;

import android.os.SystemClock;

/** Measures the same access unit at MediaCodec input and output, even if other units are dropped. */
public final class DecoderMeasurements {
  public interface OutputListener { void output(long elapsedNs, long durationNs); }
  private final OutputListener listener;
  public DecoderMeasurements() { this(null); }
  public DecoderMeasurements(OutputListener listener) { this.listener = listener; }
  public static final class Snapshot {
    public final long frames;
    public final long totalNs;
    public final long staleFrames;

    Snapshot(long frames, long totalNs, long staleFrames) {
      this.frames = frames;
      this.totalNs = totalNs;
      this.staleFrames = staleFrames;
    }
  }

  /**
   * Bounded PTS index for non-negative times. The caller serializes access. Increasing
   * PTS and FIFO output need no scan. A decoder can also repeat or reorder timestamps.
   */
  static final class Timings {
    private final long[] pts, times;
    private int head, size;
    private long highest;

    Timings(int capacity) {
      pts = new long[capacity];
      times = new long[capacity];
    }

    void clear() { head = size = 0; }

    void put(long key, long time) {
      // As in the original insertion-ordered map, evict before admitting a full slot.
      if (size == pts.length) {
        head = (head + 1) % pts.length;
        size--;
      }
      if (size == 0 || key > highest) {
        highest = key;
      } else {
        for (int i = 0; i < size; i++) {
          int at = (head + i) % pts.length;
          if (pts[at] == key) {
            times[at] = time;
            return;
          }
        }
      }
      int tail = (head + size++) % pts.length;
      pts[tail] = key;
      times[tail] = time;
    }

    long take(long key) {
      if (size == 0) return -1;
      if (pts[head] == key) {
        long time = times[head];
        head = (head + 1) % pts.length;
        size--;
        return time;
      }
      // When earlier frames were dropped the most recent entry often matches.
      for (int i = size - 1; i > 0; i--) {
        int slot = (head + i) % pts.length;
        if (pts[slot] != key) continue;
        long result = times[slot];
        // Close the shorter side of the gap, preserving insertion order across wrap.
        if (i < size / 2) {
          for (; i > 0; i--) copy(i - 1, i);
          head = (head + 1) % pts.length;
        } else {
          for (; i < size - 1; i++) copy(i + 1, i);
        }
        size--;
        return result;
      }
      return -1;
    }

    private void copy(int from, int to) {
      int src = (head + from) % pts.length;
      int dst = (head + to) % pts.length;
      pts[dst] = pts[src];
      times[dst] = times[src];
    }
  }

  static final class Inputs {
    private static final int MAX_PENDING = 128;
    private final DecoderMeasurements measurements;
    private final Timings pending = new Timings(MAX_PENDING);

    Inputs(DecoderMeasurements measurements) { this.measurements = measurements; }

    synchronized void queue(long ptsUs) {
      pending.put(ptsUs, SystemClock.elapsedRealtimeNanos());
    }

    synchronized void discard(long ptsUs) { pending.take(ptsUs); }
    synchronized void clear() { pending.clear(); }

    synchronized Integer output(long ptsUs) {
      long start = pending.take(ptsUs);
      if (start < 0) return null;
      long now = SystemClock.elapsedRealtimeNanos();
      Integer duration = measurements.recordDuration(now - start);
      if (duration != null && measurements.listener != null) measurements.listener.output(now, now - start);
      return duration;
    }
  }

  synchronized Integer recordDuration(long ns) {
    if (ns < 0 || ns >= 1_000_000_000L) {
      staleFrames++;
      return null;
    }
    frames++;
    totalNs += ns;
    return (int) (ns / 1_000_000L);
  }

  // Elapsed time spent acquiring a codec slot, before copying/queuing the input.
  // Separate from decode duration. No media timestamps or network times enter this clock.
  private long waits, totalWaitNs, maxWaitNs, empty;
  synchronized void recordInputWait(long elapsedNs, boolean acquired) {
    if (elapsedNs < 0) return;
    waits++;
    totalWaitNs += elapsedNs;
    maxWaitNs = Math.max(maxWaitNs, elapsedNs);
    if (!acquired) empty++;
  }

  public String inputDiagnostics() {
    long count, total, peak, unavailable;
    synchronized (this) {
      count = waits;
      total = totalWaitNs;
      peak = maxWaitNs;
      unavailable = empty;
    }
    if (count == 0) return "";
    return "\nCODEC_INPUT_WAIT/samples=" + count + " mean_us=" + total / count / 1000
        + " max_us=" + peak / 1000 + " no_slot=" + unavailable;
  }

  private long frames;
  private long totalNs;
  private long staleFrames;
  public synchronized Snapshot snapshot() { return new Snapshot(frames, totalNs, staleFrames); }
}
