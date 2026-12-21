package dev.tetraform.world;

import dev.tetraform.math.BlockPos4;
import dev.tetraform.math.Direction4;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DiodeBlock;
import net.minecraft.world.level.block.ObserverBlock;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RedstoneSide;

import java.util.function.Function;

/** Which way redstone dust runs, with six horizontal directions: vanilla's rules, with W next to x and z. */
public final class Wires4 {
    private Wires4() {}

    private static boolean joins(BlockState s, Direction4 d) {
        if (d != null && (s.getBlock() instanceof DiodeBlock || s.getBlock() instanceof ObserverBlock)) {
            Direction own = AlongW.dir(d, AlongW.is(s));
            return own != null && s.shouldRedstoneWireConnectTo(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, own);
        }
        return s.shouldRedstoneWireConnectTo(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, d == null ? null : Direction.NORTH);
    }

    private static boolean conducts(BlockState s) {
        return s.isRedstoneConductor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
    }

    /** Is the side of s that faces back along d closed? A block's side towards W is its whole shape. */
    private static boolean closed(BlockState s, Direction4 d) {
        Direction own = AlongW.dir(d.opposite(), false);
        return own != null ? s.isFaceSturdy(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, own)
                : Block.isShapeFullBlock(s.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO));
    }

    /** What dust at p has to connect to on side d. */
    private static RedstoneSide side(Function<BlockPos4, BlockState> at, BlockPos4 p, Direction4 d) {
        BlockPos4 n = p.relative(d);
        BlockState s = at.apply(n);
        if (!conducts(at.apply(p.above()))) {
            boolean stands = s.getBlock() instanceof TrapDoorBlock || s.isFaceSturdy(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, Direction.UP) || s.is(Blocks.HOPPER);
            if (stands && joins(at.apply(n.above()), null)) return closed(s, d) ? RedstoneSide.UP : RedstoneSide.SIDE;
        }
        return joins(s, d) || !conducts(s) && joins(at.apply(n.below()), null) ? RedstoneSide.SIDE : RedstoneSide.NONE;
    }

    /**
     * The sides dust points to, by {@code Direction4} (vertical ones null): what it connects to, and straight on where it
     * connects to one side only. With nothing around it is the cross or the dot that its state says.
     */
    public static RedstoneSide[] sides(Function<BlockPos4, BlockState> at, BlockPos4 p, BlockState wire) {
        RedstoneSide[] r = new RedstoneSide[8];
        int axes = 0;
        for (Direction4 d : Direction4.HORIZONTAL) if ((r[d.ordinal()] = side(at, p, d)) != RedstoneSide.NONE) axes |= 1 << d.axis;
        for (Direction4 d : Direction4.HORIZONTAL) {
            if (r[d.ordinal()] == RedstoneSide.NONE && (axes == 1 << d.axis || axes == 0 && cross(wire))) r[d.ordinal()] = RedstoneSide.SIDE;
        }
        return r;
    }

    private static boolean cross(BlockState wire) {
        for (var q : RedstoneWireBlock.PROPERTY_BY_DIRECTION.values()) if (!wire.getValue(q).isConnected()) return false;
        return true;
    }
}
