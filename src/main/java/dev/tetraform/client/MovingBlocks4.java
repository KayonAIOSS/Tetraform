package dev.tetraform.client;

import dev.tetraform.math.BlockPos4;
import dev.tetraform.math.Direction4;
import dev.tetraform.net.Net4;
import dev.tetraform.world.AlongW;
import dev.tetraform.world.Pistons4;
import dev.tetraform.world.View4;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Blocks on their way with a piston, along any of the four axes. In between two places a block is still a unit
 * hypercube, so the slice cuts it like any other: one that moves along the hidden axis is suddenly there, one that moves
 * along the visible part of W slides. The local player is pushed and carried the way vanilla does it.
 */
public final class MovingBlocks4 {
    private MovingBlocks4() {}

    /** One block; {@code pos} is where vanilla keeps its block entity (the place it goes to, or a retracting piston). */
    public static final class Moving {
        public final BlockPos4 pos;
        public final BlockState state;
        final Direction4 facing;
        public final boolean extending, source;
        float progress, before;
        int age;

        Moving(Net4.Piston4S2C p) {
            pos = BlockPos4.of(p.pos());
            state = Block.stateById(p.state());
            facing = Direction4.VALUES[p.facing()];
            extending = p.extending();
            source = p.source();
        }

        public float progress(float pt) {
            return Mth.lerp(pt, before, progress);
        }

        /** How far from {@link #pos} along {@link #facing} it is. */
        public double offset(float progress) {
            return extending ? progress - 1 : 1 - progress;
        }

        public double[] at(double off) {
            return new double[]{pos.x() + facing.dx * off, pos.y() + facing.dy * off, pos.z() + facing.dz * off, pos.w() + facing.dw * off};
        }
    }

    public static final List<Moving> ALL = new ArrayList<>();
    /** The player is being pushed right now: what pushes them is not in their way. */
    private static boolean pushing;

    static void start(Net4.Piston4S2C p) {
        Moving m = new Moving(p);
        ALL.removeIf(o -> o.pos.equals(m.pos));
        ALL.add(m);
    }

    static void clear() {
        ALL.clear();
    }

    /** Where the parts of a shape are in the view when the block is at the 4D place {@code at}. */
    private static List<AABB> placed(View4 v, BlockState s, double[] at) {
        List<AABB> out = new ArrayList<>();
        VoxelShape sh = v.seenShape(s, s.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO));
        double[] r = new double[2];
        v.rangeAt(at[2], at[3], r);
        if (!sh.isEmpty() && r[1] - r[0] > 1.0E-6) v.place(sh, at[0], at[1], r[0], r[1], out);
        return out;
    }

    /** What is on the move and in the way of {@code box}. */
    public static void solids(View4 v, AABB box, List<View4.Solid> out) {
        if (pushing || ALL.isEmpty()) return;
        for (Moving m : ALL) {
            BlockState s = Pistons4.pushing(m.state, m.extending, m.source);
            for (AABB b : placed(v, s, m.at(m.offset(m.progress)))) {
                if (b.intersects(box)) out.add(new View4.Solid(Shapes.create(b), m.pos, m.state));
            }
        }
    }

    static void tick(LocalPlayer player) {
        for (Iterator<Moving> it = ALL.iterator(); it.hasNext(); ) {
            Moving m = it.next();
            m.before = m.progress;
            if (m.progress >= 1) {
                // the block itself is there again as soon as the server has said so
                if (!ClientState4.LEVEL.getBlock(m.pos).is(Blocks.MOVING_PISTON) || ++m.age > 40) it.remove();
                continue;
            }
            m.progress += 0.5f;
            if (!player.noPhysics && !player.isPassenger() && ClientState4.hasPos) push(player, m);
        }
    }

    /**
     * Vanilla's moveCollidedEntities and moveStuckEntities for the player: a flat body (a stretch of the view's z' axis,
     * with x and y) against 4D boxes. They are pushed straight along the way the block goes, whatever the view: partly
     * across it, partly out of it.
     */
    private static void push(LocalPlayer player, Moving m) {
        View4 v = ClientState4.view();
        Direction4 d = Pistons4.movement(m.facing, m.extending);
        BlockState s = Pistons4.pushing(m.state, m.extending, m.source);
        VoxelShape shape = s.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        AABB body = player.getBoundingBox();
        double[] a = m.at(m.offset(m.before)), b = m.at(m.offset(m.progress));
        double by = 0;
        boolean touched = false;
        for (AABB part : shape.toAabbs()) {
            double need = need(v, box(part, s, a, b), body, d);
            if (Double.isNaN(need)) continue;
            touched = true;
            by = Math.max(by, need);
        }
        if (DevSelfTest.ENABLED && touched) DevSelfTest.log("PUSH " + m.state + " " + m.before + "->" + m.progress + " by " + by + " at " + ClientState4.pos + " body " + body);
        if (touched && m.state.isSlimeBlock()) Movement4.launch(player, d);
        if (by > 0) {
            shift(player, v, d, Math.min(by, 0.5) + 0.01);
        } else if (m.state.is(Blocks.HONEY_BLOCK) && d.axis != 1 && player.onGround()) {
            AABB on = new AABB(0, shape.max(Direction.Axis.Y), 0, 1, 1.5, 1);
            if (!Double.isNaN(need(v, box(on, s, a, a), body, d))) shift(player, v, d, 0.5);
        }
    }

    /** What a part of the block sweeps over from a to b, as {x0, y0, z0, w0, x1, y1, z1, w1}. */
    private static double[] box(AABB part, BlockState s, double[] a, double[] b) {
        boolean turned = AlongW.is(s);
        double[] lo = {part.minX, part.minY, turned ? 0 : part.minZ, turned ? part.minZ : 0}, hi = {part.maxX, part.maxY, turned ? 1 : part.maxZ, turned ? part.maxZ : 1};
        double[] r = new double[8];
        for (int i = 0; i < 4; i++) {
            r[i] = lo[i] + Math.min(a[i], b[i]);
            r[i + 4] = hi[i] + Math.max(a[i], b[i]);
        }
        return r;
    }

    /** How far the body has to go along d to be out of the box, or NaN if it isn't in it. */
    private static double need(View4 v, double[] box, AABB body, Direction4 d) {
        double x0 = body.minX - v.offX, x1 = body.maxX - v.offX;
        if (x1 <= box[0] || x0 >= box[4] || body.maxY <= box[1] || body.minY >= box[5]) return Double.NaN;
        // the stretch of z' that lies in the box's z and w
        double lo = body.minZ - v.offZ, hi = body.maxZ - v.offZ;
        double depth = v.frame.depthOf(ClientState4.pos); // the exact one, not the step the view is drawn at
        double[] slope = {v.c, v.s}, zero = {-v.s * depth, v.c * depth};
        for (int i = 0; i < 2; i++) {
            double from = box[2 + i], to = box[6 + i];
            if (Math.abs(slope[i]) < 1.0E-9) {
                if (zero[i] <= from || zero[i] >= to) return Double.NaN;
                continue;
            }
            double p = (from - zero[i]) / slope[i], q = (to - zero[i]) / slope[i];
            lo = Math.max(lo, Math.min(p, q));
            hi = Math.min(hi, Math.max(p, q));
        }
        if (hi - lo < 1.0E-7) return Double.NaN;
        return switch (d.axis) {
            case 0 -> d.sign > 0 ? box[4] - x0 : x1 - box[0];
            case 1 -> d.sign > 0 ? box[5] - body.minY : body.maxY - box[1];
            default -> {
                int i = d.axis - 2;
                double p = zero[i] + slope[i] * lo, q = zero[i] + slope[i] * hi;
                yield d.sign > 0 ? box[6 + i] - Math.min(p, q) : Math.max(p, q) - box[2 + i];
            }
        };
    }

    private static void shift(LocalPlayer player, View4 v, Direction4 d, double by) {
        pushing = true;
        try {
            player.move(MoverType.PISTON, new Vec3(d.dx * by, d.dy * by, (d.dz * v.c + d.dw * v.s) * by));
            Movement4.pull(player);
            double out = (d.dw * v.c - d.dz * v.s) * by;
            if (Math.abs(out) > 1.0E-9) Movement4.step(player, out);
        } finally {
            pushing = false;
        }
    }
}
