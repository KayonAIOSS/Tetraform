package dev.tetraform.client.render;

import net.irisshaders.iris.shaderpack.materialmap.BlockRenderType;
import net.irisshaders.iris.shaderpack.materialmap.WorldRenderingSettings;
import net.irisshaders.iris.vertices.sodium.terrain.ChunkVertexExtension;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.fml.ModList;

/** Gives shader packs what they get for vanilla terrain: which block each quad is, and the pack's own layers and shading. */
public final class IrisCompat {
    private IrisCompat() {}

    private static final boolean PRESENT = ModList.get().isLoaded("iris");

    /** Shader packs that light terrain themselves want it without the baked-in darker sides. */
    static boolean unshaded() {
        return PRESENT && Access.unshaded();
    }

    /** The layer the shader pack puts this block in, or null for its own. */
    static ChunkSectionLayer layer(BlockState s) {
        return PRESENT ? Access.layer(s) : null;
    }

    /** Tags one vertex (a Sodium vertex with Iris's extra fields) with its block. */
    public static void tag(Object[] vertices, BlockState s, boolean fluid, int cx, int cy, int cz) {
        if (PRESENT) Access.tag(vertices, s, fluid, cx, cy, cz);
    }

    /** Only loaded when Iris is there. */
    private static final class Access {
        static boolean unshaded() {
            return WorldRenderingSettings.INSTANCE.getBlockStateIds() != null && WorldRenderingSettings.INSTANCE.shouldDisableDirectionalShading();
        }

        static ChunkSectionLayer layer(BlockState s) {
            var types = WorldRenderingSettings.INSTANCE.getBlockTypeIds();
            BlockRenderType t = types == null ? null : types.get(s.getBlock());
            return t == null ? null : switch (t) {
                case SOLID -> ChunkSectionLayer.SOLID;
                case CUTOUT, CUTOUT_MIPPED -> ChunkSectionLayer.CUTOUT;
                case TRANSLUCENT -> ChunkSectionLayer.TRANSLUCENT;
            };
        }

        static void tag(Object[] vertices, BlockState s, boolean fluid, int cx, int cy, int cz) {
            var ids = WorldRenderingSettings.INSTANCE.getBlockStateIds();
            if (ids == null || !(vertices[0] instanceof ChunkVertexExtension)) return;
            int id = fluid ? ids.getInt(s.getFluidState().createLegacyBlock()) : ids.getOrDefault(s, -1);
            byte emission = (byte) s.getLightEmission(), type = (byte) (fluid ? 1 : 0);
            for (Object v : vertices) ((ChunkVertexExtension) v).iris$setData(emission, type, id, cx, cy, cz);
        }
    }
}
