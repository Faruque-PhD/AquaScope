package com.example.root.ffttest2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Java translation of the UFlash modem's pure channel codec.
 *
 * No Android APIs are used here, so the framing/FEC logic can be exercised in
 * a JVM unit test. The on-air chain is unchanged from UFlash:
 *
 *   payload -> convolutional 1/2 code + puncturing -> 4B5B RLL
 *          -> preamble/START/LEN/body/CRC/STOP -> OOK slots
 *
 * The receiver reverses it with a soft-decision Viterbi decoder.
 */
final class UflashFrame {
    static final int PREAMBLE_BITS = 16;
    static final int START_BITS = 8;
    static final int LEN_BITS = 16;
    static final int CRC_BITS = 16;
    static final int STOP_BITS = 8;

    static final int[] PREAMBLE = alternating();
    static final int[] START = filled(START_BITS, 1);
    static final int[] STOP = filled(STOP_BITS, 0);

    private UflashFrame() {}

    private static int[] alternating() {
        int[] out = new int[PREAMBLE_BITS];
        for (int i = 0; i < out.length; i++) {
            out[i] = (i % 2 == 0) ? 1 : 0;
        }
        return out;
    }

    private static int[] filled(int n, int value) {
        int[] out = new int[n];
        Arrays.fill(out, value);
        return out;
    }
}

/** 100BASE-TX style 4B5B: <= 3 zeros and <= 4 ones, so START/STOP are unique. */
final class Rll4b5b {
    private static final int[] ENC = {
            0b11110, 0b01001, 0b10100, 0b10101,
            0b01010, 0b01011, 0b01110, 0b01111,
            0b10010, 0b10011, 0b10110, 0b10111,
            0b11010, 0b11011, 0b11100, 0b11101
    };
    private static final int[] DEC = new int[32];

    static {
        Arrays.fill(DEC, -1);
        for (int n = 0; n < ENC.length; n++) {
            DEC[ENC[n]] = n;
        }
    }

    private Rll4b5b() {}

    static int[] encode(int[] bits) {
        if ((bits.length % 4) != 0) {
            throw new IllegalArgumentException("4B5B needs a multiple of 4 bits");
        }
        int[] out = new int[bits.length / 4 * 5];
        int o = 0;
        for (int i = 0; i < bits.length; i += 4) {
            int n = 0;
            for (int j = 0; j < 4; j++) {
                n = (n << 1) | (bits[i + j] & 1);
            }
            int code = ENC[n];
            for (int s = 4; s >= 0; s--) {
                out[o++] = (code >> s) & 1;
            }
        }
        return out;
    }

    /** Soft MAP decode. Positive soft = confident 1, negative = confident 0, 0 = erasure. */
    static SoftResult decodeSoft(int[] soft) {
        int[] out = new int[soft.length / 5 * 4];
        int[] softOut = new int[out.length];
        int o = 0;
        for (int i = 0; i + 5 <= soft.length; i += 5) {
            long[] costs = new long[ENC.length];
            for (int candidate = 0; candidate < ENC.length; candidate++) {
                long cost = 0L;
                for (int j = 0; j < 5; j++) {
                    int b = (ENC[candidate] >> (4 - j)) & 1;
                    int s = soft[i + j];
                    // A missing camera observation is neutral, not a weak 1.
                    if (s == 0) {
                        // neutral
                    } else if (s > 0) {
                        if (b == 0) {
                            cost += s + 1L;
                        }
                    } else {
                        if (b == 1) {
                            cost += -(long) s;
                        }
                    }
                }
                costs[candidate] = cost;
            }

            long[] cost1 = new long[4];
            long[] cost0 = new long[4];
            Arrays.fill(cost1, Long.MAX_VALUE);
            Arrays.fill(cost0, Long.MAX_VALUE);
            for (int candidate = 0; candidate < ENC.length; candidate++) {
                for (int s = 0; s < 4; s++) {
                    // The data nibble is the codeword *index*, not its low bits.
                    int b = (candidate >> (3 - s)) & 1;
                    if (b == 1) {
                        cost1[s] = Math.min(cost1[s], costs[candidate]);
                    } else {
                        cost0[s] = Math.min(cost0[s], costs[candidate]);
                    }
                }
            }
            for (int s = 0; s < 4; s++) {
                if (cost1[s] < cost0[s]) {
                    out[o] = 1;
                    softOut[o] = (int) Math.min(127L, cost0[s] - cost1[s]);
                } else if (cost0[s] < cost1[s]) {
                    out[o] = 0;
                    softOut[o] = -(int) Math.min(127L, cost1[s] - cost0[s]);
                } else {
                    out[o] = 0;
                    softOut[o] = 0;
                }
                o++;
            }
        }
        return new SoftResult(out, softOut);
    }
}

/** Output of the soft 4B5B decoder: hard bits plus Viterbi confidence per bit. */
final class SoftResult {
    final int[] bits;
    final int[] soft;

    SoftResult(int[] bits, int[] soft) {
        this.bits = bits;
        this.soft = soft;
    }
}

/** Rate-1/2 K=3 convolutional code (g1=7, g2=5) with periodic puncturing. */
final class ConvCodec {
    static final int[] RATE_HALF = {1, 1};
    static final int[] RATE_TWO_THIRDS = {1, 1, 1, 0};
    static final int[] RATE_THREE_QUARTERS = {1, 1, 0};
    static final int[] RATE_SEVEN_EIGHTHS = {1, 1, 0, 1, 1, 0, 0};

    private final int[] puncture;
    private final int kept;

    ConvCodec(int[] puncture) {
        if (puncture == null || puncture.length == 0) {
            throw new IllegalArgumentException("puncturing pattern must be non-empty");
        }
        this.puncture = puncture.clone();
        int n = 0;
        for (int p : puncture) {
            if (p != 0) {
                n++;
            }
        }
        this.kept = n;
    }

    int[] encode(int[] bits) {
        ArrayList<Integer> out = new ArrayList<Integer>();
        int s1 = 0;
        int s2 = 0;
        int pi = 0;
        for (int b0 : bits) {
            int b = b0 & 1;
            int g1 = b ^ s1 ^ s2;
            int g2 = b ^ s2;
            s2 = s1;
            s1 = b;
            if (puncture[pi % puncture.length] != 0) {
                out.add(g1);
            }
            pi++;
            if (puncture[pi % puncture.length] != 0) {
                out.add(g2);
            }
            pi++;
        }
        // Flush the encoder with two zero bits.
        for (int flush = 0; flush < 2; flush++) {
            int b = 0;
            int g1 = b ^ s1 ^ s2;
            int g2 = b ^ s2;
            s2 = s1;
            s1 = b;
            if (puncture[pi % puncture.length] != 0) {
                out.add(g1);
            }
            pi++;
            if (puncture[pi % puncture.length] != 0) {
                out.add(g2);
            }
            pi++;
        }
        int[] result = new int[out.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = out.get(i);
        }
        return result;
    }

    int encodedLength(int infoBits) {
        int expanded = (infoBits + 2) * 2;
        int base = expanded * kept / puncture.length;
        return base + ((expanded * kept) % puncture.length == 0 ? 0 : 1);
    }

    /** Soft-decision Viterbi decode; soft values are clamped to [-127, 127], 0 = erasure. */
    int[] decode(int[] soft, int infoBits) {
        int unpuncturedLen = (infoBits + 2) * 2;
        int[] expanded = new int[unpuncturedLen];
        int p = 0;
        for (int k = 0; k < unpuncturedLen; k++) {
            if (puncture[k % puncture.length] != 0) {
                expanded[k] = (p < soft.length) ? soft[p] : 0;
                p++;
            }
        }

        final int inf = 1_000_000;
        final int steps = infoBits + 2;
        int[] metrics = new int[] {inf, inf, inf, inf};
        metrics[0] = 0;
        int[][] back = new int[steps][4];
        for (int[] row : back) {
            Arrays.fill(row, -1);
        }

        for (int t = 0; t < steps; t++) {
            int[] next = new int[] {inf, inf, inf, inf};
            int[] nextBack = new int[] {-1, -1, -1, -1};
            for (int state = 0; state < 4; state++) {
                int m = metrics[state];
                if (m >= inf) {
                    continue;
                }
                int s1 = state >> 1;
                int s2 = state & 1;
                for (int b = 0; b <= 1; b++) {
                    int g1 = b ^ s1 ^ s2;
                    int g2 = b ^ s2;
                    int ns = (b << 1) | s1;
                    int idx = t * 2;
                    int bm = 0;
                    if (idx < expanded.length) {
                        bm += (g1 == 1) ? expanded[idx] : -expanded[idx];
                    }
                    if (idx + 1 < expanded.length) {
                        bm += (g2 == 1) ? expanded[idx + 1] : -expanded[idx + 1];
                    }
                    int nm = m - bm;
                    if (nm < next[ns]) {
                        next[ns] = nm;
                        nextBack[ns] = state;
                    }
                }
            }
            for (int s = 0; s < 4; s++) {
                metrics[s] = next[s];
                back[t][s] = nextBack[s];
            }
        }

        int cur = 0;
        for (int s = 1; s < 4; s++) {
            if (metrics[s] < metrics[cur]) {
                cur = s;
            }
        }
        int[] all = new int[steps];
        for (int t = steps - 1; t >= 0; t--) {
            int prev = back[t][cur];
            all[t] = cur >> 1;
            cur = (prev < 0) ? 0 : prev;
        }
        return Arrays.copyOf(all, infoBits);
    }
}

/** CRC-16/CCITT-FALSE, bit-at-a-time so it matches the Kotlin modem exactly. */
final class Crc16 {
    private static final int[] TABLE = new int[256];

    static {
        for (int i = 0; i < 256; i++) {
            int c = i << 8;
            for (int bit = 0; bit < 8; bit++) {
                c = ((c & 0x8000) != 0) ? ((c << 1) ^ 0x1021) & 0xFFFF : (c << 1) & 0xFFFF;
            }
            TABLE[i] = c;
        }
    }

    private Crc16() {}

    static int compute(int[] bits) {
        int crc = 0xFFFF;
        for (int b : bits) {
            int mix = ((crc >>> 8) ^ (b & 1)) & 0xFF;
            crc = ((crc << 8) & 0xFFFF) ^ TABLE[mix];
        }
        return crc & 0xFFFF;
    }

    static int[] toBits(int value) {
        int[] out = new int[16];
        for (int i = 0; i < 16; i++) {
            out[i] = (value >> (15 - i)) & 1;
        }
        return out;
    }

    static int fromBits(int[] bits, int offset) {
        int v = 0;
        for (int i = 0; i < 16; i++) {
            v = (v << 1) | (bits[offset + i] & 1);
        }
        return v;
    }
}

/** Result of a successful frame parse. */
final class UflashDecodeResult {
    final int[] payload;
    final int badRll;

    UflashDecodeResult(int[] payload, int badRll) {
        this.payload = payload;
        this.badRll = badRll;
    }
}

/** Frame construction and parsing, kept byte-for-byte compatible with UFlash. */
final class UflashLink {
    static String lastFailure = "";

    private UflashLink() {}

    static int[] padToMultipleOf4(int[] bits) {
        int padded = (bits.length + 3) / 4 * 4;
        int[] out = Arrays.copyOf(bits, padded);
        return out;
    }

    /** Build the full on-air OOK slot stream for one payload. */
    static int[] buildFrame(int[] payload, int[] puncturing) {
        int[] conv = new ConvCodec(puncturing).encode(payload);
        ArrayList<Integer> bodyList = new ArrayList<Integer>(16 + conv.length + 16);
        append(bodyList, Crc16.toBits(payload.length));
        append(bodyList, conv);
        append(bodyList, Crc16.toBits(Crc16.compute(conv)));

        int[] body = new int[bodyList.size()];
        for (int i = 0; i < body.length; i++) {
            body[i] = bodyList.get(i);
        }
        int[] line = Rll4b5b.encode(padToMultipleOf4(body));

        int[] frame = new int[UflashFrame.PREAMBLE_BITS + UflashFrame.START_BITS
                + line.length + UflashFrame.STOP_BITS];
        int o = 0;
        System.arraycopy(UflashFrame.PREAMBLE, 0, frame, o, UflashFrame.PREAMBLE.length);
        o += UflashFrame.PREAMBLE.length;
        System.arraycopy(UflashFrame.START, 0, frame, o, UflashFrame.START.length);
        o += UflashFrame.START.length;
        System.arraycopy(line, 0, frame, o, line.length);
        o += line.length;
        System.arraycopy(UflashFrame.STOP, 0, frame, o, UflashFrame.STOP.length);
        return frame;
    }

    /** Clean-channel parse (used by unit tests). */
    static UflashDecodeResult parseFrame(int[] raw, int[] puncturing) {
        int[] soft = new int[raw.length];
        for (int i = 0; i < raw.length; i++) {
            soft[i] = (raw[i] == 1) ? 100 : -100;
        }
        return parseFrameSoft(soft, puncturing, -1, -1, -1);
    }

    /**
     * Parse a soft bit stream. soft[i] in [-127, 127], 0 = no camera observation.
     * When the receiver has locked the preamble it supplies known START/STOP
     * indices; short slots at 30 fps otherwise break marker detection.
     */
    static UflashDecodeResult parseFrameSoft(int[] soft, int[] puncturing,
                                             int expectedBits, int knownStart, int knownStop) {
        final int hi = 40;
        final int lo = -40;

        int start = knownStart;
        if (start < 0) {
            start = -1;
            int run = 0;
            for (int i = 0; i < soft.length; i++) {
                if (soft[i] >= hi) {
                    run++;
                    if (run == UflashFrame.START_BITS) {
                        start = i - run + 1;
                        break;
                    }
                } else {
                    run = 0;
                }
            }
            if (start < 0) {
                return fail("no START");
            }
        }
        int bodyStart = start + UflashFrame.START_BITS;

        int stopRunStart = knownStop;
        if (stopRunStart < 0) {
            stopRunStart = -1;
            int run = 0;
            for (int i = bodyStart; i < soft.length; i++) {
                if (soft[i] <= lo) {
                    if (run == 0) {
                        stopRunStart = i;
                    }
                    run++;
                    if (run == UflashFrame.STOP_BITS) {
                        break;
                    }
                } else {
                    run = 0;
                }
            }
            if (stopRunStart < 0 || stopRunStart <= bodyStart) {
                return fail("no STOP");
            }
        }
        if (stopRunStart + UflashFrame.STOP_BITS > soft.length) {
            return fail("truncated STOP");
        }

        String lastDetail = "";
        for (int z = 0; z <= 3; z++) {
            int stop = stopRunStart + z;
            if (stop + UflashFrame.STOP_BITS > soft.length) {
                break;
            }
            boolean markerHasHigh = false;
            for (int i = stop; i < stop + UflashFrame.STOP_BITS; i++) {
                if (soft[i] >= hi) {
                    markerHasHigh = true;
                    break;
                }
            }
            if (markerHasHigh) {
                continue;
            }

            int[] lineSoft = Arrays.copyOfRange(soft, bodyStart, stop);
            SoftResult decoded = Rll4b5b.decodeSoft(lineSoft);
            lastDetail = "z=" + z + " badRll=0 body=" + decoded.bits.length;
            if (decoded.bits.length < 32) {
                continue;
            }
            int len = Crc16.fromBits(decoded.bits, 0);
            int infoBits = (expectedBits > 0) ? expectedBits : len;
            lastDetail += " len=" + len + " info=" + infoBits;
            if (expectedBits <= 0 && (len <= 0 || len > 4096)) {
                continue;
            }
            int convLen = new ConvCodec(puncturing).encodedLength(infoBits);
            lastDetail += " convLen=" + convLen;
            if (convLen <= 0 || decoded.bits.length < 16 + convLen + 16) {
                continue;
            }
            int gotCrc = Crc16.fromBits(decoded.bits, 16 + convLen);
            // LEN occupies the first 16 RLL-decoded bits; convolutional soft
            // values start immediately after it (the CRC comes after the body).
            int[] softConv = Arrays.copyOfRange(decoded.soft, 16, 16 + convLen);
            int[] payload = new ConvCodec(puncturing).decode(softConv, infoBits);
            int[] reencoded = new ConvCodec(puncturing).encode(payload);
            lastDetail += " crc=" + Integer.toHexString(Crc16.compute(reencoded))
                    + "/" + Integer.toHexString(gotCrc);
            if (Crc16.compute(reencoded) != gotCrc) {
                continue;
            }
            lastFailure = "";
            return new UflashDecodeResult(payload, 0);
        }
        return fail("body/LEN/CRC rejected (start=" + start
                + " stopRun=" + stopRunStart + ") " + lastDetail);
    }

    /**
     * Build the short-slot frame: preamble/START, then every payload bit
     * repeated {@link UflashConfig#ERASURE_REPEATS} times, then STOP. No FEC,
     * RLL or CRC: at 17 ms those overhead slots would be erased too, and the
     * recovery transformer needs complete tokens, not 12% FEC redundancy.
     *
     * <p>Copies are aligned by bit index and separated by one full payload,
     * so a rolling-shutter gap cannot erase every copy of the same bit.
     */
    static int[] buildErasureFrame(int[] payload) {
        int bodyBits = payload.length * UflashConfig.ERASURE_REPEATS;
        int[] frame = new int[UflashFrame.PREAMBLE_BITS + UflashFrame.START_BITS
                + bodyBits + UflashFrame.STOP_BITS];
        int o = 0;
        System.arraycopy(UflashFrame.PREAMBLE, 0, frame, o, UflashFrame.PREAMBLE.length);
        o += UflashFrame.PREAMBLE.length;
        System.arraycopy(UflashFrame.START, 0, frame, o, UflashFrame.START.length);
        o += UflashFrame.START.length;
        for (int r = 0; r < UflashConfig.ERASURE_REPEATS; r++) {
            System.arraycopy(payload, 0, frame, o + r * payload.length, payload.length);
        }
        o += bodyBits;
        System.arraycopy(UflashFrame.STOP, 0, frame, o, UflashFrame.STOP.length);
        return frame;
    }

    /** Soft magnitude below this is treated as "no reliable observation". */
    static final int ERASURE_SOFT_MIN = 30;

    /**
     * Parse an erasure frame. The returned bit array is always the full payload
     * length; {@code valid} marks which bits had at least one usable copy. The
     * highest-magnitude observation wins, so a weak boundary strip cannot
     * override a clean one.
     */
    static UflashErasureResult parseErasureFrameSoft(int[] soft, int payloadBits) {
        int bodyStart = UflashFrame.PREAMBLE_BITS + UflashFrame.START_BITS;
        int bodyBits = payloadBits * UflashConfig.ERASURE_REPEATS;
        if (soft == null || bodyStart + bodyBits > soft.length) {
            return failErasure("truncated repeated raw payload (need "
                    + (bodyStart + bodyBits) + " slots, have "
                    + (soft == null ? 0 : soft.length) + ")");
        }
        int[] bits = new int[payloadBits];
        boolean[] valid = new boolean[payloadBits];
        for (int i = 0; i < payloadBits; i++) {
            int bestMag = ERASURE_SOFT_MIN - 1;
            int bestSoft = 0;
            for (int r = 0; r < UflashConfig.ERASURE_REPEATS; r++) {
                int s = soft[bodyStart + r * payloadBits + i];
                int mag = Math.abs(s);
                if (mag > bestMag) {
                    bestMag = mag;
                    bestSoft = s;
                }
            }
            if (bestMag >= ERASURE_SOFT_MIN) {
                bits[i] = (bestSoft > 0) ? 1 : 0;
                valid[i] = true;
            }
        }
        lastFailure = "";
        return new UflashErasureResult(bits, valid);
    }

    private static UflashErasureResult failErasure(String reason) {
        lastFailure = reason;
        return null;
    }

    private static UflashDecodeResult fail(String reason) {
        lastFailure = reason;
        return null;
    }

    private static void append(ArrayList<Integer> out, int[] bits) {
        for (int b : bits) {
            out.add(b);
        }
    }
}

/** Raw-frame payload bits plus the observation mask handed to the transformer. */
final class UflashErasureResult {
    final int[] bits;
    final boolean[] valid;

    UflashErasureResult(int[] bits, boolean[] valid) {
        this.bits = bits;
        this.valid = valid;
    }
}

/** Deterministic payload used by the link check, matching UFlash's PRBS. */
final class UflashPrbs {
    private UflashPrbs() {}

    static int[] bits(int n) {
        return bits(n, 0xACE1);
    }

    static int[] bits(int n, int seed) {
        int reg = seed & 0xFFFF;
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            int bit = ((reg >>> 0) ^ (reg >>> 2) ^ (reg >>> 4) ^ (reg >>> 15)) & 1;
            out[i] = bit;
            reg = (reg >>> 1) | (bit << 15);
        }
        return out;
    }
}
