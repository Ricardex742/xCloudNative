package org.webrtc;

import android.os.SystemClock;
import java.util.LinkedHashMap;

/** Measures the same access unit at MediaCodec input and output, even if other units are dropped. */
public final class DecoderMeasurements {
  public static final class Snapshot {
    public final long frames;
    public final long totalNs;

    Snapshot(long frames, long totalNs) {
      this.frames = frames;
      this.totalNs = totalNs;
    }
  }

  static final class Inputs {
    private static final int MAX_PENDING = 128;
    private final DecoderMeasurements measurements;
    private final LinkedHashMap<Long, Long> pending = new LinkedHashMap<>();

    Inputs(DecoderMeasurements measurements) { this.measurements = measurements; }

    synchronized void queue(long ptsUs) {
      if (pending.size() >= MAX_PENDING) pending.remove(pending.keySet().iterator().next());
      pending.put(ptsUs, SystemClock.elapsedRealtimeNanos());
    }

    synchronized void discard(long ptsUs) { pending.remove(ptsUs); }
    synchronized void clear() { pending.clear(); }

    synchronized Integer output(long ptsUs) {
      Long start = pending.remove(ptsUs);
      if (start == null) return null;
      long ns = SystemClock.elapsedRealtimeNanos() - start;
      if (ns < 0) return null;
      measurements.add(ns);
      return (int) (ns / 1_000_000L);
    }
  }

  private long frames;
  private long totalNs;
  private synchronized void add(long ns) { frames++; totalNs += ns; }
  public synchronized Snapshot snapshot() { return new Snapshot(frames, totalNs); }
}
