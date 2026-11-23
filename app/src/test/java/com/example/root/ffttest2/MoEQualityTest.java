package com.example.root.ffttest2;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * Tests for the OFDM-derived quality values that feed the MoE.
 *
 * These are the numbers that used to be discarded: the ACK/preamble SNR was
 * computed for the link adaptation and then the router saw only a boolean. The
 * mapping is intentionally simple, so it can be locked down without a device.
 */
public class MoEQualityTest {

    private static final double THRESHOLD = 13.0;

    @Test
    public void detectionThresholdMapsToFifty() {
        assertEquals(50, MoE.normaliseSnr(THRESHOLD, THRESHOLD));
    }

    @Test
    public void twiceThresholdMapsToFullScale() {
        assertEquals(100, MoE.normaliseSnr(2 * THRESHOLD, THRESHOLD));
    }

    @Test
    public void weakLinksClampAtZero() {
        assertEquals(0, MoE.normaliseSnr(0, THRESHOLD));
        assertEquals(0, MoE.normaliseSnr(-10, THRESHOLD));
    }

    @Test
    public void fullWidthAtThresholdIsSixtyFive() {
        // 70% of the score is SNR (50/100) and 30% is width (100/100).
        assertEquals(65, MoE.channelQuality(THRESHOLD, THRESHOLD, 30, 30));
    }

    @Test
    public void narrowBandIsPenalised() {
        // Full SNR but only half the band usable: 70 + 15 = 85.
        int halfBand = MoE.channelQuality(2 * THRESHOLD, THRESHOLD, 15, 30);
        int fullBand = MoE.channelQuality(2 * THRESHOLD, THRESHOLD, 30, 30);
        assertEquals(85, halfBand);
        assertEquals(100, fullBand);
        assertEquals("a narrow band must score below the same SNR across the band",
                true, halfBand < fullBand);
    }

    @Test
    public void unusableWidthStillScoresTheSnrTerm() {
        assertEquals(70, MoE.channelQuality(2 * THRESHOLD, THRESHOLD, 0, 30));
    }

    @Test
    public void unsampledNoiseIsNeutralRatherThanSilent() {
        // NoiseAnalyzer is normally off because it competes with the acoustic
        // receiver for the microphone. A default of 0 would make acoustic look
        // like a perfectly quiet channel and starve the optical expert.
        assertEquals(RouterConfig.UNSAMPLED_NOISE_PRIOR,
                ContextVector.current().noiseScore, 0.0001f);
    }
}
