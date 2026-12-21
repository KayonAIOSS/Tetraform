package dev.tetraform.world;

import dev.tetraform.math.BlockPos4;
import dev.tetraform.math.Direction4;
import dev.tetraform.mixin.FlowingFluidAccessor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CommandBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.RedstoneTorchBlock;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What blocks do in four dimensions. Every block runs its own vanilla code in its own W slice; this class adds the two
 * neighbours vanilla doesn't know about (one step along W either way) and does the three things that spread through
 * space itself, because they have six horizontal directions here instead of four:
 * <ul>
 *   <li><b>Fluids</b>: vanilla's {@code FlowingFluid} rules, step for step.</li>
 *   <li><b>Redstone dust</b>: one connected network at a time, fed by vanilla's own signals.</li>
 *   <li><b>Signals</b> along W, for every block that asks whether it is powered.</li>
 * </ul>
 */
public final class Behaviors4 {
    private final ServerWorld4 world;

    public Behaviors4(ServerWorld4 world) {
        this.world = world;
    }

    private BlockState get(BlockPos4 p) {
        return world.getBlock(p);
    }

    private ServerLevel level() {
        return world.serverLevel();
    }

    /** Blocks whose reaction to their surroundings is done here rather than by their vanilla code. */
    public static boolean custom4D(Block b) {
        return b instanceof LiquidBlock || b instanceof RedstoneWireBlock || b instanceof CommandBlock;
    }

    static BlockPos pos3(BlockPos4 p) {
        return new BlockPos(p.x(), p.y(), p.z());
    }

    /** Runs a block's own code in its own slice: the W layer it is in, or the sideways one if it points along W. */
    private <T> T own(BlockPos4 p, BlockState s, java.util.function.Function<BlockPos, T> f) {
        return Access4.run(AlongW.slice(world, p, s), () -> f.apply(AlongW.pos(p, s)));
    }

    private void act(BlockPos4 p, BlockState s, java.util.function.Consumer<BlockPos> f) {
        own(p, s, q -> {
            f.accept(q);
            return null;
        });
    }

    // ------------------------------------------------------------------ dispatch

    /** The orders vanilla goes through neighbours in, with W last ({@code Direction4.VALUES} is its order for signals). */
    private static final Direction4[] SHAPE_ORDER = {Direction4.WEST, Direction4.EAST, Direction4.NORTH, Direction4.SOUTH, Direction4.DOWN, Direction4.UP, Direction4.KATA, Direction4.ANA};
    private static final Direction4[] FLOW_ORDER = {Direction4.NORTH, Direction4.SOUTH, Direction4.WEST, Direction4.EAST, Direction4.KATA, Direction4.ANA};

    private record Update(BlockPos4 pos, BlockPos4 from, Block block, boolean shape, int flags) {}

    /** What is left to do, next on top; and what the update that is running right now has added. */
    private final ArrayDeque<Update> stack = new ArrayDeque<>();
    private final List<Update> added = new ArrayList<>();
    private boolean updating;

    /** Neighbour updates run one after another in vanilla's order (its CollectingNeighborUpdater), however long the chain. */
    private void enqueue(Update u) {
        added.add(u);
        if (updating) return;
        updating = true;
        try {
            for (int left = 1_000_000; left > 0; left--) {
                for (int i = added.size() - 1; i >= 0; i--) stack.push(added.get(i));
                added.clear();
                Update n = stack.poll();
                if (n == null) break;
                run(n);
            }
        } finally {
            stack.clear();
            added.clear();
            updating = false;
        }
    }

    /** A block was replaced: its departure and arrival, then its eight neighbours, as vanilla's update flags ask for. */
    public void onChanged(BlockPos4 p, BlockState old, BlockState now, int flags) {
        boolean other = old.getBlock() != now.getBlock(), piston = (flags & Block.UPDATE_MOVE_BY_PISTON) != 0;
        boolean signals = (flags & Block.UPDATE_NEIGHBORS) != 0, shapes = (flags & Block.UPDATE_KNOWN_SHAPE) == 0;
        boolean dust = now.getBlock() instanceof RedstoneWireBlock, wasDust = old.getBlock() instanceof RedstoneWireBlock;
        if ((signals || piston) && (other || now.getBlock() instanceof net.minecraft.world.level.block.BaseRailBlock)) {
            if (wasDust) dustGone(p);
            else if (!old.isAir()) act(p, old, q -> old.affectNeighborsAfterRemoval(level(), q, piston));
        }
        if (get(p).getBlock() != now.getBlock()) return;
        if ((flags & Block.UPDATE_SKIP_ON_PLACE) == 0) {
            if (now.getBlock() instanceof LiquidBlock) {
                if (!mix(p, now)) scheduleFluid(p, now.getFluidState());
                if (get(p) == now) bubbles(p, now);
            } else if (dust) {
                if (other) updateWireNetwork(p);
            } else if (now.getBlock() instanceof CommandBlock) {
                commandBlockNeighbor(p, now);
            } else if (!now.isAir()) {
                // vanilla's onPlace: fire lights nether portals, sand starts to fall, repeaters pass their signal on...
                act(p, now, q -> now.onPlace(level(), q, old, piston));
                if (now.getBlock() instanceof BaseFireBlock && get(p) == now) lightSidewaysPortal(p);
            }
        }
        if (get(p) != now) return;
        if (signals) {
            signalAround(p, old.getBlock(), null);
            if (now.hasAnalogOutputSignal()) {
                Access4.inSlice(world, p.w() + 0.5, () -> level().updateNeighbourForOutputSignal(pos3(p), now.getBlock()));
            }
        }
        if (!shapes) return;
        int f = flags & ~(Block.UPDATE_NEIGHBORS | Block.UPDATE_SUPPRESS_DROPS);
        if ((wasDust || dust) && other) {
            BlockState wire = dust ? now : old;
            Access4.inSlice(world, p.w() + 0.5, () -> wire.updateIndirectNeighbourShapes(level(), pos3(p), f, 511));
        }
        for (Direction4 d : SHAPE_ORDER) enqueue(new Update(p.relative(d), p, now.getBlock(), true, f));
    }

    /** Vanilla's updateNeighborsAt: the eight blocks around {@code p} look at their signals again. */
    public void signalAround(BlockPos4 p, Block block, BlockPos4 skip) {
        for (Direction4 d : Direction4.VALUES) {
            BlockPos4 n = p.relative(d);
            if (!n.equals(skip) && !get(n).isAir()) enqueue(new Update(n, p, block, false, 0));
        }
    }

    public void signalAt(BlockPos4 p, Block block) {
        enqueue(new Update(p, p, block, false, 0));
    }

    /** Vanilla's updateNeighbourShapes: the eight blocks around p look at its shape again. */
    void shapesAround(BlockPos4 p, int flags) {
        for (Direction4 d : SHAPE_ORDER) shapeAt(p.relative(d), p, flags);
    }

    /** One block's shape is checked against one neighbour. */
    public void shapeAt(BlockPos4 p, BlockPos4 from, int flags) {
        enqueue(new Update(p, from, get(from).getBlock(), true, flags));
    }

    private void run(Update u) {
        BlockPos4 p = u.pos, from = u.from;
        BlockState s = get(p);
        if (s.isAir() || p.y() < 0) return;
        Block b = s.getBlock();
        if (b == Blocks.NETHER_PORTAL) {
            if (u.shape) portalNeighbor(p, from, s);
        } else if (b instanceof LiquidBlock) {
            if (u.shape) {
                if (s.getFluidState().isSource() || get(from).getFluidState().isSource()) scheduleFluid(p, s.getFluidState());
                if (from.y() < p.y()) bubbles(p, s);
            } else {
                if (!mix(p, s)) scheduleFluid(p, s.getFluidState());
                if (get(p) == s) bubbles(p, s);
            }
        } else if (b instanceof CommandBlock) {
            commandBlockNeighbor(p, s);
        } else if (u.shape) {
            BlockState shaped = reshape(p, from, s);
            if (shaped != s) act(p, s, q -> Block.updateOrDestroy(s, shaped, level(), q, u.flags));
        } else if (b instanceof RedstoneWireBlock) {
            if (Access4.inSlice(world, p.w() + 0.5, () -> s.canSurvive(level(), pos3(p)))) updateWireNetwork(p);
            else Access4.inSlice(world, p.w() + 0.5, () -> {
                Block.dropResources(s, level(), pos3(p));
                level().removeBlock(pos3(p), false);
            });
        } else {
            act(p, s, q -> s.handleNeighborChanged(level(), q, u.block, null, false));
        }
    }

    /** Dust was taken away: what it fed, next to it, up and down slopes and through blocks, looks again. */
    private void dustGone(BlockPos4 p) {
        for (BlockPos4 n : wiresAround(p)) if (wire(n)) updateWireNetwork(n);
        for (Direction4 d : Direction4.VALUES) signalAround(p.relative(d), Blocks.REDSTONE_WIRE, p);
    }

    /**
     * Vanilla's updateShape (fences and stairs connect, unsupported torches break off, waterlogged blocks flow). A torch,
     * ladder or bed placed while looking along W holds on to the block beside it along W, so what vanilla would break
     * for want of a z neighbour stays if the same block is content with its W neighbour, and the other way round.
     */
    private BlockState reshape(BlockPos4 p, BlockPos4 from, BlockState s) {
        boolean turned = AlongW.is(s);
        int across = turned ? from.z() - p.z() : from.w() - p.w();
        if (across == 0) {
            Direction dir = Direction.getNearest(from.x() - p.x(), from.y() - p.y(), turned ? from.w() - p.w() : from.z() - p.z(), null);
            if (dir == null) return s;
            BlockState r = own(p, s, q -> s.updateShape(level(), level(), q, dir, AlongW.pos(from, s), get(from), world.random()));
            return r.isAir() && content(p, s) ? s : r;
        }
        if (!s.getFluidState().isEmpty()) scheduleFluid(p, s.getFluidState());
        if (!sided(s) || content(p, s)) return s;
        return s.getFluidState().createLegacyBlock();
    }

    /** Can this block be attached to, or joined with, what is north or south of it? */
    static boolean sided(BlockState s) {
        if (s.getBlock() instanceof BedBlock) return true;
        if (AlongW.is(s)) return false; // it knows which way it lies
        if (!s.hasProperty(BlockStateProperties.HORIZONTAL_FACING) || s.getValue(BlockStateProperties.HORIZONTAL_FACING).getAxis() != Direction.Axis.Z) return false;
        return !s.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).equals(Shapes.block());
    }

    /** Is the block properly held where it is, with z taken as it is or with W in its place? */
    private boolean content(BlockPos4 p, BlockState s) {
        if (!sided(s)) return false;
        return content1(p, s, Access4.server(world, p.w() + 0.5), p.z()) || content1(p, s, Access4.swapped(world, p.z()), p.w());
    }

    private boolean content1(BlockPos4 p, BlockState s, Access4.Mapper m, int third) {
        BlockPos q = new BlockPos(p.x(), p.y(), third);
        return Access4.run(m, () -> {
            if (s.getBlock() instanceof BedBlock) {
                Direction f = s.getValue(BedBlock.FACING);
                BlockState o = level().getBlockState(q.relative(s.getValue(BedBlock.PART) == BedPart.FOOT ? f : f.getOpposite()));
                return o.is(s.getBlock()) && o.getValue(BedBlock.PART) != s.getValue(BedBlock.PART) && o.getValue(BedBlock.FACING) == f;
            }
            return s.canSurvive(level(), q);
        });
    }

    /** The other half of a bed that lies along W, or null. */
    BlockPos4 bedHeadAlongW(BlockPos4 p, BlockState s) {
        Direction f = s.getValue(BedBlock.FACING);
        if (s.getValue(BedBlock.PART) != BedPart.FOOT || f.getAxis() != Direction.Axis.Z) return null;
        BlockPos4 o = p.offset(0, 0, 0, f.getStepZ());
        BlockState os = get(o), z = get(p.offset(0, 0, f.getStepZ(), 0));
        if (z.is(s.getBlock()) && z.getValue(BedBlock.PART) == BedPart.HEAD && z.getValue(BedBlock.FACING) == f) return null;
        return os.is(s.getBlock()) && os.getValue(BedBlock.PART) == BedPart.HEAD && os.getValue(BedBlock.FACING) == f ? o : null;
    }

    public void scheduledTick(BlockPos4 p) {
        BlockState s = get(p);
        if (s.getBlock() instanceof CommandBlock) tickCommandBlock(p, s);
        else if (!s.isAir()) act(p, s, q -> s.tick(level(), q, world.random()));
    }

    // ------------------------------------------------------------------ nether portals

    private static boolean portalDimension(net.minecraft.world.level.Level l) {
        return l.dimension() == net.minecraft.world.level.Level.OVERWORLD || l.dimension() == net.minecraft.world.level.Level.NETHER;
    }

    /**
     * Fire that didn't light a portal in its own slice may sit in a frame built in the w-y plane (a portal turned a
     * quarter turn into W). Vanilla's frame check runs in a sideways slice where W stands in for z; the portal
     * blocks it creates have axis z (thin along x), which is exactly that sheet seen from either view.
     */
    private void lightSidewaysPortal(BlockPos4 p) {
        var level = world.serverLevel();
        if (!portalDimension(level)) return;
        BlockPos vp = new BlockPos(p.x(), p.y(), p.w());
        Access4.run(Access4.swapped(world, p.z()), () -> {
            var shape = net.minecraft.world.level.portal.PortalShape.findAnyShape(level, vp, Direction.Axis.Z);
            if (shape.isValid() && !shape.isComplete()) shape.createPortalBlocks(level);
            return null;
        });
    }

    private boolean portalComplete(BlockPos4 p, Direction.Axis axis, boolean sideways) {
        var level = world.serverLevel();
        if (sideways) {
            return Access4.run(Access4.swapped(world, p.z()), () -> net.minecraft.world.level.portal.PortalShape
                    .findAnyShape(level, new BlockPos(p.x(), p.y(), p.w()), axis).isComplete());
        }
        return Access4.inSlice(world, p.w() + 0.5, () -> net.minecraft.world.level.portal.PortalShape.findAnyShape(level, pos3(p), axis).isComplete());
    }

    /**
     * Vanilla's "a nether portal breaks when its frame does", in 4D. A portal with axis x spans x and y; one with
     * axis z spans z and y, or W and y when it was lit sideways. Changes beside the sheet (across it) never matter.
     */
    private void portalNeighbor(BlockPos4 p, BlockPos4 from, BlockState s) {
        if (get(from).is(Blocks.NETHER_PORTAL)) return;
        int dx = from.x() - p.x(), dz = from.z() - p.z(), dw = from.w() - p.w();
        var axis = s.getValue(net.minecraft.world.level.block.NetherPortalBlock.AXIS);
        boolean keep;
        if (axis == Direction.Axis.X) keep = dz != 0 || dw != 0 || portalComplete(p, axis, false);
        else keep = dx != 0 || portalComplete(p, axis, false) || portalComplete(p, axis, true);
        if (!keep) world.setBlock(p, Level4.AIR, true);
    }

    // ------------------------------------------------------------------ fluids

    private void scheduleFluid(BlockPos4 p, FluidState f) {
        if (!f.isEmpty()) world.scheduleFluid(p, f.getType(), f.getType().getTickDelay(level()));
    }

    /** Water on soul sand or magma turns into a bubble column. */
    private void bubbles(BlockPos4 p, BlockState s) {
        FluidState f = s.getFluidState();
        if (!f.isSource() || !f.is(net.minecraft.tags.FluidTags.BUBBLE_COLUMN_CAN_OCCUPY)) return;
        BlockState below = get(p.below());
        if (below.is(BlockTags.ENABLES_BUBBLE_COLUMN_DRAG_DOWN) || below.is(BlockTags.ENABLES_BUBBLE_COLUMN_PUSH_UP)) world.schedule(p, 20);
    }

    /** Lava next to water (obsidian, cobblestone) or to blue ice on soul soil (basalt), and modded mixtures. */
    private boolean mix(BlockPos4 p, BlockState s) {
        if (Access4.inSlice(world, p.w() + 0.5, () -> net.neoforged.neoforge.fluids.FluidInteractionRegistry.canInteract(level(), pos3(p)))) return true;
        if (!isLava(s.getFluidState())) return false;
        for (Direction4 d : new Direction4[]{Direction4.KATA, Direction4.ANA}) {
            BlockState n = get(p.relative(d));
            BlockState to = null;
            if (n.getFluidState().is(net.minecraft.tags.FluidTags.WATER)) {
                to = s.getFluidState().isSource() ? Blocks.OBSIDIAN.defaultBlockState() : Blocks.COBBLESTONE.defaultBlockState();
            } else if (n.is(Blocks.BLUE_ICE) && get(p.below()).is(Blocks.SOUL_SOIL)) {
                to = Blocks.BASALT.defaultBlockState();
            }
            if (to == null) continue;
            world.setBlock(p, to, true);
            Access4.inSlice(world, p.w() + 0.5, () -> level().levelEvent(1501, pos3(p), 0));
            return true;
        }
        return false;
    }

    private static boolean isLava(FluidState f) {
        return f.is(Fluids.LAVA) || f.is(Fluids.FLOWING_LAVA);
    }

    /** {@code FlowingFluid.tick} in 4D, also for the water in waterlogged blocks. */
    public void fluidTick(BlockPos4 p) {
        BlockState s = get(p);
        FluidState f = s.getFluidState();
        if (!(f.getType() instanceof FlowingFluid type)) return;
        FlowingFluidAccessor a = (FlowingFluidAccessor) type;
        if (!f.isSource()) {
            FluidState next = newLiquid(type, a, p, s);
            FluidState was = f;
            if (next.isEmpty()) {
                f = next;
                s = Level4.AIR;
                world.setBlock(p, s, true);
            } else if (next != f) {
                int delay = a.tetraform$spreadDelay(level(), pos3(p), was, next);
                f = next;
                s = next.createLegacyBlock();
                world.setBlock(p, s, true);
                world.scheduleFluid(p, f.getType(), delay);
            }
        }
        spread(type, a, p, s, f);
    }

    private boolean same(FlowingFluid type, FluidState f) {
        return f.getType().isSame(type);
    }

    private boolean source(FlowingFluid type, FluidState f) {
        return same(type, f) && f.isSource();
    }

    private void spread(FlowingFluid type, FlowingFluidAccessor a, BlockPos4 p, BlockState s, FluidState f) {
        if (f.isEmpty()) return;
        BlockPos4 below = p.below();
        BlockState bs = get(below);
        FluidState bf = bs.getFluidState();
        if (below.y() >= 0 && mayPass(type, p, s, Direction4.DOWN, below, bs, bf)) {
            FluidState nf = newLiquid(type, a, below, bs);
            if (bf.canBeReplacedWith(level(), pos3(below), nf.getType(), Direction.DOWN) && holds(below, bs, nf.getType())) {
                spreadTo(a, below, bs, Direction4.DOWN, nf);
                int sources = 0;
                for (Direction4 d : Direction4.HORIZONTAL) if (source(type, get(p.relative(d)).getFluidState())) sources++;
                if (sources >= 3) toSides(type, a, p, s, f);
                return;
            }
        }
        if (f.isSource() || !waterHole(type, p, s, below, bs)) toSides(type, a, p, s, f);
    }

    private void toSides(FlowingFluid type, FlowingFluidAccessor a, BlockPos4 p, BlockState s, FluidState f) {
        int amount = f.getAmount() - a.tetraform$dropOff(level());
        if (f.getValue(FlowingFluid.FALLING)) amount = 7;
        if (amount <= 0) return;
        for (Map.Entry<Direction4, FluidState> e : directions(type, a, p, s).entrySet()) {
            BlockPos4 n = p.relative(e.getKey());
            spreadTo(a, n, get(n), e.getKey(), e.getValue());
        }
    }

    private void spreadTo(FlowingFluidAccessor a, BlockPos4 p, BlockState s, Direction4 d, FluidState f) {
        Direction d3 = d == Direction4.DOWN ? Direction.DOWN : Direction.NORTH;
        Access4.inSlice(world, p.w() + 0.5, () -> a.tetraform$spreadTo(level(), pos3(p), s, d3, f));
    }

    private FluidState newLiquid(FlowingFluid type, FlowingFluidAccessor a, BlockPos4 p, BlockState s) {
        int highest = 0, sources = 0;
        for (Direction4 d : Direction4.HORIZONTAL) {
            BlockPos4 n = p.relative(d);
            BlockState ns = get(n);
            FluidState nf = ns.getFluidState();
            if (!same(type, nf) || !throughWall(d, s, ns)) continue;
            if (nf.isSource() && Access4.inSlice(world, n.w() + 0.5, () -> net.neoforged.neoforge.event.EventHooks.canCreateFluidSource(level(), pos3(n), ns))) sources++;
            highest = Math.max(highest, nf.getAmount());
        }
        if (sources >= 2) {
            BlockState below = get(p.below());
            if (below.isSolid() || source(type, below.getFluidState())) return type.getSource(false);
        }
        BlockState above = get(p.above());
        if (same(type, above.getFluidState()) && throughWall(Direction4.UP, s, above)) return type.getFlowing(8, true);
        int amount = highest - a.tetraform$dropOff(level());
        return amount <= 0 ? Fluids.EMPTY.defaultFluidState() : type.getFlowing(amount, false);
    }

    /** Does fluid get from one block into the next one, past their shapes? */
    private static boolean throughWall(Direction4 d, BlockState from, BlockState to) {
        if (d.dw == 0) {
            return FlowingFluidAccessor.tetraform$throughWall(dir3(d), EmptyBlockGetter.INSTANCE, BlockPos.ZERO, from, BlockPos.ZERO, to);
        }
        // the side towards W of a block is its whole shape: it is shut where the two shapes together fill the cube
        VoxelShape a = from.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO), b = to.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        if (a == Shapes.block() || b == Shapes.block()) return false;
        if (a.isEmpty() || b.isEmpty()) return !Block.isShapeFullBlock(a) && !Block.isShapeFullBlock(b);
        return !Block.isShapeFullBlock(Shapes.or(a, b));
    }

    private boolean holds(BlockPos4 p, BlockState s, Fluid f) {
        return !(s.getBlock() instanceof LiquidBlockContainer c)
                || Access4.inSlice(world, p.w() + 0.5, () -> c.canPlaceLiquid(null, level(), pos3(p), s, f));
    }

    private static boolean holdsAny(BlockState s) {
        return s.getBlock() instanceof LiquidBlockContainer || s.is(BlockTags.WASHED_AWAY_BY_FLUIDS);
    }

    private boolean mayPass(FlowingFluid type, BlockPos4 from, BlockState fs, Direction4 d, BlockPos4 to, BlockState ts, FluidState tf) {
        return !source(type, tf) && holdsAny(ts) && throughWall(d, fs, ts);
    }

    private boolean waterHole(FlowingFluid type, BlockPos4 top, BlockState ts, BlockPos4 bottom, BlockState bs) {
        if (bottom.y() < 0 || !throughWall(Direction4.DOWN, ts, bs)) return false;
        return same(type, bs.getFluidState()) || holdsAny(bs) && holds(bottom, bs, type.getFlowing());
    }

    private boolean hole(FlowingFluid type, BlockPos4 p, BlockState s) {
        BlockPos4 below = p.below();
        return waterHole(type, p, s, below, get(below));
    }

    /**
     * Where a fluid goes sideways: only towards the nearest drop within its reach, or every way if there is none.
     * Vanilla tries every path from every side; one search outward that remembers which first steps lead to each cell
     * finds the same answer, and in 4D there would be 6 x 5 x 5 x 5 x 5 paths.
     */
    private Map<Direction4, FluidState> directions(FlowingFluid type, FlowingFluidAccessor a, BlockPos4 p, BlockState s) {
        Direction4[] dirs = FLOW_ORDER;
        FluidState[] into = new FluidState[dirs.length];
        Map<BlockPos4, Integer> seen = new HashMap<>(), ring = new HashMap<>();
        int found = 0, open = 0;
        seen.put(p, 0);
        for (int i = 0; i < dirs.length; i++) {
            BlockPos4 n = p.relative(dirs[i]);
            BlockState ns = get(n);
            if (!mayPass(type, p, s, dirs[i], n, ns, ns.getFluidState())) continue;
            FluidState nf = newLiquid(type, a, n, ns);
            if (!holds(n, ns, nf.getType())) continue;
            into[i] = nf;
            open |= 1 << i;
            if (hole(type, n, ns)) found |= 1 << i;
            seen.put(n, 1 << i);
            ring.put(n, 1 << i);
        }
        int reach = a.tetraform$slopeFindDistance(level());
        for (int depth = 1; found == 0 && depth <= reach && !ring.isEmpty() && (open & open - 1) != 0; depth++) {
            Map<BlockPos4, Integer> next = new HashMap<>();
            for (Map.Entry<BlockPos4, Integer> e : ring.entrySet()) {
                BlockPos4 c = e.getKey();
                BlockState cs = get(c);
                for (int i = 0; i < dirs.length; i++) {
                    BlockPos4 n = c.relative(dirs[i]);
                    if (seen.containsKey(n)) continue;
                    BlockState ns = get(n);
                    if (!mayPass(type, c, cs, dirs[i], n, ns, ns.getFluidState()) || !holds(n, ns, type.getFlowing())) continue;
                    if (hole(type, n, ns)) found |= e.getValue();
                    next.merge(n, e.getValue(), (x, y) -> x | y);
                }
            }
            seen.putAll(next);
            ring = next;
        }
        Map<Direction4, FluidState> out = new LinkedHashMap<>();
        for (int i = 0; i < dirs.length; i++) {
            if ((open >> i & 1) == 0 || found != 0 && (found >> i & 1) == 0) continue;
            BlockPos4 n = p.relative(dirs[i]);
            if (get(n).getFluidState().canBeReplacedWith(level(), pos3(n), into[i].getType(), Direction.NORTH)) out.put(dirs[i], into[i]);
        }
        return out;
    }

    // ------------------------------------------------------------------ redstone

    /**
     * The signal the block at {@code n} gives to whoever asks from the other end of {@code d} (vanilla's convention: d
     * leads from the asker to n). Its own code answers for the directions of the slice it lies in; along the fourth it
     * gives what it gives to at least three of its four sides (levers, torches, redstone blocks, pressure plates), while
     * what only points one way (repeaters, comparators, observers) gives nothing there.
     */
    private int gives(BlockPos4 n, Direction4 d, boolean direct) {
        BlockState s = get(n);
        if (s.isAir()) return 0;
        if (s.getBlock() instanceof RedstoneWireBlock && d.axis != 1) {
            int power = s.getValue(RedstoneWireBlock.POWER);
            return power > 0 && s.isSignalSource() && Wires4.sides(world::getBlock, n, s)[d.opposite().ordinal()].isConnected() ? power : 0;
        }
        Direction in = AlongW.dir(d, AlongW.is(s));
        if (in != null) return own(n, s, q -> direct ? s.getDirectSignal(level(), q, in) : s.getSignal(level(), q, in));
        if (!s.isSignalSource()) return 0;
        if (s.getBlock() instanceof RedstoneTorchBlock) return !direct && s.getValue(BlockStateProperties.LIT) ? 15 : 0;
        return own(n, s, q -> {
            int[] v = new int[4];
            int i = 0;
            for (Direction e : Direction.Plane.HORIZONTAL) v[i++] = direct ? s.getDirectSignal(level(), q, e) : s.getSignal(level(), q, e);
            java.util.Arrays.sort(v);
            return v[1];
        });
    }

    /** Vanilla's getDirectSignal, along any of the eight directions. */
    public int direct(BlockPos4 n, Direction4 d) {
        return gives(n, d, true);
    }

    /** Vanilla's getDirectSignalTo: strong power into p from all eight sides. */
    public int directTo(BlockPos4 p) {
        int best = 0;
        for (Direction4 d : Direction4.VALUES) if ((best = Math.max(best, gives(p.relative(d), d, true))) >= 15) break;
        return best;
    }

    /** Vanilla's getSignal: what comes out of n, through it as well if it is solid. */
    public int signal(BlockPos4 n, Direction4 d) {
        BlockState s = get(n);
        if (s.isAir()) return 0;
        int v = gives(n, d, false);
        if (v >= 15) return v;
        Direction in = AlongW.dir(d, AlongW.is(s));
        boolean through = own(n, s, q -> s.shouldCheckWeakPower(level(), q, in == null ? Direction.NORTH : in));
        return through ? Math.max(v, directTo(n)) : v;
    }

    /** Vanilla's getBestNeighborSignal, from all eight sides. */
    public int bestAround(BlockPos4 p) {
        int best = 0;
        for (Direction4 d : Direction4.VALUES) if ((best = Math.max(best, signal(p.relative(d), d))) >= 15) break;
        return best;
    }

    private static final Direction4[] ACROSS_W = {Direction4.KATA, Direction4.ANA}, ACROSS_Z = {Direction4.NORTH, Direction4.SOUTH};

    /** Is there power on the two sides of p that lead out of a W layer, or out of a sideways slice? */
    public boolean poweredAcross(BlockPos4 p, boolean sideways) {
        for (Direction4 d : sideways ? ACROSS_Z : ACROSS_W) if (signal(p.relative(d), d) > 0) return true;
        return false;
    }

    /** The two neighbours across the slice m look at the block at pos again (vanilla's own code told the other six). */
    public void shapesAcross(Access4.Mapper m, BlockPos pos, int flags) {
        BlockPos4 p = m.at(pos.getX(), pos.getY(), pos.getZ());
        for (Direction4 d : Double.isNaN(m.sideways()) ? ACROSS_W : ACROSS_Z) shapeAt(p.relative(d), p, flags);
    }

    private boolean wire(BlockPos4 p) {
        return get(p).getBlock() instanceof RedstoneWireBlock;
    }

    private boolean conducts(BlockPos4 p) {
        BlockState s = get(p);
        return !s.isAir() && s.isRedstoneConductor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
    }

    /** Every piece of dust one step away, sideways or one block up or down. */
    private List<BlockPos4> wiresAround(BlockPos4 p) {
        List<BlockPos4> out = new ArrayList<>(18);
        for (Direction4 d : Direction4.HORIZONTAL) for (int dy = -1; dy <= 1; dy++) {
            BlockPos4 q = p.relative(d).offset(0, dy, 0, 0);
            if (wire(q)) out.add(q);
        }
        return out;
    }

    /** Vanilla's rule for what dust at {@code to} takes power from: up a solid block, and down past anything else. */
    private boolean feeds(BlockPos4 from, BlockPos4 to) {
        int dy = from.y() - to.y();
        if (dy == 0) return true;
        BlockPos4 beside = new BlockPos4(from.x(), to.y(), from.z(), from.w());
        return dy > 0 ? conducts(beside) && !conducts(to.above()) : !conducts(beside);
    }

    /** Works out a whole connected net of dust at once: sources first, then 15 down to 1. */
    private void updateWireNetwork(BlockPos4 start) {
        Set<BlockPos4> net = new LinkedHashSet<>();
        ArrayDeque<BlockPos4> todo = new ArrayDeque<>();
        todo.add(start);
        net.add(start);
        while (!todo.isEmpty() && net.size() < 8192) for (BlockPos4 n : wiresAround(todo.poll())) if (net.add(n)) todo.add(n);
        Map<BlockPos4, Integer> power = new HashMap<>();
        List<List<BlockPos4>> buckets = new ArrayList<>();
        for (int i = 0; i <= 15; i++) buckets.add(new ArrayList<>());
        for (BlockPos4 w : net) {
            RedstoneWireBlock b = (RedstoneWireBlock) get(w).getBlock();
            int src = Access4.inSlice(world, w.w() + 0.5, () -> b.getBlockSignal(level(), pos3(w)));
            power.put(w, src);
            if (src > 0) buckets.get(src).add(w);
        }
        for (int lvl = 15; lvl > 1; lvl--) {
            List<BlockPos4> at = buckets.get(lvl);
            for (int i = 0; i < at.size(); i++) {
                BlockPos4 w = at.get(i);
                if (power.get(w) != lvl) continue;
                for (BlockPos4 n : wiresAround(w)) {
                    Integer cur = power.get(n);
                    if (cur == null || cur >= lvl - 1 || !feeds(w, n)) continue;
                    power.put(n, lvl - 1);
                    buckets.get(lvl - 1).add(n);
                }
            }
        }
        Set<BlockPos4> touched = new LinkedHashSet<>();
        for (BlockPos4 w : net) {
            BlockState s = get(w);
            int np = power.get(w);
            if (s.getValue(RedstoneWireBlock.POWER) == np) continue;
            world.setBlock(w, s.setValue(RedstoneWireBlock.POWER, np), Block.UPDATE_CLIENTS);
            for (Direction4 d : Direction4.VALUES) {
                BlockPos4 n = w.relative(d);
                touched.add(n);
                for (Direction4 e : Direction4.VALUES) touched.add(n.relative(e));
            }
        }
        if (touched.isEmpty()) return;
        for (BlockPos4 n : touched) if (!net.contains(n) && !get(n).isAir()) enqueue(new Update(n, start, Blocks.REDSTONE_WIRE, false, 0));
    }

    static Direction dir3(Direction4 d) {
        return switch (d) {
            case EAST -> Direction.EAST;
            case WEST -> Direction.WEST;
            case NORTH -> Direction.NORTH;
            case SOUTH -> Direction.SOUTH;
            case UP -> Direction.UP;
            case DOWN -> Direction.DOWN;
            default -> null;
        };
    }

    // ------------------------------------------------------------------ command blocks

    static Direction4 dir4(Direction d) {
        return switch (d) {
            case EAST -> Direction4.EAST;
            case WEST -> Direction4.WEST;
            case NORTH -> Direction4.NORTH;
            case SOUTH -> Direction4.SOUTH;
            case UP -> Direction4.UP;
            case DOWN -> Direction4.DOWN;
        };
    }

    private static net.minecraft.world.level.block.entity.CommandBlockEntity.Mode mode(BlockState s) {
        if (s.is(Blocks.CHAIN_COMMAND_BLOCK)) return net.minecraft.world.level.block.entity.CommandBlockEntity.Mode.SEQUENCE;
        if (s.is(Blocks.REPEATING_COMMAND_BLOCK)) return net.minecraft.world.level.block.entity.CommandBlockEntity.Mode.AUTO;
        return net.minecraft.world.level.block.entity.CommandBlockEntity.Mode.REDSTONE;
    }

    private void commandBlockNeighbor(BlockPos4 p, BlockState s) {
        if (!(world.blockEntityOrCreate(p) instanceof BlockEntities4.CommandBlock4 cb)) return;
        boolean powered = Access4.inSlice(world, p.w() + 0.5, () -> world.serverLevel().hasNeighborSignal(pos3(p)));
        if (powered == cb.powered) return;
        cb.powered = powered;
        cb.markChanged();
        if (powered && !cb.auto && mode(s) != net.minecraft.world.level.block.entity.CommandBlockEntity.Mode.SEQUENCE) world.schedule(p, 1);
    }

    private boolean conditionMet(BlockPos4 p, BlockState s) {
        if (!s.getValue(CommandBlock.CONDITIONAL)) return true;
        BlockPos4 behind = p.relative(dir4(s.getValue(CommandBlock.FACING)).opposite());
        return world.blockEntity(behind) instanceof BlockEntities4.CommandBlock4 b && b.commandBlock.getSuccessCount() > 0;
    }

    /** Vanilla command block semantics (impulse / repeat / chain, conditional, always active) in 4D. */
    public void tickCommandBlock(BlockPos4 p, BlockState s) {
        if (!(world.blockEntityOrCreate(p) instanceof BlockEntities4.CommandBlock4 cb)) return;
        var mode = mode(s);
        if (mode == net.minecraft.world.level.block.entity.CommandBlockEntity.Mode.SEQUENCE) return;
        if (!cb.powered && !cb.auto) return;
        run(p, s, cb);
        // chain forward along FACING
        BlockPos4 cur = p;
        BlockState cs = s;
        for (int i = 0; i < 64; i++) {
            cur = cur.relative(dir4(cs.getValue(CommandBlock.FACING)));
            cs = get(cur);
            if (!cs.is(Blocks.CHAIN_COMMAND_BLOCK)) break;
            if (!(world.blockEntityOrCreate(cur) instanceof BlockEntities4.CommandBlock4 next)) break;
            if (next.powered || next.auto) run(cur, cs, next);
            else next.commandBlock.setSuccessCount(0);
        }
        if (mode == net.minecraft.world.level.block.entity.CommandBlockEntity.Mode.AUTO) world.schedule(p, 1);
    }

    private void run(BlockPos4 p, BlockState s, BlockEntities4.CommandBlock4 cb) {
        cb.conditionMet = conditionMet(p, s);
        if (cb.conditionMet) cb.execute(world.serverLevel());
        else cb.commandBlock.setSuccessCount(0);
    }
}
