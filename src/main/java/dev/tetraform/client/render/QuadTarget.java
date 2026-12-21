package dev.tetraform.client.render;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.world.level.block.state.BlockState;

/** A faster way into another renderer's chunk buffers than one virtual call per vertex attribute (Sodium). */
public interface QuadTarget {
    /**
     * Four corners in {@code QuadOut}'s arrays. {@code facing}: 0-5 = +x, +y, +z, -x, -y, -z, 6 = slanted. {@code ao}: null, or the shade
     * of each corner, whose light is then in {@code lights}. {@code block}
     * is the block the quad belongs to, at section-local cell (cx, cy, cz), for shader packs.
     */
    void tetraform$quad(float[] x, float[] y, float[] z, float[] u, float[] v, int argb, int light, float[] ao, int[] lights, int facing,
                        TextureAtlasSprite sprite, BlockState block, boolean fluid, int cx, int cy, int cz);
}
