package dev.tetraform.mixin;

import dev.tetraform.client.Fade4;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(EntityRenderState.class)
public abstract class RenderStateFade4Mixin implements Fade4 {
    @Unique
    private float tetraform$alpha = 1.0f;

    @Override
    public float tetraform$alpha() {
        return tetraform$alpha;
    }

    @Override
    public void tetraform$setAlpha(float alpha) {
        tetraform$alpha = alpha;
    }
}
