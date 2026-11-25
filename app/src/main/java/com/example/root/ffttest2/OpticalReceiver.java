package com.example.root.ffttest2;

import android.graphics.ImageFormat;

import androidx.annotation.NonNull;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;

import java.util.Arrays;

/**
 * Optical receiver: demodulates an OOK torch burst captured with the phone camera
 * and reconstructs the transmitted image.
 *
 * The link is a camera, not a photodiode, which shapes every design choice here:
 *
 *   - Frames arrive at roughly 30/s, so a symbol must be long enough to be
 *     oversampled. The transmitted symbol duration is
 *     {@link FlashTransmitter#SYMBOL_DURATION_MS}.
 *   - Each frame's luminance is averaged over a small centre ROI. Averaging is
 *     what makes a point-source torch visible: the LED may be far smaller than a
 *     pixel, and the frame's exposure varies between devices.
 *   - There is no reference level available, so the decision threshold is
 *     adaptive: the ambient is tracked with a slow moving average and the signal
 *     level is taken from the burst peak. This is the same logic an AGC would do.
 *
 * Symbol timing is recovered from the preamble rather than assumed. The detector
 * waits for a brightness jump, then slides a symbol-rate decision window across
 * the samples looking for the alternating preamble pattern. Once the preamble is
 * matched, the payload follows at a known symbol rate.
 *
 * Demodulated 5-bit groups that do not exist in the 4B5B table are channel
 * errors, not random data. They become the lost-token marker (4096) so the
 * error-correcting transformer can repair them, which is the same treatment the
 * acoustic receiver gives its CRC failures.
 */
public class OpticalReceiver {

    private static final String TAG = "OpticalReceiver";

    // ---- Adaptive threshold parameters --------------------------------------
    /** Samples of burst needed before the signal level is considered known. */
    private static final int MIN_BURST_SAMPLES = 6;
    /** Fraction of the noise span the threshold sits above the ambient. */
    private static final float THRESHOLD_FRACTION = 0.45f;
    /** Ratio of signal to ambient required to call a burst. */
    private static final float MIN_SIGNAL_RATIO = 1.6f;
    /**
     * Expected ON fraction of the 4B5B payload: the table has 49 ones in 80 bits
     * (0.6125), and the alternating preamble / solid postamble leave the whole
     * frame at ~0.61. A camera observable that is carrying the OOK waveform must
     * show roughly this duty cycle; one that does not is being mis-sliced.
     */
    private static final float EXPECTED_ON_FRACTION = 0.61f;
    /** Recent frames used to decide which camera observable carries the OOK waveform. */
    private static final int SOURCE_WINDOW_SAMPLES = 180;
    /** Minimum samples before the observable choice is trusted. */
    private static final int MIN_SOURCE_SAMPLES = 24;
    /** Centre ROI as a fraction of the frame, in both dimensions. */
    private static final float ROI_FRACTION = 0.30f;

    // ---- Demodulator state --------------------------------------------------
    // A full image burst is 984 symbols * 300 ms ~= 295 s. At ~26 fps that is
    // ~7700 samples, so a 4096-entry buffer cannot hold a complete burst and the
    // demodulator will never see the payload end. Size for the worst realistic
    // case (60 fps camera and a short pre-burst tail) with headroom; the arrays
    // are only a few hundred kB.
    private static final int MAX_SAMPLES = 32768;
    private float[] samples = new float[MAX_SAMPLES];
    /** ROI-max luminance, parallel to samples; a point flash shows up here, not in the mean. */
    private float[] maxSamples = new float[MAX_SAMPLES];
    private long[] sampleTimeMs = new long[MAX_SAMPLES];
    private int sampleCount = 0;

    private float ambient = Float.NaN;
    private long lastFrameMs = 0;
    private long lastFrameWallMs = 0;
    private int frameCount = 0;
    private float frameRate = 0f;
    private long lastRateLogMs = 0;
    private int imgWidth = 0;
    private int imgHeight = 0;
    private long analyzeSumNanos = 0;
    private int analyzeFrames = 0;

    private volatile boolean armed = false;
    private volatile boolean burstInProgress = false;
    /** When the current burst was first seen; drives the decode deadline. */
    private long burstStartMs = 0;
    /** Burst start in the same monotonic ms domain as sampleTimeMs/Demodulator. */
    private long burstStartMonoMs = 0;
    private float signal = Float.NaN;
    /** Peak ROI-max level seen in this burst; threshold source when demodulating max samples. */
    private float signalMax = Float.NaN;
    /** Set by burst detection: a point flash is visible in ROI max, a flood in ROI mean. */
    private boolean useMaxSamples = false;
    /** Threshold used by the last demodulate call, for the periodic diagnostic log. */
    private volatile float lastDemodThreshold = Float.NaN;
    /** Measured ON duty of the two observables over the recent source window. */
    private volatile float lastMeanDuty = Float.NaN;
    private volatile float lastMaxDuty = Float.NaN;
    /** Frames seen since this burst was confirmed, for source re-evaluation. */
    private int burstSampleCount = 0;

    /** Set by the host so the recovered image can be displayed. */
    public interface Listener {
        void onOpticalTokensReceived(long[] tokens, boolean[] tokenValid, int errorCount);
    }

    private Listener listener;

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    // =======================================================================
    // Arming
    // =======================================================================

    public void arm() {
        armed = true;
        reset();
        Utils.log("OpticalReceiver: armed, waiting for a flash burst");
    }

    public void disarm() {
        armed = false;
        reset();
    }

    public boolean isArmed() {
        return armed;
    }

    private void reset() {
        sampleCount = 0;
        burstInProgress = false;
        burstStartMs = 0;
        burstOutcomeRecorded = false;
        signal = Float.NaN;
        signalMax = Float.NaN;
        useMaxSamples = false;
        ambientMax = Float.NaN;
        brightCandidateCount = 0;
        burstSampleCount = 0;
        lastMeanDuty = Float.NaN;
        lastMaxDuty = Float.NaN;
        frameCount = 0;
    }

    /**
     * Drop long-idle history when a real burst is confirmed.
     *
     * <p>The analyzer keeps collecting frames while armed, so a transmitter that
     * starts 10 minutes later finds a nearly full buffer. If those idle samples
     * are retained, the 295 s payload overruns the array and the preamble - the
     * only reliable timing anchor - is shifted out before decode. A couple of
     * seconds of pre-burst samples is enough context for edge detection while
     * leaving the entire burst room to land.
     */
    private void trimBufferToBurstStart() {
        int keepMs = 2000;
        int tail = frameRate > 0f
                ? (int) Math.round(frameRate * keepMs / 1000.0)
                : (int) Math.round(Constants.opticalSymbolDurationMs / 1000.0 * 4.0);
        int keep = Math.min(sampleCount, Math.max(8, tail + 8));
        int drop = sampleCount - keep;
        if (drop <= 0) return;
        System.arraycopy(samples, drop, samples, 0, keep);
        System.arraycopy(maxSamples, drop, maxSamples, 0, keep);
        System.arraycopy(sampleTimeMs, drop, sampleTimeMs, 0, keep);
        sampleCount = keep;
        Utils.log("OpticalReceiver: trimmed " + drop + " idle samples at burst start, kept "
                + keep + " (" + String.format("%.1f", frameRate) + "fps)");
    }

    /**
     * Diagnostic: how many current buffered frames fall either side of the
     * threshold, and their mean levels. A working link has a dark cluster near
     * ambient and a bright cluster well above the threshold; if many bright
     * frames sit just below it, slicing - not timing - is the problem.
     */
    private String splitStats(float thresh) {
        if (Float.isNaN(thresh) || sampleCount == 0) return "";
        float[] src = useMaxSamples ? maxSamples : samples;
        int lo = 0, hi = 0;
        double loSum = 0, hiSum = 0;
        for (int i = 0; i < sampleCount; i++) {
            float v = src[i];
            if (v >= thresh) {
                hi++;
                hiSum += v;
            } else {
                lo++;
                loSum += v;
            }
        }
        if (lo == 0 || hi == 0) {
            return " | split low=" + lo + " high=" + hi;
        }
        return " | split low=" + lo + "@" + String.format("%.1f", loSum / lo)
                + " high=" + hi + "@" + String.format("%.1f", hiSum / hi);
    }

    /** Result of a two-cluster split of one camera observable. */
    private static final class ClusterStats {
        float threshold = Float.NaN;
        float lowMean;
        float highMean;
        float highFraction;
        float separation;
    }

    private static String duty(float value) {
        return Float.isNaN(value) ? "n/a" : String.format("%.2f", value);
    }

    /**
     * Split the most recent frames into dark/bright clusters with Otsu's criterion.
     *
     * <p>This is not used as a detector - the burst detector has already fired.
     * It answers a different question: which of the two things the camera measured
     * (centre-ROI mean or centre-ROI max) actually contains the torch waveform?
     * A saturated ROI max from a static glare has almost no split, while a point
     * flash that misses the centre ROI has a clean split only in the max stream.
     * The threshold is the midpoint of the two cluster means, which follows the
     * camera's auto-exposure instead of a single peak seen at burst detection.
     */
    private static ClusterStats clusterStats(float[] src, int count) {
        int n = Math.min(count, SOURCE_WINDOW_SAMPLES);
        if (n < MIN_SOURCE_SAMPLES) return null;

        float[] window = Arrays.copyOfRange(src, count - n, count);
        Arrays.sort(window);
        double[] prefix = new double[n + 1];
        for (int i = 0; i < n; i++) {
            prefix[i + 1] = prefix[i] + window[i];
        }
        double total = prefix[n];

        int minSide = Math.max(4, n / 12);
        int bestSplit = -1;
        double bestBetween = -1;
        for (int k = minSide; k <= n - minSide; k++) {
            double wLow = k;
            double wHigh = n - k;
            double meanLow = prefix[k] / wLow;
            double meanHigh = (total - prefix[k]) / wHigh;
            double delta = meanHigh - meanLow;
            double between = wLow * wHigh * delta * delta;
            if (between > bestBetween) {
                bestBetween = between;
                bestSplit = k;
            }
        }
        if (bestSplit < 0) return null;

        double lowSum = 0;
        double highSum = 0;
        for (int i = 0; i < bestSplit; i++) lowSum += window[i];
        for (int i = bestSplit; i < n; i++) highSum += window[i];

        ClusterStats stats = new ClusterStats();
        stats.lowMean = (float) (lowSum / bestSplit);
        stats.highMean = (float) (highSum / (n - bestSplit));
        stats.highFraction = (float) (n - bestSplit) / n;
        stats.separation = Math.abs(stats.highMean - stats.lowMean);
        // A flat stream (e.g. a permanently saturated ROI max) carries no bits.
        if (stats.separation < 6f) return null;
        stats.threshold = (stats.lowMean + stats.highMean) * 0.5f;
        return stats;
    }

    /** Higher is better: real contrast whose ON duty matches the 4B5B line code. */
    private static float sourceScore(ClusterStats stats) {
        if (stats == null || Float.isNaN(stats.threshold)) return -1f;
        float dutyError = Math.abs(stats.highFraction - EXPECTED_ON_FRACTION)
                / EXPECTED_ON_FRACTION;
        return Math.max(0f, stats.separation * (1f - Math.min(1f, dutyError)));
    }

    /**
     * Choose the observable and threshold from the burst itself.
     *
     * <p>The 11-25 12:00 run had a healthy 27 fps and an exact 305.5 ms symbol fit,
     * yet only 18% of frames were above threshold although the transmitted payload
     * had 61% ON bits. The ROI max was often 255 while the ROI mean stayed near
     * ambient: the flash was a point source, but `maxJump` had been disabled by an
     * idle ROI max already sitting at 255, so the receiver demodulated the mean.
     * Scoring both streams by duty cycle fixes that without depending on whether
     * burst detection happened to trip on mean or max.
     */
    private void refineSourceAndThreshold() {
        ClusterStats meanStats = clusterStats(samples, sampleCount);
        ClusterStats maxStats = clusterStats(maxSamples, sampleCount);
        lastMeanDuty = meanStats != null ? meanStats.highFraction : Float.NaN;
        lastMaxDuty = maxStats != null ? maxStats.highFraction : Float.NaN;

        float meanScore = sourceScore(meanStats);
        float maxScore = sourceScore(maxStats);
        boolean wantMax = useMaxSamples;
        if (maxScore > meanScore * 1.15f) {
            wantMax = true;
        } else if (meanScore > maxScore * 1.15f) {
            wantMax = false;
        } else if (maxScore > 0f && meanScore <= 0f) {
            wantMax = true;
        } else if (meanScore > 0f && maxScore <= 0f) {
            wantMax = false;
        }

        ClusterStats chosen = wantMax ? maxStats : meanStats;
        if (chosen == null || !(chosen.threshold > 0f)) return;

        if (wantMax != useMaxSamples) {
            Utils.log("OpticalReceiver: switched to ROI-" + (wantMax ? "max" : "mean")
                    + " slicing (meanDuty=" + duty(lastMeanDuty)
                    + " maxDuty=" + duty(lastMaxDuty) + ")");
        }
        useMaxSamples = wantMax;
        lastDemodThreshold = chosen.threshold;
    }

    public float measuredFrameRate() {
        return frameRate;
    }

    // =======================================================================
    // Frame ingestion
    // =======================================================================

    /**
     * Build an analyzer that feeds every frame into the demodulator. Attach it as
     * an additional CameraX use case; the same camera cannot run it and drive the
     * torch at once, which is why the sender releases the session first.
     *
     * The analysis resolution is deliberately low. The demodulator only needs the
     * mean luminance of a centre ROI, so full resolution buys nothing.
     *
     * Note this is not what sets the link rate. Measured on an SM-A346E, the
     * analysis rate is ~9 fps whether analysis is bound alone, or alongside
     * preview and capture, and at full or reduced resolution. The rate is a
     * property of the camera, which is why {@link FlashTransmitter#SYMBOL_DURATION_MS}
     * is sized to it rather than the other way round.
     */
    public static ImageAnalysis buildAnalyzer(OpticalReceiver receiver) {
        ImageAnalysis analysis = new ImageAnalysis.Builder()
                .setTargetResolution(new android.util.Size(640, 480))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .build();
        analysis.setAnalyzer(receiver.executor, image -> receiver.onFrame(image));
        return analysis;
    }

    private final java.util.concurrent.ExecutorService executor =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "OpticalReceiver");
                t.setDaemon(true);
                return t;
            });

    // Demodulation is deliberately NOT run on the camera executor. The full-payload
    // fine sweep can take several seconds; in the 23:39 run it blocked onFrame for
    // ~4 s, which made the frame-gap guard close a perfectly good burst right when
    // the final fit appeared. A snapshot is handed to this thread and the result is
    // posted back to the camera thread for all state changes.
    private final java.util.concurrent.ExecutorService demodExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "OpticalDemod");
                t.setDaemon(true);
                return t;
            });
    private final java.util.concurrent.atomic.AtomicBoolean demodInFlight =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    void onFrame(@NonNull ImageProxy image) {
        try {
            if (!armed) return;
            if (image.getFormat() != ImageFormat.YUV_420_888) return;

            long t0 = System.nanoTime();
            float level = meanCentreLuminance(image);
            long t1 = System.nanoTime();
            analyzeSumNanos += (t1 - t0);
            analyzeFrames++;
            if (imgWidth == 0) {
                imgWidth = image.getWidth();
                imgHeight = image.getHeight();
            }
            long now = t1 / 1_000_000L;

            // A long camera gap (app backgrounded, USB disconnect, screen off)
            // leaves a burst window open across wall-clock time. Reset it
            // silently instead of recording a false NACK when frames resume.
            // The threshold is 15 s, not 3 s: the full-payload fine sweep is now
            // on a separate thread, but a slow device can still stall the camera
            // for a few seconds, and that must not destroy the burst at the exact
            // moment the final fit is computed.
            long wallNow = System.currentTimeMillis();
            if (burstInProgress && lastFrameWallMs > 0
                    && wallNow - lastFrameWallMs > 15000L) {
                Utils.log("OpticalReceiver: reset burst after "
                        + (wallNow - lastFrameWallMs) + "ms frame gap");
                reset();
            }
            lastFrameWallMs = wallNow;

            // Track frame rate so a device that cannot oversample the symbol rate
            // is reported rather than silently producing garbage.
            if (lastFrameMs != 0 && now > lastFrameMs) {
                frameCount++;
                if (frameCount >= 10) {
                    frameRate = 1000f * (frameCount - 1) / (now - lastFrameMs);
                    frameCount = 0;
                    lastFrameMs = now;
                    // Logged every few seconds rather than once. The first
                    // reading after a bind includes camera warm-up and can come
                    // out well under the steady-state rate, so a single sample is
                    // not something to tune a symbol duration against, and
                    // tuning is exactly what this line is for.
                    if (now - lastRateLogMs >= 5000) {
                        lastRateLogMs = now;
                        double sps = frameRate * Constants.opticalSymbolDurationMs / 1000.0;
                        // The average time this thread spends inside the analyzer
                        // separates the two possible causes of a low rate: if it
                        // is a small fraction of the frame interval the camera
                        // simply is not delivering more, and if it is close to
                        // the interval the callback itself is the ceiling.
                        double analyzeMs = analyzeFrames > 0
                                ? analyzeSumNanos / 1e6 / analyzeFrames : 0;
                        double intervalMs = frameRate > 0 ? 1000.0 / frameRate : 0;
                        analyzeSumNanos = 0;
                        analyzeFrames = 0;
                        Utils.log("OpticalReceiver: camera delivers " + String.format("%.1f", frameRate)
                                + " fps, " + String.format("%.1f", sps)
                                + " samples per " + Constants.opticalSymbolDurationMs
                                + "ms symbol" + (sps < 2.0
                                ? " - TOO FEW to resolve the eye pattern, raise the symbol duration"
                                : " - sufficient to demodulate")
                                + " | analysis " + imgWidth + "x" + imgHeight
                                + " " + String.format("%.2f", analyzeMs) + "ms of "
                                + String.format("%.1f", intervalMs) + "ms interval"
                                + " | luma now=" + String.format("%.1f", level)
                                + " max=" + String.format("%.1f", lastRoiMax)
                                + " ambient=" + String.format("%.1f", ambient)
                                + " burst=" + burstInProgress
                                + " mode=" + (useMaxSamples ? "max" : "mean")
                                + " thresh=" + (Float.isNaN(lastDemodThreshold)
                                        ? "n/a" : String.format("%.1f", lastDemodThreshold))
                                + " samples=" + sampleCount
                                + " duty=" + duty(useMaxSamples ? lastMaxDuty : lastMeanDuty)
                                + " meanDuty=" + duty(lastMeanDuty)
                                + " maxDuty=" + duty(lastMaxDuty)
                                + splitStats(lastDemodThreshold));
                    }
                }
            } else {
                lastFrameMs = now;
            }

            // While idle the receiver may be armed for minutes before any burst.
            // Keep the live level available for detection and maintain a sliding
            // window of recent samples so the buffer never freezes full of stale
            // pre-burst data (which would make a later flash invisible) and so a
            // detected burst still has preamble context. Once a burst is in
            // progress, retain every sample until decode or timeout.
            if (!burstInProgress && sampleCount >= samples.length) {
                int drop = samples.length / 4;
                System.arraycopy(samples, drop, samples, 0, sampleCount - drop);
                System.arraycopy(maxSamples, drop, maxSamples, 0, sampleCount - drop);
                System.arraycopy(sampleTimeMs, drop, sampleTimeMs, 0, sampleCount - drop);
                sampleCount -= drop;
            }
            if (sampleCount < samples.length) {
                samples[sampleCount] = level;
                maxSamples[sampleCount] = lastRoiMax;
                sampleTimeMs[sampleCount] = now;
                sampleCount++;
            } else if (burstInProgress) {
                // Extreme case: buffer exhausted mid-burst. Keep the newest sample
                // so the live level/timestamps still advance for deadline logic.
                System.arraycopy(samples, 1, samples, 0, samples.length - 1);
                System.arraycopy(maxSamples, 1, maxSamples, 0, samples.length - 1);
                System.arraycopy(sampleTimeMs, 1, sampleTimeMs, 0, samples.length - 1);
                samples[samples.length - 1] = level;
                maxSamples[samples.length - 1] = lastRoiMax;
                sampleTimeMs[samples.length - 1] = now;
            }
            detectBurst(level);
        } catch (Throwable t) {
            Utils.logd("OpticalReceiver frame error: " + t);
        } finally {
            image.close();
        }
    }

    /** Last ROI max luma observed, for burst detection of point-source flashes. */
    private volatile float lastRoiMax = 0f;
    /** Reusable row buffer for ROI sampling to avoid per-frame allocation. */
    private byte[] roiRow = new byte[0];

    /**
     * Mean and max luma over the centre ROI. The Y plane of YUV_420_888 is full
     * resolution and is the luminance channel, so no colour conversion is needed.
     * Max is tracked because a distant torch is a small bright spot whose mean
     * contribution can be diluted below the detection threshold.
     */
    private float meanCentreLuminance(ImageProxy image) {
        ImageProxy.PlaneProxy plane = image.getPlanes()[0];
        java.nio.ByteBuffer buffer = plane.getBuffer();
        int rowStride = plane.getRowStride();
        int width = image.getWidth();
        int height = image.getHeight();

        int roiW = Math.max(1, (int) (width * ROI_FRACTION));
        int roiH = Math.max(1, (int) (height * ROI_FRACTION));
        int x0 = (width - roiW) / 2;
        int y0 = (height - roiH) / 2;

        double sum = 0;
        int n = 0;
        int max = 0;
        if (roiRow.length < rowStride) {
            roiRow = new byte[rowStride];
        }
        byte[] row = roiRow;
        for (int y = y0; y < y0 + roiH; y++) {
            int offset = y * rowStride + x0;
            if (offset + roiW > buffer.limit()) break;
            buffer.position(offset);
            buffer.get(row, 0, roiW);
            for (int x = 0; x < roiW; x++) {
                int v = row[x] & 0xFF;
                sum += v;
                if (v > max) max = v;
                n++;
            }
        }
        lastRoiMax = max;
        if (n == 0) return -1f;
        return (float) (sum / n);
    }

    // =======================================================================
    // Burst detection and demodulation
    // =======================================================================

    /** Tracked ambient of the ROI max luma, for point-source flash detection. */
    private float ambientMax = Float.NaN;
    /** Consecutive idle frames that looked bright enough to be a burst start. */
    private int brightCandidateCount = 0;

    private void detectBurst(float liveLevel) {
        float liveMax = lastRoiMax;
        if (sampleCount < MIN_BURST_SAMPLES) {
            if (Float.isNaN(ambient)) {
                ambient = liveLevel;
                ambientMax = liveMax;
            } else {
                ambient = 0.99f * ambient + 0.01f * liveLevel;
                ambientMax = 0.99f * ambientMax + 0.01f * liveMax;
            }
            return;
        }

        if (!burstInProgress) {
            // Idle: always decide from the live frame level, never from a possibly
            // compacted/stale buffer tail, and track ambient as a slow EMA so it
            // follows gradual lighting changes without chasing a real flash step.
            if (Float.isNaN(ambient)) {
                ambient = liveLevel;
                ambientMax = liveMax;
            }
            boolean meanJump = liveLevel > ambient * MIN_SIGNAL_RATIO && liveLevel > 8f;
            // A distant/point torch may barely move the ROI mean but will create a
            // bright spot: detect a strong jump in ROI max as well. Require the max
            // to be notably above its ambient and reasonably bright in absolute terms.
            boolean maxJump = !Float.isNaN(ambientMax)
                    && liveMax > ambientMax + 40f
                    && liveMax > ambientMax * 1.25f
                    && liveMax > 80f;
            // Also accept a clear absolute rise in mean luminance, which covers the
            // case where the torch floods the ROI but the ratio is diluted by a
            // bright ambient. Require a meaningful relative rise too to avoid
            // triggering on small/noisy ambient fluctuations.
            boolean absJump = liveLevel > ambient + 25f
                    && liveLevel > ambient * 1.35f
                    && liveLevel > 30f;
            boolean candidateBright = meanJump || maxJump || absJump;
            if (candidateBright) {
                brightCandidateCount++;
            } else {
                brightCandidateCount = 0;
            }
            // Require sustained brightness (consecutive frames) before declaring a
            // burst. A real torch ON symbol lasts a full symbol period (>=300ms),
            // so multiple frames in a row will be bright; single-frame spikes from
            // glare/reflections/ambient noise are rejected. The buffer retains
            // recent history, so demodulation can still locate the true start.
            int required = maxJump ? 2 : 3;
            if (brightCandidateCount >= required) {
                // Seed the signal level from the triggering frame; demodulation
                // uses the adaptive threshold against it. Using the live level
                // (not the buffer max, which may include old glare) avoids a stale
                // high estimate suppressing the threshold logic.
                signal = Math.max(liveLevel, ambient * MIN_SIGNAL_RATIO);
                float threshold;
                // Initial guess only. A distant torch is a small bright spot that
                // may or may not trip maxJump (an idle saturated ROI max disables
                // that flag), and a saturated max is not proof that the mean is
                // carrying the bits either. refineSourceAndThreshold() revisits
                // this choice from the captured OOK duty cycle on later frames.
                useMaxSamples = maxJump;
                if (useMaxSamples) {
                    signalMax = Math.max(liveMax, ambientMax * 1.25f);
                    threshold = ambientMax + THRESHOLD_FRACTION
                            * (Math.max(signalMax, liveMax) - ambientMax);
                } else {
                    threshold = ambient + THRESHOLD_FRACTION
                            * (Math.max(signal, liveLevel) - ambient);
                }
                if (liveLevel >= threshold || maxJump) {
                    // The receiver may have been armed for many minutes before the
                    // transmitter starts. Idle frames still fill the buffer, so by
                    // the end of a 295 s burst they would push the preamble out of
                    // even a 16k buffer (observed today: 13,367 idle samples at
                    // detection, buffer full 2 min into the burst). Keep only a
                    // short pre-burst tail so the whole preamble and payload fit.
                    trimBufferToBurstStart();
                    signal = Math.max(signal, liveLevel);
                    burstInProgress = true;
                    burstOutcomeRecorded = false;
                    brightCandidateCount = 0;
                    burstSampleCount = 0;
                    burstStartMs = System.currentTimeMillis();
                    burstStartMonoMs = sampleTimeMs[sampleCount > 0 ? sampleCount - 1 : 0];
                    Utils.log("OpticalReceiver: burst detected, ambient=" + ambient
                            + " signal=" + signal + " threshold=" + threshold
                            + " frameRate=" + String.format("%.1f", frameRate) + "fps"
                            + " samples=" + sampleCount
                            + " luma=" + liveLevel + " max=" + liveMax
                            + " (meanJump=" + meanJump + " maxJump=" + maxJump
                            + " absJump=" + absJump + ")");
                    // The pulse just measured how much light survived the path,
                    // which is what turbidity actually does to a link. Feed it back
                    // into the MoE context before demodulating.
                    publishLinkQuality(ambient, signal);
                    lastDemodThreshold = threshold;
                    scheduleDemodulate(threshold);
                } else {
                    brightCandidateCount = 0;
                    ambient = 0.99f * ambient + 0.01f * liveLevel;
                    ambientMax = 0.99f * ambientMax + 0.01f * liveMax;
                }
            } else if (!candidateBright) {
                // Exponential moving average keeps up with slow ambient drift
                // without being dragged up by the burst itself.
                ambient = 0.99f * ambient + 0.01f * liveLevel;
                ambientMax = 0.99f * ambientMax + 0.01f * liveMax;
            }
            // When candidateBright but not yet confirmed, hold ambient steady so
            // we can compare consistently across the confirmation window.
            return;
        }

        burstSampleCount++;

        // Keep the peak estimates as a fallback for the very start of a burst,
        // before there are enough frames to score the two observables reliably.
        if (liveLevel > signal || Float.isNaN(signal)) {
            signal = liveLevel;
        }
        if (liveMax > signalMax || Float.isNaN(signalMax)) {
            signalMax = liveMax;
        }

        // Do not trust the source chosen by burst detection. An idle ROI max that
        // is already saturated disables maxJump, and the flash may still be a
        // point source visible only in the max stream. Decide from the OOK duty
        // cycle of the captured frames instead.
        if (burstSampleCount >= MIN_SOURCE_SAMPLES) {
            refineSourceAndThreshold();
        }
        float threshold = lastDemodThreshold;
        if (Float.isNaN(threshold)) {
            threshold = useMaxSamples
                    ? ambientMax + THRESHOLD_FRACTION * (signalMax - ambientMax)
                    : ambient + THRESHOLD_FRACTION * (signal - ambient);
            lastDemodThreshold = threshold;
        }
        scheduleDemodulate(threshold);
    }

    private void updateAmbient() {
        if (sampleCount > 0) {
            float v = samples[sampleCount - 1];
            ambient = Float.isNaN(ambient) ? v : 0.99f * ambient + 0.01f * v;
        }
    }

    private float estimateSignal() {
        float max = 0;
        for (int i = 0; i < sampleCount; i++) {
            if (samples[i] > max) max = samples[i];
        }
        return max;
    }

    /**
     * Hand a snapshot of the current burst to the demodulation thread.
     *
     * <p>The camera executor must stay free to receive frames. Copying up to
     * ~9000 samples is cheap; the symbol/period sweep is not. Only one sweep is
     * allowed at a time, and a stale result is discarded if the burst was reset
     * while it was running.
     */
    private void scheduleDemodulate(float threshold) {
        if (!demodInFlight.compareAndSet(false, true)) return;
        final int count = sampleCount;
        final long burstToken = burstStartMonoMs;
        final float[] snapshot = Arrays.copyOf(
                useMaxSamples ? maxSamples : samples, count);
        final long[] times = Arrays.copyOf(sampleTimeMs, count);
        final float th = threshold;
        final long started = System.currentTimeMillis();

        demodExecutor.execute(new Runnable() {
            @Override
            public void run() {
                int[] result = null;
                try {
                    result = Demodulator.demodulate(snapshot, times, count, th,
                            Constants.opticalSymbolDurationMs,
                            FlashTransmitter.PREAMBLE_SYMBOLS, expectedLineBits());
                } catch (Throwable t) {
                    Utils.log("OpticalReceiver: demodulation error: " + t);
                } finally {
                    demodInFlight.set(false);
                }
                final int[] recovered = result;
                final long elapsed = System.currentTimeMillis() - started;
                // All receiver state lives on the camera executor.
                executor.execute(new Runnable() {
                    @Override
                    public void run() {
                        if (!burstInProgress || burstToken != burstStartMonoMs) return;
                        if (elapsed > 1000L) {
                            Utils.log("OpticalReceiver: demod sweep took " + elapsed + "ms");
                        }
                        finishDemodulate(recovered);
                    }
                });
            }
        });
    }

    /**
     * Apply the result of a demodulation pass. Runs on the camera executor.
     */
    private void finishDemodulate(int[] recovered) {
        if (frameRate > 0f && frameRate * Constants.opticalSymbolDurationMs / 1000.0 < 2.0) {
            Utils.log("OpticalReceiver: " + String.format("%.1f", frameRate)
                    + "fps is too low for " + Constants.opticalSymbolDurationMs + "ms symbols; "
                    + String.format("%.1f", frameRate * Constants.opticalSymbolDurationMs / 1000.0)
                    + " samples per symbol");
        }
        if (recovered == null) {
            // Returning null is the normal state for most of a burst: the
            // demodulator is asked on every frame and only succeeds once the
            // whole payload has landed. So this is not a failure yet.
            //
            // It becomes one when the burst has run past its own length without
            // decoding. Recording the failure here rather than at detection is
            // what makes the outcome exactly one sample per burst - a naive
            // record-on-null would fire on the first frame of every burst, while
            // the preamble was still incomplete, and would then suppress the
            // real result.
            //
            // Closing the burst also matters on its own account: without it a
            // burst that never decodes stays in progress until the receiver is
            // re-armed, and every following frame is spent demodulating a buffer
            // that will never change.
            //
            // The deadline is the framing plus slack. The slack has to swallow
            // the transmitter's rate error: the real cadence runs long of
            // nominal (204.7 ms per symbol against a configured 200 ms measured
            // on this hardware), so the payload's last symbol lands ~4.7 ms x
            // 976 symbols later than nominal predicts. A 2 s slack expired one
            // second before the payload finished, closing the burst before the
            // sweep ever saw a complete buffer; the slack is now 8 s.
            long deadline = (long) (FlashTransmitter.PREAMBLE_SYMBOLS
                    + expectedLineBits()
                    + FlashTransmitter.POSTAMBLE_SYMBOLS)
                    * (long) Constants.opticalSymbolDurationMs + 20000L;
            long burstAge = burstStartMs > 0 ? System.currentTimeMillis() - burstStartMs : 0;

            // Confirm the burst quickly. A real 16-symbol preamble lasts 4.8 s,
            // so within 8 s it must produce a plausible alternating preamble fit.
            // A single exposure/ambient spike does not, and must not hold the
            // receiver hostage for the whole 5-minute deadline: in the 22:23 run
            // a false trigger 100 s before TX made the receiver miss the real
            // preamble entirely. Reset silently (no NACK) and re-arm.
            if (burstAge > 8000 && !Demodulator.lastPreambleFitFound) {
                Utils.log("OpticalReceiver: no preamble within 8s; resetting idle"
                        + " (starts=" + Demodulator.lastCandidateStartCount
                        + " score=" + Demodulator.lastFittedScore + ")");
                reset();
                return;
            }

            if (burstStartMs > 0 && burstAge > deadline) {
                // If the 4B5B grid is good enough, salvage it as erasures rather
                // than dropping the whole burst. Every invalid group is passed to
                // the recovery model as a 4096 token; the raw image is still shown
                // first so an imperfect recovery can never hide the link result.
                int[] bestEffort = Demodulator.lastBestEffortBytes;
                boolean[] bestValid = Demodulator.lastByteValid;
                int groups = Math.max(1, expectedLineBits() / 5);
                int score = Demodulator.lastFittedScore;
                if (bestEffort != null && Demodulator.worthSalvaging(score, groups)) {
                    int invalidBytes = 0;
                    if (bestValid != null) {
                        for (boolean ok : bestValid) if (!ok) invalidBytes++;
                    }
                    Utils.log("OpticalReceiver: salvaging usable burst at deadline"
                            + " (score=" + score + "/" + groups
                            + ", invalidGroups=" + Demodulator.lastBestEffortInvalidGroups
                            + ", invalidBytes=" + invalidBytes + "/" + bestEffort.length
                            + ", P=" + String.format("%.2f", Demodulator.lastFittedPeriodMs)
                            + "ms phase=" + (long) Demodulator.lastFittedPhaseMs
                            + ", preambleP=" + String.format("%.2f", Demodulator.lastPreamblePeriodMs)
                            + "ms)");
                    deliver(bestEffort, bestValid);
                    return;
                }
                recordBurstOutcome(false);
                long bufferSpanMs = sampleCount > 1
                        ? sampleTimeMs[sampleCount - 1] - sampleTimeMs[0] : 0;
                Utils.log("OpticalReceiver: burst ran " + burstAge
                        + "ms without decoding (deadline " + deadline + "ms"
                        + "; buffer=" + bufferSpanMs + "ms/" + sampleCount + " samples"
                        + "; last fit P=" + String.format("%.2f", Demodulator.lastFittedPeriodMs)
                        + "ms phase=" + (long) Demodulator.lastFittedPhaseMs
                        + " score=" + score + "/" + groups
                        + "); closing it");
                burstInProgress = false;
                sampleCount = 0;
            }
            return;
        }
        deliver(recovered);
    }

    /**
     * Whether this burst has already been reported to {@link MoE}, so each burst
     * contributes exactly one sample to the error history.
     */
    private boolean burstOutcomeRecorded = false;

    /**
     * Record the burst's result against optical, once per burst.
     *
     * <p>A success lands after the payload decodes; a failure lands the first
     * time the demodulator comes back empty. Either way, this is how the MoE
     * finally gets an optical quality history: {@link #lastMeasuredOpticalSnr}
     * carries the pulse contrast measured at detection, so the record is
     * outcome plus the link quality that produced it rather than an unrelated
     * number.
     */
    private void recordBurstOutcome(boolean ok) {
        if (burstOutcomeRecorded) {
            return;
        }
        burstOutcomeRecorded = true;
        MoE.recordResult(ok, lastMeasuredOpticalSnr, Constants.CommMedium.OPTICAL);
        Utils.log("MoE: optical burst recorded (" + (ok ? "ok" : "failed")
                + ", quality=" + lastMeasuredOpticalSnr + ")");
    }

    /**
     * Last optical link quality published by {@link #publishLinkQuality}, 0-100,
     * so the decode outcome can be recorded with a matching SNR rather than with
     * the acoustic expert's number.
     */
    private static volatile int lastMeasuredOpticalSnr = 0;

    /**
     * Turn a detected pulse into a turbidity reading and publish it.
     *
     * <p>This measures the thing the camera-from-the-scene metric cannot: light
     * actually reaching the receiver through the path between the two phones.
     * Suspended particles scatter and absorb it, so the gap between the ambient
     * level and the received pulse is a direct, propagation-based turbidity
     * proxy — closer in spirit to an optical time-domain measurement than to
     * judging sharpness of a photograph.
     *
     * <p>Calibration: detection itself requires signal > ambient *
     * {@link #MIN_SIGNAL_RATIO}, so any burst that reaches here already has a
     * contrast of at least 1 - 1/1.6 = 0.375. That observed floor is mapped onto
     * 1.0 turbidity and a full-scale pulse onto 0. Without this rescaling the
     * value would top out around 0.63 and could never reach the router's 0.70
     * veto threshold, making the measurement decorative.
     */
    private static void publishLinkQuality(float ambient, float signal) {
        if (signal <= 0f || Float.isNaN(signal) || Float.isNaN(ambient)) {
            return;
        }
        float contrast = (signal - Math.max(ambient, 0f)) / signal;
        float floor = 1f - 1f / MIN_SIGNAL_RATIO;   // 0.375 for a 1.6x trigger
        float norm = (contrast - floor) / (1f - floor);
        if (norm < 0f) norm = 0f;
        if (norm > 1f) norm = 1f;
        float turbidity = 1f - norm;
        lastMeasuredOpticalSnr = Math.round(100f * (1f - turbidity));
        ContextVector prev = ContextVector.current();
        ContextVector.publish(new ContextVector(
                turbidity, prev.noiseScore, prev.meanLuminance, prev.laplacianVariance));
        Utils.log("MoE: optical pulse -> contrast=" + String.format("%.2f", contrast)
                + " turbidity=" + String.format("%.2f", turbidity)
                + " quality=" + lastMeasuredOpticalSnr);
    }

    /** Payload size implied by the active codebook, so the receiver knows when a
     * burst is complete without any out-of-band signalling. A link check sends a
     * short fixed pattern instead of an image, so expect its length when active. */
    int expectedLineBits() {
        if (Constants.opticalLinkCheck) {
            return FlashTransmitter.LINK_CHECK_PATTERN.length * 10; // 4B5B
        }
        int bitsPerToken = Constants.codebookSize.equals("4096") ? 12
                : Constants.codebookSize.equals("256") ? 8 : 10;
        int tokens = 64;
        int payloadBits = tokens * bitsPerToken;
        int bytes = (payloadBits + 7) / 8;
        return bytes * 10; // 4B5B
    }

    // =======================================================================
    // Delivery
    // =======================================================================

    private int[] lastBytes;

    /** Payload bytes from the most recent successful burst, or null. */
    public int[] lastPayloadBytes() {
        return lastBytes == null ? null : Arrays.copyOf(lastBytes, lastBytes.length);
    }

    private void deliver(int[] bytes) {
        deliver(bytes, null);
    }

    private void deliver(int[] bytes, boolean[] byteValid) {
        lastBytes = bytes;
        byte[] payload = new byte[bytes.length];
        for (int i = 0; i < bytes.length; i++) {
            payload[i] = (byte) bytes[i];
        }
        long[] tokens = Utils.Bytes2Embedding(payload);
        if (tokens == null || tokens.length == 0) {
            Utils.log("OpticalReceiver: payload decoded to no tokens");
            // The symbols recovered but the payload did not survive the 4B5B and
            // parity stages, which is the clearest possible optical NACK.
            recordBurstOutcome(false);
            return;
        }
        boolean[] valid = new boolean[tokens.length];
        Arrays.fill(valid, true);
        int errorCount = 0;
        if (byteValid != null) {
            int bitsPerToken = Constants.codebookSize.equals("4096") ? 12
                    : Constants.codebookSize.equals("256") ? 8 : 10;
            for (int t = 0; t < tokens.length; t++) {
                int bitStart = t * bitsPerToken;
                int bitEnd = bitStart + bitsPerToken;
                boolean tokOk = true;
                int firstByte = bitStart / 8;
                int lastByte = (bitEnd - 1) / 8;
                for (int b = firstByte; b <= lastByte && b < byteValid.length; b++) {
                    if (!byteValid[b]) { tokOk = false; break; }
                }
                if (!tokOk) {
                    valid[t] = false;
                    tokens[t] = Utils.ERASURE_MARKER;
                    errorCount++;
                }
            }
        }
        int badBytes = 0;
        if (byteValid != null) {
            for (boolean ok : byteValid) if (!ok) badBytes++;
        }
        Utils.log("OpticalReceiver: recovered " + tokens.length + " tokens"
                + (errorCount > 0 ? " (" + errorCount + " erasures)" : "")
                + " from " + (bytes.length - badBytes) + "/" + bytes.length + " valid bytes"
                + ": " + Arrays.toString(tokens));
        recordBurstOutcome(errorCount == 0);
        if (listener != null) {
            listener.onOpticalTokensReceived(tokens, valid, errorCount);
        }
        burstInProgress = false;
        sampleCount = 0;
    }
}
