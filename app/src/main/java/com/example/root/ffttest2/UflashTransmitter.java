package com.example.root.ffttest2;

import android.annotation.SuppressLint;
import android.content.Context;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.os.Process;

import java.util.concurrent.locks.LockSupport;

/**
 * OOK-only torch transmitter from the UFlash modem.
 *
 * Slot boundaries are referenced to one absolute start time instead of a
 * per-slot sleep, so jitter cannot accumulate over the ~52 s image burst.
 * Only the proven OOK branch is ported; 4-PPM is deliberately not included.
 */
public class UflashTransmitter {
    /** Log sink kept as a tiny interface so the codec stays Android-free. */
    public interface LogSink {
        void log(String message);
    }

    /** Progress callback, invoked every 16 slots plus once at completion. */
    public interface Progress {
        void onProgress(int done, int total);
    }

    private final CameraManager cameraManager;
    private final LogSink log;
    private volatile boolean cancel;

    public UflashTransmitter(Context context, LogSink log) {
        this.cameraManager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        this.log = log;
    }

    public void cancel() {
        cancel = true;
    }

    public boolean isCancelled() {
        return cancel;
    }

    /** Back camera with a flashlight, i.e. the UFlash TX device. */
    public String flashCameraId() {
        try {
            for (String id : cameraManager.getCameraIdList()) {
                CameraCharacteristics c = cameraManager.getCameraCharacteristics(id);
                Boolean flash = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (Boolean.TRUE.equals(flash)
                        && facing != null
                        && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    return id;
                }
            }
        } catch (Exception e) {
            log.log("TX camera enumeration failed: " + e.getMessage());
        }
        return null;
    }

    /** Back camera without a flashlight, i.e. the UFlash RX device. */
    public static String receiveCameraId(Context context) {
        CameraManager cm = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        try {
            for (String id : cm.getCameraIdList()) {
                CameraCharacteristics c = cm.getCameraCharacteristics(id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                Boolean flash = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (facing != null
                        && facing == CameraCharacteristics.LENS_FACING_BACK
                        && !Boolean.TRUE.equals(flash)) {
                    return id;
                }
            }
            for (String id : cm.getCameraIdList()) {
                CameraCharacteristics c = cm.getCameraCharacteristics(id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    return id;
                }
            }
        } catch (Exception e) {
            return null;
        }
        return null;
    }

    /**
     * Transmit one OOK bit stream.
     *
     * @return elapsed milliseconds, or -1 if cancelled before completion.
     */
    @SuppressLint("MissingPermission")
    public long transmit(int[] bits, long slotMs, Progress progress) {
        cancel = false;
        String id = flashCameraId();
        if (id == null) {
            log.log("TX: no back camera with flash found");
            return -1L;
        }
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);

        long startNs = System.nanoTime() + 100_000_000L;
        long totalMs = (long) bits.length * slotMs;
        log.log("TX: " + bits.length + " OOK slots @ " + slotMs
                + "ms/slot, est " + totalMs + "ms");

        boolean lastState = false;
        try {
            for (int i = 0; i < bits.length; i++) {
                if (cancel) {
                    break;
                }
                sleepUntil(startNs + i * slotMs * 1_000_000L);
                boolean on = bits[i] == 1;
                if (on != lastState) {
                    try {
                        cameraManager.setTorchMode(id, on);
                    } catch (Exception e) {
                        log.log("torch error: " + e.getMessage());
                    }
                    lastState = on;
                }
                if (progress != null && (i % 16 == 0)) {
                    progress.onProgress(i, bits.length);
                }
            }
        } finally {
            try {
                cameraManager.setTorchMode(id, false);
            } catch (Exception ignored) {
                // Camera may already have been handed to another client.
            }
            if (progress != null) {
                progress.onProgress(bits.length, bits.length);
            }
        }
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        return cancel ? -1L : elapsedMs;
    }

    private static void sleepUntil(long targetNs) {
        while (true) {
            long remaining = targetNs - System.nanoTime();
            if (remaining <= 0L) {
                return;
            }
            if (remaining > 300_000L) {
                LockSupport.parkNanos(remaining - 200_000L);
            }
        }
    }
}
