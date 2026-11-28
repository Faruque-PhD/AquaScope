package com.example.root.ffttest2;

/**
 * Constants for the U-Flash style optical transport.
 *
 * These values are deliberately fixed to the configuration that was measured
 * end-to-end in the UFlash modem repo: OOK, 35 ms per on-air slot, 7/8 FEC and
 * a 980-bit framed payload. The AquaScope embedding is padded into that wire
 * format so the proven frame length, preamble lock and CRC phase refinement
 * do not need to be re-validated.
 */
public final class UflashConfig {
    private UflashConfig() {}

    /** On-air payload length used by the UFlash frame codec. */
    public static final int PAYLOAD_BITS = 980;

    /** Proven OOK slot duration at 30 fps rolling shutter. */
    public static final long BIT_PERIOD_MS = 35L;

    /** Camera2 manual settings used by the successful receiver run. */
    public static final long EXPOSURE_US = 300L;
    public static final int ISO = 100;
    public static final int FPS = 30;

    /** Number of VQGAN tokens in an AquaScope embedding. */
    public static final int TOKEN_COUNT = 64;

    /** Full frame length for the 980-bit / 7/8-FEC OOK frame. */
    public static final int FRAME_SLOTS_7_8 = 1477;
}
