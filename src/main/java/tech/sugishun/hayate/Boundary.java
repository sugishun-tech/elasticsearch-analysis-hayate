package tech.sugishun.hayate;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Hayate HPLEX002 classifier. Offsets match precision/internal.h.
 * The immutable model and derived tables can be shared by all tokenizers.
 */
final class Boundary {
    private static final int BMP = 1 << 16;
    private static final int TYPES = 1 << 18;
    private static final int BI = 1 << 14;
    private static final int TRI = BI + (1 << 17);
    private static final int WORD = (TRI + (1 << 17)) * 8;
    private static final int PAIR = WORD + 3 * (256 + 32 + 9);
    private static final int CONTEXT = PAIR + 3 * (65536 + 1024 + 81);
    private static final int LENGTH = CONTEXT + 3 * 9 * 64;
    private static final int NEIGHBOR = LENGTH + 729;
    private static final int LEXICAL = NEIGHBOR + 3 * 512;
    private static final int FEATURES = LEXICAL + (1 << 17);
    private static final int HEADER = 16 + TYPES * 2 + FEATURES + (4 - FEATURES % 4) + 8 + BMP * 4;
    private static final int BASE_MASK = 0x00ff_ffff;
    private static final int MULT = 0x9e37_79b1;

    final boolean shortUnits;
    private final short[] types = new short[TYPES];
    private final byte[] weights = new byte[FEATURES];
    private final int[] roots = new int[BMP];
    private final long[] edges;
    private final byte[] kinds = new byte[BMP + 1];
    private final short[] lengths = new short[512 * 64];
    private final long[] pairs = new long[3 * 65536];

    Boundary(byte[] model) {
        ByteBuffer in = ByteBuffer.wrap(model).order(ByteOrder.LITTLE_ENDIAN);
        if (model.length < HEADER || !new String(model, 0, 8, StandardCharsets.US_ASCII).equals("HPLEX002")
                || in.getInt(8) != 7 || (in.getInt(12) & ~1) != 0) {
            throw new IllegalArgumentException("Invalid Hayate boundary model header");
        }
        shortUnits = in.getInt(12) == 1;
        in.position(16);
        for (int i = 0; i < TYPES; i++) types[i] = in.getShort();
        in.get(weights);
        in.position(in.position() + 4 - FEATURES % 4);
        int states = in.getInt();
        int slots = in.getInt();
        if (states != 0 || slots < BMP || slots > (1 << 27) || HEADER + slots * 8 != model.length) {
            throw new IllegalArgumentException("Invalid Hayate boundary dictionary size");
        }
        for (int i = 0; i < BMP; i++) {
            roots[i] = in.getInt();
            checkState(roots[i], slots);
            kinds[i + 1] = (byte) kind(i); // zero is reserved for out-of-window padding
        }
        edges = new long[slots];
        for (int i = 0; i < slots; i++) {
            edges[i] = in.getLong();
            checkState((int) (edges[i] >>> 32), slots);
        }
        prepareTables();
    }

    private static void checkState(int state, int slots) {
        if ((state & BASE_MASK) > slots - BMP || (state >>> 24) >= 32) {
            throw new IllegalArgumentException("Invalid Hayate boundary dictionary state");
        }
    }

    private static int kind(int ch) {
        if ((ch >= 0x4e00 && ch <= 0x9fff) || ch == 0x3005) return 1;
        if (ch >= 0x3041 && ch <= 0x309f) return 2;
        if ((ch >= 0x30a1 && ch <= 0x30ff && ch != 0x30fb) || (ch >= 0xff66 && ch <= 0xff9f)) return 3;
        if (ch >= 0xff01 && ch <= 0xff5e) ch -= 0xfee0;
        if (ch >= '0' && ch <= '9') return 4;
        if ((ch | 32) >= 'a' && (ch | 32) <= 'z') return 5;
        if (ch < 128 || (ch >= 0x3000 && ch <= 0x3040) || ch == 0x30fb) return 6;
        return 7;
    }

    private void prepareTables() {
        byte[] q = weights;
        for (int i = 0; i < 3; i++) {
            int f = WORD + i * (256 + 32 + 9);
            int g = PAIR + i * (65536 + 1024 + 81);
            int ext = NEIGHBOR + i * 512;
            for (int a = 0; a < 256; a++) {
                int base = q[f + a] + q[f + 256 + (a & 31)] + q[f + 288 + (a >>> 5)];
                // Bias three signed scores so summing three entries cannot carry between 16-bit lanes.
                long sides = ((128L + q[ext + a]) << 16) | ((128L + q[ext + 256 + a]) << 32);
                for (int b = 0; b < 256; b++) {
                    int local = base + q[g + a * 256 + b] + q[g + 65536 + (a & 31) * 32 + (b & 31)]
                            + q[g + 66560 + (a >>> 5) * 9 + (b >>> 5)];
                    pairs[i * 65536 + a * 256 + b] = sides | (768 + local);
                }
            }
        }
        for (int i = 0; i < 512; i++) {
            int a = i >>> 6, b = (i >>> 3) & 7, c = i & 7;
            for (int k = 0; k < 64; k++) {
                lengths[i * 64 + k] = (short) (q[LENGTH + a * 81 + b * 9 + c] + q[CONTEXT + a * 64 + k]
                        + q[CONTEXT + (9 + b) * 64 + k] + q[CONTEXT + (18 + c) * 64 + k]);
            }
        }
    }

    /* Each boundary has three 8-bit marks for words starting, ending and spanning it.
       The low five bits of a mark hold the POS and the rest encode the length.
       Scan in start order so an earlier (longer) word wins ties in bucket 7. */
    private int[] match(int[] cp, int n) {
        int[] marks = new int[n + 1];
        for (int i = 0; i < n; i++) {
            int state = cp[i] < BMP ? roots[cp[i]] : 0;
            int limit = i + Math.min(n - i, 8);
            for (int j = i; state != 0; j++) {
                int pos = state >>> 24;
                if (pos != 0) {
                    int value = (Math.min(j - i + 1, 7) << 5) | pos;
                    marks[i] = (marks[i] & ~255) | value;
                    if ((marks[j + 1] & 0xff00) == 0) marks[j + 1] |= value << 8;
                    for (int k = i + 1; k <= j; k++) {
                        if ((marks[k] >>> 16) < value) marks[k] = (marks[k] & 0xffff) | (value << 16);
                    }
                }
                int base = state & BASE_MASK;
                if (base == 0 || j + 1 == limit) break;
                int ch = cp[j + 1];
                if (ch >= BMP) break;
                long edge = edges[base + ch];
                if ((int) edge != ch) break;
                state = (int) (edge >>> 32);
            }
        }
        return marks;
    }

    private long packed(int mark) {
        int a = mark & 255, b = (mark >>> 8) & 255, c = mark >>> 16;
        return pairs[a * 256 + b] + pairs[65536 + b * 256 + c] + pairs[131072 + c * 256 + a];
    }

    private static int context(int feature, int mark, int x) {
        return LEXICAL + ((((257 * feature + mark) * MULT ^ x) * MULT) >>> 15);
    }

    private int dictionary(int mark, int x, int y, int tid, long left, long here, long right) {
        int a = mark & 255, b = (mark >>> 8) & 255, c = mark >>> 16;
        int lens = ((a >>> 5) << 6) | ((b >>> 5) << 3) | (c >>> 5);
        int score = (int) ((here & 65535) + ((left >>> 16) & 65535) + (right >>> 32)) - 3 * (768 + 128 + 128);
        return score + lengths[lens * 64 + ((tid >>> 6) & 63)]
                + weights[context(0, a, x)] + weights[context(1, a, y)]
                + weights[context(2, b, x)] + weights[context(3, b, y)]
                + weights[context(4, c, x)] + weights[context(5, c, y)];
    }

    /** Signed margins and cuts AFTER each scalar. A positive margin starts a new word. */
    void predict(int[] cp, int n, byte[] cuts, int[] scores) {
        if (n == 0) return;
        if (n > 1) {
            int[] marks = match(cp, n);
            long left = packed(marks[0]), here = packed(marks[1]);
            int x = 0, y = 0, tid = 0;
            int s0 = 0, s1 = 0, s2 = 0, s3 = 0, s4 = 0;
            byte[] q = weights;
            // Roll a six-character window. Hash each n-gram once and distribute
            // its row across the current boundary and the five following ones.
            for (int j = 0; j < n + 4; j++) {
                int z = j < n ? cp[j] + 1 : 0;
                int h1 = x * MULT;
                int h2 = (h1 ^ y) * MULT;
                int h3 = (h2 ^ z) * MULT;
                int u = (h1 >>> 18) * 8, v = (BI + (h2 >>> 15)) * 8, w = (TRI + (h3 >>> 15)) * 8;
                int margin = s0 + q[u] + q[v] + q[w];
                s0 = s1 + q[u + 1] + q[v + 1] + q[w + 1];
                s1 = s2 + q[u + 2] + q[v + 2] + q[w + 2];
                s2 = s3 + q[u + 3] + q[v + 3] + q[w + 3];
                s3 = s4 + q[u + 4] + q[v + 4] + q[w + 4];
                s4 = q[u + 5] + q[v + 5] + q[w + 5];
                tid = ((tid << 3) | (x <= BMP ? kinds[x] : 7)) & (TYPES - 1);
                x = y;
                y = z;
                if (j >= 5) {
                    int i = j - 5;
                    long right = packed(marks[i + 2]);
                    margin += types[tid] + dictionary(marks[i + 1], cp[i] + 1, cp[i + 1] + 1, tid, left, here, right);
                    cuts[i] = (byte) (margin > 0 ? 1 : 0);
                    if (scores != null) scores[i] = margin;
                    left = here;
                    here = right;
                }
            }
        }
        cuts[n - 1] = 1;
        if (scores != null) scores[n - 1] = Integer.MAX_VALUE;
    }
}
