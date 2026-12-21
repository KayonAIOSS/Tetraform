package dev.tetraform.mixin.sodium;

import dev.tetraform.client.render.IrisCompat;
import dev.tetraform.client.render.QuadTarget;
import net.caffeinemc.mods.sodium.client.model.quad.properties.ModelQuadFacing;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.buffers.ChunkModelBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.material.Material;
import net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.TranslucentGeometryCollector;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Sodium's stand-in vertex consumer collects a quad attribute by attribute, then works out its direction and looks
 * its texture up by coordinates. The slice mesher knows both already, so it hands over whole quads.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.compile.buffers.ChunkVertexConsumer", remap = false)
public abstract class ChunkVertexConsumer4Mixin implements QuadTarget {
    @Shadow @Final private ChunkModelBuilder modelBuilder;
    @Shadow @Final private ChunkVertexEncoder.Vertex[] vertices;
    @Shadow private Material material;
    @Shadow private TranslucentGeometryCollector collector;

    @Override
    public void tetraform$quad(float[] x, float[] y, float[] z, float[] u, float[] v, int argb, int light, float[] ao, int[] lights, int facing,
                               TextureAtlasSprite sprite, BlockState block, boolean fluid, int cx, int cy, int cz) {
        int abgr = argb & 0xFF00FF00 | (argb & 0xFF) << 16 | argb >> 16 & 0xFF;
        for (int i = 0; i < 4; i++) {
            ChunkVertexEncoder.Vertex q = vertices[i];
            q.x = x[i];
            q.y = y[i];
            q.z = z[i];
            q.ao = ao == null ? 1f : ao[i];
            q.color = abgr;
            q.u = u[i];
            q.v = v[i];
            q.light = ao == null ? light : lights[i];
        }
        IrisCompat.tag(vertices, block, fluid, cx, cy, cz);
        ModelQuadFacing side = ModelQuadFacing.VALUES[facing];
        if (material.isTranslucent() && collector != null) {
            int normal = facing < 6 ? side.getPackedAlignedNormal() : tetraform$normal(x, y, z);
            if (collector.appendQuad(vertices, side, normal)) return;
        }
        modelBuilder.getVertexBuffer(side).push(vertices, material);
        modelBuilder.addSprite(sprite);
    }

    private static int tetraform$normal(float[] x, float[] y, float[] z) {
        float ax = x[2] - x[0], ay = y[2] - y[0], az = z[2] - z[0], bx = x[3] - x[1], by = y[3] - y[1], bz = z[3] - z[1];
        float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
        float l = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (l > 0) {
            nx /= l;
            ny /= l;
            nz /= l;
        }
        return (int) (nx * 127f) & 0xFF | ((int) (ny * 127f) & 0xFF) << 8 | ((int) (nz * 127f) & 0xFF) << 16;
    }
}
