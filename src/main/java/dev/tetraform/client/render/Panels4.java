package dev.tetraform.client.render;

import dev.tetraform.client.ClientLevel4;
import dev.tetraform.math.BlockPos4;
import dev.tetraform.math.Direction4;
import dev.tetraform.world.BlockShapes4;
import dev.tetraform.world.Column4;
import dev.tetraform.world.Level4;
import dev.tetraform.world.Light4;
import dev.tetraform.world.Section4;
import dev.tetraform.world.Wires4;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RedstoneSide;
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
 * <p>
 * Smooth light: a side of a 4D block is a cube with eight corners, and the light at a corner is the average of the eight
 * blocks in front of the side that touch it (vanilla: a square, four corners, four blocks). A slice through the side
 * takes what lies between the corners. Vanilla knows four levels of shade, so the eight corners fit into a face's
 * spare bits; only where the light itself changes across the side does one more long follow.
 */
final class Panels4 {
    private Panels4() {}

    static final long[] EMPTY = new long[0];

    static final int KIND_FACE = 0, KIND_MODEL = 1, KIND_BOX = 2, KIND_FLUID = 3;

    // bits: x 0-3, y 4-7, direction 8-10, sky 11-14, block light 15-18, kind 19-20, state 21-40, mask 41-48,
    // fluid overlay mask 49-56, fluid underside 57
    static final int DIR_SHIFT = 8, SKY_SHIFT = 11, BLOCK_SHIFT = 15, KIND_SHIFT = 19, STATE_SHIFT = 21, MASK_SHIFT = 41, OVERLAY_SHIFT = 49, BACK_SHIFT = 57;
    /** Models only shown while the view runs along z, or along W (redstone dust looks different then). */
    static final int ONLY_Z_SHIFT = 58, ONLY_W_SHIFT = 59;
    /** Faces: shade at the eight corners, 2 bits each (0 none, up to 3: six of the eight blocks around it are in the way). */
    static final int SHADE_SHIFT = 41;
    /** Faces: a long with the light at the corners follows: 4 bits of block light each, then 4 bits of sky light each. */
    static final int LIGHT_SHIFT = 62;
    /** Models: two longs follow with the shade of the sides by Direction4, 16 bits each, and eight with their light. */
    static final int SIDES_SHIFT = 60;

    /** The same light at all corners. */
    static long evenLight(int sky, int block) {
        return (sky * 0x11111111L & 0xFFFFFFFFL) << 32 | block * 0x11111111L & 0xFFFFFFFFL;
    }

    private static final Direction[] TO3 = {Direction.WEST, Direction.EAST, Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.NORTH, Direction.SOUTH};

    static Direction to3(int dir4) {
        return TO3[dir4];
    }

    /** The nine z-w squares a panel looks at: itself, z-1, z+1, w-1, w+1, and the four between those. */
    private static final int[] DZ = {0, -1, 1, 0, 0, -1, 1, -1, 1}, DW = {0, 0, 0, -1, 1, -1, -1, 1, 1};
    /** Which of those is at (dz, dw): [(dw + 1) * 3 + dz + 1]. */
    private static final int[] SQUARE_AT = {5, 3, 6, 1, 0, 2, 7, 4, 8};
    /** Which of those each Direction4 leads to. */
    private static final int[] SQUARE = {0, 0, 0, 0, 1, 2, 3, 4};

    /** The three squares in front of the side facing z-, z+, w-, w+. */
    private static final int[][] FRONT = {{1, 5, 7}, {2, 6, 8}, {3, 5, 6}, {4, 7, 8}};

    // the 27 blocks around the middle of a side's front, i + 3 j + 9 k + 13: by corner the eight that touch it, the far
    // one of those and the three before it; and the twelve that lie behind two others
    private static final int[] AROUND = new int[8], BEHIND = new int[8], FAR = new int[8], BESIDE = new int[12], EDGE = new int[12];

    static {
        int e = 0;
        for (int n = 0; n < 8; n++) {
            int i = (n & 1) != 0 ? 1 : -1, j = (n & 2) != 0 ? 3 : -3, k = (n & 4) != 0 ? 9 : -9;
            for (int m = 0; m < 8; m++) AROUND[n] |= 1 << 13 + ((m & 1) != 0 ? i : 0) + ((m & 2) != 0 ? j : 0) + ((m & 4) != 0 ? k : 0);
            FAR[n] = 13 + i + j + k;
            BEHIND[n] = 1 << 13 + i + j | 1 << 13 + i + k | 1 << 13 + j + k;
        }
        int[] step = {1, 3, 9};
        for (int a = 0; a < 3; a++) for (int b = a + 1; b < 3; b++) for (int s = 0; s < 4; s++) {
            int p = (s & 1) != 0 ? step[a] : -step[a], q = (s & 2) != 0 ? step[b] : -step[b];
            BESIDE[e] = 1 << 13 + p | 1 << 13 + q;
            EDGE[e++] = 1 << 13 + p + q;
        }
    }

    /** What is known about the blocks over one z-w square, x and y from -1 to 16. */
    private static final class Square {
        int stamp;
        int lz, lw, base;
        final Column4[] cols = new Column4[3];
        /** Light: sky &lt;&lt; 4 | block, -1 where not looked at yet. */
        final short[] plane = new short[18 * 18];
        /** Opaque blocks, and all that darken corners: rows by y + 1 with x + 1 as the bit, -1 where not looked at yet. */
        final int[] opaque = new int[18], dim = new int[18];
        /** From this y up the light is full sky and nothing else (-1: not looked at yet), and below that one there is none. */
        int clear, black;
        /** Light of a whole row (x -1 to 16) if it is all full sky (240) or all dark (0), else -1; 1 where not looked at yet. */
        final short[] rowLight = new short[18];
        /** By y + 1: which cells of a row aren't plain full sky [0] or plain dark [1] (-1: not looked at). */
        final int[][] odd = new int[2][18];
    }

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
        /** The squares over and around the section being looked at, z and w from -1 to 16: neighbouring panels share them. */
        final Square[] squares = new Square[18 * 18];
        Column4 section;
        int sectionY, stamp;
        long sectionEpoch;
        /** The nine around the panel at hand. */
        final Square[] near = new Square[9];
        final short[][][] rows = new short[5][][];
        final int[] cell = new int[27];
        final long[] sides = new long[8];
        /** What {@link #corners} found: shade and light at the corners, or whether the light is the same at all of them. */
        int shade;
        long light;
        boolean sameLight;
        /** By y + 1: which cells of a row aren't plain full sky [0] or plain dark [1], over all nine squares (-1: not looked at). */
        final int[][] odd = new int[2][18];
        /** The same over the three squares in front of the side facing z-, z+, w-, w+. */
        final int[][][] oddSide = new int[2][4][18];

        /** Finds or clears the nine squares around (z, w), which lie in or beside section sy of column c. */
        void around(Column4 c) {
            if (section != c || sectionY != sy || sectionEpoch != epoch) {
                section = c;
                sectionY = sy;
                sectionEpoch = epoch;
                stamp++;
            }
            for (int q = 0; q < 9; q++) {
                int qz = z + DZ[q], qw = w + DW[q], i = (qw - c.cw * 16 + 1) * 18 + qz - c.cz * 16 + 1;
                Square s = squares[i];
                if (s == null) s = squares[i] = new Square();
                near[q] = s;
                if (s.stamp == stamp) continue;
                s.stamp = stamp;
                s.lz = qz & 15;
                s.lw = qw & 15;
                s.base = s.lw << 8 | s.lz;
                for (int k = 0; k < 3; k++) s.cols[k] = around[(((qw >> 4) - c.cw + 1) * 3 + (qz >> 4) - c.cz + 1) * 3 + k];
                Arrays.fill(s.plane, (short) -1);
                Arrays.fill(s.opaque, -1);
                Arrays.fill(s.rowLight, (short) 1);
                Arrays.fill(s.odd[0], -1);
                Arrays.fill(s.odd[1], -1);
                s.clear = -1;
            }
        }

        void add(long l) {
            if (n == out.length) out = Arrays.copyOf(out, n * 2);
            out[n++] = l;
        }

        /** Light at x, y (section-local, -1..16) over square q: sky &lt;&lt; 4 | block. */
        int light(int q, int x, int y) {
            int r = rowLight(q, y);
            if (r >= 0) return r;
            Square s = near[q];
            int i = (y + 1) * 18 + x + 1;
            short v = s.plane[i];
            if (v >= 0) return v;
            Column4 c = s.cols[(x >> 4) + 1];
            int l = 15 << 4;
            if (c != null) {
                ColumnMesh m = ColumnMesh.of(c);
                int wy = y0 + y, lz = s.lz, lw = s.lw;
                l = ColumnMesh.skyLight(c, m.sky(level), x & 15, wy, lz, lw) << 4;
                if (wy >= 0 && wy < Column4.HEIGHT) l |= Light4.at(m.light(level, wy >> 4), x & 15, wy & 15, lz, lw);
            }
            s.plane[i] = (short) l;
            return l;
        }

        private int rowLight(int q, int y) {
            Square s = near[q];
            int r = s.rowLight[y + 1];
            if (r != 1) return r;
            if (s.clear < 0) heights(s);
            int wy = y0 + y;
            r = wy >= s.clear ? 15 << 4 : wy < s.black ? 0 : -1;
            if (r >= 0 && wy >= 0 && wy < Column4.HEIGHT) for (int i = 0; i < 3; i++) {
                if (s.cols[i] != null && ColumnMesh.of(s.cols[i]).light(level, wy >> 4).length > 0) r = -1;
                else if (s.cols[i] == null && r == 0) r = -1;
            }
            s.rowLight[y + 1] = (short) r;
            return r;
        }

        private void heights(Square s) {
            int top = 0, low = Integer.MAX_VALUE;
            for (int i = 0; i < 3; i++) {
                Column4 c = s.cols[i];
                if (c == null) continue;
                byte[] sky = ColumnMesh.of(c).sky(level);
                for (int x = i == 0 ? 15 : 0; x < (i == 2 ? 1 : 16); x++) {
                    top = Math.max(top, c.height(x, s.lz, s.lw));
                    low = Math.min(low, ColumnMesh.darkBelow(sky, s.lw << 8 | s.lz << 4 | x));
                }
            }
            s.clear = top;
            s.black = low == Integer.MAX_VALUE ? -1 : low;
        }

        /** The cells of row y over square q that are shaded or have other light than {@code base} (240 or 0). */
        private int odd(int q, int y, int base) {
            Square s = near[q];
            int[] o = s.odd[base == 0 ? 1 : 0];
            if (o[y + 1] >= 0) return o[y + 1];
            if (s.opaque[y + 1] < 0) look(s, y);
            int r = rowLight(q, y), m = s.dim[y + 1];
            if (r >= 0 && r != base) m = 0x3FFFF;
            else if (r < 0) for (int x = -1; x <= 16; x++) if ((m >> x + 1 & 1) == 0 && light(q, x, y) != base) m |= 1 << x + 1;
            return o[y + 1] = m;
        }

        private int oddAll(int y, int base) {
            int[] o = odd[base == 0 ? 1 : 0];
            if (o[y + 1] >= 0) return o[y + 1];
            int m = 0;
            for (int q = 0; q < 9 && m != 0x3FFFF; q++) m |= odd(q, y, base);
            return o[y + 1] = m;
        }

        private int oddSide(int side, int y, int base) {
            int[] o = oddSide[base == 0 ? 1 : 0][side];
            if (o[y + 1] >= 0) return o[y + 1];
            int m = 0;
            for (int q : FRONT[side]) m |= odd(q, y, base);
            return o[y + 1] = m;
        }

        /** Is everything around the block in front of side {@code dir} of the block at (x, y) open and lit like {@code base}? */
        private boolean even(int dir, int x, int y, int base) {
            if (base != 15 << 4 && base != 0) return false;
            if (dir < 2) {
                int b = dir == 0 ? x : x + 2;
                return ((oddAll(y - 1, base) | oddAll(y, base) | oddAll(y + 1, base)) >> b & 1) == 0;
            }
            if (dir < 4) return (oddAll(dir == 2 ? y - 1 : y + 1, base) >> x & 7) == 0;
            return ((oddSide(dir - 4, y - 1, base) | oddSide(dir - 4, y, base) | oddSide(dir - 4, y + 1, base)) >> x & 7) == 0;
        }

        /** Looks up row y (-1..16) of square q for {@link #opaque} and {@link #dim}. */
        private void look(Square sq, int y) {
            int a = 0, b = 0, wy = y0 + y;
            if (wy >= 0 && wy < Column4.HEIGHT) for (int i = 0; i < 3; i++) {
                Column4 c = sq.cols[i];
                if (c == null) continue;
                short[][] r = ColumnMesh.of(c).rows(wy >> 4);
                int at = sq.base | (wy & 15) << 4;
                int s = r[ColumnMesh.SOLID] == null ? 0 : r[ColumnMesh.SOLID][at] & 0xFFFF, d = s | (r[ColumnMesh.SHADE] == null ? 0 : r[ColumnMesh.SHADE][at] & 0xFFFF);
                a |= i == 0 ? s >> 15 : i == 1 ? s << 1 : (s & 1) << 17;
                b |= i == 0 ? d >> 15 : i == 1 ? d << 1 : (d & 1) << 17;
            }
            sq.opaque[y + 1] = a;
            sq.dim[y + 1] = b;
        }

        /**
         * Works out the eight corners of the side facing along {@code axis} that has the block at (x, y, square (dz, dw)) in
         * front of it. Corner bits 0, 1, 2 stand for the other three axes in the order x, y, z, w.
         */
        void corners(int axis, int x, int y, int dz, int dw) {
            int a = axis == 0 ? 1 : 0, b = axis <= 1 ? 2 : 1, c = axis <= 2 ? 3 : 2;
            int solid = 0, dark = 0, middle = light(SQUARE_AT[(dw + 1) * 3 + dz + 1], x, y);
            // walls and shade around it, three cells of a row at a time where the side runs along x
            for (int n = 0, k = -1; k <= 1; k++) for (int j = -1; j <= 1; j++, n += 3) {
                int cz = dz + (b == 2 ? j : c == 2 ? k : 0), cw = dw + (c == 3 ? k : 0), q = SQUARE_AT[(cw + 1) * 3 + cz + 1];
                Square s = near[q];
                if (a == 0) {
                    int cy = y + (b == 1 ? j : 0);
                    if (s.opaque[cy + 1] < 0) look(s, cy);
                    solid |= (s.opaque[cy + 1] >> x & 7) << n;
                    dark |= (s.dim[cy + 1] >> x & 7) << n;
                } else for (int i = 0; i < 3; i++) {
                    if (s.opaque[y + i] < 0) look(s, y + i - 1);
                    solid |= (s.opaque[y + i] >> x + 1 & 1) << n + i;
                    dark |= (s.dim[y + i] >> x + 1 & 1) << n + i;
                }
            }
            boolean same = true;
            for (int n = 0, k = -1; k <= 1; k++) for (int j = -1; j <= 1; j++) {
                int cz = dz + (b == 2 ? j : c == 2 ? k : 0), cw = dw + (c == 3 ? k : 0), q = SQUARE_AT[(cw + 1) * 3 + cz + 1];
                for (int i = -1; i <= 1; i++, n++) {
                    int l = (solid >> n & 1) != 0 ? middle : light(q, a == 0 ? x + i : x, a == 1 ? y + i : b == 1 ? y + j : y);
                    cell[n] = l;
                    same &= l == middle;
                }
            }
            // what lies behind two walls can't be seen from here and counts as wall
            int hid = solid;
            for (int e = 0; e < 12; e++) if ((solid & BESIDE[e]) == BESIDE[e]) hid |= EDGE[e];
            for (int n = 0; n < 8; n++) if ((hid & BEHIND[n]) == BEHIND[n]) hid |= 1 << FAR[n];
            int shaded = dark | hid;
            shade = 0;
            for (int n = 0; n < 8; n++) shade |= Math.min(3, Integer.bitCount(shaded & AROUND[n]) + 1 >> 1) << n * 2;
            sameLight = same;
            if (same) {
                light = evenLight(middle >> 4, middle & 15);
                return;
            }
            for (int bits = hid & ~solid; bits != 0; bits &= bits - 1) cell[Integer.numberOfTrailingZeros(bits)] = middle;
            light = 0;
            for (int n = 0; n < 8; n++) {
                // both sums at once: block light at most 8 * 15 in the low half, sky light above
                int sum = 0;
                for (int bits = AROUND[n]; bits != 0; bits &= bits - 1) {
                    int l = cell[Integer.numberOfTrailingZeros(bits)];
                    sum += l & 15 | (l & 0xF0) << 12;
                }
                light |= (long) ((sum & 0xFFFF) + 4 >> 3) << n * 4 | (long) ((sum >> 16) + 4 >> 3) << 32 + n * 4;
            }
        }

        /** Block at x, y (section-local, may reach one out) over square q; null if that column isn't loaded. */
        BlockState at(int q, int x, int y) {
            Column4 c = near[q].cols[(x >> 4) + 1];
            return c == null ? null : c.get(x & 15, y0 + y, near[q].lz, near[q].lw);
        }

        /** Row y (-1..16) of a class over square q; an unloaded column counts as {@code missing}. */
        int row(int q, int cls, int y, int missing) {
            if (y >= 0 && y < 16) {
                short[][] r = rows[q];
                if (r == null) return missing;
                return r[cls] == null ? 0 : r[cls][near[q].base | y << 4] & 0xFFFF;
            }
            // only the panel's own square looks up and down
            int s2 = y < 0 ? sy - 1 : sy + 1;
            if (s2 < 0) return missing;
            if (s2 >= Column4.SECTIONS) return 0;
            short[][] r = ColumnMesh.of(near[q].cols[1]).rows(s2);
            return r[cls] == null ? 0 : r[cls][near[q].base | (y & 15) << 4] & 0xFFFF;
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
        long t0 = dev.tetraform.client.TurnStats.ENABLED ? System.nanoTime() : 0;
        p = build(level, c, sec, sy, z, w);
        if (t0 != 0) dev.tetraform.client.TurnStats.panel(System.nanoTime() - t0);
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
        t.around(c);
        for (int q = 0; q < 5; q++) t.rows[q] = t.near[q].cols[1] == null ? null : q == 0 ? own : ColumnMesh.of(t.near[q].cols[1]).rows(sy);
        for (int i = 0; i < 2; i++) {
            Arrays.fill(t.odd[i], -1);
            for (int[] o : t.oddSide[i]) Arrays.fill(o, -1);
        }
        short[][] west = t.near[0].cols[0] == null ? null : ColumnMesh.of(t.near[0].cols[0]).rows(sy);
        short[][] east = t.near[0].cols[2] == null ? null : ColumnMesh.of(t.near[0].cols[2]).rows(sy);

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
                    if (b.kind == Baked4.CUBE) faces(t, b, x, y, id, mask);
                    else model(t, b, x, y, id, 0xFF & ~mask, 0);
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
                        faces(t, b, x, y, id, mask);
                    } else {
                        int hidden = 0;
                        for (int d = 0; d < 8; d++) {
                            BlockState n = neighbour(t, d, x, y);
                            if (n == null || BlockShapes4.fullOpaque(n)) hidden |= 1 << d;
                        }
                        if (hidden != 0xFF) {
                            if (s.getBlock() instanceof RedstoneWireBlock) wire(t, s, x, y, hidden);
                            else model(t, b, x, y, id, hidden, 0);
                        }
                    }
                }
            }
        }
        return t.n == 0 ? EMPTY : Arrays.copyOf(t.out, t.n);
    }

    private static boolean vanillaFluid(BlockState s) {
        var f = s.getFluidState().getType();
        return f.isSame(net.minecraft.world.level.material.Fluids.WATER) || f.isSame(net.minecraft.world.level.material.Fluids.LAVA);
    }

    private static BlockState neighbour(Scratch t, int d, int x, int y) {
        Direction4 dir = Direction4.VALUES[d];
        return t.at(SQUARE[d], x + dir.dx, y + dir.dy);
    }

    private static void faces(Scratch t, Baked4 b, int x, int y, int id, int mask) {
        for (; mask != 0; mask &= mask - 1) {
            int d = Integer.numberOfTrailingZeros(mask);
            Direction4 dir = Direction4.VALUES[d];
            int l = t.light(SQUARE[d], x + dir.dx, y + dir.dy);
            long r = x | y << 4 | (long) d << DIR_SHIFT | (long) (l >> 4) << SKY_SHIFT | (long) Math.max(l & 15, b.emission) << BLOCK_SHIFT
                    | (long) KIND_FACE << KIND_SHIFT | (long) id << STATE_SHIFT;
            if (!b.smooth || t.even(d, x, y, l)) {
                t.add(r);
                continue;
            }
            t.corners(dir.axis, x + dir.dx, y + dir.dy, dir.dz, dir.dw);
            r |= (long) t.shade << SHADE_SHIFT;
            t.add(t.sameLight ? r : r | 1L << LIGHT_SHIFT);
            if (!t.sameLight) t.add(t.light);
        }
    }

    /** Dust as it runs in the slice along z and in the one along W: its north and south arms stand for either. */
    private static void wire(Scratch t, BlockState s, int x, int y, int hidden) {
        RedstoneSide[] side = Wires4.sides(t.level::getBlock, new BlockPos4(t.x0 + x, t.y0 + y, t.z, t.w), s);
        BlockState flat = s.setValue(RedstoneWireBlock.EAST, side[1]).setValue(RedstoneWireBlock.WEST, side[0]);
        BlockState alongZ = flat.setValue(RedstoneWireBlock.NORTH, side[4]).setValue(RedstoneWireBlock.SOUTH, side[5]);
        BlockState alongW = flat.setValue(RedstoneWireBlock.NORTH, side[6]).setValue(RedstoneWireBlock.SOUTH, side[7]);
        int id = Block.getId(alongZ), id2 = Block.getId(alongW);
        if (id == id2) {
            model(t, Baked4.get(id), x, y, id, hidden, 0);
            return;
        }
        model(t, Baked4.get(id), x, y, id, hidden, 1L << ONLY_Z_SHIFT);
        model(t, Baked4.get(id2), x, y, id2, hidden, 1L << ONLY_W_SHIFT);
    }

    /** {@code hidden}: bit d set when the neighbour in Direction4 d covers that side. */
    private static void model(Scratch t, Baked4 b, int x, int y, int id, int hidden, long flags) {
        int own = t.light(0, x, y), up = t.light(0, x, y + 1);
        int sky = BlockShapes4.fullShape(b.state) ? up >> 4 : Math.max(own >> 4, up >> 4);
        long s0 = 0, s1 = 0, even = evenLight(sky, own & 15);
        boolean soft = false, uneven = false;
        if (b.smooth) for (int d = 0; d < 8; d++) {
            t.sides[d] = even;
            int side = b.sides[to3(d).ordinal()];
            if (side == 0 && b.cut) side = 1;
            if (side == 0 || side == 1 && (hidden >> d & 1) != 0) continue;
            Direction4 dir = Direction4.VALUES[d];
            if (side == 1) t.corners(dir.axis, x + dir.dx, y + dir.dy, dir.dz, dir.dw);
            else t.corners(dir.axis, x, y, 0, 0);
            if (d < 4) s0 |= (long) t.shade << d * 16;
            else s1 |= (long) t.shade << (d - 4) * 16;
            t.sides[d] = t.light;
            uneven |= t.light != even;
            soft |= t.shade != 0;
        }
        soft |= uneven;
        t.add(flags | x | y << 4 | (long) sky << SKY_SHIFT | (long) Math.max(own & 15, b.emission) << BLOCK_SHIFT
                | (long) (b.kind == Baked4.BOX ? KIND_BOX : KIND_MODEL) << KIND_SHIFT | (long) id << STATE_SHIFT | (long) hidden << MASK_SHIFT
                | (soft ? 1L << SIDES_SHIFT : 0) | (uneven ? 1L << LIGHT_SHIFT : 0));
        if (!soft) return;
        t.add(s0);
        t.add(s1);
        if (uneven) for (int d = 0; d < 8; d++) t.add(t.sides[d]);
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
