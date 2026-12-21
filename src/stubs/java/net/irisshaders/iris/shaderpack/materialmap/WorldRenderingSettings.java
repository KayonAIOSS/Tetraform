// Compile-time outline of a class from Iris; the real one is there when that mod is installed.
package net.irisshaders.iris.shaderpack.materialmap;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import java.util.Map;
public class WorldRenderingSettings {
    public static final WorldRenderingSettings INSTANCE = null;
    public Object2IntMap<BlockState> getBlockStateIds() { return null; }
    public Map<Block, BlockRenderType> getBlockTypeIds() { return null; }
    public boolean shouldDisableDirectionalShading() { return false; }
}
