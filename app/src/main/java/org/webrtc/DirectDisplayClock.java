package org.webrtc;

import java.util.concurrent.locks.ReentrantLock;

/**
 * A SurfaceView can replace two pictures targeting the same refresh. Only use a
 * timestamp for a predicted collision close to a confirmed TV refresh boundary.
 * The decoder never sleeps or holds an output slot for the display.
 */
final class DirectDisplayClock {
  static final long MAX_LEAD_NS = 3_000_000L;
  private static final long TOLERANCE_NS = 250_000L;
  private static final long PHASE_GUARD_NS = 375_000L;
  private static final long EVIDENCE_NS = 5_000_000_000L;
  private static final long INPUT_WINDOW_NS = 250_000_000L;
  private static final long MAX_LATCH_NS = 2_500_000L;
  // Integer moving averages. Count one unit per event over about ten seconds
  // of raw overlaps and one second of gaps inferred from render feedback.
  private static final int RATE_WINDOW = 600;
  private static final int RATE_UNIT = 1_000;
  private static final int FREQUENT_OVERLAPS = RATE_WINDOW * RATE_UNIT * 45 / 1_000;
  private static final int PRESSURE_LIMIT = 90;
  private static final long MAX_BIAS_NS = 400_000L;
  private static final int MAX_CONSECUTIVE = 8;
  private static final int SLOTS = 128;
  private final long[] pts = new long[SLOTS], releases = new long[SLOTS];
  private final boolean[] scheduled = new boolean[SLOTS];
  private long latch, previousLatch, naturalSlot, uncertainUntil;
  private int earlyPressure, overlapRate, recentGaps;
  private final ReentrantLock lock = new ReentrantLock();
  private long minimum = Long.MAX_VALUE, previousMinimum = Long.MAX_VALUE;
  private long submitted, lastSeen, lastRender, lastPeriod, anchor;
  private long previousSlot, previousRelease, previousPts, lastGap, repeatedUntil;
  private long releaseCenter, previousGap, irregularUntil;
  private int stable, recent, consecutive, settled, irregular;
  // A short run of apparently good callbacks after a phase discontinuity
  // can be a coincidence. Reacquire for a quarter second before shifting.
  private long reacquireUntil;
  // Only the single codec output thread reads or writes this flag.
  private boolean missedRelease;

  static boolean recentInput(long now, long inputNs) {
    return inputNs != 0 && now >= inputNs && now - inputNs <= INPUT_WINDOW_NS;
  }

  // Some TV codecs report render times one to three refreshes downstream.
  // A fixed whole-cycle offset preserves the phase. Infer it only from a
  // coherent run of unshifted matches. Never subtract it from diagnostics.
  private long pipelineFloor = Long.MAX_VALUE, pipelineOffset;
  private int pipelineSamples, deepMatches;
  private long lastPipelineAdjustment;
  private static final long BUTTON_WINDOW_NS = 100_000_000L;

  static boolean recentButton(long now, long buttonNs) {
    return buttonNs != 0 && now >= buttonNs && now - buttonNs <= BUTTON_WINDOW_NS;
  }

  private void clearPipeline() {
    pipelineSamples = deepMatches = 0;
    pipelineOffset = 0;
    pipelineFloor = Long.MAX_VALUE;
  }

  private long pipeline(long elapsed, long period, boolean shifted, boolean coherent) {
    // A requested next refresh may itself cross the four-period bound.
    // Keep the learned offset for that acknowledgement only, without
    // using the requested delay as evidence of a deeper pipeline.
    if (shifted && coherent && pipelineOffset != 0 && elapsed >= pipelineOffset &&
        elapsed - pipelineOffset <= period + MAX_LEAD_NS) return pipelineOffset;
    // Do not convert a nearly two-cycle match into evidence for one
    // cycle. Until a shorter path has been measured it is ambiguous.
    boolean ambiguous = elapsed < 2 * period && elapsed >= 2 * period - TOLERANCE_NS &&
        pipelineFloor >= 2 * period;
    if (!coherent || elapsed < period - TOLERANCE_NS / 8 || elapsed >= 4 * period ||
        ambiguous || (pipelineOffset >= 2 * period && elapsed < 2 * period)) {
      if (pipelineOffset != 0) resetPhase();
      clearPipeline();
      return 0;
    }
    if (!shifted) {
      pipelineFloor = Math.min(pipelineFloor, elapsed);
      if (pipelineSamples < 24) pipelineSamples++;
      // Near a latch deadline a normal pipeline can also exceed one
      // refresh. Require repeated evidence beyond the entire latch window,
      // either from the visible picture or the preceding replaced one.
      if (elapsed > period + MAX_LEAD_NS && deepMatches < 12) deepMatches++;
      long offset = pipelineSamples < 24 || deepMatches < 12
          ? 0 : Math.max(period, pipelineFloor / period * period);
      if (offset != pipelineOffset) {
        resetPhase();
        pipelineOffset = offset;
      }
    }
    return pipelineOffset;
  }
  // Written and read only on the render notification thread.
  long intervening;

  // A preempted or batched notification must never hold up a decoded picture.
  // The unregistered PTS will be unmatched. Reacquire the phase before adjusting.
  long target(long now, long ptsUs, long age, long period) {
    return target(now, ptsUs, age, period, 0L);
  }

  long target(long now, long ptsUs, long age, long period, long inputNs) {
    return target(now, ptsUs, age, period, inputNs, 0);
  }

  long target(long now, long ptsUs, long age, long period, long inputNs, long buttonNs) {
    if (!lock.tryLock()) {
      missedRelease = true;
      return 0;
    }
    try {
      if (missedRelease || period != lastPeriod) {
        clearPipeline();
        resetPhase();
        missedRelease = false;
      }
      boolean action = recentButton(now, buttonNs);
      return register(now, ptsUs, age, period, recentInput(now, inputNs), action);
    } finally {
      lock.unlock();
    }
  }

  private void resetPhase() {
    previousMinimum = minimum = Long.MAX_VALUE;
    latch = previousLatch = naturalSlot = uncertainUntil = 0;
    earlyPressure = overlapRate = recentGaps = 0;
    anchor = lastGap = repeatedUntil = previousSlot = 0;
    stable = consecutive = recent = settled = irregular = 0;
    irregularUntil = releaseCenter = previousGap = 0;
  }

  // The renderer can notify before releaseOutputBuffer returns. Register first,
  // with a monotonic clock common to the Surface timestamp and codec callback.
  private long register(long now, long ptsUs, long age, long period, boolean interactive, boolean action) {
    int index = (int) (++submitted % SLOTS);
    pts[index] = ptsUs;
    releases[index] = now;
    scheduled[index] = false;
    long gap = now - previousRelease;
    boolean sequential = ptsUs > previousPts && gap >= 8_000_000L && gap <= 25_000_000L &&
        age >= 0 && age < 16_666_667L;
    // Track the source cadence, never the adjusted timestamps. At 60 Hz the
    // 1/16 correction averages short bursts over roughly a quarter second.
    long expected = sequential && releaseCenter != 0 ? releaseCenter + period : now;
    releaseCenter = expected + (now - expected) / 16;
    previousPts = ptsUs;
    previousRelease = now;
    recent = sequential ? Math.min(5, recent + 1) : 0;
    // Sum pairs to recognize regular long/short delivery. Keep evidence of
    // variable cadence across short quiet intervals between bursts.
    if (!sequential || previousGap == 0) {
      irregular = 0;
    } else if (Math.abs(gap + previousGap - 2 * period) > TOLERANCE_NS) {
      irregular = Math.min(5, irregular + 1);
    } else {
      irregular = Math.max(0, irregular - 1);
    }
    if (irregular >= 3) irregularUntil = now + 1_000_000_000L;
    previousGap = gap;
    // Three settled intervals can drift by at most one phase tolerance in total.
    settled = sequential && Math.abs(gap - period) <= TOLERANCE_NS / 4 ? Math.min(3, settled + 1) : 0;
    int chain = consecutive;
    consecutive = 0;
    if (period == 0 || period != lastPeriod || anchor == 0 || now < anchor || now < reacquireUntil) {
      previousSlot = 0;
      return 0;
    }
    if (now - anchor > 150_000_000L) {
      resetPhase();
      return 0;
    }
    // The shortest release-to-render interval is an upper bound on how
    // early the compositor latches. Leave room for callback timestamp noise.
    // Only unadjusted frames that missed the boundary can corroborate it.
    // Otherwise our own timestamps could keep inflating this estimate.
    long upper = Math.max(0L, Math.min(minimum, previousMinimum) - PHASE_GUARD_NS);
    boolean variable = now <= irregularUntil;
    boolean adapt = variable && now > uncertainUntil;
    long margin = Math.min(upper, MAX_LATCH_NS);
    if (adapt) margin = Math.min(margin, Math.max(latch, previousLatch));
    long slot = now + margin + period - (now + margin - anchor) % period;
    recentGaps -= recentGaps / 60;
    overlapRate -= overlapRate / RATE_WINDOW;
    // Count natural overlaps independently of requested shifts. Bias towards
    // early collisions when more than one in three falls on the early side.
    if (adapt && recent >= 2 && naturalSlot != 0 && Math.abs(naturalSlot - slot) < period / 4) {
      overlapRate += RATE_UNIT;
      earlyPressure = slot - expected - margin > 2 * TOLERANCE_NS
          ? Math.min(PRESSURE_LIMIT, earlyPressure + 2)
          : Math.max(-PRESSURE_LIMIT, earlyPressure - 1);
    }
    naturalSlot = slot;
    long prior = previousSlot;
    previousSlot = slot;
    // Do not apply the low-delay policy while a deeper pipeline is
    // being measured. Once calibrated preserve immediate button edges.
    if (pipelineOffset == 0 && deepMatches >= 2) return 0;
    if ((action && pipelineOffset != 0) || recent < (adapt ? 2 : 5) || lastGap == 0 ||
        now - lastGap < period / 2 || now - lastGap > EVIDENCE_NS ||
        chain >= MAX_CONSECUTIVE || (chain > 0 && settled == 3) ||
        Math.abs(slot - prior) > period / 4 ||
        slot - now > MAX_LEAD_NS - TOLERANCE_NS) return 0;

    // A near-steady pair can straddle the previous refresh within the
    // precision of the feedback. Start a shift only if the prior release
    // missed that refresh even with the smallest confirmed latch margin.
    // In a chain its requested timestamp already establishes the slot.
    long confirmed = Math.max(latch, previousLatch);
    if (chain == 0 && now - gap < slot - period + TOLERANCE_NS - confirmed)
      return 0;

    // A confirmed gap and a new overlap can be enough for a short burst.
    // With repeated gaps allow a little more uncertainty. If the source has
    // settled ahead of the boundary, stop carrying a one-refresh delay forward.
    boolean repeated = now <= repeatedUntil;
    // No chains on a delayed pipeline. Never carry a timestamp forward
    // through a burst of input, or experimentally move an isolated gap.
    // A short lead can still move a frame by a whole refresh. Budget at
    // most one such request per 24 refreshes on a downstream pipeline.
    if (pipelineOffset != 0 && (!repeated || chain != 0 || now <= uncertainUntil ||
        (lastPipelineAdjustment != 0 && now - lastPipelineAdjustment < 24 * period))) return 0;
    // Regular cadence retains the original 2.5 s window after two gaps.
    if (!variable && now > repeatedUntil - EVIDENCE_NS / 2) return 0;
    if (!repeated && (stable < 12 || slot - now > MAX_LEAD_NS - PHASE_GUARD_NS)) return 0;
    long uncertainty = repeated ? margin / 3 : margin / 2;
    long allowance;
    if (adapt) {
      allowance = variableAllowance(slot - now - margin, interactive);
    } else {
      allowance = (repeated ? 3 : 2) * PHASE_GUARD_NS;
      if (now - lastGap < MAX_CONSECUTIVE * period) allowance += TOLERANCE_NS;
    }
    if (expected + margin - uncertainty + allowance < slot) return 0;
    consecutive = chain + 1;
    if (pipelineOffset != 0) lastPipelineAdjustment = now;
    scheduled[index] = true;
    previousSlot += period;
    return slot + TOLERANCE_NS;
  }

  private long variableAllowance(long lead, boolean interactive) {
    long bias = earlyPressure * MAX_BIAS_NS / PRESSURE_LIMIT;
    long extra = Math.min(PHASE_GUARD_NS, Math.max(0L, lead - MAX_LEAD_NS / 2));
    long allowance = 1_000_000L + bias + extra;
    // A shift can cost a full refresh. During input skip marginal shifts
    // when overlaps are frequent, unless this is already the least tolerant
    // part of the range and we are still seeing several gaps per second.
    boolean struggling = bias < -MAX_BIAS_NS / 2 && recentGaps >= 4 * RATE_UNIT;
    if (interactive && overlapRate > FREQUENT_OVERLAPS && !struggling) {
      allowance -= Math.max(0L, 350_000L - Math.max(0L, bias));
    }
    return allowance;
  }

  // Return the interval from release call to codec-reported render, or -1 for
  // unmatched, stale or repeated PTS. No extrapolation from callback arrival.
  long observe(long ptsUs, long rendered, long period) {
    lock.lock();
    try {
      return match(ptsUs, rendered, period);
    } finally {
      lock.unlock();
    }
  }

  private long match(long ptsUs, long rendered, long period) {
    intervening = 0;
    long first = Math.max(lastSeen + 1, submitted - SLOTS + 1);
    for (long seq = first; seq <= submitted; seq++) {
      int i = (int) (seq % SLOTS);
      if (pts[i] != ptsUs) continue;
      long elapsed = rendered - releases[i];
      if (elapsed < 0 || rendered <= lastRender) return -1;
      if (lastSeen > 0) intervening = seq - lastSeen - 1;
      long dt = rendered - lastRender;
      long cycles = period > 0 ? (dt + period / 2) / period : 0;
      boolean coherent = period > 0 && period == lastPeriod && cycles >= 1 && cycles <= 4 &&
          Math.abs(dt - cycles * period) <= TOLERANCE_NS;
      if (coherent && intervening == 1 && !scheduled[i] && elapsed >= period &&
          elapsed <= period + MAX_LEAD_NS && deepMatches < 12) {
        int before = (int) ((seq - 1) % SLOTS);
        long span = rendered - releases[before];
        if (!scheduled[before] && span > period + MAX_LEAD_NS && span <= 2 * period)
          deepMatches++;
      }
      long offset = pipeline(elapsed, period, scheduled[i], coherent);
      long phaseDelay = Math.max(0L, elapsed - offset);
      if (seq / 60 != lastSeen / 60) {
        previousLatch = latch;
        latch = 0;
        previousMinimum = minimum;
        minimum = Long.MAX_VALUE;
      }
      if (!scheduled[i] && phaseDelay > period && phaseDelay <= period + MAX_LEAD_NS) {
        latch = Math.max(latch, phaseDelay - period);
      }
      minimum = Math.min(minimum, phaseDelay);
      lastSeen = seq;
      if (!coherent || phaseDelay > 2 * period) {
        if (lastRender > 0 && lastPeriod == period && period > 0 &&
            cycles >= 1 && cycles <= 4 && Math.abs(dt - cycles * period) > TOLERANCE_NS)
          reacquireUntil = rendered + 15 * period;
        resetPhase();
        minimum = phaseDelay;
      } else if (++stable >= 6) {
        // A noisy callback phase can still support the original two-cycle
        // check, but cannot reliably locate a replacement inside one cycle.
        if (Math.abs(dt - cycles * period) > TOLERANCE_NS / 8) {
          uncertainUntil = rendered + 60 * period;
        }
        // Smooth small deviations, and re-anchor when the phase drifts.
        long phase = anchor == 0 ? rendered : anchor + cycles * period;
        long error = rendered - phase;
        anchor = Math.abs(error) > TOLERANCE_NS ? rendered : phase + error / 4;
        // With irregular delivery a replacement and the empty refresh can
        // occur apart. Require both releases in the same refresh window and
        // the second close to the boundary, not just a missing notification.
        long other = rendered - offset - releases[(int) ((seq - 1) % SLOTS)];
        boolean sameSlot = phaseDelay < MAX_LEAD_NS && other > phaseDelay &&
            other <= period + Math.min(latch, MAX_LATCH_NS);
        boolean overlap = rendered < irregularUntil && rendered > uncertainUntil && sameSlot;
        // With a delayed pipeline, require evidence from both release times.
        // A late notification or a missing callback alone is insufficient.
        if (intervening == 1 && (cycles == 2 || overlap) && recent == 5 &&
            (offset == 0 || (sameSlot && rendered > uncertainUntil))) {
          if (lastGap > 0 && rendered - lastGap <= 2_000_000_000L)
            repeatedUntil = rendered + EVIDENCE_NS;
          recentGaps += RATE_UNIT;
          lastGap = rendered;
        }
      }
      lastPeriod = period;
      lastRender = rendered;
      return elapsed;
    }
    return -1;
  }
}
