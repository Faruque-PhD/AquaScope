package com.example.root.ffttest2;

import java.util.Arrays;

/**
 * Pure signal processing for the optical link: OOK demodulation, 4B5B decoding.
 *
 * Split out of {@link OpticalReceiver} deliberately. The receiver class is bound
 * to CameraX and Android image formats, which makes it untestable without a
 * device. Everything that decides "was that bit a 1?" lives here and takes plain
 * arrays, so the whole chain can be exercised against a synthetic frame stream
 * with known ground truth.
 *
 * A symbol is decided by averaging the samples inside its time window, which is
 * a majority vote that tolerates the dropped and duplicated frames a phone camera
 * produces under load.
 */
final class Demodulator {

    private Demodulator() {}

    /**
     * Find the burst, lock onto its symbol grid, then read the payload.
     *
     * Timing recovery is the crux of this link, and the frame rate makes the
     * obvious approaches wrong.
     *
     * Chaining windows frame to frame accumulates rounding error until a window
     * straddles two symbols, so the grid is anchored on absolute time from the
     * burst start instead.
     *
     * The transmitter's actual symbol cadence is recovered: the preamble's
     * rising edges give the true period to within a couple of milliseconds, and
     * a fine period sweep at sub-millisecond resolution finishes the job. The
     * real cadence is the configured sleep plus the torch toggle and scheduler
     * latency (measured 204.7 ms against a nominal 200 ms), a 'rate error'
     * rather than an offset, so a fixed grid alone can never land on it. The
     * 4B5B code table grades every candidate: a misaligned grid turns valid
     * code words into invalid ones, so the table acts as a checksum over the
     * whole payload, and among candidates that pass it fully the most-centered
     * grid wins (a near-miss grid can read full-valid yet sit partly over a
     * symbol boundary, so validity alone is not enough). A lock that reads the
     * preamble but still yields invalid code is discarded rather than returned
     * as a plausible wrong image.
     *
     * Each symbol is sampled over its middle 60 percent, keeping samples that
     * land near a boundary out of both symbols it touches.
     *
     * @param samples     per-frame luminance in arrival order
     * @param times       arrival timestamps in ms, parallel to samples
     * @param count       number of valid entries
     * @param threshold   decision threshold; a symbol is ON if its mean >= this
     * @param symbolMs    nominal symbol duration
     * @param preambleLen expected preamble length in symbols
     * @param expectedBits payload length in line bits
     * @return payload bytes, or null if the burst was not found or was short
     */
    static int[] demodulate(float[] samples, long[] times, int count, float threshold,
                            int symbolMs, int preambleLen, int expectedBits) {
        if (count < preambleLen || threshold <= 0f) return null;

        // A receiver re-arm (burst close or medium switch) restarts the capture
        // from an empty buffer, so a shrinking count marks a new burst. The fine
        // sweep is throttled by wall clock, but a burst that starts before the
        // previous burst's throttle expired must still be allowed its first
        // sweep; reset the throttle here instead of holding back a whole burst.
        if (count < lastDemodCount - 2) {
            lastFineSweepTime = -10_000;
            lastPartialScoreTime = -10_000;
        }
        lastDemodCount = count;

        // Use the first rising edge only. Searching 24 starts lets a noisy
        // payload edge masquerade as a preamble and produced a spurious
        // preambleP=299 fit with score=99/192 in the 16:11 run. The best
        // (189/192) decode locked onto the real first edge.
        int[] starts = findBurstStartCandidates(samples, count, threshold, 1);
        if (starts.length == 0) return null;

        // A transition can only be seen at the next frame, so the burst start is
        // at most one frame early. Search one frame either side of it.
        long nominalFrame = estimateFramePeriod(times, count);
        int groups = expectedBits / 5;
        Candidate best = new Candidate();
        best.score = -1;
        best.period = symbolMs;
        best.phase = times[starts[0]];
        lastFittedPeriodMs = 0;
        lastFittedPhaseMs = 0;
        lastFittedScore = -1;
        lastCandidateStartCount = 0;
        lastPreambleFitFound = false;
        lastPreamblePeriodMs = 0;
        lastPreamblePhaseMs = 0;
        lastBestEffortBytes = null;
        lastByteValid = null;
        lastBestEffortGroups = 0;
        lastBestEffortScore = -1;
        lastBestEffortInvalidGroups = 0;
        lastBestEffortInvalidBytes = 0;
        int partialBestScore = -1;
        double partialBestPhase = 0;
        double partialBestPeriod = symbolMs;

        double[] preambleFitLog = null;
        boolean anyCaptured = false;
        long now = System.currentTimeMillis();
        boolean allowHeavy = now - lastFineSweepTime > FINE_SWEEP_INTERVAL_MS;

        for (int si = 0; si < starts.length; si++) {
            int start = starts[si];

            double[] preambleFit = estimatePreamblePeriod(samples, times, count, threshold,
                    start, preambleLen, symbolMs);
            if (preambleFit != null) {
                double fp = preambleFit[1];
                // Reject clearly implausible fits (missed/aliased edges). A real
                // transmitter runs close to nominal (small scheduler overhead).
                if (fp < symbolMs * 0.80 || fp > symbolMs * 1.20) {
                    preambleFit = null;
                }
            }
            if (preambleFit != null) {
                // A real preamble is at the start of the burst. Fits found deep in
                // the payload are spurious rising-edge patterns, not preambles.
                long earliest = times[starts[0]];
                if (preambleFit[0] > earliest + 15000 || preambleFit[0] < earliest - 2000) {
                    preambleFit = null;
                }
            }
            if (preambleFit != null) preambleFitLog = preambleFit;

            // The receiver has "captured the payload" only when the buffer is long
            // enough for the *longest* period we are about to test, not merely the
            // nominal 300 ms. In the 23:39 run the preamble measured 307.54 ms while
            // the transmitter ran at 308.1 ms; at 292.8 s of buffer the 307.5 ms
            // grid could not read 960 line bits yet, so only a bogus 292.72 ms grid
            // fitted and scored 84/192. Waiting for the preamble-derived period
            // (plus 1%) leaves the real grid eligible before the deadline.
            double capturePeriod = Math.max(symbolMs,
                    preambleFit != null ? preambleFit[1] : symbolMs) * 1.01;
            boolean payloadCaptured = times[start]
                    + (long) ((preambleLen + expectedBits) * capturePeriod + 2 * nominalFrame)
                    <= times[count - 1];
            if (payloadCaptured) anyCaptured = true;

            if (!payloadCaptured) {
                if (preambleFit != null) {
                    consider(samples, times, count, threshold, preambleFit[0], preambleFit[1],
                            preambleLen, expectedBits, groups, best);
                }
                // Partial scoring helps lock alignment before the full 5-min payload
                // is buffered. It is expensive (it reads every available 4B5B group
                // for each phase offset), so run it at most once a second rather
                // than on every frame: during accumulation `allowHeavy` stays true
                // because the fine-sweep timestamp is only refreshed once the
                // payload is complete, and scoring every frame starves the camera.
                if (allowHeavy && now - lastPartialScoreTime >= PARTIAL_SCORE_INTERVAL_MS) {
                    lastPartialScoreTime = now;
                    double[] phaseCenters = preambleFit != null
                            ? new double[]{preambleFit[0], times[start]}
                            : new double[]{times[start]};
                    for (double center : phaseCenters) {
                        for (long off = -nominalFrame * 2; off <= nominalFrame * 2; off += PHASE_STEP_MS) {
                            int ps = scorePartial(samples, times, count, threshold,
                                    center + off, symbolMs, preambleLen, expectedBits);
                            if (ps > partialBestScore) {
                                partialBestScore = ps;
                                partialBestPhase = center + off;
                                partialBestPeriod = symbolMs;
                            }
                        }
                    }
                }
                continue;
            }

            // Cheap attempts for this candidate start.
            if (preambleFit != null) {
                consider(samples, times, count, threshold, preambleFit[0], preambleFit[1],
                        preambleLen, expectedBits, groups, best);
                for (double dph = -nominalFrame; dph <= nominalFrame; dph += PHASE_STEP_MS) {
                    consider(samples, times, count, threshold, preambleFit[0] + dph, preambleFit[1],
                            preambleLen, expectedBits, groups, best);
                }
            }
            for (long offset = -nominalFrame; offset <= nominalFrame; offset += PHASE_STEP_MS) {
                consider(samples, times, count, threshold, times[start] + offset, symbolMs,
                        preambleLen, expectedBits, groups, best);
                if (best.score >= groups) break;
            }
            // Try best partial-alignment hint once we have full payload.
            if (partialBestScore > 0) {
                consider(samples, times, count, threshold, partialBestPhase, partialBestPeriod,
                        preambleLen, expectedBits, groups, best);
                for (double dph = -nominalFrame; dph <= nominalFrame; dph += PHASE_STEP_MS) {
                    consider(samples, times, count, threshold, partialBestPhase + dph, partialBestPeriod,
                            preambleLen, expectedBits, groups, best);
                    if (best.score >= groups) break;
                }
            }

            if (best.score < groups && allowHeavy) {
                long phaseSpan = Math.max(nominalFrame, symbolMs / 2L);
                for (int candMs : candidateSymbolPeriodsMs(symbolMs)) {
                    double period = candMs;
                    for (long offset = -phaseSpan; offset <= phaseSpan; offset += PHASE_STEP_MS) {
                        consider(samples, times, count, threshold, times[start] + offset, period,
                                preambleLen, expectedBits, groups, best);
                    }
                    if (best.score >= groups) break;
                }
                if (best.score < groups && preambleFit != null) {
                    for (int candMs : candidateSymbolPeriodsMs(symbolMs)) {
                        double period = candMs;
                        for (long offset = -phaseSpan; offset <= phaseSpan; offset += PHASE_STEP_MS) {
                            consider(samples, times, count, threshold, preambleFit[0] + offset, period,
                                    preambleLen, expectedBits, groups, best);
                        }
                        if (best.score >= groups) break;
                    }
                }

                if (best.score < groups) {
                    double fineLo = Math.min(symbolMs, preambleFit != null ? preambleFit[1] : symbolMs)
                            - FINE_WINDOW_MARGIN_MS;
                    double fineHi = Math.max(symbolMs, preambleFit != null ? preambleFit[1] : symbolMs)
                            + FINE_WINDOW_MARGIN_MS;
                    double[] phaseCenters = (preambleFit != null)
                            ? new double[]{best.phase, preambleFit[0]}
                            : new double[]{best.phase};
                    for (double period = fineLo; period <= fineHi; period += FINE_PERIOD_STEP_MS) {
                        for (double center : phaseCenters) {
                            for (double phase = center - FINE_PHASE_SPAN_MS;
                                 phase <= center + FINE_PHASE_SPAN_MS;
                                 phase += FINE_PHASE_STEP_MS) {
                                consider(samples, times, count, threshold, phase, period,
                                        preambleLen, expectedBits, groups, best);
                            }
                        }
                        if (best.score >= groups) break;
                    }

                    double[] refineCenters = (preambleFit != null)
                            ? new double[]{best.phase, preambleFit[0]}
                            : new double[]{best.phase};
                    for (double period = best.period - FINE_REFINE_SPAN_MS;
                         period <= best.period + FINE_REFINE_SPAN_MS;
                         period += FINE_PERIOD_STEP_REFINE_MS) {
                        for (double center : refineCenters) {
                            for (double phase = center - FINE_PHASE_SPAN_MS;
                                 phase <= center + FINE_PHASE_SPAN_MS;
                                 phase += FINE_PHASE_STEP_MS / 2) {
                                consider(samples, times, count, threshold, phase, period,
                                        preambleLen, expectedBits, groups, best);
                            }
                        }
                        if (best.score >= groups && best.centered >= 1.0) break;
                    }

                    // When close to a full decode, do a tighter/finer search around
                    // the best candidate - small phase/period nudges often fix the
                    // last few marginal symbols.
                    if (best.score >= groups - 4 && best.score < groups) {
                        double bp = best.period;
                        double bph = best.phase;
                        for (double period = bp - 1.0; period <= bp + 1.0; period += 0.005) {
                            for (double phase = bph - 20.0; phase <= bph + 20.0; phase += 0.5) {
                                consider(samples, times, count, threshold, phase, period,
                                        preambleLen, expectedBits, groups, best);
                            }
                            if (best.score >= groups) break;
                        }
                    }
                }
            }

            if (best.score >= groups) break;
        }

        if (allowHeavy && anyCaptured) {
            lastFineSweepTime = now;
            try {
                Utils.log("Demodulator: period fit P=" + String.format("%.2f", best.period)
                        + "ms phase=" + (long) best.phase + " score=" + best.score + "/" + groups
                        + " centered=" + String.format("%.3f", best.centered)
                        + (preambleFitLog != null
                        ? " preambleP=" + String.format("%.2f", preambleFitLog[1])
                        + " preamblePh=" + (long) preambleFitLog[0]
                        : " preambleFit=none")
                        + " starts=" + starts.length);
            } catch (Throwable ignored) {
                // Host unit tests run Demodulator without Android/Utils runtime.
            }
        }

        lastFittedPeriodMs = best.period;
        lastFittedPhaseMs = best.phase;
        lastFittedScore = best.score;
        lastCandidateStartCount = starts.length;
        lastPreambleFitFound = preambleFitLog != null;
        lastPreamblePeriodMs = preambleFitLog != null ? preambleFitLog[1] : 0;
        lastPreamblePhaseMs = preambleFitLog != null ? preambleFitLog[0] : 0;
        lastBestEffortGroups = groups;

        if (best.bits == null || best.score < groups) {
            // Keep a tolerant best-effort decode for usable bursts so the receiver
            // can salvage them at deadline instead of dropping everything. Invalid
            // 4B5B groups become erasure-marked tokens for the recovery model.
            if (best.bits != null && worthSalvaging(best.score, groups)) {
                boolean[] groupOk = new boolean[groups];
                int[] bytes = decodeLineBitsTolerant(best.bits, groupOk);
                if (bytes != null) {
                    boolean[] byteValid = groupOkToByteValid(groupOk, bytes.length);
                    int invalidGroups = 0;
                    for (boolean ok : groupOk) if (!ok) invalidGroups++;
                    int invalidBytes = 0;
                    for (boolean ok : byteValid) if (!ok) invalidBytes++;
                    lastBestEffortBytes = bytes;
                    lastByteValid = byteValid;
                    lastBestEffortGroups = groups;
                    lastBestEffortScore = best.score;
                    lastBestEffortInvalidGroups = invalidGroups;
                    lastBestEffortInvalidBytes = invalidBytes;
                }
            }
            return null;
        }
        lastBestEffortBytes = null;
        lastByteValid = null;
        return decodeLineBits(best.bits);
    }

    /**
     * A candidate grid and its quality measures.
     */
    private static final class Candidate {
        int[] bits;
        int score;
        double centered = -1;
        double period;
        double phase;
    }

    /** Capture length of the previous demodulate call, for burst detection. */
    private static int lastDemodCount = 0;

    /**
     * Score one (phase, period) pair and fold it into the best so far.
     *
     * <p>Phase, not score, is the scalar that matters once the grid is even
     * close: any phase inside the wide band where the preamble alternates reads
     * the whole payload with the same 4B5B words, because a window that sits
     * entirely inside its symbol decides identically. The centeredness measure
     * (does the inset decision agree with the full-symbol majority?) separates
     * those full-valid candidates cheaply, and it is the grid the transmitter
     * actually used - not just any grid that decodes to valid words - that wins
     * a fully valid but near-miss tie. Comparing centeredness on every partial
     * score would swamp the sweep, so it is only computed for full-valid
     * candidates, which is exactly where a wrong-but-plausible decode hurts.
     */
    private static void consider(float[] samples, long[] times, int count, float threshold,
                                 double phase, double period, int preambleLen, int expectedBits,
                                 int groups, Candidate best) {
        int[] bits = readBits(samples, times, count, threshold, phase, period,
                preambleLen, expectedBits);
        if (bits == null) return;

        int score = scoreCodeValidity(bits, expectedBits);
        if (score < best.score) return;
        if (score == best.score && best.score >= 0 && best.centered >= 0 && score < groups) {
            // Partial-score ties carry no content risk; keep the first.
            return;
        }
        double centered = score >= groups
                ? centeredness(samples, times, count, threshold, phase, period,
                        preambleLen, expectedBits)
                : -1;
        if (score > best.score
                || (score == best.score && centered > best.centered)) {
            best.bits = bits;
            best.score = score;
            best.centered = centered;
            best.period = period;
            best.phase = phase;
        }
    }

    /**
     * Fraction of symbols whose inset-window decision matches the full-window
     * majority. A grid that straddles a boundary disagrees at that symbol; a
     * centered grid agrees everywhere.
     */
    private static double centeredness(float[] samples, long[] times, int count, float threshold,
                                       double phase, double period, int preambleLen,
                                       int expectedBits) {
        int agree = 0;
        int total = 0;
        for (int k = 0; k < preambleLen + expectedBits; k++) {
            double symStart = phase + k * period;
            if (symStart + period > times[count - 1]) break;
            int full = decide(samples, times, count, symStart, symStart + period, threshold);
            int inset = decide(samples, times, count, symStart + period * SAMPLE_INSET,
                    symStart + period * (1.0 - SAMPLE_INSET), threshold);
            agree += (full == inset) ? 1 : 0;
            total++;
        }
        return total == 0 ? 0 : agree / (double) total;
    }

    /**
     * Fit the transmitter's actual symbol period from the preamble.
     *
     * <p>The transmitter sleeps for the configured period per symbol, but the
     * torch toggle call and the scheduler ride on top of each sleep, so the real
     * cadence is a few percent longer than nominal (204.7 ms measured against a
     * configured 200 ms). That matters: 2.5 % over a 984-symbol burst is ~24
     * symbols of drift, which destroys any fixed-grid decode. Fitting the
     * period from the preamble is the only way to learn it, because the payload
     * bits are unknown until it is known.
     *
     * <p>Only the preamble's rising edges (OFF to ON) are used. The torch's ON
     * to OFF tail is a falling ramp whose threshold crossing lags the true
     * boundary, while an OFF to ON step crosses promptly; any residual latency
     * that all rising edges share in the same direction cancels in the slope,
     * leaving the period bias-free. Each edge sits on a 2-symbol boundary in the
     * alternating preamble, so the regression is over (boundary, frame time)
     * pairs, and a missing edge shifts the tail's indices uniformly, which does
     * not change the slope.
     *
     * <p>The scan stops after a nominal-scaled preamble window (one nominal
     * period per preamble symbol). Without that bound, the scan runs into the
     * payload, whose transitions are not on the 2-symbol lattice, and a stray
     * payload boundary pulls the fit off - a wrong center the fine sweep can
     * never recover from.
     *
     * @return {phase0, period} where phase0 is the symbol-0 start time, or null
     *         when fewer than 4 usable rising edges were captured
     */
    private static double[] estimatePreamblePeriod(float[] samples, long[] times, int count,
                                                   float threshold, int start, int preambleLen,
                                                   int symbolMs) {
        int cap = preambleLen / 2 + 1;
        long[] edges = new long[cap];
        int n = 0;
        long windowEnd = times[start] + (long) preambleLen * symbolMs;
        for (int i = start + 1; i < count && n < cap; i++) {
            if (times[i] > windowEnd) break;
            if (samples[i] >= threshold && samples[i - 1] < threshold) {
                edges[n++] = times[i];
            }
        }
        if (n < 4) return null;

        // The first rising edge behind the burst start is the boundary after the
        // first OFF symbol, i.e. boundary index 2 (0-indexed from symbol 0), and
        // the preamble alternates, so every further rising edge is 2 symbols
        // later. Least squares over (boundary, time) recovers phase0 as the
        // intercept and the period as the slope.
        double sx = 0, sy = 0, sxx = 0, sxy = 0;
        for (int i = 0; i < n; i++) {
            double x = 2 + 2 * i;
            double y = edges[i];
            sx += x;
            sy += y;
            sxx += x * x;
            sxy += x * y;
        }
        double den = n * sxx - sx * sx;
        if (den == 0) return null;
        double period = (n * sxy - sx * sy) / den;
        if (period <= 0 || period > 2000) return null;
        double phase0 = (sy - period * sx) / n;

        // Validate the fitted grid actually looks like an alternating preamble.
        // Random payload rising edges can produce a plausible period fit; reject
        // those so we don't lock onto mid-burst data.
        int mismatches = 0;
        for (int k = 0; k < preambleLen; k++) {
            double symStart = phase0 + k * period;
            double from = symStart + period * SAMPLE_INSET;
            double to = symStart + period * (1.0 - SAMPLE_INSET);
            if (to > times[count - 1]) { mismatches++; continue; }
            int bit = decide(samples, times, count, from, to, threshold);
            int expected = ((k & 1) == 0) ? 1 : 0;
            if (bit != expected) {
                mismatches++;
                if (mismatches > 2) return null;
            }
        }
        return new double[]{phase0, period};
    }

    /**
     * Symbol periods to try, nominal first, then the shared grid, deduplicated.
     *
     * <p>The nominal is first so the common (matching) case scores full validity
     * on the first period and the grid loop above exits immediately. The grid
     * values after it cover the case where this receiver and the transmitter were
     * configured differently but both picked from {@link
     * Constants#OPTICAL_SYMBOL_MS_OPTIONS}.
     */
    private static int[] candidateSymbolPeriodsMs(int nominal) {
        boolean[] seen = new boolean[701];
        int[] out = new int[Constants.OPTICAL_SYMBOL_MS_OPTIONS.length + 1];
        int n = 0;
        if (nominal > 0 && nominal <= 700) {
            seen[nominal] = true;
            out[n++] = nominal;
        }
        for (int o : Constants.OPTICAL_SYMBOL_MS_OPTIONS) {
            if (!seen[o]) {
                seen[o] = true;
                out[n++] = o;
            }
        }
        return Arrays.copyOf(out, n);
    }

    /** Phase search resolution in ms; finer than one frame is unnecessary. */
    private static final long PHASE_STEP_MS = 2;

    /**
     * Display diagnostics for the receiver, which logs them on a failed burst.
     * Reset at the top of {@link #demodulate}.
     */
    static volatile double lastFittedPeriodMs;
    static volatile double lastFittedPhaseMs;
    static volatile int lastFittedScore;
    static volatile int lastCandidateStartCount;
    static volatile boolean lastPreambleFitFound;
    static volatile double lastPreamblePeriodMs;
    static volatile double lastPreamblePhaseMs;
    /** Best-effort decode from the last demodulate call (may include erasures). */
    static volatile int[] lastBestEffortBytes;
    static volatile boolean[] lastByteValid;
    static volatile int lastBestEffortGroups;
    static volatile int lastBestEffortScore;
    static volatile int lastBestEffortInvalidGroups;
    static volatile int lastBestEffortInvalidBytes;

    /**
     * Minimum 4B5B validity needed before a failed decode is worth salvaging.
     *
     * <p>Random 5-bit words land on one of the 16 defined 4B5B codes about half
     * the time, so a 50% score carries no information. Keep a margin above that
     * chance floor: 60% or "at most 64 broken groups" accepts a 144/192 run while
     * still rejecting the 99/192 spurious-fit run.
     */
    static boolean worthSalvaging(int score, int groups) {
        return score >= Math.max(groups - 64, (groups * 60) / 100);
    }

    /** Resolution of the fine period sweep. */
    private static final double FINE_PERIOD_STEP_MS = 0.05;

    /** Polish resolution for the second (tight) pass of the fine sweep. */
    private static final double FINE_PERIOD_STEP_REFINE_MS = 0.01;

    /** Phase grid and half-span used around the current best fit. */
    private static final double FINE_PHASE_STEP_MS = 2;
    private static final double FINE_PHASE_SPAN_MS = 12;

    /** Half-span of the tight pass around the wide-pass winner. */
    private static final double FINE_REFINE_SPAN_MS = 0.6;

    /** Per-burst window margin either side of the fitted/nominal period. */
    private static final double FINE_WINDOW_MARGIN_MS = 12;

    /** How often the (expensive) fine period sweep may run, in ms. */
    /** Full-payload sweeps are expensive; once every 3 s is enough within the deadline slack. */
    private static final long FINE_SWEEP_INTERVAL_MS = 3000;

    private static volatile long lastFineSweepTime = -10_000;

    /** How often the (expensive) accumulation-time partial scoring may run, in ms. */
    private static final long PARTIAL_SCORE_INTERVAL_MS = 1000;

    private static volatile long lastPartialScoreTime = -10_000;

    /** Fraction of each symbol skipped at its edges when sampling. */
    private static final double SAMPLE_INSET = 0.20;

    /**
     * Median inter-frame interval, used to bound the phase search.
     *
     * The median is used rather than the mean because the first frame after a
     * burst boundary can be late, and a mean would be skewed by it.
     */
    private static long estimateFramePeriod(long[] times, int count) {
        if (count < 3) return 0;
        long[] gaps = new long[count - 1];
        for (int i = 1; i < count; i++) {
            gaps[i - 1] = times[i] - times[i - 1];
        }
        Arrays.sort(gaps);
        return gaps[gaps.length / 2];
    }

    /**
     * Read preamble and payload off a fixed grid.
     *
     * @return the payload bits, or null if the preamble does not alternate or the
     *         burst is too short to contain the whole payload
     */
    private static int[] readBits(float[] samples, long[] times, int count, float threshold,
                                  double phase, double period, int preambleLen,
                                  int expectedBits) {
        if (count <= 0) return null;
        // Fast reject: if the last required symbol window is not yet in the buffer,
        // the full payload cannot be read. Avoid allocating/sampling during the long
        // accumulation phase (most of the burst).
        double lastTo = phase + (preambleLen + expectedBits) * period - period * SAMPLE_INSET;
        if (lastTo > times[count - 1]) {
            return null; // burst incomplete
        }
        // Validate the alternating preamble without allocating the payload array.
        // Allow a small number of mismatches for noisy single-sample edges.
        int preambleErrors = 0;
        for (int k = 0; k < preambleLen; k++) {
            double symStart = phase + k * period;
            double from = symStart + period * SAMPLE_INSET;
            double to = symStart + period * (1.0 - SAMPLE_INSET);
            int bit = decide(samples, times, count, from, to, threshold);
            if (bit != ((k & 1) == 0 ? 1 : 0)) {
                preambleErrors++;
                if (preambleErrors > 2) return null;
            }
        }
        int[] bits = new int[expectedBits];
        for (int k = 0; k < expectedBits; k++) {
            double symStart = phase + (preambleLen + k) * period;
            double from = symStart + period * SAMPLE_INSET;
            double to = symStart + period * (1.0 - SAMPLE_INSET);
            bits[k] = decide(samples, times, count, from, to, threshold);
        }
        return bits;
    }

    /**
     * Number of 5-bit groups that are valid 4B5B code words.
     *
     * Used to compare candidate phases. A correct grid maps every group to a
     * defined code; a misaligned one lands in the unused codes.
     */
    private static int scoreCodeValidity(int[] bits, int expectedBits) {
        int groups = expectedBits / 5;
        int score = 0;
        for (int g = 0; g < groups; g++) {
            if (FlashTransmitter.decode5b4b(bitsAt(bits, g * 5)) >= 0) {
                score++;
            }
        }
        return score;
    }

    /** Score as many complete 4B5B groups as are available in the buffer. */
    private static int scorePartial(float[] samples, long[] times, int count, float threshold,
                                    double phase, double period, int preambleLen, int expectedBits) {
        if (count <= 0) return -1;
        // Check preamble (allow up to 2 mismatches, same as readBits).
        int preambleErrors = 0;
        for (int k = 0; k < preambleLen; k++) {
            double symStart = phase + k * period;
            double from = symStart + period * SAMPLE_INSET;
            double to = symStart + period * (1.0 - SAMPLE_INSET);
            if (to > times[count - 1]) return -1;
            int bit = decide(samples, times, count, from, to, threshold);
            if (bit != ((k & 1) == 0 ? 1 : 0)) {
                preambleErrors++;
                if (preambleErrors > 2) return -1;
            }
        }
        int maxGroups = expectedBits / 5;
        int availableGroups = 0;
        for (int g = 0; g < maxGroups; g++) {
            int bitIdx = preambleLen + g * 5;
            double symEnd = phase + (bitIdx + 5) * period - period * SAMPLE_INSET;
            if (symEnd > times[count - 1]) break;
            availableGroups++;
        }
        if (availableGroups < 20) return -1;
        int score = 0;
        for (int g = 0; g < availableGroups; g++) {
            int v = 0;
            boolean ok = true;
            for (int i = 0; i < 5; i++) {
                int k = preambleLen + g * 5 + i;
                double symStart = phase + k * period;
                double from = symStart + period * SAMPLE_INSET;
                double to = symStart + period * (1.0 - SAMPLE_INSET);
                v = (v << 1) | decide(samples, times, count, from, to, threshold);
            }
            if (FlashTransmitter.decode5b4b(v) >= 0) score++;
        }
        // Scale score to expected groups so it can be compared consistently, but
        // keep it below groups to avoid premature "complete" return.
        int scaled = (int) Math.round(score * (maxGroups / (double) availableGroups));
        if (scaled >= maxGroups) scaled = maxGroups - 1;
        return scaled;
    }

    /** First index of a run that starts with the torch ON, or -1. */
    private static int findBurstStart(float[] samples, int count, float threshold) {
        for (int i = 0; i < count; i++) {
            if (samples[i] < threshold) continue;
            // index 0 is a valid start: the receiver may have begun sampling
            // while the first preamble symbol was already lit.
            if (i == 0) return 0;
            if (samples[i - 1] < threshold) return i;
        }
        return -1;
    }

    /**
     * Collect candidate burst-start indices (rising edges into >= threshold).
     * Multiple candidates help when a false/early trigger captured non-burst
     * samples before the real preamble appeared later in the buffer.
     */
    private static int[] findBurstStartCandidates(float[] samples, int count, float threshold,
                                                  int maxCandidates) {
        int[] tmp = new int[Math.max(1, maxCandidates * 4)];
        int n = 0;
        for (int i = 0; i < count && n < tmp.length; i++) {
            if (samples[i] < threshold) continue;
            if (i == 0 || samples[i - 1] < threshold) {
                tmp[n++] = i;
            }
        }
        if (n == 0) return new int[0];
        if (n <= maxCandidates) {
            int[] out = new int[n];
            System.arraycopy(tmp, 0, out, 0, n);
            return out;
        }
        // With a single candidate the caller explicitly wants the FIRST rising
        // edge. The generic spread code below would set out[0]=tmp[0] and then
        // immediately overwrite it with tmp[n-1], silently selecting the LAST
        // edge. During the preamble that last edge is already several symbols
        // inside the burst, so estimatePreamblePeriod() validates the grid
        // against the wrong phase and returns null - which made the 8 s
        // confirmation reset the real burst over and over.
        if (maxCandidates == 1) {
            return new int[]{tmp[0]};
        }
        // Keep first, last, and a spread of interior candidates so we consider both
        // early and late possible preamble starts without trying every edge.
        int[] out = new int[maxCandidates];
        out[0] = tmp[0];
        out[maxCandidates - 1] = tmp[n - 1];
        for (int k = 1; k < maxCandidates - 1; k++) {
            int idx = (int) ((long) k * (n - 1) / (maxCandidates - 1));
            out[k] = tmp[idx];
        }
        return out;
    }

    /**
     * Mean level over an absolute time window, thresholded.
     *
     * @return 1 for ON, 0 for OFF
     */
    private static int decide(float[] samples, long[] times, int count, double fromMs,
                              double toMs, float threshold) {
        int lo = lowerBound(times, count, (long) Math.ceil(fromMs));
        double sum = 0;
        int n = 0;
        for (int i = lo; i < count && times[i] <= toMs; i++) {
            sum += samples[i];
            n++;
        }
        if (n == 0) return 0;
        return (sum / n) >= threshold ? 1 : 0;
    }

    private static int lowerBound(long[] times, int count, long value) {
        int lo = 0, hi = count;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (times[mid] < value) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    /**
     * 4B5B decode. A 5-bit group absent from the table is a channel error, so the
     * whole burst is rejected rather than mapped to a plausible wrong nibble.
     */
    static int[] decodeLineBits(int[] bits) {
        int byteCount = bits.length / 10;
        int[] out = new int[byteCount];
        for (int b = 0; b < byteCount; b++) {
            int hi = FlashTransmitter.decode5b4b(bitsAt(bits, b * 10));
            int lo = FlashTransmitter.decode5b4b(bitsAt(bits, b * 10 + 5));
            if (hi < 0 || lo < 0) return null;
            out[b] = (hi << 4) | lo;
        }
        return out;
    }

    /**
     * Tolerant 4B5B decode: invalid groups become 0 nibbles and are reported in
     * groupOk so callers can mark affected tokens as erasures.
     */
    static int[] decodeLineBitsTolerant(int[] bits, boolean[] groupOk) {
        int groups = bits.length / 5;
        int byteCount = bits.length / 10;
        int[] out = new int[byteCount];
        if (groupOk != null && groupOk.length != groups) {
            return null;
        }
        for (int g = 0; g < groups; g++) {
            int v = FlashTransmitter.decode5b4b(bitsAt(bits, g * 5));
            boolean ok = v >= 0;
            if (groupOk != null) groupOk[g] = ok;
            if (!ok) v = 0;
            int b = g / 2;
            if ((g & 1) == 0) {
                out[b] = (v << 4) | (out[b] & 0x0F);
            } else {
                out[b] = (out[b] & 0xF0) | v;
            }
        }
        return out;
    }

    private static boolean[] groupOkToByteValid(boolean[] groupOk, int byteCount) {
        boolean[] bv = new boolean[byteCount];
        for (int b = 0; b < byteCount; b++) {
            boolean hi = b * 2 < groupOk.length && groupOk[b * 2];
            boolean lo = b * 2 + 1 < groupOk.length && groupOk[b * 2 + 1];
            bv[b] = hi && lo;
        }
        return bv;
    }

    private static int bitsAt(int[] bits, int offset) {
        int v = 0;
        for (int i = 0; i < 5; i++) {
            v = (v << 1) | bits[offset + i];
        }
        return v;
    }
}
