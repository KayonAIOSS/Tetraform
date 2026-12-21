package dev.tetraform.client.render;

import dev.tetraform.client.ClientLevel4;
import dev.tetraform.world.BlockShapes4;
import dev.tetraform.world.Column4;
import dev.tetraform.world.Light4;
import dev.tetraform.world.Section4;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;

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
    /** Blocks that aren't opaque but still darken the corners next to them (leaves...). */
    static final int SHADE = 4, CLASSES = 5;

    /** One 16^4 section. */
    static final class Sec {
        int version;
        /** Rows by class (SOLID, OTHER, WATER, LAVA, SHADE), each indexed (w &lt;&lt; 8) | (y &lt;&lt; 4) | z with x as the bit. */
        volatile short[][] rows;
        /** Panels by (w &lt;&lt; 4) | z. */
        final AtomicReferenceArray<long[]> panels = new AtomicReferenceArray<>(256);
        /** Block light ({@link Light4#flood}), or null if not known (any more). */
        volatile byte[] light;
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

        synchronized void drop(boolean blocks, boolean lights, int z0, int z1, int w0, int w1) {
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
            if (lights) forgetLight();
        }

        synchronized void forgetLight() {
            if (light != null && light.length > 0) BYTES.addAndGet(-light.length);
            light = null;
        }

        synchronized void storeLight(int v, byte[] l) {
            if (v != version || light != null) return;
            light = l;
            if (l.length == 0) return;
            BYTES.addAndGet(l.length);
            LIT.add(this);
            // the panels keep what they have read: the oldest can be worked out again if it is ever needed
            for (long n = LIT_COUNT.incrementAndGet(), most = PanelWarmer.limit() / 8 / l.length; n > most; n = LIT_COUNT.get()) {
                Sec old = LIT.poll();
                if (old == null) break;
                LIT_COUNT.decrementAndGet();
                if (old != this) old.forgetLight();
            }
        }

        synchronized void storeRows(int v, short[][] r) {
            if (v != version || rows != null) return;
            rows = r;
            int n = 0;
            for (short[] q : r) if (q != null) n += 8208;
            BYTES.addAndGet(n);
        }

    }

    private static final java.util.concurrent.ConcurrentLinkedQueue<Sec> LIT = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private static final AtomicLong LIT_COUNT = new AtomicLong();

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
        for (int sy = Math.max(0, sy0); sy <= Math.min(secs.length - 1, sy1); sy++) secs[sy].drop(blocks, emitters, z0, z1, w0, w1);
    }

    /** Gives back all memory (the column is gone, or the cache is over budget). Later requests build again. */
    public void free() {
        for (Sec s : secs) s.drop(true, true, 0, 15, 0, 15);
        synchronized (this) {
            version++;
            sky = null;
        }
    }

    private synchronized int version() {
        return version;
    }

    // ------------------------------------------------------------------ bit rows

    private static final short[][] NO_ROWS = new short[CLASSES][];

    /** Class bits of a block state for the rows. */
    private static int classOf(BlockState s) {
        if (s.isAir()) return 0;
        if (BlockShapes4.fullOpaque(s)) return 1 << SOLID;
        var f = s.getFluidState();
        int m = 1 << OTHER;
        if (s.getShadeBrightness(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) < 0.5f) m |= 1 << SHADE;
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
        r = sec == null || sec.isEmpty() ? NO_ROWS : sec.classify(ColumnMesh::classOf, CLASSES);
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

    /** Below this height {@link #skyLight} is 0 at entry i of the column. */
    static int darkBelow(byte[] sky, int i) {
        return (sky[SKY_SPREAD * 4096 + i] & 255) - 5;
    }

    // ------------------------------------------------------------------ block light

    private static final int[][] DARK = Light4.DARK;

    private int[][] emitters() {
        int[][] e = emit;
        if (e != null) return e;
        int v = version();
        int[][] out = Light4.emitters(col);
        synchronized (this) {
            if (v == version) emit = out;
        }
        return out;
    }

    /** Does this column hold any light source? */
    public boolean glows() {
        return emitters() != DARK;
    }

    private record World(ClientLevel4 level) implements Light4.Source {
        @Override
        public Column4 column(int cx, int cz, int cw) {
            return level.getColumn(cx, cz, cw);
        }

        @Override
        public short[] solid(Column4 c, int sy) {
            return of(c).rows(sy)[SOLID];
        }

        @Override
        public int[][] emitters(Column4 c) {
            return of(c).emitters();
        }
    }

    /** Block light of section sy, for {@link Light4#at}. */
    byte[] light(ClientLevel4 level, int sy) {
        Sec s = secs[sy];
        byte[] l = s.light;
        if (l != null) return l;
        int v = s.version();
        long t0 = dev.tetraform.client.TurnStats.ENABLED ? System.nanoTime() : 0;
        l = Light4.flood(new World(level), col.cx, sy, col.cz, col.cw);
        if (t0 != 0) dev.tetraform.client.TurnStats.light(System.nanoTime() - t0, l.length > 0);
        s.storeLight(v, l);
        return l;
    }

    /** Main thread: the most light there can be at a block, without working anything out. */
    public int knownLight(ClientLevel4 level, int x, int y, int z, int w) {
        byte[] l = secs[y >> 4].light;
        if (l != null) return Light4.at(l, x & 15, y & 15, z & 15, w & 15);
        return Light4.lit(new World(level), col.cx, y >> 4, col.cz, col.cw) ? 15 : 0;
    }

    /**
     * A column came or went that light may now go through or no longer has to go around: forgets the block light in reach
     * wherever there is any. Returns whether there was.
     */
    public boolean relight(ClientLevel4 level, int z0, int z1, int w0, int w1) {
        boolean any = false;
        World src = new World(level);
        for (int sy = 0; sy < secs.length; sy++) {
            Sec s = secs[sy];
            if (s.light == null && s.built == 0 || !Light4.lit(src, col.cx, sy, col.cz, col.cw)) continue;
            s.drop(false, true, z0, z1, w0, w1);
            any = true;
        }
        return any;
    }

    public static int skyLight(ClientLevel4 level, Column4 c, int x, int y, int z, int w) {
        return skyLight(c, of(c).sky(level), x & 15, y, z & 15, w & 15);
    }

    public static int blockLight(ClientLevel4 level, Column4 c, int x, int y, int z, int w) {
        return Light4.at(of(c).light(level, y >> 4), x & 15, y & 15, z & 15, w & 15);
    }
}
