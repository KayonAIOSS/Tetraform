package dev.tetraform.world;

import dev.tetraform.math.BlockPos4;
import dev.tetraform.math.Direction4;
import dev.tetraform.math.SliceFrame;
import dev.tetraform.math.Vec4;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.List;

/**
 * One viewer's slice of the 4D world as an ordinary 3D space, exactly as it is drawn.
 * <p>
 * x and y are never rotated, so the slice is a straight line through the z-w plane: every block it meets shows up as
 * a box whose x and y are the block's own and whose third side is the piece [u0, u1] of the line inside the block's z-w
 * square. A block's shape is spread over that piece the way its model is ({@code SliceMesher}). Since all of these are
 * axis-aligned boxes in (x, y, z'), whatever the angle, vanilla's own 3D collision, ray casts, stepping, sneaking and
 * swimming work on them unchanged. This class answers the questions they ask.
 */
public final class View4 {
    public final Level4 level;
    public final SliceFrame frame;
    public final double depth, offX, offZ, c, s;
    /** Does z' run mostly along z (models' z axis is then world z), or along w? */
    public final boolean alongZ;
    /** Does the model axis run backwards along z'? */
    public final boolean mirrored;

    public View4(Level4 level, SliceFrame frame, double depth, double offX, double offZ) {
        this.level = level;
        this.frame = frame;
        this.depth = depth;
        this.offX = offX;
        this.offZ = offZ;
        c = frame.get(1, 1);
        s = frame.get(2, 1);
        alongZ = Math.abs(c) >= Math.abs(s) - 1.0E-9;
        mirrored = (alongZ ? c : s) < 0;
    }

    public View4 atDepth(double d) {
        return new View4(level, frame, d, offX, offZ);
    }

    public Vec4 toWorld(double x, double y, double z) {
        return frame.toWorld(x - offX, y, z - offZ, depth);
    }

    public Vec3 toView(Vec4 p) {
        return new Vec3(frame.localX(p.x(), p.z(), p.w()) + offX, p.y(), frame.localZ(p.x(), p.z(), p.w()) + offZ);
    }

    /** The world z and w block coordinates at the slice coordinate u. */
    private int zAt(double u) { return (int) Math.floor(c * u - s * depth); }
    private int wAt(double u) { return (int) Math.floor(s * u + c * depth); }

    /** The 4D block at a point of this space. */
    public BlockPos4 blockAt(double x, double y, double z) {
        double u = z - offZ;
        return new BlockPos4((int) Math.floor(x - offX), (int) Math.floor(y), zAt(u), wAt(u));
    }

    /** The 4D block shown at the middle of a unit cell. */
    public BlockPos4 cell(int x, int y, int z) {
        double u = z + 0.5 - offZ;
        return new BlockPos4((int) Math.floor(x + 0.5 - offX), y, zAt(u), wAt(u));
    }

    /** The unit cell a block is called by: the one the middle of its piece of the slice is in. */
    public BlockPos shownIn(int x, int y, int z, int w) {
        double[] r = new double[2];
        range(z, w, r);
        return new BlockPos((int) Math.floor(x + 0.5 + offX), y, (int) Math.floor((r[0] + r[1]) / 2 + offZ));
    }

    /** A state as it looks in this space: turned around when the view shows the model axis backwards (and back again). */
    public BlockState seen(BlockState st) {
        return mirrored ? st.mirror(net.minecraft.world.level.block.Mirror.LEFT_RIGHT) : st;
    }

    @FunctionalInterface
    public interface SquareVisitor {
        /** The slice runs through the square (z, w) from u0 to u1. */
        void square(int z, int w, double u0, double u1);
    }

    /** Visits the z-w squares the slice crosses between view z' = lo and hi. */
    public void squares(double lo, double hi, SquareVisitor v) {
        double u = lo - offZ, end = hi - offZ;
        int zi = zAt(u), wi = wAt(u);
        double[] r = new double[2];
        for (int guard = 0; guard < 4096; guard++) {
            range(zi, wi, r);
            if (r[1] - r[0] > 1.0E-7) v.square(zi, wi, r[0], r[1]);
            double uz = Math.abs(c) < 1.0E-12 ? Double.POSITIVE_INFINITY : ((c > 0 ? zi + 1 : zi) + s * depth) / c;
            double uw = Math.abs(s) < 1.0E-12 ? Double.POSITIVE_INFINITY : ((s > 0 ? wi + 1 : wi) - c * depth) / s;
            u = Math.min(uz, uw);
            if (u >= end) return;
            if (uz <= uw) zi += c > 0 ? 1 : -1;
            else wi += s > 0 ? 1 : -1;
        }
    }

    /** The piece of the line inside a square, as {u0, u1} (empty when u1 <= u0). */
    public void range(int zi, int wi, double[] out) {
        double lo = Double.NEGATIVE_INFINITY, hi = Double.POSITIVE_INFINITY;
        if (Math.abs(c) >= 1.0E-12) {
            double a = (zi + s * depth) / c, b = (zi + 1 + s * depth) / c;
            lo = Math.min(a, b);
            hi = Math.max(a, b);
        } else if (zi != (int) Math.floor(-s * depth)) hi = Double.NEGATIVE_INFINITY;
        if (Math.abs(s) >= 1.0E-12) {
            double a = (wi - c * depth) / s, b = (wi + 1 - c * depth) / s;
            lo = Math.max(lo, Math.min(a, b));
            hi = Math.min(hi, Math.max(a, b));
        } else if (wi != (int) Math.floor(c * depth)) hi = Double.NEGATIVE_INFINITY;
        out[0] = lo;
        out[1] = hi;
    }

    /** The piece of the line inside the unit square with its corner at (z, w), which may lie between blocks. */
    public void rangeAt(double z, double w, double[] out) {
        double lo = Double.NEGATIVE_INFINITY, hi = Double.POSITIVE_INFINITY, z0 = -s * depth, w0 = c * depth;
        if (Math.abs(c) >= 1.0E-12) {
            double a = (z - z0) / c, b = (z + 1 - z0) / c;
            lo = Math.min(a, b);
            hi = Math.max(a, b);
        } else if (z0 < z || z0 >= z + 1) hi = Double.NEGATIVE_INFINITY;
        if (Math.abs(s) >= 1.0E-12) {
            double a = (w - w0) / s, b = (w + 1 - w0) / s;
            lo = Math.max(lo, Math.min(a, b));
            hi = Math.min(hi, Math.max(a, b));
        } else if (w0 < w || w0 >= w + 1) hi = Double.NEGATIVE_INFINITY;
        out[0] = lo;
        out[1] = hi;
    }

    /** A block's shape as this view shows it: a piston or repeater that points out of the view is cut across. */
    public VoxelShape seenShape(BlockState st, VoxelShape sh) {
        return AlongW.hidden(st, alongZ) && AlongW.cut(st) ? AlongW.across(sh) : sh;
    }

    // ------------------------------------------------------------------ collision

    public record Solid(VoxelShape shape, BlockPos4 pos, BlockState state) {}

    /** A block-local shape placed in the piece [u0, u1] of the slice. */
    public void place(VoxelShape sh, double x, double y, double u0, double u1, List<AABB> out) {
        double a = u0 + offZ, len = u1 - u0;
        for (AABB b : sh.toAabbs()) {
            double m0 = mirrored ? 1 - b.maxZ : b.minZ, m1 = mirrored ? 1 - b.minZ : b.maxZ;
            out.add(new AABB(x + offX + b.minX, y + b.minY, a + m0 * len, x + offX + b.maxX, y + b.maxY, a + m1 * len));
        }
    }

    /** Every solid block shape touching {@code box}, as vanilla's collision iterator would list them. */
    public List<Solid> solids(CollisionContext ctx, AABB box, boolean onlySuffocating) {
        List<Solid> out = new ArrayList<>();
        int x0 = (int) Math.floor(box.minX - offX - 1.0E-7), x1 = (int) Math.floor(box.maxX - offX + 1.0E-7);
        int y0 = (int) Math.floor(box.minY - 1.0E-7) - 1, y1 = (int) Math.floor(box.maxY + 1.0E-7);
        List<AABB> parts = new ArrayList<>();
        squares(box.minZ - 1.0E-7, box.maxZ + 1.0E-7, (z, w, u0, u1) -> {
            for (int x = x0; x <= x1; x++) {
                Column4 col = level.getColumnAt(x, z, w);
                if (col == null) {
                    // terrain that isn't here yet is solid, so nothing falls out of the world while it streams in
                    AABB wall = new AABB(x + offX, -64, u0 + offZ, x + 1 + offX, Column4.HEIGHT + 64, u1 + offZ);
                    if (!onlySuffocating && wall.intersects(box)) out.add(new Solid(Shapes.create(wall), new BlockPos4(x, y0, z, w), Level4.AIR));
                    continue;
                }
                for (int y = Math.max(0, y0); y <= y1; y++) {
                    BlockState st = col.get(x & 15, y, z & 15, w & 15);
                    if (st.isAir()) continue;
                    BlockPos p = new BlockPos(x, y, z);
                    if (onlySuffocating && !st.isSuffocating(EmptyBlockGetter.INSTANCE, p)) continue;
                    VoxelShape sh = seenShape(st, solidShape(st, p, ctx));
                    if (sh.isEmpty()) continue;
                    if (sh == Shapes.block()) {
                        AABB b = new AABB(x + offX, y, u0 + offZ, x + 1 + offX, y + 1, u1 + offZ);
                        if (b.intersects(box)) out.add(new Solid(Shapes.create(b), new BlockPos4(x, y, z, w), st));
                        continue;
                    }
                    parts.clear();
                    place(sh, x, y, u0, u1, parts);
                    for (AABB b : parts) if (b.intersects(box)) out.add(new Solid(Shapes.create(b), new BlockPos4(x, y, z, w), st));
                }
            }
        });
        if (!onlySuffocating) moving.solids(this, box, out);
        return out;
    }

    /** Installed by the client: blocks on their way with a piston. */
    public interface Moving {
        void solids(View4 v, AABB box, List<Solid> out);
    }

    public static volatile Moving moving = (v, box, out) -> {};

    private static VoxelShape solidShape(BlockState st, BlockPos p, CollisionContext ctx) {
        if (st.getBlock() instanceof LiquidBlock && !ctx.alwaysCollideWithFluid()) return Shapes.empty();
        return st.getCollisionShape(EmptyBlockGetter.INSTANCE, p, ctx);
    }

    public boolean free(AABB box) {
        return solids(CollisionContext.empty(), box, false).isEmpty();
    }

    public boolean anyLiquid(AABB box) {
        int x0 = (int) Math.floor(box.minX - offX), x1 = (int) Math.ceil(box.maxX - offX) - 1;
        int y0 = (int) Math.floor(box.minY), y1 = (int) Math.ceil(box.maxY) - 1;
        boolean[] any = new boolean[1];
        squares(box.minZ, box.maxZ, (z, w, u0, u1) -> {
            for (int y = y0; y <= y1 && !any[0]; y++) for (int x = x0; x <= x1; x++) {
                if (!level.getBlock(x, y, z, w).getFluidState().isEmpty()) any[0] = true;
            }
        });
        return any[0];
    }

    // ------------------------------------------------------------------ ray casts

    /**
     * What a ray through this space hits: the 4D block and the side of it, that side and the point on it in the
     * block's own (model) coordinates, and both again in view coordinates.
     */
    public record Hit(BlockPos4 pos, Direction4 face, Direction side, double fx, double fy, double fz, Vec3 at, BlockPos cell, Direction viewSide,
                      boolean inside) {
        public BlockHitResult toVanilla() {
            return new BlockHitResult(at, viewSide, cell, inside);
        }

        /** Is this side one that has no counterpart in a vanilla block (it looks along W)? */
        public boolean alongW() {
            return face == Direction4.ANA || face == Direction4.KATA;
        }
    }

    public Hit clip(Vec3 from, Vec3 to, ClipContext.ShapeGetter shapes, ClipContext.Fluid fluids, CollisionContext ctx) {
        Vec4 a = toWorld(from.x, from.y, from.z), b = toWorld(to.x, to.y, to.z);
        double[] p = {a.x(), a.y(), a.z(), a.w()}, d = {b.x() - a.x(), b.y() - a.y(), b.z() - a.z(), b.w() - a.w()};
        int[] cell = new int[4], step = new int[4];
        double[] tMax = new double[4], tDelta = new double[4];
        for (int i = 0; i < 4; i++) {
            cell[i] = (int) Math.floor(p[i]);
            if (Math.abs(d[i]) < 1.0E-9) {
                tMax[i] = tDelta[i] = Double.POSITIVE_INFINITY;
            } else {
                step[i] = d[i] > 0 ? 1 : -1;
                tDelta[i] = Math.abs(1.0 / d[i]);
                tMax[i] = (d[i] > 0 ? cell[i] + 1 - p[i] : p[i] - cell[i]) * tDelta[i];
            }
        }
        Vec3 dir = to.subtract(from);
        double[] r = new double[2];
        int last = -1;
        double t = 0;
        while (t <= 1) {
            BlockState st = level.getBlock(cell[0], cell[1], cell[2], cell[3]);
            if (!st.isAir()) {
                BlockPos q = BlockShapes4.offsetPos(cell[0], cell[1], cell[2], cell[3]);
                VoxelShape solid = seenShape(st, shapes.get(st, EmptyBlockGetter.INSTANCE, q, ctx)), liquid = Shapes.empty();
                FluidState fl = st.getFluidState();
                if (!fl.isEmpty() && fluids.canPick(fl)) {
                    boolean above = fl.getType().isSame(level.getBlock(cell[0], cell[1] + 1, cell[2], cell[3]).getFluidState().getType());
                    liquid = Shapes.box(0, 0, 0, 1, above ? 1 : Math.max(0.01, fl.getOwnHeight()), 1);
                }
                if (!solid.isEmpty() || !liquid.isEmpty()) {
                    range(cell[2], cell[3], r);
                    double len = Math.max(1.0E-6, r[1] - r[0]), u = from.z - offZ;
                    double m0 = (u - r[0]) / len, dm = dir.z / len;
                    if (mirrored) {
                        m0 = 1 - m0;
                        dm = -dm;
                    }
                    Vec3 lf = new Vec3(from.x - offX - cell[0], from.y - cell[1], m0), ld = new Vec3(dir.x, dir.y, dm);
                    // only as far as this block's cell reaches: a shape may stick out of it (a fence's collision)
                    BlockHitResult hs = solid.isEmpty() ? null : solid.clip(lf, lf.add(ld), BlockPos.ZERO);
                    BlockHitResult hl = liquid.isEmpty() ? null : liquid.clip(lf, lf.add(ld), BlockPos.ZERO);
                    double ts = param(hs, lf, ld), tl = param(hl, lf, ld);
                    BlockHitResult h = ts <= tl ? hs : hl;
                    if (h != null) return hit(from, dir, Math.min(ts, tl), t, h, cell, last, step);
                }
            }
            int k = 0;
            for (int i = 1; i < 4; i++) if (tMax[i] < tMax[k]) k = i;
            t = tMax[k];
            tMax[k] += tDelta[k];
            cell[k] += step[k];
            last = k;
        }
        return null;
    }

    private static double param(BlockHitResult h, Vec3 from, Vec3 dir) {
        return h == null ? Double.POSITIVE_INFINITY : Math.max(0, h.getLocation().subtract(from).dot(dir) / dir.lengthSqr());
    }

    private Hit hit(Vec3 from, Vec3 dir, double t, double entered, BlockHitResult h, int[] cell, int last, int[] step) {
        Direction side = h.getDirection();
        Direction4 face = switch (side) {
            case EAST -> Direction4.EAST;
            case WEST -> Direction4.WEST;
            case UP -> Direction4.UP;
            case DOWN -> Direction4.DOWN;
            // the model's north and south ends: on the block's edge it is the side of the hyper-block the ray came through
            case NORTH -> last >= 2 && Math.abs(t - entered) < 1.0E-6 ? Direction4.of(last, -step[last]) : alongZ ? Direction4.NORTH : Direction4.KATA;
            case SOUTH -> last >= 2 && Math.abs(t - entered) < 1.0E-6 ? Direction4.of(last, -step[last]) : alongZ ? Direction4.SOUTH : Direction4.ANA;
        };
        Direction viewSide = mirrored && side.getAxis() == Direction.Axis.Z ? side.getOpposite() : side;
        Vec3 at = from.add(dir.scale(t)), l = h.getLocation();
        BlockPos vc = shownIn(cell[0], cell[1], cell[2], cell[3]);
        return new Hit(new BlockPos4(cell[0], cell[1], cell[2], cell[3]), face, side, unit(l.x), unit(l.y), unit(l.z), at, vc, viewSide, h.isInside());
    }

    private static double unit(double v) {
        return v < 0 ? 0 : v > 1 ? 1 : v;
    }
}
