package dev.tetraform.world;

import java.util.Arrays;

/**
 * Block light in 4D: it fades by one per block along each of the four axes and has to go around whatever is opaque.
 * <p>
 * Worked out for a whole 16^4 section at a time, brightest first: "everything at least this bright" is a set of bits,
 * and the next darker set is that one spread by one block to all eight sides, minus the walls, plus the sources of that
 * brightness. A row of blocks along x is one long, so a step costs a few operations per row however many sources there
 * are. Only what can still reach the section is looked at, so the area shrinks with every step.
 */
public final class Light4 {
    private Light4() {}

    /** The world as the flood needs it. */
    public interface Source {
        Column4 column(int cx, int cz, int cw);

        /** Opaque blocks of a section as rows ((w &lt;&lt; 8) | (y &lt;&lt; 4) | z, x as the bit), or null for none. */
        short[] solid(Column4 c, int sy);

        /** {@link #emitters} of a column. */
        int[][] emitters(Column4 c);
    }

    /** No light at all. */
    public static final byte[] NONE = new byte[0];
    public static final int[][] DARK = new int[0][];

    /** How far the brightest light reaches past its source. */
    public static final int REACH = 14;
    private static final int N = 16 + 2 * REACH, NN = N * N, LAST = N - 1, HI = REACH + 15;

    /** Light at a cell of {@link #flood}'s result. */
    public static int at(byte[] light, int lx, int ly, int lz, int lw) {
        if (light.length == 0) return 0;
        int i = lw << 12 | ly << 8 | lz << 4 | lx;
        return light[i >> 1] >> ((i & 1) << 2) & 15;
    }

    /**
     * Light sources of a column by (w &lt;&lt; 4) | z, each packed as y &lt;&lt; 8 | x &lt;&lt; 4 | light. A source with
     * sources at least as bright on all eight sides adds nothing (whatever it reaches, a neighbour reaches sooner), so
     * only the skin of a lava sea is listed.
     */
    @SuppressWarnings("deprecation")
    public static int[][] emitters(Column4 col) {
        int[][] out = null;
        int[] count = null;
        for (int sy = 0; sy < Column4.SECTIONS; sy++) {
            Section4 sec = col.section(sy);
            if (sec == null || sec.emitterCount() == 0) continue;
            int[] top = {0};
            sec.paletteAny(st -> { top[0] = Math.max(top[0], st.getLightEmission()); return false; });
            short[][] r = sec.classify(st -> st.getLightEmission() <= 0 ? 0 : st.getLightEmission() == top[0] ? 3 : 1, 2);
            short[] any = r[0], max = r[1];
            if (any == null) continue;
            if (out == null) { out = new int[256][]; count = new int[256]; }
            for (int i = 0; i < 4096; i++) {
                int bits = any[i] & 0xFFFF;
                if (bits == 0) continue;
                int z = i & 15, y = i >> 4 & 15, w = i >> 8;
                if (max != null && max[i] != 0 && z > 0 && z < 15 && y > 0 && y < 15 && w > 0 && w < 15) {
                    int m = max[i] & 0xFFFF;
                    bits &= ~(m & m << 1 & m >> 1 & max[i - 1] & max[i + 1] & max[i - 16] & max[i + 16] & max[i - 256] & max[i + 256]);
                }
                int zw = w << 4 | z;
                for (; bits != 0; bits &= bits - 1) {
                    int x = Integer.numberOfTrailingZeros(bits);
                    int l = Math.min(15, sec.get(i << 4 | x).getLightEmission());
                    int[] a = out[zw];
                    if (a == null) a = out[zw] = new int[4];
                    else if (count[zw] == a.length) a = out[zw] = Arrays.copyOf(a, a.length * 2);
                    a[count[zw]++] = (sy * 16 + y) << 8 | x << 4 | l;
                }
            }
        }
        if (out == null) return DARK;
        for (int i = 0; i < 256; i++) if (out[i] != null) out[i] = Arrays.copyOf(out[i], count[i]);
        return out;
    }

    /** Is there any light source in the 81 sections around this one (as far as light can come from)? */
    public static boolean lit(Source src, int cx, int sy, int cz, int cw) {
        for (int i = 0; i < 27; i++) {
            Column4 c = src.column(cx + i % 3 - 1, cz + i / 3 % 3 - 1, cw + i / 9 - 1);
            if (c == null) continue;
            for (int y = Math.max(0, sy - 1); y <= Math.min(Column4.SECTIONS - 1, sy + 1); y++) {
                Section4 s = c.section(y);
                if (s != null && s.emitterCount() > 0) return true;
            }
        }
        return false;
    }

    private static final class Work {
        final long[] solid = new long[N * NN];
        long[] cur = new long[N * NN], next = new long[N * NN];
        /** Sources by brightness, each row &lt;&lt; 6 | x. */
        final int[][] seeds = new int[16][64];
        final int[] count = new int[16];
        final short[] seen = new short[4096];
    }

    private static final ThreadLocal<Work> WORK = ThreadLocal.withInitial(Work::new);

    /** How far coordinate i of the area lies outside the section. */
    private static int out(int i) {
        return i < REACH ? REACH - i : i > HI ? i - HI : 0;
    }

    /** Light in section sy of column (cx, cz, cw): 4 bits per block, or {@link #NONE}. */
    public static byte[] flood(Source src, int cx, int sy, int cz, int cw) {
        if (!lit(src, cx, sy, cz, cw)) return NONE;
        Work t = WORK.get();
        Arrays.fill(t.count, 0);
        int bx = cx * 16 - REACH, by = sy * 16 - REACH, bz = cz * 16 - REACH, bw = cw * 16 - REACH;
        // sources close enough to matter, and the box around them
        int y0 = N, y1 = -1, z0 = N, z1 = -1, w0 = N, w1 = -1, top = 0;
        for (int i = 0; i < 27; i++) {
            int dx = i % 3 - 1, dz = i / 3 % 3 - 1, dw = i / 9 - 1;
            Column4 c = src.column(cx + dx, cz + dz, cw + dw);
            if (c == null) continue;
            int[][] em = src.emitters(c);
            if (em == DARK) continue;
            for (int zw = 0; zw < 256; zw++) {
                int[] list = em[zw];
                if (list == null) continue;
                int z = REACH + dz * 16 + (zw & 15), w = REACH + dw * 16 + (zw >> 4);
                if (z < 0 || z > LAST || w < 0 || w > LAST) continue;
                int far = out(z) + out(w);
                for (int e : list) {
                    int y = (e >> 8) - by, x = REACH + dx * 16 + (e >> 4 & 15), l = e & 15;
                    if (y < 0 || y > LAST || x < 0 || x > LAST || l - far - out(y) - out(x) <= 0) continue;
                    int n = t.count[l]++;
                    if (n == t.seeds[l].length) t.seeds[l] = Arrays.copyOf(t.seeds[l], n * 2);
                    t.seeds[l][n] = ((w * N + z) * N + y) << 6 | x;
                    top = Math.max(top, l);
                    y0 = Math.min(y0, y); y1 = Math.max(y1, y);
                    z0 = Math.min(z0, z); z1 = Math.max(z1, z);
                    w0 = Math.min(w0, w); w1 = Math.max(w1, w);
                }
            }
        }
        if (top == 0) return NONE;
        // the walls, as far as any of the light can get
        int g = top - 1;
        int by0 = Math.max(0, y0 - g), by1 = Math.min(LAST, y1 + g), bz0 = Math.max(0, z0 - g), bz1 = Math.min(LAST, z1 + g);
        int bw0 = Math.max(0, w0 - g), bw1 = Math.min(LAST, w1 + g);
        short[][][] rows = new short[3][3][];
        for (int w = Math.max(0, bw0 - 1); w <= Math.min(LAST, bw1 + 1); w++) for (int z = Math.max(0, bz0 - 1); z <= Math.min(LAST, bz1 + 1); z++) {
            int at = (w * N + z) * N, from = at + Math.max(0, by0 - 1), to = at + Math.min(LAST, by1 + 1) + 1;
            Arrays.fill(t.cur, from, to, 0L);
            Arrays.fill(t.next, from, to, 0L);
        }
        for (int dw = bw0 + bw >> 4; dw <= bw1 + bw >> 4; dw++) for (int dz = bz0 + bz >> 4; dz <= bz1 + bz >> 4; dz++) {
            boolean[] gone = new boolean[3];
            for (int i = 0; i < 3; i++) {
                Column4 c = src.column(cx + i - 1, dz, dw);
                gone[i] = c == null;
                for (int k = 0; k < 3; k++) rows[i][k] = c == null || sy + k - 1 < 0 || sy + k - 1 >= Column4.SECTIONS ? null : src.solid(c, sy + k - 1);
            }
            for (int w = Math.max(bw0, dw * 16 - bw); w <= Math.min(bw1, dw * 16 + 15 - bw); w++) for (int z = Math.max(bz0, dz * 16 - bz); z <= Math.min(bz1, dz * 16 + 15 - bz); z++) {
                int row = (w + bw & 15) << 8 | z + bz & 15, at = (w * N + z) * N;
                for (int y = by0; y <= by1; y++) {
                    int wy = y + by;
                    if (wy < 0) {
                        t.solid[at + y] = -1L;
                        continue;
                    }
                    int k = (wy >> 4) - sy + 1, r = row | (wy & 15) << 4;
                    long a = gone[0] ? 0xFFFF : rows[0][k] == null ? 0 : rows[0][k][r] & 0xFFFF;
                    long b = gone[1] ? 0xFFFF : rows[1][k] == null ? 0 : rows[1][k][r] & 0xFFFF;
                    long c = gone[2] ? 0xFFFF : rows[2][k] == null ? 0 : rows[2][k][r] & 0xFFFF;
                    t.solid[at + y] = a >>> 16 - REACH | b << REACH | c << REACH + 16;
                }
            }
        }
        Arrays.fill(t.seen, (short) 0);
        byte[] light = null;
        // the box of what is lit so far
        y0 = z0 = w0 = N;
        y1 = z1 = w1 = -1;
        for (int l = top; l > 0; l--) {
            long[] cur = t.cur, next = t.next, solid = t.solid;
            if (y1 >= 0) {
                y0 = Math.max(by0, y0 - 1); y1 = Math.min(by1, y1 + 1);
                z0 = Math.max(bz0, z0 - 1); z1 = Math.min(bz1, z1 + 1);
                w0 = Math.max(bw0, w0 - 1); w1 = Math.min(bw1, w1 + 1);
                int left = l - 1; // further out than this, light of this brightness can't reach the section
                for (int w = w0; w <= w1; w++) {
                    int a = left - out(w);
                    if (a < 0) continue;
                    for (int z = Math.max(z0, REACH - a); z <= Math.min(z1, HI + a); z++) {
                        int b = a - out(z), at = (w * N + z) * N;
                        for (int i = at + Math.max(y0, REACH - b), end = at + Math.min(y1, HI + b); i <= end; i++) {
                            long c = cur[i], n = c << 1 | c >>> 1;
                            int y = i - at;
                            if (y > 0) n |= cur[i - 1];
                            if (y < LAST) n |= cur[i + 1];
                            if (z > 0) n |= cur[i - N];
                            if (z < LAST) n |= cur[i + N];
                            if (w > 0) n |= cur[i - NN];
                            if (w < LAST) n |= cur[i + NN];
                            next[i] = c | n & ~solid[i];
                        }
                    }
                }
                t.cur = next;
                t.next = cur;
                cur = next;
            }
            int[] s = t.seeds[l];
            for (int i = 0; i < t.count[l]; i++) {
                int r = s[i] >> 6, y = r % N, z = r / N % N, w = r / NN;
                cur[r] |= 1L << (s[i] & 63);
                y0 = Math.min(y0, y); y1 = Math.max(y1, y);
                z0 = Math.min(z0, z); z1 = Math.max(z1, z);
                w0 = Math.min(w0, w); w1 = Math.max(w1, w);
            }
            // blocks of the section that are this bright and no brighter
            for (int w = Math.max(w0, REACH); w <= Math.min(w1, HI); w++) for (int z = Math.max(z0, REACH); z <= Math.min(z1, HI); z++) {
                int at = (w * N + z) * N;
                for (int y = Math.max(y0, REACH); y <= Math.min(y1, HI); y++) {
                    int bits = (int) (cur[at + y] >>> REACH) & 0xFFFF;
                    if (bits == 0) continue;
                    int i = w - REACH << 8 | y - REACH << 4 | z - REACH, fresh = bits & ~t.seen[i];
                    if (fresh == 0) continue;
                    t.seen[i] |= (short) fresh;
                    if (light == null) light = new byte[32768];
                    for (; fresh != 0; fresh &= fresh - 1) {
                        int x = Integer.numberOfTrailingZeros(fresh);
                        light[i << 3 | x >> 1] |= (byte) (l << ((x & 1) << 2));
                    }
                }
            }
        }
        return light == null ? NONE : light;
    }
}
