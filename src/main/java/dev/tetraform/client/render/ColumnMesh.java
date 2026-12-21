package dev.tetraform.client.render;

import dev.tetraform.client.ClientLevel4;
import dev.tetraform.world.BlockShapes4;
import dev.tetraform.world.Column4;
import dev.tetraform.world.Section4;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Everything the client works out once per loaded 4D column and then reuses at every angle: bit rows of solid
 * blocks, the sky and block light, and the {@link Panels4 panels} (visible faces per z-w square).
 * <p>
 * Built on demand by whichever thread needs it first. Each piece has a version that the main thread bumps when
 * blocks nearby change; a result worked out from older blocks is used once and thrown away instead of stored.
 */
public final class ColumnMesh {
    /** Bytes of panels and bit rows held by all columns (see {@link PanelWarmer} for the limit). */
    public static final AtomicLong BYTES = new AtomicLong();

    /** How far sky light spreads sideways under overhangs and canopies (4D Manhattan distance). */
    public static final int SKY_SPREAD = 4;

    static final int SOLID = 0, OTHER = 1, WATER = 2, LAVA = 3;

    /** One 16^4 section. */
    static final class Sec {
        int version;
        /** Rows by class (SOLID, OTHER, WATER, LAVA), each indexed (w &lt;&lt; 8) | (y &lt;&lt; 4) | z with x as the bit. */
        volatile short[][] rows;
        /** Panels by (w &lt;&lt; 4) | z. */
        final AtomicReferenceArray<long[]> panels = new AtomicReferenceArray<>(256);
        /** Block light in the plane of each z-w square: 18 x 18 bytes, x and y from -1 to 16. */
        AtomicReferenceArray<byte[]> glow;
        /** Known to have no light source within reach. */
        volatile boolean dark;
        int bytes;
        int built;

        synchronized int version() {
            return version;
        }

        synchronized void store(int v, int zw, long[] p) {
            if (v != version) return;
            long[] old = panels.getAndSet(zw, p);
            int d = size(p) - (old == null ? 0 : size(old));
            if (old == null) built++;
            bytes += d;
            BYTES.addAndGet(d);
        }

        private static int size(long[] p) {
            return p.length == 0 ? 4 : 24 + p.length * 8;
        }

        synchronized void drop(boolean blocks, int z0, int z1, int w0, int w1) {
            version++;
            if (blocks && rows != null) {
                int n = 0;
                for (short[] r : rows) if (r != null) n += 8208;
                rows = null;
                BYTES.addAndGet(-n);
            }
            if (built > 0) for (int w = w0; w <= w1; w++) for (int z = z0; z <= z1; z++) {
                long[] old = panels.getAndSet((w << 4) | z, null);
                if (old == null) continue;
                built--;
                int d = size(old);
                bytes -= d;
                BYTES.addAndGet(-d);
            }
            glow = null;
            dark = false;
        }

        synchronized void storeRows(int v, short[][] r) {
            if (v != version || rows != null) return;
            rows = r;
            int n = 0;
            for (short[] q : r) if (q != null) n += 8208;
            BYTES.addAndGet(n);
        }

        synchronized void storeDark(int v) {
            if (v == version) dark = true;
        }

        synchronized void storeGlow(int v, int zw, byte[] g) {
            if (v != version) return;
            if (glow == null) glow = new AtomicReferenceArray<>(256);
            glow.set(zw, g);
        }
    }

    final Column4 col;
    final Sec[] secs = new Sec[Column4.SECTIONS];

    private int version;
    private volatile byte[] sky;
    private volatile byte[] opaqueTop;
    private volatile int[][] emit;

    public ColumnMesh(Column4 col) {
        this.col = col;
        for (int i = 0; i < secs.length; i++) secs[i] = new Sec();
    }

    public static ColumnMesh of(Column4 c) {
        ColumnMesh m = (ColumnMesh) c.clientData;
        if (m != null) return m;
        synchronized (c) {
            m = (ColumnMesh) c.clientData;
            if (m == null) c.clientData = m = new ColumnMesh(c);
            return m;
        }
    }

    // ------------------------------------------------------------------ invalidation (main thread)

    /**
     * Forgets everything that depended on the given part of this column. {@code blocks}: the blocks of sections
     * sy0..sy1 changed; {@code light}: heights or emitters changed too. z and w are the local ranges affected.
     */
    public void invalidate(int sy0, int sy1, int z0, int z1, int w0, int w1, boolean blocks, boolean heights, boolean emitters) {
        if (heights || emitters) synchronized (this) {
            version++;
            if (heights) sky = null;
            if (blocks && heights) opaqueTop = null;
            if (blocks && emitters) emit = null;
        }
        for (int sy = Math.max(0, sy0); sy <= Math.min(secs.length - 1, sy1); sy++) secs[sy].drop(blocks, z0, z1, w0, w1);
    }

    /** Gives back all memory (the column is gone, or the cache is over budget). Later requests build again. */
    public void free() {
        for (Sec s : secs) s.drop(true, 0, 15, 0, 15);
        synchronized (this) {
            version++;
            sky = null;
        }
    }

    private synchronized int version() {
        return version;
    }

    // ------------------------------------------------------------------ bit rows

    private static final short[][] NO_ROWS = new short[4][];

    /** Class bits of a block state for the rows. */
    private static int classOf(BlockState s) {
        if (s.isAir()) return 0;
        if (BlockShapes4.fullOpaque(s)) return 1 << SOLID;
        var f = s.getFluidState();
        int m = 1 << OTHER;
        if (!f.isEmpty()) {
            if (f.getType().isSame(Fluids.WATER)) m |= 1 << WATER;
            else if (f.getType().isSame(Fluids.LAVA)) m |= 1 << LAVA;
        }
        return m;
    }

    short[][] rows(int sy) {
        Sec s = secs[sy];
        short[][] r = s.rows;
        if (r != null) return r;
        int v = s.version();
        Section4 sec = col.section(sy);
        r = sec == null || sec.isEmpty() ? NO_ROWS : sec.classify(ColumnMesh::classOf, 4);
        s.storeRows(v, r);
        return r;
    }

    // ------------------------------------------------------------------ sky light

    /** Height (up to 255) of the topmost block that stops sky light completely; leaves, glass and water don't. */
    private byte[] opaqueTop() {
        byte[] t = opaqueTop;
        if (t != null) return t;
        int v = version();
        t = new byte[4096];
        for (int i = 0; i < 4096; i++) {
            int lx = i & 15, lz = i >> 4 & 15, lw = i >> 8;
            int h = col.height(lx, lz, lw), r = Math.max(0, h - 48);
            for (int y = h - 1, n = 0; y >= 0 && n < 48; y--, n++) {
                if (stopsSky(col.get(lx, y, lz, lw))) { r = y + 1; break; }
            }
            t[i] = (byte) Math.min(255, r);
        }
        synchronized (this) {
            if (v == version) opaqueTop = t;
        }
        return t;
    }

    public static boolean stopsSky(BlockState s) {
        return !s.isAir() && s.canOcclude() && !(s.getBlock() instanceof net.minecraft.world.level.block.LeavesBlock);
    }

    /**
     * For distance d = 0..SKY_SPREAD: the lowest {@link #opaqueTop} within d blocks (Manhattan, in x, z and w) of each
     * (x, z, w), at {@code [d * 4096 + index]}. A Manhattan ball in 3D is a one-block spread repeated d times, so
     * each layer is the smallest of the seven neighbouring entries of the one before.
     */
    byte[] sky(ClientLevel4 level) {
        byte[] s = sky;
        if (s != null) return s;
        int v = version();
        final int b = SKY_SPREAD, n = 16 + 2 * b;
        int[] cur = new int[n * n * n], next = new int[n * n * n];
        for (int dw = -1; dw <= 1; dw++) for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            Column4 c = dx == 0 && dz == 0 && dw == 0 ? col : level.getColumn(col.cx + dx, col.cz + dz, col.cw + dw);
            byte[] t = c == null ? null : of(c).opaqueTop();
            int w0 = Math.max(-b, dw * 16), w1 = Math.min(16 + b, dw * 16 + 16);
            int z0 = Math.max(-b, dz * 16), z1 = Math.min(16 + b, dz * 16 + 16);
            int x0 = Math.max(-b, dx * 16), x1 = Math.min(16 + b, dx * 16 + 16);
            for (int w = w0; w < w1; w++) for (int z = z0; z < z1; z++) for (int x = x0; x < x1; x++) {
                cur[((w + b) * n + z + b) * n + x + b] = t == null ? 0 : t[(w & 15) << 8 | (z & 15) << 4 | x & 15] & 255;
            }
        }
        s = new byte[4096 * (b + 1)];
        for (int d = 0; ; d++) {
            for (int w = 0; w < 16; w++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                s[d * 4096 + (w << 8 | z << 4 | x)] = (byte) cur[((w + b) * n + z + b) * n + x + b];
            }
            if (d == b) break;
            int m = d + 1; // the outer d + 1 cells no longer know all their neighbours
            for (int w = m; w < n - m; w++) for (int z = m; z < n - m; z++) {
                int i = (w * n + z) * n + m;
                for (int x = m; x < n - m; x++, i++) {
                    int a = Math.min(cur[i], Math.min(cur[i - 1], cur[i + 1]));
                    a = Math.min(a, Math.min(cur[i - n], cur[i + n]));
                    next[i] = Math.min(a, Math.min(cur[i - n * n], cur[i + n * n]));
                }
            }
            int[] t = cur;
            cur = next;
            next = t;
        }
        synchronized (this) {
            if (v == version) sky = s;
        }
        return s;
    }

    /**
     * 4D sky light. Full sky above the surface; under leaves it drops by about one level per leaf layer; under
     * solid cover it spreads in sideways from nearby open columns (one level per block, like vanilla), and fades
     * quickly with depth beneath that.
     */
    static int skyLight(Column4 c, byte[] sky, int lx, int y, int lz, int lw) {
        int top = c.height(lx, lz, lw);
        if (y >= top) return 15;
        int i = lw << 8 | lz << 4 | lx, best = 0;
        if (y >= (sky[i] & 255)) best = 15 - Math.min(3, (top - y + 1) / 2);
        for (int d = 1; d <= SKY_SPREAD && best < 15 - d; d++) {
            int l = 15 - d - 3 * Math.max(0, (sky[d * 4096 + i] & 255) - y);
            if (l > best) best = l;
        }
        return best;
    }

    // ------------------------------------------------------------------ block light

    private static final int[][] DARK = new int[0][];

    /**
     * Light sources by (w &lt;&lt; 4) | z, each packed as y &lt;&lt; 8 | x &lt;&lt; 4 | light. A source with sources at
     * least as bright on all eight sides adds nothing (whatever it reaches, a neighbour reaches sooner), so only the
     * skin of a lava sea is listed.
     */
    private int[][] emitters() {
        int[][] e = emit;
        if (e != null) return e;
        int v = version();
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
                    int l = sec.get(i << 4 | x).getLightEmission();
                    int[] a = out[zw];
                    if (a == null) a = out[zw] = new int[4];
                    else if (count[zw] == a.length) a = out[zw] = Arrays.copyOf(a, a.length * 2);
                    a[count[zw]++] = (sy * 16 + y) << 8 | x << 4 | l;
                }
            }
        }
        if (out == null) out = DARK;
        else for (int i = 0; i < 256; i++) if (out[i] != null) out[i] = Arrays.copyOf(out[i], count[i]);
        synchronized (this) {
            if (v == version) emit = out;
        }
        return out;
    }

    /** Does this column hold any light source? */
    public boolean glows() {
        return emitters() != DARK;
    }

    static final byte[] NO_GLOW = new byte[0];
    /** Is there any light source in the 81 sections around section sy (as far as light can come from)? */
    private boolean lit(ClientLevel4 level, int sy) {
        for (int i = 0; i < 27; i++) {
            Column4 c = i == 13 ? col : level.getColumn(col.cx + i % 3 - 1, col.cz + i / 3 % 3 - 1, col.cw + i / 9 - 1);
            if (c == null) continue;
            for (int y = Math.max(0, sy - 1); y <= Math.min(Column4.SECTIONS - 1, sy + 1); y++) {
                Section4 s = c.section(y);
                if (s != null && s.emitterCount() > 0) return true;
            }
        }
        return false;
    }

    private static final int GW = 48; // 16 blocks plus 16 either side
    private static final ThreadLocal<int[]> GLOW = ThreadLocal.withInitial(() -> new int[GW * GW]);

    /**
     * Block light over section sy of the z-w square (lz, lw), for x and y from -1 to 16 (index (y + 1) * 18 + x + 1),
     * or an empty array if it is dark. Light fades by one per block along each of the four axes, so first every
     * source is flattened onto this square's plane (losing its z and w distance), then one sweep each way along x
     * and along y spreads it: the cost doesn't depend on how many sources there are.
     */
    byte[] glow(ClientLevel4 level, int sy, int lz, int lw) {
        Sec s = secs[sy];
        if (s.dark) return NO_GLOW;
        int zw = lw << 4 | lz;
        AtomicReferenceArray<byte[]> cache = s.glow;
        byte[] g = cache == null ? null : cache.get(zw);
        if (g != null) return g;
        int v = s.version();
        if (cache == null && !lit(level, sy)) {
            s.storeDark(v);
            return NO_GLOW;
        }
        int[] f = null;
        int y0 = sy * 16 - 16;
        for (int dw = -14; dw <= 14; dw++) {
            int r = 14 - Math.abs(dw), w = lw + dw, cw = w >> 4;
            for (int cz = (lz - r) >> 4; cz <= (lz + r) >> 4; cz++) for (int cx = -1; cx <= 1; cx++) {
                Column4 c = cx == 0 && cz == 0 && cw == 0 ? col : level.getColumn(col.cx + cx, col.cz + cz, col.cw + cw);
                if (c == null) continue;
                int[][] em = of(c).emitters();
                if (em == DARK) continue;
                for (int z = Math.max(lz - r, cz * 16); z <= Math.min(lz + r, cz * 16 + 15); z++) {
                    int[] list = em[(w & 15) << 4 | z & 15];
                    if (list == null) continue;
                    int loss = Math.abs(dw) + Math.abs(z - lz);
                    for (int e : list) {
                        int y = (e >> 8) - y0, l = (e & 15) - loss;
                        if (l <= 0 || y < 0 || y >= GW) continue;
                        if (f == null) {
                            f = GLOW.get();
                            Arrays.fill(f, 0);
                        }
                        int i = y * GW + (e >> 4 & 15) + cx * 16 + 16;
                        if (l > f[i]) f[i] = l;
                    }
                }
            }
        }
        if (f == null) {
            g = NO_GLOW;
        } else {
            for (int y = 0; y < GW; y++) {
                int i = y * GW;
                for (int x = 1; x < GW; x++) f[i + x] = Math.max(f[i + x], f[i + x - 1] - 1);
                for (int x = GW - 2; x >= 0; x--) f[i + x] = Math.max(f[i + x], f[i + x + 1] - 1);
            }
            for (int i = GW; i < GW * GW; i++) f[i] = Math.max(f[i], f[i - GW] - 1);
            for (int i = GW * GW - GW - 1; i >= 0; i--) f[i] = Math.max(f[i], f[i + GW] - 1);
            g = new byte[18 * 18];
            boolean lit = false;
            for (int y = 0; y < 18; y++) for (int x = 0; x < 18; x++) {
                g[y * 18 + x] = (byte) Math.max(0, f[(y + 15) * GW + x + 15]);
                lit |= g[y * 18 + x] > 0;
            }
            if (!lit) g = NO_GLOW;
        }
        s.storeGlow(v, zw, g);
        return g;
    }

    public static int skyLight(ClientLevel4 level, Column4 c, int x, int y, int z, int w) {
        return skyLight(c, of(c).sky(level), x & 15, y, z & 15, w & 15);
    }

    public static int blockLight(ClientLevel4 level, Column4 c, int x, int y, int z, int w) {
        byte[] g = of(c).glow(level, y >> 4, z & 15, w & 15);
        return g.length == 0 ? 0 : g[((y & 15) + 1) * 18 + (x & 15) + 1];
    }
}
