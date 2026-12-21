package dev.tetraform.client;

import dev.tetraform.math.BlockPos4;
import dev.tetraform.world.ServerWorld4;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.RepeaterBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ComparatorMode;
import net.minecraft.world.level.block.state.properties.SlabType;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

/**
 * Dev self-test: is the 4D world vanilla when nothing leaves its W layer? Code that runs outside a slice still reaches
 * the level's own (otherwise unused) 3D chunks, where vanilla's fluids and redstone run untouched. The same random
 * structure is built there and in a W layer walled off with glass on both sides, and after it has settled every block
 * has to be the same.
 */
final class DevParityTest {
    private DevParityTest() {}

    private static final int SIZE = 11, HIGH = 7;

    private static BlockState[] fluidParts(RandomSource r) {
        BlockState[] s = new BlockState[SIZE * SIZE * HIGH];
        for (int i = 0; i < s.length; i++) {
            float f = r.nextFloat();
            s[i] = f < 0.62f ? null : f < 0.84f ? Blocks.STONE.defaultBlockState() : f < 0.9f ? slab(r) : f < 0.94f ? Blocks.OAK_FENCE.defaultBlockState()
                    : f < 0.97f ? Blocks.TORCH.defaultBlockState() : Blocks.SOUL_SOIL.defaultBlockState();
        }
        return s;
    }

    private static BlockState slab(RandomSource r) {
        return Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, r.nextBoolean() ? SlabType.BOTTOM : SlabType.TOP);
    }

    private static Direction side(RandomSource r) {
        return Direction.Plane.HORIZONTAL.getRandomDirection(r);
    }

    private static BlockState[] redstoneParts(RandomSource r) {
        BlockState[] s = new BlockState[SIZE * SIZE * HIGH];
        for (int y = 0; y < HIGH; y++) for (int z = 0; z < SIZE; z++) for (int x = 0; x < SIZE; x++) {
            int i = (y * SIZE + z) * SIZE + x;
            boolean floor = y == 0 || s[i - SIZE * SIZE] == Blocks.STONE.defaultBlockState();
            float f = r.nextFloat();
            if (y % 2 == 0) s[i] = f < 0.7f ? Blocks.STONE.defaultBlockState() : f < 0.76f ? Blocks.REDSTONE_LAMP.defaultBlockState() : null;
            else if (!floor) s[i] = f < 0.2f ? Blocks.STONE.defaultBlockState() : null;
            else if (f < 0.45f) s[i] = Blocks.REDSTONE_WIRE.defaultBlockState();
            else if (f < 0.53f) s[i] = Blocks.REPEATER.defaultBlockState().setValue(RepeaterBlock.FACING, side(r)).setValue(RepeaterBlock.DELAY, 1 + r.nextInt(4));
            else if (f < 0.57f) s[i] = Blocks.COMPARATOR.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, side(r))
                    .setValue(BlockStateProperties.MODE_COMPARATOR, r.nextBoolean() ? ComparatorMode.COMPARE : ComparatorMode.SUBTRACT);
            else if (f < 0.62f) s[i] = Blocks.LEVER.defaultBlockState().setValue(LeverBlock.FACE, AttachFace.FLOOR).setValue(LeverBlock.FACING, side(r));
            else if (f < 0.65f) s[i] = Blocks.REDSTONE_TORCH.defaultBlockState();
            else if (f < 0.68f) s[i] = Blocks.REDSTONE_BLOCK.defaultBlockState();
            else if (f < 0.72f) s[i] = Blocks.REDSTONE_LAMP.defaultBlockState();
            else if (f < 0.78f) s[i] = Blocks.STONE.defaultBlockState();
            else if (f < 0.80f) s[i] = Blocks.OAK_FENCE_GATE.defaultBlockState();
            else s[i] = null;
        }
        return s;
    }

    private static BlockState[] pistonParts(RandomSource r) {
        BlockState[] s = new BlockState[SIZE * SIZE * HIGH];
        for (int i = 0; i < s.length; i++) {
            float f = r.nextFloat();
            s[i] = f < 0.5f ? null : f < 0.58f ? Blocks.STONE.defaultBlockState() : f < 0.66f ? Blocks.PISTON.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.getRandom(r))
                    : f < 0.76f ? Blocks.STICKY_PISTON.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.getRandom(r))
                    : f < 0.82f ? Blocks.SLIME_BLOCK.defaultBlockState() : f < 0.85f ? Blocks.HONEY_BLOCK.defaultBlockState()
                    : f < 0.87f ? Blocks.REDSTONE_BLOCK.defaultBlockState() : f < 0.93f ? Blocks.LEVER.defaultBlockState().setValue(LeverBlock.FACE, AttachFace.FLOOR).setValue(LeverBlock.FACING, side(r))
                    : f < 0.96f ? Blocks.REDSTONE_LAMP.defaultBlockState() : Blocks.GLAZED_TERRACOTTA.pick(net.minecraft.world.item.DyeColor.RED).defaultBlockState();
        }
        return s;
    }

    /** {@code turned}: the machine is built with W in the place of z, and has to work just like the flat one. */
    private record Case(String kind, int seed, BlockPos at, int w, boolean turned) {
        BlockPos4 cell(BlockPos p, int across) {
            return turned ? new BlockPos4(p.getX(), p.getY(), at.getZ() + across, w + p.getZ() - at.getZ()) : new BlockPos4(p.getX(), p.getY(), p.getZ(), w + across);
        }

        BlockPos4 cell(BlockPos p) {
            return cell(p, 0);
        }

        BlockState state(BlockState s) {
            return turned ? dev.tetraform.world.AlongW.placed(s) : s;
        }

        boolean same(BlockState a, BlockState b) {
            // the arms of dust say what is along z, whichever way the rest lies
            if (turned && a.is(Blocks.REDSTONE_WIRE) && b.is(Blocks.REDSTONE_WIRE)) return a.getValue(BlockStateProperties.POWER).equals(b.getValue(BlockStateProperties.POWER));
            return state(a) == b;
        }
    }

    private static final List<Case> CASES = new ArrayList<>();
    private static int same, different, unsettled;

    /** Builds one case twice; {@code place} order is the same, so scheduled ticks come in the same order. */
    private static void build(ServerLevel l, ServerWorld4 w4, Case c) {
        RandomSource r = RandomSource.create(c.seed);
        boolean fluid = c.kind.startsWith("fluid");
        BlockState[] parts = fluid ? fluidParts(r) : c.kind.startsWith("piston") ? pistonParts(r) : redstoneParts(r);
        BlockState air = Blocks.AIR.defaultBlockState(), glass = (c.kind.startsWith("piston") ? Blocks.BARRIER : Blocks.GLASS).defaultBlockState();
        int quiet = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE;
        for (int y = -1; y <= HIGH; y++) for (int z = -1; z <= SIZE; z++) for (int x = -1; x <= SIZE; x++) {
            boolean wall = y < 0 || x < 0 || z < 0 || x == SIZE || z == SIZE;
            BlockPos p = c.at.offset(x, y, z);
            l.setBlock(p, wall ? glass : air, quiet);
            w4.setBlock(c.cell(p), wall ? glass : air, quiet);
            for (int d = -1; d <= 1; d += 2) w4.setBlock(c.cell(p, d), glass, quiet);
        }
        BiFunction<BlockPos, BlockState, Boolean> put = (p, s) -> {
            boolean a = l.setBlock(p, s, 3), b = w4.setBlock(c.cell(p), c.state(s), 3);
            return a && b;
        };
        for (int y = 0; y < HIGH; y++) for (int z = 0; z < SIZE; z++) for (int x = 0; x < SIZE; x++) {
            BlockState s = parts[(y * SIZE + z) * SIZE + x];
            BlockPos p = c.at.offset(x, y, z);
            if (s != null && s.canSurvive(l, p)) put.apply(p, s);
        }
        if (!fluid) {
            // a player's placement looks at the signals around; raw blocks have to be told to
            for (BlockPos q : BlockPos.betweenClosed(c.at, c.at.offset(SIZE - 1, HIGH - 1, SIZE - 1))) {
                l.neighborChanged(q.immutable(), Blocks.AIR, null);
                w4.behaviors().signalAt(c.cell(q), Blocks.AIR);
            }
            pull(l, w4, c, r);
            return;
        }
        int n = c.kind.equals("fluid-mixed") ? 6 : 3;
        for (int i = 0; i < n; i++) {
            BlockPos p = c.at.offset(r.nextInt(SIZE), 2 + r.nextInt(HIGH - 2), r.nextInt(SIZE));
            BlockState liquid = c.kind.equals("fluid-lava") || c.kind.equals("fluid-mixed") && i % 2 == 1 ? Blocks.LAVA.defaultBlockState() : Blocks.WATER.defaultBlockState();
            BlockState here = l.getBlockState(p);
            if (here.getBlock() instanceof SlabBlock && liquid.is(Blocks.WATER)) put.apply(p, here.setValue(SlabBlock.WATERLOGGED, true));
            else put.apply(p, liquid);
        }
    }

    /** Flips about half of the levers, the way a player does. */
    private static void pull(ServerLevel l, ServerWorld4 w4, Case c, RandomSource r) {
        for (BlockPos q : BlockPos.betweenClosed(c.at, c.at.offset(SIZE - 1, HIGH - 1, SIZE - 1))) {
            BlockPos p = q.immutable();
            BlockState a = l.getBlockState(p), b = w4.getBlock(c.cell(p));
            if (!(a.getBlock() instanceof LeverBlock lever) || !r.nextBoolean()) continue;
            lever.pull(a, l, p, null);
            if (b.getBlock() instanceof LeverBlock) dev.tetraform.world.Access4.run(dev.tetraform.world.AlongW.slice(w4, c.cell(p), b), () -> {
                lever.pull(b, l, dev.tetraform.world.AlongW.pos(c.cell(p), b), null);
                return null;
            });
        }
    }

    private static final java.util.Map<Case, List<BlockState>> EARLIER = new java.util.HashMap<>();
    private static final java.util.Set<Case> MOVING = new java.util.HashSet<>();

    /** Clocks and flickering torches never settle; which half of the beat they are in says nothing. */
    private static void watch(ServerLevel l, Case c) {
        List<BlockState> now = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(c.at, c.at.offset(SIZE - 1, HIGH - 1, SIZE - 1))) now.add(l.getBlockState(p));
        List<BlockState> was = EARLIER.put(c, now);
        if (was != null && !was.equals(now)) MOVING.add(c);
    }

    private static String shortly(BlockState s) {
        return s.toString().replace("minecraft:", "").replace("Block{", "").replace("redstone_", "").replace("}", "").replace("=none", "=-").replace("false", "f").replace("true", "t");
    }

    private static void compare(ServerLevel l, ServerWorld4 w4, Case c) {
        if (MOVING.contains(c)) unsettled++;
        int bad = 0;
        StringBuilder sb = new StringBuilder();
        for (int y = 0; y < HIGH; y++) for (int z = 0; z < SIZE; z++) for (int x = 0; x < SIZE; x++) {
            BlockPos p = c.at.offset(x, y, z);
            BlockState a = l.getBlockState(p), b = w4.getBlock(c.cell(p));
            if (c.same(a, b)) continue;
            if (++bad == 1 && different < 6 && !c.kind.startsWith("fluid")) for (Direction d : Direction.values()) {
                BlockPos q = p.relative(d);
                sb.append(" {").append(d).append(' ').append(shortly(l.getBlockState(q))).append(" | ").append(shortly(w4.getBlock(c.cell(q)))).append('}');
            }
            if (bad <= 6 && different < 6) sb.append(" [").append(x).append(' ').append(y).append(' ').append(z).append(": 3D ").append(shortly(a)).append(" 4D ").append(shortly(b)).append(']');
        }
        if (bad == 0) same++;
        else {
            if (different++ < 6) DevSelfTest.log("DIFF " + c.kind + " seed " + c.seed + ": " + bad + " blocks" + sb.toString().replace("minecraft:", ""));
        }
    }

    /** Removes the 3D copy again (the chunk it is in is saved with the world). */
    private static void clear(ServerLevel l, ServerWorld4 w4, Case c) {
        int quiet = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE;
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int y = HIGH; y >= -1; y--) for (int z = -1; z <= SIZE; z++) for (int x = -1; x <= SIZE; x++) {
            BlockPos p = c.at.offset(x, y, z);
            l.setBlock(p, air, quiet);
            for (int d = -1; d <= 1; d++) w4.setBlock(c.cell(p, d), air, quiet);
        }
    }

    static void addSteps() {
        DevSelfTest.step(0, () -> {
            DevSelfTest.cmd("gamemode creative");
            DevSelfTest.cmd("gamerule random_tick_speed 0");
            DevSelfTest.cmd("tp @s 40 170 40 0.5");
        });
        String[][] rounds = {{"fluid-water", "160"}, {"fluid-lava", "420"}, {"fluid-mixed", "420"}, {"redstone", "80"}, {"fluid-water", "160"}, {"redstone", "80"}, {"redstone", "80"}};
        if ("redstone".equals(System.getProperty("tetraform.selftest.mode"))) rounds = new String[][]{{"redstone", "80"}, {"redstone-w", "80"}, {"piston", "80"}, {"piston-w", "80"}, {"redstone", "80"}, {"redstone-w", "80"}, {"piston", "80"}, {"piston-w", "80"}};
        for (int round = 0; round < rounds.length; round++) {
            String kind = rounds[round][0];
            int wait = Integer.parseInt(rounds[round][1]), base = 1000 * (round / 2 + 1);
            DevSelfTest.step(round == 0 ? 400 : 20, () -> DevSelfTest.server(l -> {
                ServerWorld4 w4 = ServerWorld4.get(l);
                boolean ready = true;
                for (int cx = 0; cx <= 5; cx++) for (int cz = 0; cz <= 5; cz++) ready &= l.shouldTickBlocksAt(net.minecraft.world.level.ChunkPos.pack(cx, cz));
                if (!ready) DevSelfTest.log("the 3D chunks are not ticking yet: no comparison possible");
                same = different = unsettled = 0;
                CASES.clear();
                EARLIER.clear();
                MOVING.clear();
                for (int i = 0; i < 16; i++) CASES.add(new Case(kind, base + i, new BlockPos(8 + (i % 4) * 15, 200, 8 + (i / 4) * 15), 0, kind.endsWith("-w")));
                for (Case c : CASES) build(l, w4, c);
            }));
            if (!kind.startsWith("fluid")) for (int k = 0; k < 2; k++) DevSelfTest.step(15, () -> DevSelfTest.server(l -> {
                RandomSource r = RandomSource.create(base);
                for (Case c : CASES) pull(l, ServerWorld4.get(l), c, r);
            }));
            for (int k = 0; k < 6; k++) DevSelfTest.step(k == 0 ? wait - 35 : 5, () -> DevSelfTest.server(l -> CASES.forEach(c -> watch(l, c))));
            DevSelfTest.step(10, () -> DevSelfTest.server(l -> {
                ServerWorld4 w4 = ServerWorld4.get(l);
                for (Case c : CASES) compare(l, w4, c);
                for (Case c : CASES) clear(l, w4, c);
                DevSelfTest.log((different == 0 ? "PASS" : "FAIL") + " parity " + kind + ": " + same + " identical, " + different + " different (" + unsettled + " of them still moving when compared)");
            }));
        }
        DevSelfTest.step(40, () -> DevSelfTest.cmd("gamerule random_tick_speed 3"));
        DevSelfTest.step(20, () -> DevSelfTest.mc().stop());
    }
}
