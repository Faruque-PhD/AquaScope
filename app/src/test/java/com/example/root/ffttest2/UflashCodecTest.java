package com.example.root.ffttest2;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** JVM-only checks for the ported UFlash frame/FEC chain. */
public class UflashCodecTest {

    @Test
    public void sevenEighthsFrameHasProvenLength() {
        int[] frame = UflashLink.buildFrame(
                UflashPrbs.bits(UflashConfig.PAYLOAD_BITS), ConvCodec.RATE_SEVEN_EIGHTHS);
        assertEquals(UflashConfig.FRAME_SLOTS_7_8, frame.length);
    }

    @Test
    public void embeddingFillsThe768BitPayloadExactly() {
        assertEquals(UflashConfig.TOKEN_COUNT * 12, UflashConfig.PAYLOAD_BITS);
        assertEquals(1172, UflashConfig.FRAME_SLOTS_7_8);
    }

    @Test
    public void cleanFrameRoundTrips768Bits() {
        int[] payload = UflashPrbs.bits(UflashConfig.PAYLOAD_BITS);
        int[] frame = UflashLink.buildFrame(payload, ConvCodec.RATE_SEVEN_EIGHTHS);
        UflashDecodeResult decoded = UflashLink.parseFrame(frame, ConvCodec.RATE_SEVEN_EIGHTHS);
        assertNotNull(UflashLink.lastFailure, decoded);
        assertArrayEquals(payload, decoded.payload);
    }

    @Test
    public void frameSurvivesTenPercentCameraErasures() {
        int[] payload = UflashPrbs.bits(UflashConfig.PAYLOAD_BITS);
        int[] frame = UflashLink.buildFrame(payload, ConvCodec.RATE_SEVEN_EIGHTHS);
        int convLen = new ConvCodec(ConvCodec.RATE_SEVEN_EIGHTHS)
                .encodedLength(UflashConfig.PAYLOAD_BITS);
        int[] soft = new int[frame.length];
        int convStart = UflashFrame.PREAMBLE_BITS + UflashFrame.START_BITS
                + Rll4b5b.encode(Crc16.toBits(UflashConfig.PAYLOAD_BITS)).length;
        for (int i = 0; i < frame.length; i++) {
            // Deterministic 1-in-10 empty slots in the FEC body, like a 33 ms
            // camera sampling 35 ms OOK slots. LEN/CRC stay intact so this
            // isolates the Viterbi erasure tolerance from marker ambiguity.
            boolean erased = i >= convStart && i < convStart + convLen && ((i % 10) == 3);
            soft[i] = erased ? 0 : (frame[i] == 1 ? 100 : -100);
        }
        int bodyLen = UflashFrame.LEN_BITS + convLen + UflashFrame.CRC_BITS;
        int lineLen = ((bodyLen + 3) / 4) * 5;
        int knownStart = UflashFrame.PREAMBLE_BITS;
        int knownStop = knownStart + UflashFrame.START_BITS + lineLen;

        UflashDecodeResult decoded = UflashLink.parseFrameSoft(soft,
                ConvCodec.RATE_SEVEN_EIGHTHS, UflashConfig.PAYLOAD_BITS,
                knownStart, knownStop);
        assertNotNull(UflashLink.lastFailure, decoded);
        assertArrayEquals(payload, decoded.payload);
    }

    @Test
    public void rllEncodeDecodeIsExact() {
        int[] nibbleBits = new int[768];
        Arrays.fill(nibbleBits, 0, 192, 1);
        int[] line = Rll4b5b.encode(nibbleBits);
        assertEquals(960, line.length);
        SoftResult decoded = Rll4b5b.decodeSoft(line);
        assertArrayEquals(nibbleBits, decoded.bits);
    }

    @Test
    public void shortSlotUsesRawErasureMode() {
        assertTrue(UflashConfig.useErasureMode(17));
        assertFalse(UflashConfig.useErasureMode(35));
    }

    @Test
    public void erasureFrameHasRawPayloadLength() {
        int[] frame = UflashLink.buildErasureFrame(
                UflashPrbs.bits(UflashConfig.PAYLOAD_BITS));
        assertEquals(UflashConfig.FRAME_SLOTS_ERASURE, frame.length);
        assertEquals(3872, UflashConfig.FRAME_SLOTS_ERASURE);
    }

    @Test
    public void erasureFrameMarksErasedBitsWithoutRejectingTheFrame() {
        int[] payload = UflashPrbs.bits(UflashConfig.PAYLOAD_BITS);
        int[] frame = UflashLink.buildErasureFrame(payload);
        int payloadStart = UflashFrame.PREAMBLE_BITS + UflashFrame.START_BITS;
        int[] soft = new int[frame.length];
        for (int i = 0; i < frame.length; i++) {
            soft[i] = (frame[i] == 1) ? 100 : -100;
        }
        // Erase every copy of half the bits: one surviving copy must still
        // recover the other half, matching the 17 ms camera measurements.
        for (int i = 0; i < UflashConfig.PAYLOAD_BITS; i += 2) {
            for (int r = 0; r < UflashConfig.ERASURE_REPEATS; r++) {
                soft[payloadStart + r * UflashConfig.PAYLOAD_BITS + i] = 0;
            }
        }
        UflashErasureResult result = UflashLink.parseErasureFrameSoft(
                soft, UflashConfig.PAYLOAD_BITS);
        assertNotNull(UflashLink.lastFailure, result);
        int erased = 0;
        for (int i = 0; i < result.bits.length; i++) {
            if (!result.valid[i]) {
                erased++;
            } else {
                assertEquals(payload[i], result.bits[i]);
            }
        }
        assertEquals(UflashConfig.PAYLOAD_BITS / 2, erased);
    }
}
