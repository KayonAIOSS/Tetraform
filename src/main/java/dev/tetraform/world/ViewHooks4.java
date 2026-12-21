package dev.tetraform.world;

import dev.tetraform.PlayerState4;
import dev.tetraform.Tetraform;
import dev.tetraform.math.BlockPos4;
import dev.tetraform.math.Direction4;
import dev.tetraform.math.Vec4;
import dev.tetraform.mixin.EntityAccessor4;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Vanilla questions about a player's surroundings, answered in the slice that player sees. On the server a player's
 * vanilla position is their world (x, y, z), which says nothing about which way they are turned in W, so the few vanilla
 * checks that depend on the body's shape (being in a fluid, inside a wall, touching blocks, aiming) run in their view.
 */
public final class ViewHooks4 {
    /** While a hit's own knockback is dealt: how far along W it came from. NaN otherwise. Server thread only. */
    public static double hitFromW = Double.NaN;

    /** On the client: is this entity seen in full, at the very place its own x, y, z say? */
    public static java.util.function.Predicate<net.minecraft.world.entity.Entity> drawnInPlace = e -> true;

    private ViewHooks4() {}

    /** Installed by the client: other entities whose drawn box touches a box in view space. */
    public interface ClientEntities {
        void in(AABB box, BiConsumer<Entity, AABB> out);
    }

    public static volatile ClientEntities clientEntities = (box, out) -> {};
    /** Installed by the client: told which 4D block a ray cast in view space ended on. */
    public static volatile Consumer<View4.Hit> onClip = h -> {};
    /** Installed by the client: where the local player and another entity are relative to each other on screen, or null. */
    public static volatile java.util.function.BiFunction<Entity, Entity, double[]> clientOffset = (a, b) -> null;

    public static void clipped(View4.Hit h) { onClip.accept(h); }

    /** The slice a player looks through, with view coordinates equal to slice-local ones. */
    public static View4 view(ServerPlayer p) {
        ServerWorld4 w = ServerWorld4.getIfLoaded(p.level());
        if (w == null) return null;
        PlayerState4 st = ServerWorld4.state(p);
        return new View4(w.level(), st.frame, st.frame.depthOf(st.pos), 0, 0);
    }

    /** Runs {@code s} with the player standing where they are in their own view, and blocks read through it. */
    public static <T> T inView(ServerPlayer p, Supplier<T> s) {
        View4 v = view(p);
        if (v == null) return s.get();
        EntityAccessor4 a = (EntityAccessor4) p;
        Vec3 pos = p.position();
        BlockPos block = p.blockPosition();
        AABB box = p.getBoundingBox();
        Vec3 at = v.toView(ServerWorld4.state(p).pos);
        a.tetraform$setPosition(at);
        a.tetraform$setBlockPosition(BlockPos.containing(at));
        a.tetraform$setBox(box.move(at.subtract(pos)));
        Access4.Mapper prev = Access4.push(Access4.view(v));
        try {
            return s.get();
        } finally {
            Access4.pop(prev);
            a.tetraform$setPosition(pos);
            a.tetraform$setBlockPosition(block);
            a.tetraform$setBox(box);
        }
    }

    // ------------------------------------------------------------------ touching blocks

    /** Vanilla's "entity is inside this block" for a player, for every block drawn where their body is. */
    public static void insideBlocks(ServerPlayer p, InsideBlockEffectApplier.StepBasedCollector out, Consumer<BlockState> onInside) {
        View4 v = view(p);
        ServerWorld4 world = ServerWorld4.getIfLoaded(p.level());
        if (v == null || world == null || p.isSpectator() || !p.isAlive()) return;
        Vec3 at = v.toView(ServerWorld4.state(p).pos);
        AABB body = p.getBoundingBox().move(at.subtract(p.position())).deflate(1.0E-5);
        int x0 = (int) Math.floor(body.minX), x1 = (int) Math.floor(body.maxX), y0 = (int) Math.floor(body.minY), y1 = (int) Math.floor(body.maxY);
        record Cell(BlockPos4 pos, BlockState state, double u0, double u1) {}
        List<Cell> cells = new ArrayList<>();
        v.squares(body.minZ, body.maxZ, (z, w, u0, u1) -> {
            for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) {
                BlockState s = v.level.getBlock(x, y, z, w);
                if (!s.isAir()) cells.add(new Cell(new BlockPos4(x, y, z, w), s, u0, u1));
            }
        });
        List<AABB> parts = new ArrayList<>();
        for (Cell c : cells) {
            BlockPos4 q = c.pos;
            Access4.inSlice(world, q.w() + 0.5, () -> {
                BlockPos bp = new BlockPos(q.x(), q.y(), q.z());
                if (v.level.getBlock(q) != c.state) return;
                VoxelShape sh = c.state.getEntityInsideCollisionShape(p.level(), bp, p);
                parts.clear();
                if (!sh.isEmpty()) v.place(v.seenShape(c.state, sh), q.x(), q.y(), c.u0, c.u1, parts);
                boolean block = parts.stream().anyMatch(b -> b.intersects(body));
                var fluid = c.state.getFluidState();
                boolean wet = !fluid.isEmpty() && body.minY < q.y() + fluid.getHeight(p.level(), bp);
                if (block) {
                    out.advanceStep(0);
                    c.state.entityInside(p.level(), bp, p, out, true);
                    onInside.accept(c.state);
                }
                if (wet) {
                    out.advanceStep(0);
                    fluid.entityInside(p.level(), bp, p, out);
                }
            });
        }
    }

    // ------------------------------------------------------------------ aiming

    /**
     * {@code Item.getPlayerPOVHitResult} on the server: buckets, bottles, boats, lily pads and spawn eggs look for what
     * is in front of the player themselves. The ray runs through the player's view, and the rest of the item's code then
     * continues in the slice of the block it found.
     */
    public static BlockHitResult aim(ServerPlayer p, ClipContext.Fluid fluids) {
        View4 v = view(p);
        ServerWorld4 world = ServerWorld4.getIfLoaded(p.level());
        if (v == null || world == null) return null;
        Vec3 from = v.toView(ServerWorld4.state(p).pos).add(0, p.getEyeHeight(), 0);
        Vec3 look = Player.calculateViewVector(p.getXRot(), p.getYRot()), to = from.add(look.scale(p.blockInteractionRange()));
        View4.Hit h = v.clip(from, to, ClipContext.Block.OUTLINE, fluids, CollisionContext.of(p));
        if (h == null) {
            Vec4 end = v.toWorld(to.x, to.y, to.z);
            return BlockHitResult.miss(new Vec3(end.x(), end.y(), end.z()), Direction.getApproximateNearest(look).getOpposite(),
                    BlockPos.containing(end.x(), end.y(), end.z()));
        }
        // things put against a side that looks along W go into the block next to it along W
        if (h.alongW() && fluids == ClipContext.Fluid.NONE && !(v.level.getBlock(h.pos()).getBlock() instanceof LiquidBlockContainer)) {
            Placed n = beside(world, h.pos(), h.face(), h.side());
            Access4.push(Access4.server(world, n.pos.w() + 0.5));
            return new BlockHitResult(Vec3.atCenterOf(n.clicked), n.side, n.clicked, false);
        }
        Access4.push(Access4.server(world, h.pos().w() + 0.5));
        return Aim4.of(v, h).inLayer();
    }

    /** A free cell beside a W side, named the vanilla way: as the neighbour of {@code clicked} on {@code side}. */
    public record Placed(BlockPos4 pos, BlockPos clicked, Direction side) {}

    public static Placed beside(ServerWorld4 world, BlockPos4 pos, Direction4 face, Direction side) {
        BlockPos4 n = pos.relative(face);
        Direction best = side;
        for (Direction d : new Direction[]{side, Direction.UP, Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST, Direction.DOWN}) {
            BlockState under = world.level().getBlock(n.x() - d.getStepX(), n.y() - d.getStepY(), n.z() - d.getStepZ(), n.w());
            if (!(under.getBlock() instanceof LiquidBlockContainer)) {
                best = d;
                break;
            }
        }
        return new Placed(n, new BlockPos(n.x() - best.getStepX(), n.y() - best.getStepY(), n.z() - best.getStepZ()), best);
    }

    // ------------------------------------------------------------------ room for a block

    /** Vanilla's check that nobody stands where a block is about to go. */
    public static boolean unobstructed(Level level, Access4.Mapper m, Entity source, VoxelShape shape) {
        if (m.view() != null) {
            boolean[] hit = new boolean[1];
            clientEntities.in(shape.bounds(), (e, box) -> {
                if (e != source && !e.isRemoved() && e.blocksBuilding && !e.isSpectator()
                        && Shapes.joinIsNotEmpty(shape, Shapes.create(box), BooleanOp.AND)) hit[0] = true;
            });
            return !hit[0];
        }
        if (m.world() == null) return true;
        // the block's cells in 4D, whichever way the slice it is placed in lies
        record Part(BlockPos4 cell, AABB box) {}
        List<Part> parts = new ArrayList<>();
        for (AABB b : shape.toAabbs()) {
            int x = (int) Math.floor(b.minX + 1.0E-6), y = (int) Math.floor(b.minY + 1.0E-6), z = (int) Math.floor(b.minZ + 1.0E-6);
            BlockPos4 cell = m.at(x, y, z);
            if (cell == null) return true;
            parts.add(new Part(cell, b.move(-x, -y, -z)));
        }
        boolean sideways = !Double.isNaN(m.sideways());
        for (Part t : parts) {
            BlockPos4 q = t.cell;
            AABB b = t.box;
            // across the slice a block fills its layer; along it, it has its shape
            AABB xyz = new AABB(q.x() + b.minX, q.y() + b.minY, sideways ? q.z() : q.z() + b.minZ, q.x() + b.maxX, q.y() + b.maxY, sideways ? q.z() + 1 : q.z() + b.maxZ);
            double w0 = sideways ? q.w() + b.minZ : q.w(), w1 = sideways ? q.w() + b.maxZ : q.w() + 1;
            for (Entity e : Access4.anyW(() -> level.getEntities(source, xyz))) {
                if (e instanceof ServerPlayer || e.isRemoved() || !e.blocksBuilding || source != null && e.isPassengerOfSameVehicle(source)) continue;
                double w = W4.get(e), h = e.getBbWidth() / 2;
                if (w + h > w0 && w - h < w1) return false;
            }
        }
        double[] r = new double[2];
        for (ServerPlayer p : m.world().players()) {
            if (p.isSpectator() || p.isRemoved()) continue;
            View4 v = view(p);
            if (v == null) continue;
            AABB body = p.getBoundingBox().move(v.toView(ServerWorld4.state(p).pos).subtract(p.position())).deflate(1.0E-7);
            for (Part t : parts) {
                v.range(t.cell.z(), t.cell.w(), r);
                if (r[1] - r[0] <= 1.0E-7) continue;
                List<AABB> drawn = new ArrayList<>();
                v.place(Shapes.create(t.box), t.cell.x(), t.cell.y(), r[0], r[1], drawn);
                for (AABB d : drawn) if (d.intersects(body)) return false;
            }
        }
        return true;
    }

    public static boolean is4DPlayer(Entity e) {
        return e instanceof ServerPlayer p && Tetraform.is4D(p.level()) && ServerWorld4.getIfLoaded(p.level()) != null;
    }
}
