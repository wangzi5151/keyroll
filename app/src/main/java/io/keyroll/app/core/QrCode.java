package io.keyroll.app.core;

/**
 * Minimal but spec-correct QR encoder (byte mode, EC level M, versions 1..10).
 * Pipeline: bitstream -> Reed-Solomon blocks -> interleave -> matrix -> mask -> format info.
 */
public final class QrCode {

    private static final int LEVEL_M_BITS = 0x00;   // EC level bits for level M

    private static final int[] DATA_CODEWORDS = {16, 28, 44, 64, 86, 108, 124, 154, 182, 216};
    // {ecPerBlock, count, dataPerBlock, (count, dataPerBlock)*}
    private static final int[][] EC_BLOCKS = {
            {10, 1, 16}, {16, 1, 28}, {26, 1, 44}, {18, 2, 32}, {24, 2, 43},
            {16, 4, 27}, {18, 4, 31}, {22, 2, 38, 2, 39}, {22, 3, 36, 2, 37},
            {26, 4, 43, 1, 44},
    };
    private static final int[][] ALIGN = {
            {}, {6, 18}, {6, 22}, {6, 26}, {6, 30}, {6, 34}, {6, 22, 38}, {6, 24, 42},
            {6, 26, 46}, {6, 28, 50},
    };

    public final int version;
    public final int size;
    public final boolean[][] modules;
    public static byte[] DEBUG_CW;
    public static boolean[][] DEBUG_FN;
    public static int[][] DEBUG_IDX;
    private final boolean[][] fn;

    private QrCode(int version) {
        this.version = version;
        this.size = 17 + 4 * version;
        this.modules = new boolean[size][size];
        this.fn = new boolean[size][size];
    }

    public static QrCode encode(String text) {
        byte[] data = Kdf.utf8(text);
        int version = -1;
        for (int v = 1; v <= 10; v++) {
            int capacityBits = DATA_CODEWORDS[v - 1] * 8;
            int need = 4 + (v < 10 ? 8 : 16) + data.length * 8;
            if (need <= capacityBits) {
                version = v;
                break;
            }
        }
        if (version < 0) throw new IllegalArgumentException("payload too long for QR v1..10/M");

        QrCode q = new QrCode(version);
        q.paintFunctionPatterns();
        q.paintFormat(0);          // reserve with a placeholder so data skips it

        // ---------- bitstream ----------
        Bits bb = new Bits();
        bb.put(0b0100, 4);
        bb.put(data.length, version < 10 ? 8 : 16);
        for (byte b : data) bb.put(b & 0xFF, 8);
        int capacityBits = DATA_CODEWORDS[version - 1] * 8;
        bb.put(0, Math.min(4, capacityBits - bb.len));
        while (bb.len % 8 != 0) bb.put(0, 1);
        int pad = 0xEC;
        while (bb.len < capacityBits) {
            bb.put(pad, 8);
            pad = pad == 0xEC ? 0x11 : 0xEC;
        }
        byte[] codewords = bb.bytes();

        // ---------- ECC blocks ----------
        int[] spec = EC_BLOCKS[version - 1];
        int ecPerBlock = spec[0];
        int groups = (spec.length - 1) / 2;
        int[] gCount = new int[groups], gData = new int[groups];
        int blockCount = 0;
        for (int i = 0; i < groups; i++) {
            gCount[i] = spec[1 + 2 * i];
            gData[i] = spec[2 + 2 * i];
            blockCount += gCount[i];
        }
        byte[][] dBlocks = new byte[blockCount][];
        byte[][] eBlocks = new byte[blockCount][];
        byte[] divisor = rsDivisor(ecPerBlock);
        int p = 0, k = 0;
        for (int g = 0; g < groups; g++) {
            for (int c = 0; c < gCount[g]; c++) {
                dBlocks[k] = java.util.Arrays.copyOfRange(codewords, p, p + gData[g]);
                p += gData[g];
                eBlocks[k] = rsRemainder(dBlocks[k], divisor);
                k++;
            }
        }

        // ---------- interleave ----------
        Bits fin = new Bits();
        int maxData = 0;
        for (byte[] b : dBlocks) maxData = Math.max(maxData, b.length);
        for (int i = 0; i < maxData; i++)
            for (byte[] b : dBlocks) if (i < b.length) fin.put(b[i] & 0xFF, 8);
        for (int i = 0; i < ecPerBlock; i++)
            for (byte[] b : eBlocks) fin.put(b[i] & 0xFF, 8);
        byte[] all = fin.bytes();
        DEBUG_CW = all;

        // ---------- mask selection ----------
        int bestMask = 0, bestScore = Integer.MAX_VALUE;
        boolean[][] best = null;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] m = q.buildMatrix(all, mask);
            q.paintFormatOn(m, mask);
            int s = q.penalty(m);
            if (s < bestScore) {
                bestScore = s;
                bestMask = mask;
                best = m;
            }
        }
        for (int y = 0; y < q.size; y++) System.arraycopy(best[y], 0, q.modules[y], 0, q.size);
        q.paintFormat(bestMask);
        DEBUG_FN = q.fn;
        DEBUG_IDX = q.dbgIdx;
        return q;
    }

    // ------------------------------------------------------------ function patterns

    private void set(int x, int y, boolean dark) {
        if (x < 0 || y < 0 || x >= size || y >= size) return;
        modules[y][x] = dark;
        fn[y][x] = true;
    }

    private void paintFunctionPatterns() {
        // timing patterns
        for (int i = 0; i < size; i++) {
            set(6, i, i % 2 == 0);
            set(i, 6, i % 2 == 0);
        }
        // finders (with separators)
        int[][] centers = {{3, 3}, {size - 4, 3}, {3, size - 4}};
        for (int[] c : centers) {
            for (int dy = -4; dy <= 4; dy++) {
                for (int dx = -4; dx <= 4; dx++) {
                    int dist = Math.max(Math.abs(dx), Math.abs(dy));
                    int x = c[0] + dx, y = c[1] + dy;
                    if (x < 0 || y < 0 || x >= size || y >= size) continue;
                    set(x, y, dist != 2 && dist != 4);
                }
            }
        }
        // alignment patterns
        int[] centersA = ALIGN[version - 1];
        int n = centersA.length;
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                boolean skip = (i == 0 && j == 0) || (i == 0 && j == n - 1) || (i == n - 1 && j == 0);
                if (skip) continue;
                for (int dy = -2; dy <= 2; dy++)
                    for (int dx = -2; dx <= 2; dx++)
                        set(centersA[i] + dx, centersA[j] + dy,
                                Math.max(Math.abs(dx), Math.abs(dy)) != 1);
            }
        }
        // version info for v >= 7
        if (version >= 7) {
            int rem = version;
            for (int i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
            int bits = version << 12 | (rem & 0xFFF);
            for (int i = 0; i < 18; i++) {
                boolean bit = ((bits >>> i) & 1) != 0;
                int a = size - 11 + i % 3, b = i / 3;
                set(a, b, bit);
                set(b, a, bit);
            }
        }
        // dark module
        set(8, size - 8, true);
        // reserve format-info areas so data placement skips them
        for (int i = 0; i <= 5; i++) set(8, i, false);
        set(8, 7, false);
        set(8, 8, false);
        set(7, 8, false);
        for (int i = 9; i < 15; i++) set(14 - i, 8, false);
        for (int i = 0; i < 8; i++) set(size - 1 - i, 8, false);
        for (int i = 8; i < 15; i++) set(8, size - 15 + i, false);
    }

    private int formatBits(int mask) {
        int data = (LEVEL_M_BITS << 3) | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        return ((data << 10) | (rem & 0x3FF)) ^ 0x5412;
    }

    private void paintFormatOn(boolean[][] m, int mask) {
        int bits = formatBits(mask);
        for (int i = 0; i <= 5; i++) m[i][8] = bit(bits, i);
        m[7][8] = bit(bits, 6);
        m[8][8] = bit(bits, 7);
        m[8][7] = bit(bits, 8);
        for (int i = 9; i < 15; i++) m[8][14 - i] = bit(bits, i);
        for (int i = 0; i < 8; i++) m[8][size - 1 - i] = bit(bits, i);
        for (int i = 8; i < 15; i++) m[size - 15 + i][8] = bit(bits, i);
        m[size - 8][8] = true;
    }

    private void paintFormat(int mask) {
        paintFormatOn(modules, mask);
    }

    private static boolean bit(int v, int i) {
        return ((v >>> i) & 1) != 0;
    }

    // ------------------------------------------------------------ data placement

    private int[][] dbgIdx;

    private boolean[][] buildMatrix(byte[] data, int mask) {
        dbgIdx = new int[size][size];
        boolean[][] m = new boolean[size][size];
        for (int y = 0; y < size; y++) System.arraycopy(modules[y], 0, m[y], 0, size);

        int bitIdx = 0;
        int totalBits = data.length * 8;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = ((right + 1) & 2) == 0;
                    int y = upward ? size - 1 - vert : vert;
                    if (fn[y][x]) continue;
                    boolean dark = false;
                    dbgIdx[y][x] = bitIdx;
                    if (bitIdx < totalBits) {
                        dark = ((data[bitIdx >> 3] >>> (7 - (bitIdx & 7))) & 1) != 0;
                    }
                    bitIdx++;
                    m[y][x] = dark ^ maskApplies(mask, x, y);
                }
            }
        }
        return m;
    }

    private static boolean maskApplies(int mask, int x, int y) {
        switch (mask) {
            case 0: return (x + y) % 2 == 0;
            case 1: return y % 2 == 0;
            case 2: return x % 3 == 0;
            case 3: return (x + y) % 3 == 0;
            case 4: return (x / 3 + y / 2) % 2 == 0;
            case 5: return x * y % 2 + x * y % 3 == 0;
            case 6: return (x * y % 2 + x * y % 3) % 2 == 0;
            case 7: return ((x + y) % 2 + x * y % 3) % 2 == 0;
            default: return false;
        }
    }

    // ------------------------------------------------------------ penalty

    private int penalty(boolean[][] m) {
        int score = 0;
        for (int y = 0; y < size; y++) {
            int run = 1;
            for (int x = 1; x < size; x++) {
                if (m[y][x] == m[y][x - 1]) run++;
                else {
                    if (run >= 5) score += 3 + (run - 5);
                    run = 1;
                }
            }
            if (run >= 5) score += 3 + (run - 5);
        }
        for (int x = 0; x < size; x++) {
            int run = 1;
            for (int y = 1; y < size; y++) {
                if (m[y][x] == m[y - 1][x]) run++;
                else {
                    if (run >= 5) score += 3 + (run - 5);
                    run = 1;
                }
            }
            if (run >= 5) score += 3 + (run - 5);
        }
        for (int y = 0; y < size - 1; y++)
            for (int x = 0; x < size - 1; x++) {
                boolean c = m[y][x];
                if (c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1]) score += 3;
            }
        for (int y = 0; y < size; y++)
            for (int x = 0; x < size - 10; x++)
                if (findPattern(m, x, y, true)) score += 40;
        for (int x = 0; x < size; x++)
            for (int y = 0; y < size - 10; y++)
                if (findPattern(m, x, y, false)) score += 40;
        int dark = 0;
        for (boolean[] row : m) for (boolean b : row) if (b) dark++;
        int pct = dark * 100 / (size * size);
        score += Math.abs(pct - 50) / 5 * 10;
        return score;
    }

    private boolean findPattern(boolean[][] m, int x, int y, boolean horizontal) {
        int[] want = {1, 0, 1, 1, 1, 0, 1};
        for (int i = 0; i < 7; i++) {
            boolean b = horizontal ? m[y][x + i] : m[y + i][x];
            if (b != (want[i] == 1)) return false;
        }
        boolean before = true, after = true;
        for (int i = 1; i <= 4; i++) {
            int xx = horizontal ? x - i : x, yy = horizontal ? y : y - i;
            if (xx < 0 || yy < 0) break;
            if (m[yy][xx]) before = false;
        }
        for (int i = 1; i <= 4; i++) {
            int xx = horizontal ? x + 6 + i : x, yy = horizontal ? y : y + 6 + i;
            if (xx >= size || yy >= size) break;
            if (m[yy][xx]) after = false;
        }
        return before || after;
    }

    // ------------------------------------------------------------ reed-solomon

    private static final int[] GF_EXP = new int[512];
    private static final int[] GF_LOG = new int[256];

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            GF_EXP[i] = x;
            GF_LOG[x] = i;
            x <<= 1;
            if (x >= 256) x ^= 0x11D;
        }
        for (int i = 255; i < 512; i++) GF_EXP[i] = GF_EXP[i - 255];
    }

    private static int mul(int a, int b) {
        if (a == 0 || b == 0) return 0;
        return GF_EXP[GF_LOG[a] + GF_LOG[b]];
    }

    private static byte[] rsDivisor(int degree) {
        byte[] result = new byte[degree];
        result[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < result.length; j++) {
                result[j] = (byte) mul(result[j] & 0xFF, root);
                if (j + 1 < result.length) result[j] ^= result[j + 1];
            }
            root = mul(root, 0x02);
        }
        return result;
    }

    private static byte[] rsRemainder(byte[] data, byte[] divisor) {
        byte[] result = new byte[divisor.length];
        for (byte b : data) {
            int factor = (b ^ result[0]) & 0xFF;
            System.arraycopy(result, 1, result, 0, result.length - 1);
            result[result.length - 1] = 0;
            for (int i = 0; i < result.length; i++)
                result[i] ^= (byte) mul(divisor[i] & 0xFF, factor);
        }
        return result;
    }

    // ------------------------------------------------------------ bit buffer

    private static final class Bits {
        byte[] buf = new byte[512];
        int len;

        void put(int value, int bits) {
            for (int i = bits - 1; i >= 0; i--) {
                if ((len >> 3) >= buf.length) buf = java.util.Arrays.copyOf(buf, buf.length * 2);
                if (((value >>> i) & 1) != 0) buf[len >> 3] |= (byte) (0x80 >>> (len & 7));
                len++;
            }
        }

        byte[] bytes() {
            byte[] out = new byte[(len + 7) / 8];
            System.arraycopy(buf, 0, out, 0, out.length);
            return out;
        }
    }
}
