package dev.tetraform.world;

import dev.tetraform.math.BlockPos4;
import dev.tetraform.math.Direction4;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.DiodeBlock;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.ObserverBlock;
import net.minecraft.world.level.block.RedstoneWallTorchBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.piston.MovingPistonBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.piston.PistonHeadBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Blocks that can point along W. Such a block has one more property, {@code along_w}: at 1 its north-south line runs
 * along W instead of z (south is ana, north is kata). Nothing else about it is new: vanilla's own code for it runs in
 * the {@link Access4#swapped sideways slice} where W stands in for z, so a piston or repeater that points along W is
 * the same machine lying in another plane.
 */
public final class AlongW {
    private AlongW() {}

    /** An integer rather than a boolean because a property's first value is the default. */
    public static final IntegerProperty PROPERTY = IntegerProperty.create("along_w", 0, 1);

    public static boolean can(Block b) {
        return b instanceof PistonBaseBlock || b instanceof PistonHeadBlock || b instanceof MovingPistonBlock || b instanceof DiodeBlock
                || b instanceof ObserverBlock || b instanceof DispenserBlock || b instanceof HopperBlock || b instanceof LeverBlock
                || b instanceof ButtonBlock || b instanceof WallTorchBlock || b instanceof RedstoneWallTorchBlock;
    }

    public static boolean can(BlockState s) {
        return s.hasProperty(PROPERTY);
    }

    public static boolean is(BlockState s) {
        return s.hasProperty(PROPERTY) && s.getValue(PROPERTY) == 1;
    }

    public static BlockState with(BlockState s, boolean alongW) {
        return s.hasProperty(PROPERTY) ? s.setValue(PROPERTY, alongW ? 1 : 0) : s;
    }

    public static Direction facing(BlockState s) {
        if (s.hasProperty(BlockStateProperties.FACING)) return s.getValue(BlockStateProperties.FACING);
        if (s.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) return s.getValue(BlockStateProperties.HORIZONTAL_FACING);
        return s.hasProperty(BlockStateProperties.FACING_HOPPER) ? s.getValue(BlockStateProperties.FACING_HOPPER) : Direction.UP;
    }

    /**
     * A state just worked out in a sideways slice (or view), as it has to be stored. A block pointing along x or y is the
     * same in both planes, except a repeater or comparator, which also has sides.
     */
    public static BlockState placed(BlockState s) {
        return can(s) && (facing(s).getAxis() == Direction.Axis.Z || s.getBlock() instanceof DiodeBlock) ? with(s, true) : s;
    }

    /** Does the block point along the line that is hidden when z ({@code alongZ}) or else W is looked along? */
    public static boolean hidden(BlockState s, boolean alongZ) {
        return can(s) && is(s) == alongZ && facing(s).getAxis() == Direction.Axis.Z;
    }

    /** Blocks that look different from the side and from the end; the rest (levers, wall torches...) are too thin to tell. */
    public static boolean cut(BlockState s) {
        Block b = s.getBlock();
        return can(s) && facing(s).getAxis() == Direction.Axis.Z && (b instanceof PistonBaseBlock || b instanceof PistonHeadBlock || b instanceof DiodeBlock
                || b instanceof ObserverBlock || b instanceof DispenserBlock);
    }

    private static final java.util.concurrent.ConcurrentHashMap<VoxelShape, VoxelShape> ACROSS = new java.util.concurrent.ConcurrentHashMap<>();

    /** A shape cut through the middle, across the line the block points along: what a slice that runs across it shows. */
    public static VoxelShape across(VoxelShape s) {
        if (s.isEmpty() || s == Shapes.block()) return s;
        return ACROSS.computeIfAbsent(s, k -> {
            VoxelShape r = Shapes.empty();
            for (AABB b : k.toAabbs()) if (b.minZ <= 0.5 && b.maxZ >= 0.5) r = Shapes.or(r, Shapes.box(b.minX, b.minY, 0, b.maxX, b.maxY, 1));
            return Block.isShapeFullBlock(r) ? Shapes.block() : r.isEmpty() ? k : r;
        });
    }

    // ------------------------------------------------------------------ the slice a block's own code runs in

    public static Access4.Mapper slice(ServerWorld4 w, BlockPos4 p, BlockState s) {
        return is(s) ? Access4.swapped(w, p.z()) : Access4.server(w, p.w() + 0.5);
    }

    public static BlockPos pos(BlockPos4 p, BlockState s) {
        return new BlockPos(p.x(), p.y(), is(s) ? p.w() : p.z());
    }

    /** A direction of the 4D world in that slice, or null if it leads out of it. */
    public static Direction dir(Direction4 d, boolean alongW) {
        return switch (d) {
            case WEST -> Direction.WEST;
            case EAST -> Direction.EAST;
            case DOWN -> Direction.DOWN;
            case UP -> Direction.UP;
            case NORTH -> alongW ? null : Direction.NORTH;
            case SOUTH -> alongW ? null : Direction.SOUTH;
            case KATA -> alongW ? Direction.NORTH : null;
            case ANA -> alongW ? Direction.SOUTH : null;
        };
    }

    public static Direction4 dir4(Direction d, boolean alongW) {
        return switch (d) {
            case WEST -> Direction4.WEST;
            case EAST -> Direction4.EAST;
            case DOWN -> Direction4.DOWN;
            case UP -> Direction4.UP;
            case NORTH -> alongW ? Direction4.KATA : Direction4.NORTH;
            case SOUTH -> alongW ? Direction4.ANA : Direction4.SOUTH;
        };
    }
}
