package com.example.root.ffttest2;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;

import java.util.Arrays;

/**
 * Bridge between AquaScope VQGAN tokens and the UFlash-style OOK transport.
 *
 * TX: encode_image -> Embedding2Bytes -> the full 768-bit token embedding
 * -> UFlash framing -> OOK torch slots.
 *
 * RX: decoded 768 bits -> Bytes2Embedding -> the existing raw/recovered image
 * reconstruction in {@link MainActivity#decodeOpticalTokens}.
 */
public final class UflashImageLink {
    private static UflashReceiver receiver;
    private static UflashTransmitter transmitter;
    private static int[] lastSentPayload;

    private UflashImageLink() {}

    /** Whether the UFlash transport is selected instead of the legacy optical link. */
    public static boolean enabled() {
        return Constants.uflashOptical;
    }

    /** Whether the Camera2 receiver currently owns the camera. */
    public static synchronized boolean isReceiverRunning() {
        return receiver != null;
    }

    /** Stop any receive session. Safe to call repeatedly. */
    public static synchronized void stopReceiver() {
        if (receiver != null) {
            receiver.stop();
            receiver = null;
        }
    }

    /** Cancel an in-flight torch burst. Safe to call repeatedly. */
    public static synchronized void cancelTransmitter() {
        if (transmitter != null) {
            transmitter.cancel();
            transmitter = null;
        }
    }

    /**
     * Start the Camera2 rolling-shutter receiver if this device is the optical
     * receiver. CameraX must already have released the camera; the caller does
     * that through {@link CameraHelper#releaseForTorch()} (reused here for the
     * exclusive camera handover).
     */
    public static synchronized boolean startReceiver(Activity activity) {
        if (!enabled()) {
            return false;
        }
        if (activity.checkSelfPermission(Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            Utils.log("UFlash RX: camera permission not granted yet");
            return false;
        }
        stopReceiver();

        String cameraId = Constants.uflashCameraId;
        if (cameraId == null || cameraId.length() == 0) {
            cameraId = UflashTransmitter.receiveCameraId(activity);
        }
        if (cameraId == null) {
            Utils.log("UFlash RX: no back camera found");
            return false;
        }

        UflashReceiver.LogSink logSink = new UflashReceiver.LogSink() {
            @Override
            public void log(String message) {
                Utils.log("UFlash: " + message);
            }
        };
        UflashReceiver.StatusSink statusSink = new UflashReceiver.StatusSink() {
            @Override
            public void status(String text) {
                Utils.logd("UFlash " + text);
            }
        };
        UflashReceiver.PayloadListener listener = new UflashReceiver.PayloadListener() {
            @Override
            public void onPayload(int[] bits) {
                onDecodedPayload(bits);
            }
        };
        UflashReceiver.TokenListener tokenListener = new UflashReceiver.TokenListener() {
            @Override
            public void onTokens(long[] tokens, boolean[] tokenValid, int erasedTokenCount) {
                onErasureTokens(tokens, tokenValid, erasedTokenCount);
            }
        };

        receiver = new UflashReceiver(activity, statusSink, logSink);
        receiver.setTokenListener(tokenListener);
        receiver.start(cameraId, Constants.uflashExposureUs, Constants.uflashIso,
                Constants.uflashFps, Constants.uflashBitMs,
                ConvCodec.RATE_SEVEN_EIGHTHS, listener);
        Utils.log("UFlash RX started on camera " + cameraId + " (OOK, "
                + Constants.uflashBitMs + "ms, "
                + (UflashConfig.useErasureMode(Constants.uflashBitMs)
                        ? "raw/erasure + transformer" : "FEC 7/8") + ")");
        return true;
    }

    /** Called by both the normal send task and the short physical-link check. */
    public static boolean sendTokens(Context context, long[] tokens) {
        if (tokens == null || tokens.length == 0) {
            Utils.log("UFlash TX: no tokens to send");
            return false;
        }
        int tokenBits = tokenBitsPerToken() * tokens.length;
        if (tokenBits > UflashConfig.PAYLOAD_BITS) {
            Utils.log("UFlash TX: " + tokenBits + " token bits do not fit the "
                    + UflashConfig.PAYLOAD_BITS + "-bit payload");
            return false;
        }

        byte[] bytes = Utils.Embedding2Bytes(tokens);
        int[] carrierBits = bytesToBits(bytes, tokenBits);
        int[] payload = Arrays.copyOf(carrierBits, UflashConfig.PAYLOAD_BITS);
        lastSentPayload = payload.clone();

        return transmitPayload(context, payload, "image tokens (" + tokens.length + ")");
    }

    /** Short non-image burst used by the {@code optical_link_check} launch extra. */
    public static boolean sendLinkCheck(Context context) {
        int[] payload = UflashPrbs.bits(UflashConfig.PAYLOAD_BITS);
        lastSentPayload = payload.clone();
        return transmitPayload(context, payload, "PRBS link check");
    }

    private static boolean transmitPayload(Context context, int[] payload, String label) {
        boolean erasureMode = UflashConfig.useErasureMode(Constants.uflashBitMs);
        final int[] frame = erasureMode
                ? UflashLink.buildErasureFrame(payload)
                : UflashLink.buildFrame(payload, ConvCodec.RATE_SEVEN_EIGHTHS);
        Utils.log("UFlash TX: " + label + " -> " + payload.length + " payload bits -> "
                + frame.length + " OOK slots (~"
                + (frame.length * Constants.uflashBitMs / 1000) + "s, "
                + (erasureMode ? "raw/erasure" : "FEC 7/8") + ")");
        OfflineLogCollector.metric("UFLASH", "TX",
                "payload_bits=" + payload.length
                        + " frame_slots=" + frame.length
                        + " slot_ms=" + Constants.uflashBitMs
                        + " mode=" + (erasureMode ? "raw_erasure" : "fec78")
                        + " label=" + label.replace(' ', '_'));

        UflashTransmitter.LogSink logSink = new UflashTransmitter.LogSink() {
            @Override
            public void log(String message) {
                Utils.log("UFlash: " + message);
            }
        };
        final UflashTransmitter tx;
        synchronized (UflashImageLink.class) {
            tx = new UflashTransmitter(context, logSink);
            transmitter = tx;
        }
        long elapsed = tx.transmit(frame, Constants.uflashBitMs, null);
        synchronized (UflashImageLink.class) {
            if (transmitter == tx) {
                transmitter = null;
            }
        }
        if (elapsed < 0L) {
            Utils.log("UFlash TX cancelled");
            OfflineLogCollector.metric("UFLASH", "TX_RESULT",
                    "success=0 cancelled=1 payload_bits=" + payload.length
                            + " frame_slots=" + frame.length);
            return false;
        }
        Utils.log("UFlash TX done in " + elapsed + "ms");
        OfflineLogCollector.metric("UFLASH", "TX_RESULT",
                "success=1 cancelled=0 payload_bits=" + payload.length
                        + " frame_slots=" + frame.length
                        + " duration_ms=" + elapsed);
        return true;
    }

    /** Turn a CRC-verified UFlash payload back into AquaScope images. */
    private static void onDecodedPayload(int[] payload) {
        if (Constants.opticalLinkCheck) {
            // The link-check transmitter sends a deterministic PRBS, so the
            // receiver can reconstruct the expected bits even when this device
            // never transmitted anything. That makes BER available in the
            // receiver's offline log as well as the sender's.
            int[] expected = lastSentPayload != null
                    ? lastSentPayload : UflashPrbs.bits(payload.length);
            String expectedSource = lastSentPayload != null ? "local_tx" : "prbs";
            int errors = 0;
            for (int i = 0; i < payload.length && i < expected.length; i++) {
                if (payload[i] != expected[i]) {
                    errors++;
                }
            }
            String ber = String.format(java.util.Locale.US, "%.3f",
                    100.0 * errors / Math.max(1, payload.length));
            Utils.log("UFlash link check decoded " + payload.length + " bits, BER="
                    + ber + "% (expected=" + expectedSource + ")");
            OfflineLogCollector.metric("UFLASH", "LINK_CHECK",
                    "payload_bits=" + payload.length
                            + " errors=" + errors
                            + " ber_pct=" + ber
                            + " expected=" + expectedSource);
            return;
        }

        int tokenBits = tokenBitsPerToken() * UflashConfig.TOKEN_COUNT;
        if (tokenBits > payload.length) {
            Utils.log("UFlash RX: payload too short for tokens");
            return;
        }
        byte[] bytes = bitsToBytes(payload, tokenBits);
        long[] tokens = Utils.Bytes2Embedding(bytes);
        boolean[] valid = new boolean[tokens.length];
        Arrays.fill(valid, true);
        Utils.log("UFlash RX: " + payload.length + " bits -> " + bytes.length
                + " bytes -> " + tokens.length + " tokens");
        OfflineLogCollector.metric("UFLASH", "RX_PAYLOAD",
                "frame_type=fec78 payload_bits=" + payload.length
                        + " token_count=" + tokens.length
                        + " erased_tokens=0 token_erasure_pct=0.00");
        MainActivity.decodeOpticalTokens(tokens, valid);
    }

    /** Short-slot RX: erased tokens go straight into the shared recovery path. */
    private static void onErasureTokens(long[] tokens, boolean[] tokenValid,
                                        int erasedTokenCount) {
        if (Constants.opticalLinkCheck) {
            Utils.log("UFlash erasure link check received " + tokens.length
                    + " tokens (" + erasedTokenCount + " erased)");
            return;
        }
        Utils.log("UFlash RX raw: " + tokens.length + " tokens, "
                + erasedTokenCount + " erased; using recovery path");
        MainActivity.decodeOpticalTokens(tokens, tokenValid);
    }

    private static int tokenBitsPerToken() {
        if ("1024".equals(Constants.codebookSize)) {
            return 10;
        }
        if ("256".equals(Constants.codebookSize)) {
            return 8;
        }
        return 12; // 4096 default
    }

    /** MSB-first, matching Utils.Embedding2Bytes. */
    private static int[] bytesToBits(byte[] bytes, int bitCount) {
        int[] out = new int[bitCount];
        for (int i = 0; i < bitCount; i++) {
            int b = bytes[i / 8] & 0xFF;
            out[i] = (b >> (7 - (i % 8))) & 1;
        }
        return out;
    }

    /** MSB-first, matching Utils.Bytes2Embedding. */
    private static byte[] bitsToBytes(int[] bits, int bitCount) {
        byte[] out = new byte[(bitCount + 7) / 8];
        for (int i = 0; i < bitCount; i++) {
            if (bits[i] != 0) {
                out[i / 8] |= (byte) (1 << (7 - (i % 8)));
            }
        }
        return out;
    }
}
