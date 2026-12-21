package dev.tetraform.world;

import dev.tetraform.math.BlockPos4;
import dev.tetraform.math.Direction4;
import dev.tetraform.mixin.PistonMovingAccessor;
import dev.tetraform.net.Net4;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.piston.PistonHeadBlock;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * What a piston does to the bodies in its way, along any of the four axes. Vanilla's rules, in the slice the piston lies
 * in; a player is moved by their own client, which is told about every block that starts to move.
 */
public final class Pistons4 {
    private Pistons4() {}

    /** The area of a sideways slice (its z is W) in x, y, z. */
    public static AABB layer(AABB b, Access4.Mapper m) {
        double z = m.sideways();
        return new AABB(b.minX, b.minY, z + 1.0E-6, b.maxX, b.maxY, z + 1 - 1.0E-6);
    }

    /** An entity's box in a sideways slice. */
    public static AABB sideBox(Entity e) {
        AABB b = e.getBoundingBox();
        double w = W4.get(e), h = e.getBbWidth() / 2;
        return new AABB(b.minX, b.minY, w - h, b.maxX, b.maxY, w + h);
    }

    /** A moving block entity was put into the world. */
    static void started(ServerWorld4 w, BlockPos4 p, PistonMovingBlockEntity m) {
        boolean turned = AlongW.is(w.getBlock(p));
        // the piston's own parts are made from their default states: they lie the way the piston does
        if (turned && m.isSourcePiston()) ((PistonMovingAccessor) m).tetraform$setMovedState(AlongW.placed(m.getMovedState()));
        var packet = new Net4.Piston4S2C(p.asLong(), Block.getId(m.getMovedState()), AlongW.dir4(m.getDirection(), turned).ordinal(), m.isExtending(), m.isSourcePiston());
        for (ServerPlayer sp : w.players()) {
            if (ServerWorld4.state(sp).pos.distanceSqr(p.center()) < 64 * 64) PacketDistributor.sendToPlayer(sp, packet);
        }
    }

    private static double offset(PistonMovingBlockEntity m, float progress) {
        return m.isExtending() ? progress - 1 : 1 - progress;
    }

    /** The state whose shape pushes: a piston pulling its head in pushes with the head. */
    public static BlockState pushing(BlockState moved, boolean extending, boolean source) {
        if (extending || !source || !(moved.getBlock() instanceof PistonBaseBlock)) return moved;
        return AlongW.with(Blocks.PISTON_HEAD.defaultBlockState().setValue(PistonHeadBlock.FACING, moved.getValue(PistonBaseBlock.FACING)), AlongW.is(moved));
    }

    private static AABB swept(AABB b, Direction d, double by) {
        return b.expandTowards(d.getStepX() * by, d.getStepY() * by, d.getStepZ() * by);
    }

    /** How far a body has to go in direction d to be clear of an area. */
    public static double clear(AABB area, Direction d, AABB body) {
        return switch (d) {
            case EAST -> area.maxX - body.minX;
            case WEST -> body.maxX - area.minX;
            case UP -> area.maxY - body.minY;
            case DOWN -> body.maxY - area.minY;
            case SOUTH -> area.maxZ - body.minZ;
            case NORTH -> body.maxZ - area.minZ;
        };
    }

    public static void push(Access4.Mapper m, BlockPos pos, float progress, PistonMovingBlockEntity self) {
        float was = ((PistonMovingAccessor) self).tetraform$progress();
        double step = progress - was;
        Direction d = self.getMovementDirection(), dir = self.getDirection();
        VoxelShape shape = pushing(self.getMovedState(), self.isExtending(), self.isSourcePiston()).getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        if (shape.isEmpty()) return;
        double o = offset(self, was);
        Vec3 at = new Vec3(pos.getX() + dir.getStepX() * o, pos.getY() + dir.getStepY() * o, pos.getZ() + dir.getStepZ() * o);
        boolean side = !Double.isNaN(m.sideways()), slime = self.getMovedState().isSlimeBlock();
        for (Entity e : m.world().serverLevel().getEntities((Entity) null, swept(shape.bounds().move(at), d, step), x -> !(x instanceof ServerPlayer))) {
            if (e.getPistonPushReaction() == PushReaction.IGNORE_ENTITY) continue;
            if (slime && e.canSimulateMovement()) {
                if (side && d.getAxis() == Direction.Axis.Z) {
                    m.world().throwW(e, d.getStepZ());
                } else {
                    Vec3 v = e.getDeltaMovement();
                    e.setDeltaMovement(d.getAxis() == Direction.Axis.X ? d.getStepX() : v.x, d.getAxis() == Direction.Axis.Y ? d.getStepY() : v.y,
                            d.getAxis() == Direction.Axis.Z ? d.getStepZ() : v.z);
                }
            }
            double by = 0;
            AABB body = side ? sideBox(e) : e.getBoundingBox();
            for (AABB part : shape.toAabbs()) {
                AABB area = swept(part.move(at), d, step);
                if (area.intersects(body)) by = Math.max(by, clear(area, d, body));
            }
            if (by > 0) move(m, e, d, Math.min(by, step) + 0.01);
        }
    }

    /** Honey takes along what stands on it. */
    public static void carry(Access4.Mapper m, BlockPos pos, float progress, PistonMovingBlockEntity self) {
        Direction d = self.getMovementDirection(), dir = self.getDirection();
        if (!self.getMovedState().is(Blocks.HONEY_BLOCK) || !d.getAxis().isHorizontal()) return;
        float was = ((PistonMovingAccessor) self).tetraform$progress();
        double o = offset(self, was), top = self.getMovedState().getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).max(Direction.Axis.Y);
        AABB on = new AABB(0, top, 0, 1, 1.5000010000000001, 1).move(pos.getX() + dir.getStepX() * o, pos.getY(), pos.getZ() + dir.getStepZ() * o);
        for (Entity e : m.world().serverLevel().getEntities((Entity) null, on, x -> !(x instanceof ServerPlayer) && x.getPistonPushReaction() == PushReaction.PUSH_PULL && x.onGround())) {
            move(m, e, d, progress - was);
        }
    }

    private static void move(Access4.Mapper m, Entity e, Direction d, double by) {
        if (!Double.isNaN(m.sideways()) && d.getAxis() == Direction.Axis.Z) {
            m.world().slideW(e, d.getStepZ() * by);
            return;
        }
        // the body goes through its own layer
        Access4.inSlice(m.world(), W4.get(e), () -> {
            Vec3 from = e.position();
            e.move(MoverType.PISTON, new Vec3(d.getStepX() * by, d.getStepY() * by, d.getStepZ() * by));
            e.applyEffectsFromBlocks(from, e.position());
            e.removeLatestMovementRecording();
        });
    }

    /** Can the piston at pos (in the slice m) push what is in front of it? */
    public static boolean canPush(Access4.Mapper m, BlockPos pos, Direction facing) {
        return new Structure4(m.world(), m.at(pos.getX(), pos.getY(), pos.getZ()), facing, !Double.isNaN(m.sideways()), true).resolve();
    }

    public static boolean moveBlocks(Access4.Mapper m, BlockPos pos, Direction facing, boolean extending, boolean sticky) {
        return new Structure4(m.world(), m.at(pos.getX(), pos.getY(), pos.getZ()), facing, !Double.isNaN(m.sideways()), extending).move(sticky);
    }

    /** The direction a moving block goes in. */
    public static Direction4 movement(Direction4 facing, boolean extending) {
        return extending ? facing : facing.opposite();
    }
}
