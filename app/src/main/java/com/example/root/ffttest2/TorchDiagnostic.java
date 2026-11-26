package com.example.root.ffttest2;

import android.content.Context;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * One-shot flashlight capability probe.
 *
 * <p>The public multilevel torch API arrived in API 33, while this project still
 * compiles against API 31, so the strength keys and methods are reached by
 * reflection. Nothing here runs unless the host starts the app with the
 * {@code torch_probe} boolean extra; normal optical/acoustic behavior is
 * untouched.
 *
 * <p>The probe answers three questions that decide the next modulation step:
 * how many distinct torch strength levels the A34 HAL actually accepts, how
 * quickly setTorchMode and strength changes return, and whether the driver
 * reports the level it was asked to use.
 */
final class TorchDiagnostic {

    private static final String TAG = "TorchProbe";

    private TorchDiagnostic() {}

    static void runAsync(final Context context) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    TorchDiagnostic.run(context);
                } catch (Throwable t) {
                    Log.e(TAG, "probe failed", t);
                }
            }
        }, "TorchProbe").start();
    }

    private static void run(Context context) throws Exception {
        CameraManager manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        if (manager == null) {
            Log.e(TAG, "CameraManager unavailable");
            return;
        }

        CameraCharacteristics.Key<Integer> maxKey = intKey("FLASH_INFO_STRENGTH_MAXIMUM_LEVEL");
        CameraCharacteristics.Key<Integer> defaultKey = intKey("FLASH_INFO_STRENGTH_DEFAULT_LEVEL");
        Method turnOnWithStrength = CameraManager.class.getMethod(
                "turnOnTorchWithStrengthLevel", String.class, int.class);
        Method getStrength = CameraManager.class.getMethod("getTorchStrengthLevel", String.class);

        String flashId = null;
        int maxLevel = 1;
        int defaultLevel = 1;
        for (String id : manager.getCameraIdList()) {
            CameraCharacteristics caps = manager.getCameraCharacteristics(id);
            Boolean hasFlash = caps.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            Integer max = caps.get(maxKey);
            Integer def = caps.get(defaultKey);
            Log.i(TAG, "camera=" + id + " flash=" + hasFlash
                    + " strengthMax=" + max + " strengthDefault=" + def
                    + " facing=" + caps.get(CameraCharacteristics.LENS_FACING));
            if (flashId == null && hasFlash != null && hasFlash && max != null && max > 1) {
                flashId = id;
                maxLevel = max;
                defaultLevel = def != null ? def : 1;
            }
        }

        if (flashId == null) {
            Log.e(TAG, "no flash camera with multilevel strength control");
            return;
        }
        Log.i(TAG, "selected camera=" + flashId + " maxLevel=" + maxLevel
                + " defaultLevel=" + defaultLevel);

        try {
            manager.setTorchMode(flashId, false);
            Thread.sleep(100);
            Log.i(TAG, "initial torch off, reportedLevel=" + invokeInt(getStrength, manager, flashId));

            for (int level = 1; level <= maxLevel; level++) {
                long t0 = System.nanoTime();
                invokeVoid(turnOnWithStrength, manager, flashId, level);
                long callUs = (System.nanoTime() - t0) / 1000;
                Thread.sleep(150);
                int reported = invokeInt(getStrength, manager, flashId);
                Log.i(TAG, "level=" + level + " setCallUs=" + callUs
                        + " reportedLevel=" + reported + " ok=" + (reported == level));
            }

            measureToggle(manager, flashId, false);
            measureStrengthToggle(manager, flashId, turnOnWithStrength, maxLevel);
        } finally {
            try {
                manager.setTorchMode(flashId, false);
                Thread.sleep(100);
                Log.i(TAG, "final torch off, reportedLevel="
                        + invokeInt(getStrength, manager, flashId));
            } catch (Exception e) {
                Log.e(TAG, "failed to turn torch off", e);
            }
        }
    }

    private static void measureToggle(CameraManager manager, String id, boolean ignored)
            throws CameraAccessException {
        long totalUs = 0;
        long minUs = Long.MAX_VALUE;
        long maxUs = 0;
        int calls = 0;
        for (int i = 0; i < 20; i++) {
            long t0 = System.nanoTime();
            manager.setTorchMode(id, (i & 1) == 0);
            long us = (System.nanoTime() - t0) / 1000;
            totalUs += us;
            minUs = Math.min(minUs, us);
            maxUs = Math.max(maxUs, us);
            calls++;
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        Log.i(TAG, "setTorchMode toggles=" + calls + " minUs=" + minUs
                + " meanUs=" + (calls > 0 ? totalUs / calls : 0) + " maxUs=" + maxUs);
    }

    private static void measureStrengthToggle(CameraManager manager, String id, Method turnOn,
                                              int maxLevel) throws Exception {
        long totalUs = 0;
        long minUs = Long.MAX_VALUE;
        long maxUs = 0;
        int calls = 0;
        for (int i = 0; i < 20; i++) {
            int level = (i & 1) == 0 ? 1 : maxLevel;
            long t0 = System.nanoTime();
            invokeVoid(turnOn, manager, id, level);
            long us = (System.nanoTime() - t0) / 1000;
            totalUs += us;
            minUs = Math.min(minUs, us);
            maxUs = Math.max(maxUs, us);
            calls++;
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        Log.i(TAG, "strength toggles=" + calls + " minUs=" + minUs
                + " meanUs=" + (calls > 0 ? totalUs / calls : 0) + " maxUs=" + maxUs);
    }

    @SuppressWarnings("unchecked")
    private static CameraCharacteristics.Key<Integer> intKey(String name) throws Exception {
        Field field = CameraCharacteristics.class.getField(name);
        return (CameraCharacteristics.Key<Integer>) field.get(null);
    }

    private static void invokeVoid(Method method, Object target, Object... args) throws Exception {
        try {
            method.invoke(target, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw e;
        }
    }

    private static int invokeInt(Method method, Object target, Object... args) throws Exception {
        try {
            Object value = method.invoke(target, args);
            return value instanceof Integer ? (Integer) value : -1;
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw e;
        }
    }
}
