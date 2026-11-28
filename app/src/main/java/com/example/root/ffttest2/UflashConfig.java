package com.example.root.ffttest2;

/**
 * Constants for the U-Flash style optical transport.
 *
 * These values use the same OOK/FEC chain as the UFlash modem but carry the
 * AquaScope embedding directly: 64 tokens x 12 bits = 768 payload bits. With
 * the 4/7 punctured convolutional code this is 1172 on-air slots, i.e. ~41 s
 * at 35 ms/slot instead of the earlier 980-bit/1477-slot frame.
 */
public final class UflashConfig {
    private UflashConfig() {}

    /** On-air payload length: the full 4096-codebook image embedding. */
    public static final int PAYLOAD_BITS = 768;

    /** Baseline OOK slot duration at 30 fps rolling shutter. */
    public static final long BIT_PERIOD_MS = 35L;

    /** Camera2 manual settings used by the successful receiver run. */
    public static final long EXPOSURE_US = 300L;
    public static final int ISO = 100;
    public static final int FPS = 30;

    /** Number of VQGAN tokens in an AquaScope embedding. */
    public static final int TOKEN_COUNT = 64;

    /** Full frame length for the 768-bit / 7/8-FEC OOK frame. */
    public static final int FRAME_SLOTS_7_8 = 1172;

    /**
     * Copies of every payload bit in the short-slot frame. At 17 ms a 30 fps
     * camera misses about half of all slots; five separated copies make a bit
     * observation almost certain (~96%), so roughly 39 of 64 tokens arrive
     * complete and the transformer repairs the rest. Fewer copies leave too
     * few complete tokens: with one copy every token has unobserved bits.
     */
    public static final int ERASURE_REPEATS = 5;

    /**
     * Full frame length for the unfec-coded erasure frame used below 35 ms:
     * 16-slot preamble, 8-slot START, 768 x 5 repeated payload slots, 8-slot STOP.
     */
    public static final int FRAME_SLOTS_ERASURE =
            16 + 8 + PAYLOAD_BITS * ERASURE_REPEATS + 8;

    /**
     * A 30 fps rolling shutter can only sample roughly half the slots at 17 ms.
     * FEC 7/8 cannot repair that many erasures, so short slots switch to the
     * repeated raw frame and hand erased tokens to the recovery transformer.
     */
    public static boolean useErasureMode(long bitPeriodMs) {
        return bitPeriodMs < BIT_PERIOD_MS;
    }
}
