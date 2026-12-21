package dev.tetraform.world;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.tetraform.Tetraform;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/** Block states as they are written in 4D save files: "minecraft:repeater[delay=1,facing=north,...]". */
final class States4 {
    private States4() {}

    private static final ConcurrentHashMap<BlockState, String> NAMES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, BlockState> STATES = new ConcurrentHashMap<>();
    private static volatile BlockState[] old;

    static String name(BlockState s) {
        return NAMES.computeIfAbsent(s, BlockStateParser::serialize);
    }

    static BlockState byName(String n) {
        return STATES.computeIfAbsent(n, k -> {
            try {
                return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, k, false).blockState();
            } catch (CommandSyntaxException e) {
                // a mod's block that is gone, or that lost a property: keep what is left of it
                int b = k.indexOf('[');
                Identifier id = Identifier.tryParse(b > 0 ? k.substring(0, b) : k);
                Block block = id == null ? null : BuiltInRegistries.BLOCK.getOptional(id).orElse(null);
                Tetraform.LOGGER.warn("Unknown block {} in a 4D save, replaced by {}", k, block == null ? "air" : block);
                return block == null ? Level4.AIR : block.defaultBlockState();
            }
        });
    }

    /** The state that had this number before blocks could point along W: the same list without those that do. */
    static BlockState old(int id) {
        BlockState[] o = old;
        if (o == null) {
            List<BlockState> l = new ArrayList<>();
            for (BlockState s : Block.BLOCK_STATE_REGISTRY) if (!AlongW.is(s)) l.add(s);
            old = o = l.toArray(new BlockState[0]);
        }
        return id >= 0 && id < o.length ? o[id] : Level4.AIR;
    }
}
