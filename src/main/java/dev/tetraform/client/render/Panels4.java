package dev.tetraform.client.render;

import dev.tetraform.client.ClientLevel4;
import dev.tetraform.math.Direction4;
import dev.tetraform.world.BlockShapes4;
import dev.tetraform.world.Column4;
import dev.tetraform.world.Level4;
import dev.tetraform.world.Section4;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.shapes.Shapes;

import java.util.Arrays;

/**
 * The angle-free half of the mesher.
 * <p>
 * A view only ever turns z into w; x and y stay put. So the 3D slice you see is a flat sheet: x and y as they are,
 * times one straight <em>line</em> through the z-w plane. A unit square of that plane, with the 16 x 16 blocks (x and
 * y) standing on it, is a <b>panel</b>. Which faces of a panel can be seen, what they look like and how bright they
 * are depends only on the world, never on the angle: turning only changes which panels the line runs through and how
 * long a piece it cuts from each. A panel is therefore worked out once and serves every angle and every depth.
 * <p>
 * Panel format: one long per visible face (or model, or three per fluid block). See the {@code *_SHIFT} constants.
 */
final class Panels4 {
    private Panels4() {}

    static final long[] EMPTY = new long[0];

    static final int KIND_FACE = 0, KIND_MODEL = 1, KIND_BOX = 2, KIND_FLUID = 3;

    // bits: x 0-3, y 4-7, direction 8-10, sky 11-14, block light 15-18, kind 19-20, state 21-40, mask 41-48,
    // fluid overlay mask 49-56, fluid underside 57
    static final int DIR_SHIFT = 8, SKY_SHIFT = 11, BLOCK_SHIFT = 15, KIND_SHIFT = 19, STATE_SHIFT = 21, MASK_SHIFT = 41, OVERLAY_SHIFT = 49, BACK_SHIFT = 57;

    private static final Direction[] TO3 = {Direction.WEST, Direction.EAST, Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.NORTH, Direction.SOUTH};

    static Direction to3(int dir4) {
        return TO3[dir4];
    }

    /** The five z-w squares a panel looks at: itself, z-1, z+1, w-1, w+1. */
    private static final int[] DZ = {0, -1, 1, 0, 0}, DW = {0, 0, 0, -1, 1};
    /** Which of those each Direction4 leads to. */
    private static final int[] SQUARE = {0, 0, 0, 0, 1, 2, 3, 4};

    private static final class Scratch {
        long[] out = new long[256];
        int n;
        ClientLevel4 level;
        int sy, x0, y0, z, w;
        /** The 27 columns around the last column built in, by [w][z][x], as of level epoch {@link #epoch}. */
        final Column4[] around = new Column4[27];
        Column4 center;
        long epoch;

        void center(ClientLevel4 l, Column4 c) {
            long e = l.epoch();
            if (c == center && l == level && e == epoch) return;
            level = l;
            center = c;
            epoch = e;
            for (int i = 0; i < 27; i++) around[i] = i == 13 ? c : l.getColumn(c.cx + i % 3 - 1, c.cz + i / 3 % 3 - 1, c.cw + i / 9 - 1);
        }
        /** Columns by [square][x column 0..2]. */
        final Column4[][] cols = new Column4[5][3];
        final byte[][][] sky = new byte[5][3][];
        final byte[][] glow = new byte[5][];
        final short[][][] rows = new short[5][][];
        final int[] rowBase = new int[5];

        void add(long l) {
            if (n == out.length) out = Arrays.copyOf(out, n * 2);
            out[n++] = l;
        }

        /** Light at x, y (section-local, -1..16) over square q: sky &lt;&lt; 4 | block. */
        int light(int q, int x, int y) {
            int ci = (x >> 4) + 1;
            Column4 c = cols[q][ci];
            if (c == null) return 15 << 4;
            byte[] g = glow[q];
            if (g == null) g = glow[q] = cols[q][1] == null ? ColumnMesh.NO_GLOW : ColumnMesh.of(cols[q][1]).glow(level, sy, (z + DZ[q]) & 15, (w + DW[q]) & 15);
            byte[] s = sky[q][ci];
            if (s == null) s = sky[q][ci] = ColumnMesh.of(c).sky(level);
            int sk = ColumnMesh.skyLight(c, s, x & 15, y0 + y, (z + DZ[q]) & 15, (w + DW[q]) & 15);
            return sk << 4 | (g.length == 0 ? 0 : g[(y + 1) * 18 + x + 1]);
        }

        /** Block at x, y (section-local, may reach one out) over square q; null if that column isn't loaded. */
        BlockState at(int q, int x, int y) {
            Column4 c = cols[q][(x >> 4) + 1];
            return c == null ? null : c.get(x & 15, y0 + y, (z + DZ[q]) & 15, (w + DW[q]) & 15);
        }

        /** Row y (-1..16) of a class over square q; an unloaded column counts as {@code missing}. */
        int row(int q, int cls, int y, int missing) {
            if (y >= 0 && y < 16) {
                short[][] r = rows[q];
                if (r == null) return missing;
                return r[cls] == null ? 0 : r[cls][rowBase[q] | y << 4] & 0xFFFF;
            }
            // only the panel's own square looks up and down
            int s2 = y < 0 ? sy - 1 : sy + 1;
            if (s2 < 0) return missing;
            if (s2 >= Column4.SECTIONS) return 0;
            short[][] r = ColumnMesh.of(cols[q][1]).rows(s2);
            return r[cls] == null ? 0 : r[cls][rowBase[q] | (y & 15) << 4] & 0xFFFF;
        }
    }

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    /** The panel over world square (z, w) in section sy of column c, from the cache or built now. */
    static long[] get(ClientLevel4 level, Column4 c, int sy, int z, int w) {
        int zw = (w & 15) << 4 | z & 15;
        ColumnMesh.Sec s = ColumnMesh.of(c).secs[sy];
        long[] p = s.panels.get(zw);
        if (p != null) return p;
        Section4 sec = c.section(sy);
        if (sec == null || sec.isEmpty()) return EMPTY;
        int v = s.version();
        p = build(level, c, sec, sy, z, w);
        s.store(v, zw, p);
        return p;
    }

    private static long[] build(ClientLevel4 level, Column4 c, Section4 sec, int sy, int z, int w) {
        short[][] own = ColumnMesh.of(c).rows(sy);
        int base = (w & 15) << 8 | z & 15;
        // nothing here at all?
        boolean any = false;
        for (int k = ColumnMesh.SOLID; k <= ColumnMesh.OTHER; k++) {
            if (own[k] == null) continue;
            for (int y = 0; y < 16 && !any; y++) any = own[k][base | y << 4] != 0;
        }
        if (!any) return EMPTY;

        Scratch t = SCRATCH.get();
        t.n = 0;
        t.center(level, c);
        t.sy = sy;
        t.x0 = c.cx << 4;
        t.y0 = sy << 4;
        t.z = z;
        t.w = w;
        for (int q = 0; q < 5; q++) {
            int cz = z + DZ[q] >> 4, cw = w + DW[q] >> 4;
            for (int i = 0; i < 3; i++) {
                t.cols[q][i] = t.around[((cw - c.cw + 1) * 3 + cz - c.cz + 1) * 3 + i];
                t.sky[q][i] = null;
            }
            t.glow[q] = null;
            t.rows[q] = t.cols[q][1] == null ? null : q == 0 ? own : ColumnMesh.of(t.cols[q][1]).rows(sy);
            t.rowBase[q] = (w + DW[q] & 15) << 8 | z + DZ[q] & 15;
        }
        short[][] west = t.cols[0][0] == null ? null : ColumnMesh.of(t.cols[0][0]).rows(sy);
        short[][] east = t.cols[0][2] == null ? null : ColumnMesh.of(t.cols[0][2]).rows(sy);

        // Whole opaque blocks: a face shows where the neighbour's bit is clear. Sixteen blocks at a time, all eight
        // neighbours are a shift or another row.
        if (own[ColumnMesh.SOLID] != null) {
            short[] solid = own[ColumnMesh.SOLID];
            int[] show = new int[8];
            for (int y = 0; y < 16; y++) {
                int r = solid[base | y << 4] & 0xFFFF;
                if (r == 0) continue;
                int wb = west == null ? 1 : west[ColumnMesh.SOLID] == null ? 0 : west[ColumnMesh.SOLID][base | y << 4] >> 15 & 1;
                int eb = east == null ? 1 : east[ColumnMesh.SOLID] == null ? 0 : east[ColumnMesh.SOLID][base | y << 4] & 1;
                show[0] = r & ~(r << 1 | wb);
                show[1] = r & ~(r >> 1 | eb << 15);
                show[2] = r & ~t.row(0, ColumnMesh.SOLID, y - 1, 0xFFFF);
                show[3] = r & ~t.row(0, ColumnMesh.SOLID, y + 1, 0xFFFF);
                int all = show[0] | show[1] | show[2] | show[3];
                for (int d = 4; d < 8; d++) all |= show[d] = r & ~t.row(d - 3, ColumnMesh.SOLID, y, 0xFFFF);
                for (; all != 0; all &= all - 1) {
                    int x = Integer.numberOfTrailingZeros(all);
                    BlockState s = sec.get(base << 4 | y << 8 | x);
                    int id = Block.getId(s);
                    Baked4 b = Baked4.get(id);
                    if (b.kind == Baked4.NONE) continue;
                    int mask = 0;
                    for (int d = 0; d < 8; d++) mask |= (show[d] >> x & 1) << d;
                    if (b.kind == Baked4.CUBE) faces(t, x, y, id, b.emission, mask);
                    else model(t, b, x, y, id, 0xFF & ~mask);
                }
            }
        }

        if (own[ColumnMesh.OTHER] != null) {
            short[] other = own[ColumnMesh.OTHER];
            for (int y = 0; y < 16; y++) {
                int r = other[base | y << 4] & 0xFFFF;
                if (r == 0) continue;
                for (int cls = ColumnMesh.WATER; cls <= ColumnMesh.LAVA; cls++) {
                    if (own[cls] == null) continue;
                    // fluid with the same fluid on all eight sides shows nothing
                    int f = own[cls][base | y << 4] & 0xFFFF;
                    if (f == 0) continue;
                    int wb = west == null ? 1 : west[cls] == null ? 0 : west[cls][base | y << 4] >> 15 & 1;
                    int eb = east == null ? 1 : east[cls] == null ? 0 : east[cls][base | y << 4] & 1;
                    int in = f & (f << 1 | wb) & (f >> 1 | eb << 15) & t.row(0, cls, y - 1, 0xFFFF) & t.row(0, cls, y + 1, 0);
                    for (int q = 1; q < 5; q++) in &= t.row(q, cls, y, 0xFFFF);
                    // plants and other things standing in the water still have their own model
                    for (int bits = f & ~in; bits != 0; bits &= bits - 1) fluid(t, Integer.numberOfTrailingZeros(bits), y);
                }
                for (; r != 0; r &= r - 1) {
                    int x = Integer.numberOfTrailingZeros(r);
                    BlockState s = sec.get(base << 4 | y << 8 | x);
                    // fluids from other mods aren't in the water and lava rows
                    if (!s.getFluidState().isEmpty() && !vanillaFluid(s)) fluid(t, x, y);
                    if (s.getBlock() instanceof LiquidBlock) continue;
                    int id = Block.getId(s);
                    Baked4 b = Baked4.get(id);
                    if (b.kind == Baked4.NONE) continue;
                    if (b.kind == Baked4.CUBE) {
                        // glass, leaves, ice: hidden against opaque blocks and against the same block
                        int mask = 0;
                        for (int d = 0; d < 8; d++) {
                            BlockState n = neighbour(t, d, x, y);
                            if (n != null && n != s && !BlockShapes4.fullOpaque(n)) mask |= 1 << d;
                        }
                        faces(t, x, y, id, b.emission, mask);
                    } else {
                        int hidden = 0;
                        for (int d = 0; d < 8; d++) {
                            BlockState n = neighbour(t, d, x, y);
                            if (n == null || BlockShapes4.fullOpaque(n)) hidden |= 1 << d;
                        }
                        if (hidden != 0xFF) model(t, b, x, y, id, hidden);
                    }
                }
            }
        }
        long[] p = t.n == 0 ? EMPTY : Arrays.copyOf(t.out, t.n);
        return p;
    }

    private static boolean vanillaFluid(BlockState s) {
        var f = s.getFluidState().getType();
        return f.isSame(net.minecraft.world.level.material.Fluids.WATER) || f.isSame(net.minecraft.world.level.material.Fluids.LAVA);
    }

    private static BlockState neighbour(Scratch t, int d, int x, int y) {
        Direction4 dir = Direction4.VALUES[d];
        return t.at(SQUARE[d], x + dir.dx, y + dir.dy);
    }

    private static void faces(Scratch t, int x, int y, int id, int emission, int mask) {
        for (; mask != 0; mask &= mask - 1) {
            int d = Integer.numberOfTrailingZeros(mask);
            Direction4 dir = Direction4.VALUES[d];
            int l = t.light(SQUARE[d], x + dir.dx, y + dir.dy);
            t.add(x | y << 4 | (long) d << DIR_SHIFT | (long) (l >> 4) << SKY_SHIFT | (long) Math.max(l & 15, emission) << BLOCK_SHIFT
                    | (long) KIND_FACE << KIND_SHIFT | (long) id << STATE_SHIFT);
        }
    }

    /** {@code hidden}: bit d set when the neighbour in Direction4 d covers that side. */
    private static void model(Scratch t, Baked4 b, int x, int y, int id, int hidden) {
        int own = t.light(0, x, y), up = t.light(0, x, y + 1);
        int sky = BlockShapes4.fullShape(b.state) ? up >> 4 : Math.max(own >> 4, up >> 4);
        t.add(x | y << 4 | (long) sky << SKY_SHIFT | (long) Math.max(own & 15, b.emission) << BLOCK_SHIFT
                | (long) (b.kind == Baked4.BOX ? KIND_BOX : KIND_MODEL) << KIND_SHIFT | (long) id << STATE_SHIFT | (long) hidden << MASK_SHIFT);
    }

    // ------------------------------------------------------------------ fluids (vanilla's FluidRenderer, with six sides)

    private static boolean same(FluidState f, BlockState n) {
        return n.getFluidState().getType().isSame(f.getType());
    }

    /** Vanilla's fluid height of a cell: 1 under more of the same fluid, 0 for open space, -1 for solid blocks. */
    @SuppressWarnings("deprecation")
    private static float height(FluidState f, BlockState n, BlockState above) {
        if (same(f, n)) return above != null && same(f, above) ? 1f : n.getFluidState().getOwnHeight();
        return n.isSolid() ? -1f : 0f;
    }

    private static float cellHeight(Scratch t, FluidState f, int q, int x, int y, float unloaded) {
        BlockState n = t.at(q, x, y);
        return n == null ? unloaded : height(f, n, t.at(q, x, y + 1));
    }

    private static float corner(float self, float a, float b, float diagonal) {
        if (a >= 1f || b >= 1f) return 1f;
        float sum = 0, weight = 0;
        if (a > 0f || b > 0f) {
            if (diagonal >= 1f) return 1f;
            if (diagonal >= 0.8f) { sum += diagonal * 10; weight += 10; } else if (diagonal >= 0) { sum += diagonal; weight++; }
        }
        for (float h : new float[]{self, a, b}) {
            if (h >= 0.8f) { sum += h * 10; weight += 10; } else if (h >= 0) { sum += h; weight++; }
        }
        return sum / weight;
    }

    private static final int[] SIDE_X = {-1, 1};

    @SuppressWarnings("deprecation")
    private static void fluid(Scratch t, int x, int y) {
        BlockState s = t.at(0, x, y);
        FluidState f = s.getFluidState();
        int mask = 0, overlay = 0;
        BlockState above = t.at(0, x, y + 1);
        float self = height(f, s, above);
        // heights at the corners: x side (0, 1) by edge of the z-w square (z-, z+, w-, w+)
        float[] h = new float[8];
        if (self >= 1f) {
            Arrays.fill(h, 1f);
        } else {
            float hx0 = cellHeight(t, f, 0, x - 1, y, self), hx1 = cellHeight(t, f, 0, x + 1, y, self);
            for (int e = 0; e < 4; e++) {
                float he = cellHeight(t, f, e + 1, x, y, self);
                for (int i = 0; i < 2; i++) {
                    h[i * 4 + e] = corner(self, i == 0 ? hx0 : hx1, he, cellHeight(t, f, e + 1, x + SIDE_X[i], y, self));
                }
            }
        }
        float low = 1f;
        for (float v : h) low = Math.min(low, v);
        for (int d = 0; d < 8; d++) {
            BlockState n = neighbour(t, d, x, y);
            if (n == null) continue;
            if (same(f, n) || n.shouldHideAdjacentFluidFace(TO3[d].getOpposite(), f)) continue;
            boolean covered = n.getFaceOcclusionShape(TO3[d].getOpposite()) == Shapes.block();
            if (d == Direction4.UP.ordinal()) {
                if (covered && low >= 1f) continue;
            } else {
                if (covered || s.getFaceOcclusionShape(TO3[d]) == Shapes.block()) continue;
                if (n.getBlock() instanceof net.minecraft.world.level.block.HalfTransparentBlock || n.getBlock() instanceof net.minecraft.world.level.block.LeavesBlock) overlay |= 1 << d;
            }
            mask |= 1 << d;
        }
        if (mask == 0) return;
        boolean back = false;
        if ((mask >> Direction4.UP.ordinal() & 1) != 0) {
            for (int q = 0; q < 5 && !back; q++) for (int dx = -1; dx <= 1 && !back; dx++) {
                BlockState n = t.at(q, x + dx, y + 1);
                back = n != null && !same(f, n) && !n.isSolidRender();
            }
        }
        int l = t.light(0, x, y), lu = t.light(0, x, y + 1), ld = t.light(0, x, y - 1);
        int sky = Math.max(l >> 4, lu >> 4), block = Math.max(s.getLightEmission(), Math.max(l & 15, lu & 15));
        int down = Math.max(l >> 4, ld >> 4) << 4 | Math.max(s.getLightEmission(), Math.max(l & 15, ld & 15));
        t.add(x | y << 4 | (long) sky << SKY_SHIFT | (long) block << BLOCK_SHIFT | (long) KIND_FLUID << KIND_SHIFT
                | (long) Block.getId(s) << STATE_SHIFT | (long) mask << MASK_SHIFT | (long) overlay << OVERLAY_SHIFT | (back ? 1L << BACK_SHIFT : 0));
        long hs = 0;
        for (int i = 0; i < 8; i++) hs |= (long) Math.round(h[i] * 255f) << i * 8;
        t.add(hs);
        t.add(flow(t, f, x, y) | (long) down << 48);
    }

    /** Vanilla's flow direction with the W neighbours added, as three 16-bit fractions (x, z, w). */
    private static long flow(Scratch t, FluidState f, int x, int y) {
        double fx = 0, fz = 0, fw = 0;
        float own = f.getOwnHeight();
        for (int d = 0; d < 8; d++) {
            Direction4 dir = Direction4.VALUES[d];
            if (dir.dy != 0) continue;
            BlockState n = neighbour(t, d, x, y);
            if (n == null) continue;
            FluidState nf = n.getFluidState();
            if (!nf.isEmpty() && !nf.getType().isSame(f.getType())) continue;
            float nh = nf.getOwnHeight(), dist = 0;
            if (nh == 0f) {
                if (!n.is(net.minecraft.tags.BlockTags.BLOCKS_FLUID_FLOW)) {
                    BlockState b = t.at(SQUARE[d], x + dir.dx, y - 1);
                    if (b != null && (b.getFluidState().isEmpty() || same(f, b))) {
                        nh = b.getFluidState().getOwnHeight();
                        if (nh > 0f) dist = own - (nh - 0.8888889f);
                    }
                }
            } else if (nh > 0f) {
                dist = own - nh;
            }
            fx += dir.dx * dist;
            fz += dir.dz * dist;
            fw += dir.dw * dist;
        }
        double len = Math.sqrt(fx * fx + fz * fz + fw * fw);
        if (len < 1.0E-4) return 0;
        return Math.round(fx / len * 32767) & 0xFFFFL | (Math.round(fz / len * 32767) & 0xFFFFL) << 16 | (Math.round(fw / len * 32767) & 0xFFFFL) << 32;
    }
}
