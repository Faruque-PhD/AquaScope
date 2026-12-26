package com.example.root.ffttest2;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.Camera;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.util.Range;
import android.util.Size;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;

/**
 * Camera2 rolling-shutter receiver from the UFlash modem, OOK path only.
 *
 * Each YUV frame is reduced to one timestamped observation of the brightest
 * LED strip. The strip covers many adjacent sensor rows that were read at the
 * same instant, so treating each row as a separate bit was the old AquaScope
 * receiver's main failure mode at short slot durations. Preamble correlation
 * recovers the TX clock phase, and CRC-driven phase refinement repairs the
 * sub-millisecond timestamp error left by the rolling-shutter model.
 */
public class UflashReceiver {
    public interface LogSink {
        void log(String message);
    }

    public interface StatusSink {
        void status(String text);
    }

    public interface PayloadListener {
        void onPayload(int[] bits);
    }

    /**
     * Short-slot path: tokens are delivered with their erasure mask so the
     * receiver can run the same recovery transformer used by the acoustic path.
     */
    public interface TokenListener {
        void onTokens(long[] tokens, boolean[] tokenValid, int erasedTokenCount);
    }

    private static final String TAG = "UF_RX";

    /**
     * Fixed on-air prefix: preamble, START and the RLL-encoded LEN field. LEN is
     * always UflashConfig.PAYLOAD_BITS (768), so these 44 slots are known to
     * both sides. Correlating all of them (instead of only preamble+START)
     * removes the systematic one-slot phase bias that made the first LEN nibble
     * decode incorrectly on otherwise good captures.
     */
    private static final int[] KNOWN_HEADER = buildKnownHeader();

    /** Preamble + START only: the known prefix of the short-slot raw frame. */
    private static final int[] KNOWN_PREFIX = buildKnownPrefix();

    private final Context context;
    private final CameraManager cameraManager;
    private final SensorManager sensorManager;
    private final LogSink log;
    private final StatusSink status;

    private HandlerThread cameraThread;
    private HandlerThread decodeThread;
    private Handler cameraHandler;
    private Handler decodeHandler;
    private CameraDevice device;
    private CameraCaptureSession session;
    private ImageReader reader;

    private volatile long skewNs;
    private volatile long actualExpNs;
    private volatile double fpsEst;
    private volatile double threshold = 128.0;
    private volatile double swing;
    private volatile double contrast;
    private volatile int decodedCount;
    private volatile String lastDecoded = "";

    private long fpsNs = 33_333_333L;
    private long bitPeriodNs;
    private int[] puncturing = ConvCodec.RATE_HALF;
    private PayloadListener payloadListener;
    private TokenListener tokenListener;
    private boolean rawErasureMode;
    private long epochNs = -1L;
    private int[] softBuf = new int[0];
    private final ArrayList<RowSample> rowSamples = new ArrayList<RowSample>();
    private volatile long lockedT = -1L;
    private volatile int lockedScore;
    private boolean debugFrameLogged;
    private double stripRow = -1.0;
    private volatile boolean decodeBusy;
    private final ArrayDeque<Integer> lumaWindow = new ArrayDeque<Integer>();
    private double ambientOffset;
    private int motionReject;

    private long lastFrameNs;
    private long lastStatusMs;
    private long lastDecodeTryMs;

    private final SensorEventListener sensorListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (event == null || event.sensor == null || event.values == null) {
                return;
            }
            if (event.sensor.getType() == Sensor.TYPE_GYROSCOPE) {
                double w = Math.abs(event.values[0])
                        + Math.abs(event.values[1])
                        + Math.abs(event.values[2]);
                if (w > 2.5) {
                    motionReject++;
                }
            } else if (event.sensor.getType() == Sensor.TYPE_LIGHT) {
                double lux = event.values[0];
                ambientOffset = Math.min(30.0, Math.max(-30.0, (lux - 100.0) / 50.0));
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {
            // Unused.
        }
    };

    public UflashReceiver(Context context, StatusSink status, LogSink log) {
        this.context = context;
        this.cameraManager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        this.sensorManager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        this.status = status;
        this.log = log;
    }

    public void setTokenListener(TokenListener listener) {
        tokenListener = listener;
    }

    @SuppressLint("MissingPermission")
    public void start(String cameraId, long exposureUs, int iso, int fps,
                      long bitPeriodMs, int[] punct, PayloadListener listener) {
        stop();
        puncturing = punct.clone();
        payloadListener = listener;
        rawErasureMode = UflashConfig.useErasureMode(bitPeriodMs);
        bitPeriodNs = bitPeriodMs * 1_000_000L;
        epochNs = -1L;
        softBuf = new int[0];
        rowSamples.clear();
        lumaWindow.clear();
        lockedT = -1L;
        lockedScore = 0;
        debugFrameLogged = false;
        stripRow = -1.0;
        lastDecodeTryMs = 0L;
        motionReject = 0;
        lastFrameNs = 0L;

        try {
            CameraCharacteristics c = cameraManager.getCameraCharacteristics(cameraId);
            android.hardware.camera2.params.StreamConfigurationMap map =
                    c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map == null) {
                log.log("RX: camera has no stream configuration map");
                return;
            }
            fpsNs = (long) (1e9 / fps);
            Size[] all = map.getOutputSizes(ImageFormat.YUV_420_888);
            if (all == null || all.length == 0) {
                log.log("RX: camera has no YUV_420_888 output sizes");
                return;
            }
            Size size = null;
            int bestDiff = Integer.MAX_VALUE;
            for (Size s : all) {
                long minDuration = map.getOutputMinFrameDuration(ImageFormat.YUV_420_888, s);
                if (minDuration <= 0 || 1e9 / minDuration >= fps - 0.5) {
                    int diff = (int) Math.abs((long) s.getWidth() * s.getHeight() - 1280L * 720L);
                    if (diff < bestDiff) {
                        bestDiff = diff;
                        size = s;
                    }
                }
            }
            if (size == null) {
                for (Size s : all) {
                    int diff = (int) Math.abs((long) s.getWidth() * s.getHeight() - 1280L * 720L);
                    if (diff < bestDiff) {
                        bestDiff = diff;
                        size = s;
                    }
                }
            }

            android.util.Range<Long> expRange =
                    c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
            android.util.Range<Integer> isoRange =
                    c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
            long expNs = exposureUs * 1000L;
            if (expRange != null) {
                expNs = clamp(expNs, expRange.getLower(), expRange.getUpper());
            }
            int isoValue = iso;
            if (isoRange != null) {
                isoValue = clamp(isoValue, isoRange.getLower(), isoRange.getUpper());
            }
            long frameNs = Math.max(fpsNs, expNs + 100_000L);
            final long requestExpNs = expNs;
            final int requestIso = isoValue;
            Float minFocus = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
            float focusValue = (minFocus != null && minFocus > 0f) ? minFocus : 0f;
            log.log("RX camera " + cameraId + " " + size.getWidth() + "x" + size.getHeight()
                    + " fps=" + fps + " exp=" + (expNs / 1000) + "us ISO=" + isoValue
                    + " bit=" + bitPeriodMs + "ms focus=" + focusValue + "d");

            cameraThread = new HandlerThread("uflashrx");
            cameraThread.start();
            cameraHandler = new Handler(cameraThread.getLooper());
            decodeThread = new HandlerThread("uflashdecode");
            decodeThread.start();
            decodeHandler = new Handler(decodeThread.getLooper());

            reader = ImageReader.newInstance(size.getWidth(), size.getHeight(),
                    ImageFormat.YUV_420_888, 4);
            reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                @Override
                public void onImageAvailable(ImageReader r) {
                    Image img = r.acquireLatestImage();
                    if (img == null) {
                        return;
                    }
                    try {
                        analyze(img);
                    } catch (Exception e) {
                        log.log("analyze error: " + e);
                    } finally {
                        img.close();
                    }
                }
            }, cameraHandler);

            final CameraCaptureSession.CaptureCallback metaCb =
                    new CameraCaptureSession.CaptureCallback() {
                        @Override
                        public void onCaptureCompleted(CameraCaptureSession s,
                                                       CaptureRequest request,
                                                       TotalCaptureResult result) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                Long skew = result.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW);
                                if (skew != null) {
                                    skewNs = skew;
                                }
                            }
                            Long exp = result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
                            if (exp != null) {
                                actualExpNs = exp;
                            }
                        }
                    };

            cameraManager.openCamera(cameraId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice d) {
                    device = d;
                    try {
                        final CaptureRequest.Builder b = d.createCaptureRequest(
                                CameraDevice.TEMPLATE_PREVIEW);
                        b.addTarget(reader.getSurface());
                        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_OFF);
                        b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF);
                        b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF);
                        b.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusValue);
                        b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, requestExpNs);
                        b.set(CaptureRequest.SENSOR_SENSITIVITY, requestIso);
                        b.set(CaptureRequest.SENSOR_FRAME_DURATION, frameNs);
                        b.set(CaptureRequest.NOISE_REDUCTION_MODE,
                                CaptureRequest.NOISE_REDUCTION_MODE_OFF);
                        b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF);
                        b.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF);
                        d.createCaptureSession(Arrays.asList(reader.getSurface()),
                                new CameraCaptureSession.StateCallback() {
                                    @Override
                                    public void onConfigured(CameraCaptureSession s) {
                                        session = s;
                                        try {
                                            s.setRepeatingRequest(b.build(), metaCb, cameraHandler);
                                            log.log("RX streaming. Point the TX flash at this camera.");
                                        } catch (Exception e) {
                                            log.log("RX start failed: " + e);
                                        }
                                    }

                                    @Override
                                    public void onConfigureFailed(CameraCaptureSession s) {
                                        log.log("RX configure failed");
                                    }
                                }, cameraHandler);
                    } catch (Exception e) {
                        log.log("RX camera configuration failed: " + e);
                    }
                }

                @Override
                public void onDisconnected(CameraDevice d) {
                    log.log("RX disconnected");
                    d.close();
                }

                @Override
                public void onError(CameraDevice d, int error) {
                    log.log("RX error " + error);
                    d.close();
                }
            }, cameraHandler);

            Sensor gyro = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
            if (gyro != null) {
                sensorManager.registerListener(sensorListener, gyro,
                        SensorManager.SENSOR_DELAY_NORMAL);
            }
            Sensor light = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT);
            if (light != null) {
                sensorManager.registerListener(sensorListener, light,
                        SensorManager.SENSOR_DELAY_NORMAL);
            }
        } catch (Exception e) {
            log.log("RX start failed: " + e);
        }
    }

    public void stop() {
        try {
            if (session != null) {
                session.stopRepeating();
            }
        } catch (Exception ignored) {
            // Camera may already be closed.
        }
        try {
            if (session != null) {
                session.close();
            }
        } catch (Exception ignored) {
            // Camera may already be closed.
        }
        try {
            if (device != null) {
                device.close();
            }
        } catch (Exception ignored) {
            // Camera may already be closed.
        }
        try {
            if (reader != null) {
                reader.close();
            }
        } catch (Exception ignored) {
            // Camera may already be closed.
        }
        if (cameraThread != null) {
            cameraThread.quitSafely();
        }
        if (decodeThread != null) {
            decodeThread.quitSafely();
        }
        decodeBusy = false;
        session = null;
        device = null;
        reader = null;
        cameraThread = null;
        decodeThread = null;
        cameraHandler = null;
        decodeHandler = null;
        try {
            sensorManager.unregisterListener(sensorListener);
        } catch (Exception ignored) {
            // Sensor manager may not have been registered.
        }
        payloadListener = null;
    }

    private void analyze(Image img) {
        Image.Plane plane = img.getPlanes()[0];
        analyzeProfile(rowProfile(plane.getBuffer(), plane.getRowStride(),
                plane.getPixelStride(), img.getWidth(), img.getHeight()),
                img.getTimestamp(), img.getHeight());
    }

    private void analyzeProfile(float[] profile, long ts, int height) {
        if (motionReject > 0) {
            motionReject--;
            return;
        }
        if (lastFrameNs > 0L) {
            double dt = (ts - lastFrameNs) / 1e6;
            if (dt >= 1.0 && dt <= 500.0) {
                fpsEst = fpsEst * 0.9 + (1000.0 / dt) * 0.1;
            }
        }
        lastFrameNs = ts;

        float lo = profile[0];
        float hi = profile[0];
        for (float v : profile) {
            if (v < lo) {
                lo = v;
            }
            if (v > hi) {
                hi = v;
            }
        }
        double frameSwing = hi - lo;
        // Only calibrate from frames that actually contain the LED. Dark-frame
        // noise must not be amplified into a saturated HIGH decision.
        if (hi >= 60.0) {
            threshold = lo + 0.55 * frameSwing + ambientOffset;
            swing = frameSwing;
        }
        contrast = (hi + lo > 0.0) ? frameSwing / (hi + lo) * 100.0 : 0.0;

        double rowNs = (skewNs > 0L) ? (double) skewNs / height : (double) fpsNs / height;
        if (epochNs < 0L) {
            epochNs = ts;
        }
        long frameStart = ts - epochNs;
        boolean ledPresent = hi >= 60.0;
        double centerRow = (stripRow > 0.0) ? stripRow : height * 0.86;
        double stripLuma = lo;
        if (ledPresent && frameSwing > 0.0) {
            double cut = lo + 0.5 * frameSwing;
            double sum = 0.0;
            double rowSum = 0.0;
            int n = 0;
            for (int r = 0; r < height; r++) {
                if (profile[r] >= cut) {
                    sum += profile[r];
                    rowSum += r;
                    n++;
                }
            }
            if (n > 0) {
                centerRow = rowSum / n;
                stripLuma = sum / n;
                stripRow = centerRow;
            }
        }
        rowSamples.add(new RowSample(frameStart + (long) (centerRow * rowNs), (int) stripLuma));
        if (rowSamples.size() > 20_000) {
            rowSamples.subList(0, rowSamples.size() - 15_000).clear();
        }

        // Decode off the camera callback: the phase search would otherwise drop
        // camera frames and create artificial erasures.
        long now = System.currentTimeMillis();
        final Handler handler = cameraHandler;
        if (handler == null) {
            return;
        }
        if (!decodeBusy && now - lastDecodeTryMs >= 1000
                && swing > 0.0 && rowSamples.size() >= 100) {
            lastDecodeTryMs = now;
            decodeBusy = true;
            final ArrayList<RowSample> snapshot = new ArrayList<RowSample>(rowSamples);
            final double thr = threshold;
            final double sw = swing;
            final long bp = bitPeriodNs;
            Handler dh = decodeHandler;
            if (dh != null) {
                dh.post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            tryDecode(snapshot, thr, sw, bp, ts, handler);
                        } finally {
                            decodeBusy = false;
                        }
                    }
                });
            } else {
                decodeBusy = false;
            }
        }

        if (now - lastStatusMs >= 250) {
            lastStatusMs = now;
            handler.post(new Runnable() {
                @Override
                public void run() {
                    String tail = lastDecoded.length() > 32
                            ? lastDecoded.substring(0, 32) + "…" : lastDecoded;
                    status.status(String.format(Locale.US,
                            "RX  %.1f fps | thr %.0f | swing %.0f | contrast %.0f%% | soft bits %d | decoded %d\nlast: %s",
                            fpsEst, threshold, swing, contrast, softBuf.length, decodedCount, tail));
                }
            });
        }
    }

    private static int softFromLuma(int luma, double thr, double sw) {
        if (sw <= 0.0) {
            return 0;
        }
        int v = (int) (((luma - thr) / (sw / 2.0)) * 110.0);
        return clamp(v, -127, 127);
    }

    /** Observation inside [start, end), or 0 (erasure) when no camera frame covers it. */
    private int softForSlot(ArrayList<RowSample> samples, long start, long end,
                            double thr, double sw) {
        return softForSlot(samples, start, end, thr, sw, 0);
    }

    /**
     * Sampling strategies for one slot. Mode 0 is the original first-sample
     * observation; modes 1 and 2 are CRC-gated fallbacks for runs where a strip
     * near a slot boundary produces body errors.
     */
    private int softForSlot(ArrayList<RowSample> samples, long start, long end,
                            double thr, double sw, int mode) {
        if (samples.isEmpty() || end <= start) {
            return 0;
        }
        int lo = lowerBound(samples, start);
        int hi = lo;
        while (hi < samples.size() && samples.get(hi).t < end) {
            hi++;
        }
        if (lo >= hi) {
            return 0;
        }

        RowSample sample;
        long dist;
        if (mode == 1) {
            // Sample closest to the slot centre.
            long center = start + (end - start) / 2;
            int best = lo;
            long bestDist = Long.MAX_VALUE;
            for (int i = lo; i < hi; i++) {
                long d = Math.abs(samples.get(i).t - center);
                if (d < bestDist) {
                    bestDist = d;
                    best = i;
                }
            }
            sample = samples.get(best);
            dist = Math.min(sample.t - start, end - sample.t);
        } else if (mode == 2) {
            // Mean luma of every sample in the slot, attenuated by the sample
            // closest to an edge so a transition cannot become over-confident.
            long sum = 0L;
            long minEdge = Long.MAX_VALUE;
            for (int i = lo; i < hi; i++) {
                sum += samples.get(i).luma;
                minEdge = Math.min(minEdge,
                        Math.min(samples.get(i).t - start, end - samples.get(i).t));
            }
            int mean = (int) (sum / (hi - lo));
            int v = softFromLuma(mean, thr, sw);
            long edge = Math.min(bitPeriodNs / 10, 3_000_000L);
            return (int) (v * minEdge / (double) edge);
        } else {
            sample = samples.get(lo);
            dist = Math.min(sample.t - start, end - sample.t);
        }

        int v = softFromLuma(sample.luma, thr, sw);
        // A strip drifting across a slot boundary is attenuated instead of hard
        // decided; RLL/Viterbi handle soft erasures better than a wrong bit.
        long edge = Math.min(bitPeriodNs / 10, 3_000_000L);
        return (int) (v * dist / (double) edge);
    }

    /** Rebuild a soft-frame buffer with a sampling mode and threshold offset. */
    private int[] buildSoft(ArrayList<RowSample> samples, long t0, long lastT,
                            long bp, double thr, double sw, int mode, int thrOffset) {
        int maxBits = (int) Math.min(5000, (lastT - t0) / bp + 1L);
        if (maxBits < 40) {
            return null;
        }
        int[] soft = new int[maxBits];
        double localThr = thr + thrOffset;
        for (int k = 0; k < maxBits; k++) {
            soft[k] = slotValue(samples, t0, k, bp, localThr, sw, mode);
        }
        return soft;
    }

    /**
     * Re-align a candidate soft frame against the known header prefix. The
     * CRC-gated sampling fallbacks use this so every candidate gets the same
     * phase search before Viterbi/CRC decides.
     */
    private long refineHeaderTime(ArrayList<RowSample> samples, long alignedT,
                                  long firstT, long lastT, long bp, double thr,
                                  double sw, int mode, int thrOffset) {
        int[] base = buildSoft(samples, alignedT, lastT, bp, thr, sw, mode, thrOffset);
        if (base == null || base.length < frameSlots()) {
            return alignedT;
        }
        long needNs = (long) (UflashFrame.PREAMBLE_BITS + UflashFrame.START_BITS) * bp;
        long step = Math.max(10_000L, bp / 32);
        long bestDt = 0L;
        int bestScore = scoreHeader(base);
        int[] headerSoft = new int[knownHeader().length];
        for (long dt = -10L * bp; dt <= 10L * bp; dt += step) {
            if (dt == 0L) {
                continue;
            }
            long alt = alignedT + dt;
            if (alt < firstT || lastT < alt + needNs) {
                continue;
            }
            int altMax = (int) Math.min(5000, (lastT - alt) / bp + 1L);
            if (altMax < frameSlots()) {
                continue;
            }
            for (int k = 0; k < knownHeader().length; k++) {
                headerSoft[k] = slotValue(samples, alt, k, bp, thr + thrOffset, sw, mode);
            }
            int sc = scoreHeader(headerSoft);
            if (sc > bestScore) {
                bestScore = sc;
                bestDt = dt;
            }
        }
        return alignedT + bestDt;
    }

    private void tryDecode(final ArrayList<RowSample> samples, final double thr,
                           final double sw, final long bp, long frameTs,
                           final Handler cameraHandler) {
        if (sw <= 0.0 || samples.size() < 100) {
            return;
        }

        // Initial acquisition uses only preamble+START. Waiting for the full
        // 44-slot known header here would lock before the frame has arrived:
        // the receiver has been streaming for tens of seconds, so the search
        // window is already full and picks the earliest partial match.
        final int markerBits = UflashFrame.PREAMBLE_BITS + UflashFrame.START_BITS;
        final long needNs = (long) markerBits * bp;
        long lastT = samples.get(samples.size() - 1).t;
        long firstT = samples.get(0).t;

        if (lockedT < 0L) {
            if (lastT - firstT < needNs + bp) {
                return;
            }
            long coarse = Math.max(500_000L, bp / 4);
            long fine = Math.max(10_000L, bp / 512);
            long bestT = firstT;
            int bestScore = Integer.MIN_VALUE;
            long t = firstT;
            while (t + needNs <= lastT) {
                int sc = scoreAt(samples, t, needNs, thr, sw, bp);
                if (sc > bestScore) {
                    bestScore = sc;
                    bestT = t;
                }
                t += coarse;
            }
            long refineStart = Math.max(firstT, bestT - coarse);
            long refineEnd = Math.min(lastT - needNs, bestT + coarse);
            t = refineStart;
            while (t <= refineEnd) {
                int sc = scoreAt(samples, t, needNs, thr, sw, bp);
                if (sc > bestScore) {
                    bestScore = sc;
                    bestT = t;
                }
                t += fine;
            }
            if (bestScore < 600) {
                return;
            }
            lockedT = bestT;
            lockedScore = bestScore;
            Log.d(TAG, "preamble lock t=" + bestT + " score=" + bestScore);
            OfflineLogCollector.event("UFLASH_RX", "preamble lock t=" + bestT + " score=" + bestScore);
        }

        final long t0 = lockedT;
        if (t0 < firstT || t0 > lastT) {
            lockedT = -1L;
            lockedScore = 0;
            return;
        }
        if (lastT < t0 + needNs) {
            return;
        }

        long alignedT = t0;
        int[] soft = buildSoft(samples, alignedT, lastT, bp, thr, sw, samplingMode(), 0);
        if (soft == null) {
            return;
        }
        int maxBits = soft.length;
        softBuf = soft;
        int erasures = 0;
        for (int s : soft) {
            if (s == 0) {
                erasures++;
            }
        }
        String tryMsg = "tryDecode span=" + ((lastT - firstT) / 1_000_000) + "ms lockAt="
                + ((t0 - firstT) / 1_000_000) + "ms maxBits=" + maxBits
                + " erasures=" + erasures;
        Log.d(TAG, tryMsg);
        OfflineLogCollector.event("UFLASH_RX", tryMsg);
        OfflineLogCollector.metric("UFLASH", "RX_ATTEMPT",
                "mode=" + (rawErasureMode ? "raw_erasure" : "fec78")
                        + " slot_ms=" + String.format(Locale.US, "%.1f", bp / 1_000_000.0)
                        + " span_ms=" + ((lastT - firstT) / 1_000_000)
                        + " lock_at_ms=" + ((t0 - firstT) / 1_000_000)
                        + " lock_score=" + lockedScore
                        + " max_bits=" + maxBits
                        + " fps=" + String.format(Locale.US, "%.1f", fpsEst)
                        + " contrast_pct=" + String.format(Locale.US, "%.1f", contrast)
                        + " threshold=" + String.format(Locale.US, "%.1f", thr)
                        + " swing=" + String.format(Locale.US, "%.1f", sw)
                        + " soft_erasures=" + erasures
                        + " soft_erasure_pct=" + String.format(Locale.US, "%.2f",
                                100.0 * erasures / Math.max(1, maxBits)));

        int convLen = new ConvCodec(puncturing).encodedLength(UflashConfig.PAYLOAD_BITS);
        int bodyLen = UflashFrame.LEN_BITS + convLen + UflashFrame.CRC_BITS;
        int lineLen = ((bodyLen + 3) / 4) * 5;
        int knownStart = UflashFrame.PREAMBLE_BITS;
        int knownStop = knownStart + UflashFrame.START_BITS + lineLen;

        // Preamble+START acquisition can be a fraction of a slot early. Once a
        // whole frame is buffered, re-align against the known on-air prefix
        // (preamble + START, plus RLL(LEN=768) on the FEC frame).
        if (maxBits >= frameSlots()) {
            long step = Math.max(10_000L, bp / 32);
            long bestDt = 0L;
            int bestScore = scoreHeader(soft);
            // Preamble+START correlation can lock several slots away from the real
            // frame start when camera samples land near slot boundaries. Search a
            // full slot window against the known header prefix. Only the header
            // is rebuilt per candidate; the complete soft frame is rebuilt once
            // for the winning phase.
            final int knownLen = knownHeader().length;
            int[] headerSoft = new int[knownLen];
            for (long dt = -10L * bp; dt <= 10L * bp; dt += step) {
                if (dt == 0L) {
                    continue;
                }
                long alt = alignedT + dt;
                if (alt < firstT || lastT < alt + needNs) {
                    continue;
                }
                int altMax = (int) Math.min(5000, (lastT - alt) / bp + 1L);
                if (altMax < frameSlots()) {
                    continue;
                }
                for (int k = 0; k < knownLen; k++) {
                    headerSoft[k] = slotValue(samples, alt, k, bp, thr, sw, samplingMode());
                }
                int sc = scoreHeader(headerSoft);
                if (sc > bestScore) {
                    bestScore = sc;
                    bestDt = dt;
                }
            }
            if (bestDt != 0L) {
                alignedT += bestDt;
                int altMax = (int) Math.min(5000, (lastT - alignedT) / bp + 1L);
                int[] refined = new int[altMax];
                for (int k = 0; k < altMax; k++) {
                    refined[k] = slotValue(samples, alignedT, k, bp, thr, sw, samplingMode());
                }
                soft = refined;
                softBuf = soft;
                String msg = "header phase refined by " + (bestDt / 1000) + "us score=" + bestScore;
                Log.d(TAG, msg);
                OfflineLogCollector.event("UFLASH_RX", msg);
            }
        }

        if (rawErasureMode) {
            UflashErasureResult erasure = UflashLink.parseErasureFrameSoft(
                    soft, UflashConfig.PAYLOAD_BITS);
            if (erasure != null) {
                deliverErasureTokens(erasure, frameTs);
            } else {
                String msg = "raw parse fail: " + UflashLink.lastFailure;
                Log.d(TAG, msg);
                OfflineLogCollector.event("UFLASH_RX", msg);
                OfflineLogCollector.metric("UFLASH", "RX_FRAME",
                        "success=0 frame_type=raw_erasure"
                                + " reason=" + metricReason(UflashLink.lastFailure));
                logHardBits(soft, maxBits);
            }
            return;
        }

        UflashDecodeResult parsed = UflashLink.parseFrameSoft(
                soft, puncturing, UflashConfig.PAYLOAD_BITS, knownStart, knownStop);
        if (parsed == null && maxBits >= frameSlots()) {
            long step = Math.max(50_000L, bp / 64);
            for (int mag = 1; mag <= 128; mag++) {
                boolean done = false;
                int[] signs = ((mag % 2) == 0) ? new int[] {1, -1} : new int[] {-1, 1};
                for (int sign : signs) {
                    long alt = alignedT + sign * mag * step;
                    if (alt < firstT || alt > lastT || lastT < alt + needNs) {
                        continue;
                    }
                    int altMax = (int) Math.min(5000, (lastT - alt) / bp + 1L);
                    if (altMax < 40) {
                        continue;
                    }
                    int[] altSoft = new int[altMax];
                    for (int k = 0; k < altMax; k++) {
                        altSoft[k] = slotValue(samples, alt, k, bp, thr, sw);
                    }
                    UflashDecodeResult altParsed = UflashLink.parseFrameSoft(
                            altSoft, puncturing, UflashConfig.PAYLOAD_BITS, knownStart, knownStop);
                    if (altParsed != null) {
                        parsed = altParsed;
                        softBuf = altSoft;
                        String msg = "phase refined by " + (sign * mag * step / 1000) + "us";
                        Log.d(TAG, msg);
                        OfflineLogCollector.event("UFLASH_RX", msg);
                        done = true;
                        break;
                    }
                }
                if (done) {
                    break;
                }
            }
        }

        String primaryFailure = UflashLink.lastFailure;
        if (parsed == null && soft.length >= frameSlots()) {
            // CRC-gated fallbacks: alternate slot sampling can recover runs where a
            // camera strip straddles a slot boundary. Each candidate is rebuilt and
            // re-aligned against the known header; parseFrameSoft still decides.
            int[] thresholdOffsets = {-12, 0, 12};
            for (int mode = 1; mode <= 2 && parsed == null; mode++) {
                for (int offset : thresholdOffsets) {
                    int[] altSoft = buildSoft(samples, alignedT, lastT, bp, thr, sw,
                            mode, offset);
                    if (altSoft == null || altSoft.length < frameSlots()) {
                        continue;
                    }
                    long refinedT = refineHeaderTime(samples, alignedT, firstT, lastT,
                            bp, thr, sw, mode, offset);
                    if (refinedT != alignedT) {
                        int[] reSoft = buildSoft(samples, refinedT, lastT, bp, thr, sw,
                                mode, offset);
                        if (reSoft != null
                                && reSoft.length >= frameSlots()) {
                            altSoft = reSoft;
                        }
                    }
                    UflashDecodeResult altParsed = UflashLink.parseFrameSoft(
                            altSoft, puncturing, UflashConfig.PAYLOAD_BITS,
                            knownStart, knownStop);
                    if (altParsed != null) {
                        parsed = altParsed;
                        soft = altSoft;
                        softBuf = altSoft;
                        String msg = "sampling fallback decoded mode=" + mode
                                + " thrOffset=" + offset
                                + " dt=" + ((refinedT - alignedT) / 1000) + "us";
                        Log.d(TAG, msg);
                        OfflineLogCollector.event("UFLASH_RX", msg);
                        break;
                    }
                }
            }
        }

        if (parsed != null) {
            final int[] payload = parsed.payload;
            decodedCount++;
            StringBuilder sb = new StringBuilder();
            for (int b : payload) {
                sb.append(b);
            }
            lastDecoded = sb.toString();
            final PayloadListener listener = payloadListener;
            if (listener != null) {
                listener.onPayload(payload);
            }
            final int score = lockedScore;
            int softErasures = 0;
            for (int s : soft) {
                if (s == 0) softErasures++;
            }
            OfflineLogCollector.metric("UFLASH", "RX_FRAME",
                    "success=1 frame_type=fec78"
                            + " payload_bits=" + payload.length
                            + " lock_score=" + score
                            + " soft_bits=" + soft.length
                            + " soft_erasures=" + softErasures
                            + " soft_erasure_pct=" + String.format(Locale.US, "%.2f",
                                    100.0 * softErasures / Math.max(1, soft.length))
                            + " fps=" + String.format(Locale.US, "%.1f", fpsEst)
                            + " contrast_pct=" + String.format(Locale.US, "%.1f", contrast));
            resetAfterDecode(frameTs);
            log.log("RX decoded frame #" + decodedCount + " (" + payload.length
                    + " bits, lock=" + score + ")");
        } else {
            String msg = "parse fail: " + primaryFailure;
            Log.d(TAG, msg);
            OfflineLogCollector.event("UFLASH_RX", msg);
            OfflineLogCollector.metric("UFLASH", "RX_FRAME",
                    "success=0 frame_type=fec78"
                            + " reason=" + metricReason(primaryFailure)
                            + " soft_bits=" + soft.length);
            logHardBits(soft, maxBits);
        }
    }

    private void resetAfterDecode(long frameTs) {
        cameraHandler.post(new Runnable() {
            @Override
            public void run() {
                rowSamples.clear();
                softBuf = new int[0];
                epochNs = frameTs;
                lockedT = -1L;
                lockedScore = 0;
            }
        });
    }

    private static String metricReason(String reason) {
        if (reason == null || reason.length() == 0) {
            return "unknown";
        }
        return reason.trim().replace(' ', '_');
    }

    private void logHardBits(int[] soft, int maxBits) {
        if (debugFrameLogged || maxBits < frameSlots()) {
            return;
        }
        debugFrameLogged = true;
        StringBuilder bits = new StringBuilder();
        for (int i = 0; i < Math.min(maxBits, frameSlots()); i++) {
            bits.append(soft[i] > 0 ? '1' : (soft[i] < 0 ? '0' : '?'));
        }
        String msg = "hardBits=" + bits;
        Log.d(TAG, msg);
        OfflineLogCollector.event("UFLASH_RX", msg);
    }

    /**
     * Turn raw-frame payload observations into tokens with erasure markers and
     * hand them to the same image decoder/recovery path used everywhere else.
     */
    private void deliverErasureTokens(UflashErasureResult result, long frameTs) {
        long[] tokens = new long[UflashConfig.TOKEN_COUNT];
        boolean[] valid = new boolean[UflashConfig.TOKEN_COUNT];
        int erasedTokens = 0;
        int erasedBits = 0;
        int[] observedPerToken = new int[13];
        StringBuilder bits = new StringBuilder();
        for (int i = 0; i < result.bits.length; i++) {
            bits.append(result.valid[i] ? (result.bits[i] == 1 ? '1' : '0') : '?');
            if (!result.valid[i]) {
                erasedBits++;
            }
        }
        for (int t = 0; t < tokens.length; t++) {
            int value = 0;
            boolean ok = true;
            int observed = 0;
            for (int b = 0; b < 12; b++) {
                int idx = t * 12 + b;
                if (idx >= result.bits.length || !result.valid[idx]) {
                    ok = false;
                } else {
                    observed++;
                    value = (value << 1) | result.bits[idx];
                }
            }
            observedPerToken[observed]++;
            valid[t] = ok;
            tokens[t] = ok ? value : Utils.ERASURE_MARKER;
            if (!ok) {
                erasedTokens++;
            }
        }
        StringBuilder hist = new StringBuilder("observed bits/token:");
        StringBuilder histMetric = new StringBuilder();
        for (int i = 0; i < observedPerToken.length; i++) {
            if (observedPerToken[i] > 0) {
                hist.append(" ").append(i).append(":").append(observedPerToken[i]);
                if (histMetric.length() > 0) histMetric.append(',');
                histMetric.append(i).append(':').append(observedPerToken[i]);
            }
        }
        log.log(hist.toString());
        OfflineLogCollector.metric("UFLASH", "RX_FRAME",
                "success=1 frame_type=raw_erasure"
                        + " payload_bits=" + result.bits.length
                        + " erased_bits=" + erasedBits
                        + " bit_erasure_pct=" + String.format(Locale.US, "%.2f",
                                100.0 * erasedBits / Math.max(1, result.bits.length))
                        + " erased_tokens=" + erasedTokens
                        + " token_count=" + tokens.length
                        + " token_erasure_pct=" + String.format(Locale.US, "%.2f",
                                100.0 * erasedTokens / Math.max(1, tokens.length))
                        + " observed_bits_per_token=" + histMetric
                        + " lock_score=" + lockedScore);
        lastDecoded = bits.toString();

        TokenListener listener = tokenListener;
        if (listener != null) {
            listener.onTokens(tokens, valid, erasedTokens);
        }
        resetAfterDecode(frameTs);
        decodedCount++;
        log.log("RX erasure frame #" + decodedCount + " (" + result.bits.length
                + " bits, " + erasedBits + " erased bits, " + erasedTokens
                + " erased tokens, lock=" + lockedScore + ")");
    }

    private int slotValue(ArrayList<RowSample> samples, long t0, int k,
                          long bp, double thr, double sw) {
        return slotValue(samples, t0, k, bp, thr, sw, 0);
    }

    private int slotValue(ArrayList<RowSample> samples, long t0, int k,
                          long bp, double thr, double sw, int mode) {
        long start = t0 + k * bp;
        return softForSlot(samples, start, start + bp, thr, sw, mode);
    }

    private int scoreAt(ArrayList<RowSample> samples, long t0, long needNs,
                        double thr, double sw, long bp) {
        int i = lowerBound(samples, t0);
        long stop = t0 + needNs;
        int score = 0;
        while (i < samples.size() && samples.get(i).t < stop) {
            RowSample sample = samples.get(i);
            long dt = sample.t - t0;
            int expected;
            if (dt < 0L) {
                expected = 0;
            } else {
                int k = (int) (dt / bp);
                if (k < UflashFrame.PREAMBLE_BITS) {
                    expected = (k % 2 == 0) ? 1 : -1;
                } else if (k < UflashFrame.PREAMBLE_BITS + UflashFrame.START_BITS) {
                    expected = 1;
                } else {
                    expected = 0;
                }
            }
            score += expected * softFromLuma(sample.luma, thr, sw);
            i++;
        }
        return score;
    }

    private int[] knownHeader() {
        return rawErasureMode ? KNOWN_PREFIX : KNOWN_HEADER;
    }

    private int frameSlots() {
        return rawErasureMode ? UflashConfig.FRAME_SLOTS_ERASURE
                : UflashConfig.FRAME_SLOTS_7_8;
    }

    /** Centre sampling avoids boundary strips on the short-slot raw frame. */
    private int samplingMode() {
        return rawErasureMode ? 1 : 0;
    }

    /** Correlate a soft slot array against the known on-air prefix. */
    private int scoreHeader(int[] soft) {
        int score = 0;
        int[] known = knownHeader();
        int n = Math.min(known.length, soft.length);
        for (int k = 0; k < n; k++) {
            score += (known[k] == 1) ? soft[k] : -soft[k];
        }
        return score;
    }

    private static int lowerBound(ArrayList<RowSample> samples, long t) {
        int lo = 0;
        int hi = samples.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (samples.get(mid).t < t) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    /** Mean luma per sensor row over the brightest column band (LED ROI). */
    private static float[] rowProfile(ByteBuffer buf, int rowStride, int pixelStride,
                                      int width, int height) {
        long[] colSum = new long[width];
        for (int r = 0; r < height; r += 4) {
            int base = r * rowStride;
            for (int x = 0; x < width; x++) {
                colSum[x] += (buf.get(base + x * pixelStride) & 0xFF);
            }
        }
        int win = Math.max(16, width / 8);
        long cur = 0L;
        for (int x = 0; x < win && x < width; x++) {
            cur += colSum[x];
        }
        long best = cur;
        int bestX = 0;
        for (int x = 1; x <= width - win; x++) {
            cur += colSum[x + win - 1] - colSum[x - 1];
            if (cur > best) {
                best = cur;
                bestX = x;
            }
        }
        float[] out = new float[height];
        for (int y = 0; y < height; y++) {
            int base = y * rowStride + bestX * pixelStride;
            int sum = 0;
            for (int x = 0; x < win; x++) {
                sum += buf.get(base + x * pixelStride) & 0xFF;
            }
            out[y] = (float) sum / win;
        }
        return out;
    }

    private static final class RowSample {
        final long t;
        final int luma;

        RowSample(long t, int luma) {
            this.t = t;
            this.luma = luma;
        }
    }

    private static int[] buildKnownPrefix() {
        int[] prefix = new int[UflashFrame.PREAMBLE_BITS + UflashFrame.START_BITS];
        System.arraycopy(UflashFrame.PREAMBLE, 0, prefix, 0, UflashFrame.PREAMBLE.length);
        System.arraycopy(UflashFrame.START, 0, prefix,
                UflashFrame.PREAMBLE.length, UflashFrame.START.length);
        return prefix;
    }

    private static int[] buildKnownHeader() {
        int[] lenRll = Rll4b5b.encode(Crc16.toBits(UflashConfig.PAYLOAD_BITS));
        int[] header = new int[UflashFrame.PREAMBLE_BITS + UflashFrame.START_BITS + lenRll.length];
        int o = 0;
        System.arraycopy(UflashFrame.PREAMBLE, 0, header, o, UflashFrame.PREAMBLE.length);
        o += UflashFrame.PREAMBLE.length;
        System.arraycopy(UflashFrame.START, 0, header, o, UflashFrame.START.length);
        o += UflashFrame.START.length;
        System.arraycopy(lenRll, 0, header, o, lenRll.length);
        return header;
    }

    private static long clamp(long value, long lo, long hi) {
        return Math.max(lo, Math.min(hi, value));
    }

    private static int clamp(int value, int lo, int hi) {
        return Math.max(lo, Math.min(hi, value));
    }
}
