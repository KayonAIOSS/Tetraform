package dev.tetraform.world;

import dev.tetraform.math.BlockPos4;
import dev.tetraform.math.Direction4;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.piston.MovingPistonBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.piston.PistonHeadBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.PistonType;
import net.minecraft.world.level.material.PushReaction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a piston takes along: vanilla's PistonStructureResolver and PistonBaseBlock.moveBlocks with a fourth axis. Slime
 * and honey hold on to what is beside them along W too, so a machine can be as thick in W as in any other direction.
 */
final class Structure4 {
    private static final int MOST = 12;

    private final ServerWorld4 w;
    private final BlockPos4 piston;
    private final Direction4 facing, push;
    private final boolean extending, turned;
    private final Direction4[] around;
    private List<BlockPos4> toPush = new ArrayList<>();
    private final List<BlockPos4> toDestroy = new ArrayList<>();

    /** {@code turned}: the piston lies along W. Its own slice comes first in the order of directions, then the other axis. */
    Structure4(ServerWorld4 w, BlockPos4 piston, Direction facing, boolean turned, boolean extending) {
        this.w = w;
        this.piston = piston;
        this.facing = AlongW.dir4(facing, turned);
        this.extending = extending;
        this.turned = turned;
        push = extending ? this.facing : this.facing.opposite();
        around = new Direction4[8];
        int n = 0;
        for (Direction d : Direction.values()) around[n++] = AlongW.dir4(d, turned);
        around[6] = turned ? Direction4.NORTH : Direction4.KATA;
        around[7] = turned ? Direction4.SOUTH : Direction4.ANA;
    }

    private static BlockPos4 at(BlockPos4 p, Direction4 d, int n) {
        return p.offset(d.dx * n, d.dy * n, d.dz * n, d.dw * n);
    }

    /** Vanilla's PistonBaseBlock.isPushable. */
    private boolean pushable(BlockState s, BlockPos4 p, Direction4 dir, boolean destroyable, Direction4 connection) {
        ServerLevel l = w.serverLevel();
        if (p.y() < l.getMinY() || p.y() > l.getMaxY() || !l.getWorldBorder().isWithinBounds(Behaviors4.pos3(p))) return false;
        if (s.isAir()) return true;
        if (dir == Direction4.DOWN && p.y() == l.getMinY() || dir == Direction4.UP && p.y() == l.getMaxY()) return false;
        if (s.is(Blocks.PISTON) || s.is(Blocks.STICKY_PISTON)) {
            if (s.getValue(PistonBaseBlock.EXTENDED)) return false;
        } else {
            if (Access4.run(AlongW.slice(w, p, s), () -> s.getDestroySpeed(l, AlongW.pos(p, s))) == -1) return false;
            PushReaction r = s.getPistonPushReaction();
            if (r == PushReaction.IMMOVEABLE) return false;
            if (r == PushReaction.POPPED) return destroyable;
            if (r == PushReaction.PUSH) return dir == connection;
        }
        return !s.hasBlockEntity();
    }

    private static boolean stick(BlockState a, BlockState b) {
        return a.canStickTo(b) && b.canStickTo(a);
    }

    boolean resolve() {
        BlockPos4 start = at(piston, facing, extending ? 1 : 2);
        BlockState s = w.getBlock(start);
        if (!pushable(s, start, push, false, facing)) {
            if (!extending || s.getPistonPushReaction() != PushReaction.POPPED) return false;
            toDestroy.add(start);
            return true;
        }
        if (!line(start, push)) return false;
        for (int i = 0; i < toPush.size(); i++) if (!branches(toPush.get(i))) return false;
        return true;
    }

    private boolean line(BlockPos4 start, Direction4 dir) {
        BlockState next = w.getBlock(start);
        if (next.isAir() || !pushable(next, start, push, false, dir) || start.equals(piston) || toPush.contains(start)) return true;
        int count = 1;
        if (count + toPush.size() > MOST) return false;
        while (next.isStickyBlock()) {
            BlockPos4 p = at(start, push, -count);
            BlockState before = next;
            next = w.getBlock(p);
            if (next.isAir() || !stick(before, next) || !pushable(next, p, push, false, push.opposite()) || p.equals(piston)) break;
            if (++count + toPush.size() > MOST) return false;
        }
        int added = 0;
        for (int i = count - 1; i >= 0; i--) {
            toPush.add(at(start, push, -i));
            added++;
        }
        for (int i = 1; ; i++) {
            BlockPos4 p = at(start, push, i);
            int hit = toPush.indexOf(p);
            if (hit >= 0) {
                int n = toPush.size();
                List<BlockPos4> order = new ArrayList<>(toPush.subList(0, hit));
                order.addAll(toPush.subList(n - added, n));
                order.addAll(toPush.subList(hit, n - added));
                toPush = order;
                for (int j = 0; j <= hit + added; j++) if (!branches(toPush.get(j))) return false;
                return true;
            }
            next = w.getBlock(p);
            if (next.isAir()) return true;
            if (!pushable(next, p, push, true, push) || p.equals(piston)) return false;
            if (next.getPistonPushReaction() == PushReaction.POPPED) {
                toDestroy.add(p);
                return true;
            }
            if (toPush.size() >= MOST) return false;
            toPush.add(p);
            added++;
        }
    }

    private boolean branches(BlockPos4 from) {
        BlockState s = w.getBlock(from);
        if (!s.isStickyBlock()) return true;
        for (Direction4 d : around) {
            if (d.axis == push.axis) continue;
            BlockPos4 n = from.relative(d);
            if (stick(w.getBlock(n), s) && !line(n, d)) return false;
        }
        return true;
    }

    private void moving(BlockPos4 p, PistonType type, BlockState moved, boolean source) {
        boolean turned = facing.axis == 3;
        Direction d = AlongW.dir(facing, turned);
        BlockState s = AlongW.with(Blocks.MOVING_PISTON.defaultBlockState().setValue(MovingPistonBlock.FACING, d).setValue(MovingPistonBlock.TYPE, type), turned);
        w.setBlock(p, s, 324);
        w.putVanillaBlockEntity(p, MovingPistonBlock.newMovingBlockEntity(AlongW.pos(p, s), s, moved, d, extending, source));
    }

    private void indirect(BlockState s, BlockPos4 p) {
        if (!s.isAir()) Access4.inSlice(w, p.w() + 0.5, () -> s.updateIndirectNeighbourShapes(w.serverLevel(), Behaviors4.pos3(p), 2));
    }

    /** Is p in the slice the piston lies in? */
    private boolean inside(BlockPos4 p) {
        return turned ? p.z() == piston.z() : p.w() == piston.w();
    }

    private BlockPos flat(BlockPos4 p) {
        return new BlockPos(p.x(), p.y(), turned ? p.w() : p.z());
    }

    /** Vanilla's PistonBaseBlock.moveBlocks. */
    boolean move(boolean sticky) {
        ServerLevel l = w.serverLevel();
        Behaviors4 b = w.behaviors();
        BlockPos4 arm = piston.relative(facing);
        BlockState air = Blocks.AIR.defaultBlockState();
        if (!extending && w.getBlock(arm).is(Blocks.PISTON_HEAD)) w.setBlock(arm, air, 276);
        if (!resolve()) return false;

        // in the piston's own slice vanilla goes through these in the order of its hash map; what is beside it comes after
        Map<BlockPos, BlockPos4> left = new HashMap<>();
        Map<BlockPos4, BlockPos4> beside = new LinkedHashMap<>();
        List<BlockState> shapes = new ArrayList<>(), changed = new ArrayList<>();
        for (BlockPos4 p : toPush) {
            BlockState s = w.getBlock(p);
            shapes.add(s);
            if (inside(p)) left.put(flat(p), p);
            else beside.put(p, p);
        }
        for (int i = toDestroy.size() - 1; i >= 0; i--) {
            BlockPos4 p = toDestroy.get(i);
            BlockState s = w.getBlock(p);
            Access4.run(AlongW.slice(w, p, s), () -> {
                var q = AlongW.pos(p, s);
                Block.dropResources(s, l, q, s.hasBlockEntity() ? l.getBlockEntity(q) : null);
                Direction d = AlongW.dir(facing, AlongW.is(s));
                s.onDestroyedByPushReaction(l, q, d == null ? Direction.NORTH : d, l.getFluidState(q));
                return null;
            });
            changed.add(s);
        }
        for (int i = toPush.size() - 1; i >= 0; i--) {
            BlockPos4 from = toPush.get(i), to = from.relative(push);
            BlockState s = w.getBlock(from);
            if (inside(to)) left.remove(flat(to));
            else beside.remove(to);
            moving(to, PistonType.DEFAULT, shapes.get(i), false);
            changed.add(s);
        }
        PistonType type = sticky ? PistonType.STICKY : PistonType.DEFAULT;
        if (extending) {
            left.remove(flat(arm));
            moving(arm, type, Blocks.PISTON_HEAD.defaultBlockState().setValue(PistonHeadBlock.FACING, AlongW.dir(facing, facing.axis == 3)).setValue(PistonHeadBlock.TYPE, type), true);
        }
        List<BlockPos4> empty = new ArrayList<>(left.values());
        empty.addAll(beside.values());
        for (BlockPos4 p : empty) w.setBlock(p, air, 82);
        for (BlockPos4 p : empty) {
            indirect(shapes.get(toPush.indexOf(p)), p);
            b.shapesAround(p, 2);
        }
        int n = 0;
        for (int i = toDestroy.size() - 1; i >= 0; i--) {
            BlockPos4 p = toDestroy.get(i);
            BlockState s = changed.get(n++);
            Access4.run(AlongW.slice(w, p, s), () -> {
                s.affectNeighborsAfterRemoval(l, AlongW.pos(p, s), false);
                return null;
            });
            indirect(s, p);
            b.signalAround(p, s.getBlock(), null);
        }
        for (int i = toPush.size() - 1; i >= 0; i--) b.signalAround(toPush.get(i), changed.get(n++).getBlock(), null);
        if (extending) b.signalAround(arm, Blocks.PISTON_HEAD, null);
        return true;
    }
}
