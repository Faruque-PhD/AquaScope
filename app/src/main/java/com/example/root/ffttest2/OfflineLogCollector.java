package com.example.root.ffttest2;

import android.content.Context;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/** Persists app events and this process's Logcat output for disconnected field tests. */
public final class OfflineLogCollector {
    private static final String POISON = new String("offline-log-stop");
    private static final int MAX_EVENTS = 20000;
    private static final long HEARTBEAT_INTERVAL_MS = 10000L;
    private static final LinkedBlockingQueue<String> EVENTS = new LinkedBlockingQueue<>(MAX_EVENTS);
    private static final AtomicLong DROPPED_EVENTS = new AtomicLong();
    private static volatile boolean running;
    private static volatile java.lang.Process logcatProcess;
    private static Thread eventWriter;
    private static Thread logcatReader;
    private static Thread heartbeat;
    private static File sessionDirectory;
    private static File eventFile;
    private static File logcatFile;

    private OfflineLogCollector() { }

    public static synchronized void start(Context context) {
        if (running) return;
        try {
            File root = context.getExternalFilesDir("offline_logs");
            if (root == null) root = new File(context.getFilesDir(), "offline_logs");
            sessionDirectory = new File(root, new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                    .format(new Date()) + "_pid" + Process.myPid());
            if (!sessionDirectory.mkdirs() && !sessionDirectory.isDirectory()) return;

            eventFile = new File(sessionDirectory, "app_events.txt");
            logcatFile = new File(sessionDirectory, "logcat.txt");
            running = true;

            eventWriter = new Thread(OfflineLogCollector::writeEvents, "offline-event-writer");
            eventWriter.start();
            event("SESSION_START", "device=" + Build.MANUFACTURER + " " + Build.MODEL
                    + ", android=" + Build.VERSION.RELEASE + ", sdk=" + Build.VERSION.SDK_INT
                    + ", pid=" + Process.myPid());
            event("LOG_PATH", sessionDirectory.getAbsolutePath());

            logcatReader = new Thread(OfflineLogCollector::captureLogcat, "offline-logcat-reader");
            logcatReader.start();

            heartbeat = new Thread(OfflineLogCollector::heartbeat, "offline-heartbeat");
            heartbeat.setDaemon(true);
            heartbeat.start();
        } catch (Exception ignored) {
            running = false;
        }
    }

    public static void event(String name, String message) {
        if (!running) return;
        String line = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US)
                .format(new Date()) + " elapsed_ms=" + SystemClock.elapsedRealtime()
                + " [" + Thread.currentThread().getName() + "] "
                + name + ": " + String.valueOf(message);
        if (!EVENTS.offer(line)) {
            DROPPED_EVENTS.incrementAndGet();
        }
    }

    /**
     * Append a machine-readable measurement to app_events.txt.
     *
     * <p>Free-text diagnostics are useful to a human, but underwater experiments
     * need stable keys for later analysis. Every metric keeps the normal
     * wall-clock/elapsed timestamp and adds protocol, event and key=value fields.
     * Values are expected to be whitespace-free; use commas inside list values.
     */
    public static void metric(String protocol, String event, String fields) {
        if (!running) return;
        StringBuilder line = new StringBuilder("protocol=").append(protocol)
                .append(" event=").append(event);
        if (fields != null && fields.length() > 0) {
            line.append(' ').append(fields);
        }
        event("METRIC", line.toString());
    }

    public static synchronized void stop() {
        if (!running) return;
        event("SESSION_STOP", "activity destroyed");
        running = false;
        if (heartbeat != null) heartbeat.interrupt();
        EVENTS.offer(POISON);
        if (logcatProcess != null) logcatProcess.destroy();
    }

    public static File getSessionDirectory() {
        return sessionDirectory;
    }

    private static void heartbeat() {
        while (running) {
            try {
                Thread.sleep(HEARTBEAT_INTERVAL_MS);
            } catch (InterruptedException ignored) {
                return;
            }
            long dropped = DROPPED_EVENTS.get();
            if (dropped > 0) {
                event("LOGGING_BACKPRESSURE", "dropped_event_lines=" + dropped);
            }
            Runtime rt = Runtime.getRuntime();
            long usedKb = (rt.totalMemory() - rt.freeMemory()) / 1024L;
            event("HEARTBEAT", "alive=true, usedKb=" + usedKb);
        }
    }

    private static void writeEvents() {
        try (BufferedWriter writer = new BufferedWriter(new FileWriter(eventFile, true))) {
            while (true) {
                String line = EVENTS.take();
                if (POISON.equals(line)) break;
                writer.write(line);
                writer.newLine();
                writer.flush();
            }
        } catch (Exception ignored) {
            // Logging must never interrupt the experiment.
        }
    }

    private static void captureLogcat() {
        try {
            ProcessBuilder builder = new ProcessBuilder("logcat", "-v", "epoch", "--pid=" + Process.myPid());
            builder.redirectErrorStream(true);
            logcatProcess = builder.start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(logcatProcess.getInputStream()));
                 FileOutputStream output = new FileOutputStream(logcatFile, true)) {
                byte[] newline = new byte[]{'\n'};
                String line;
                while (running && (line = reader.readLine()) != null) {
                    output.write(line.getBytes("UTF-8"));
                    output.write(newline);
                    output.flush();
                }
            }
        } catch (Exception ignored) {
            // On devices that restrict Logcat access, app_events.txt remains available.
        }
    }
}
