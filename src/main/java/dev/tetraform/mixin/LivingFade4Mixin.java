package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.tetraform.client.Fade4;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.util.ARGB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Creatures a little off your slice are drawn see-through, more faint the further off they are (see
 * {@code EntityView4.alpha}). Uses vanilla's own translucent entity rendering, the one spectators see invisible
 * mobs with. Armour and other layers are left out while a creature is faded.
 */
@Mixin(LivingEntityRenderer.class)
public abstract class LivingFade4Mixin {
    private static float tetraform$alpha(Object state) {
        return state instanceof Fade4 f ? f.tetraform$alpha() : 1.0f;
    }

    @WrapOperation(method = "submit", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/LivingEntityRenderer;getRenderType(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;ZZZ)Lnet/minecraft/client/renderer/rendertype/RenderType;"))
    private RenderType tetraform$translucent(LivingEntityRenderer<?, ?, ?> self, LivingEntityRenderState state, boolean bodyVisible, boolean forceTransparent,
                                             boolean glowing, Operation<RenderType> original) {
        RenderType r = original.call(self, state, bodyVisible, forceTransparent, glowing);
        if (r == null || tetraform$alpha(state) >= 0.999f) return r;
        return RenderTypes.entityTranslucentCull(((LivingEntityRenderer) self).getTextureLocation(state));
    }

    @WrapOperation(method = "submit", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/SubmitNodeCollector;submitModel(Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/rendertype/RenderType;IIILnet/minecraft/client/renderer/texture/UvMapping;I)V"))
    private void tetraform$fadeColor(SubmitNodeCollector collector, Model<?> model, Object state, PoseStack poseStack, RenderType renderType,
                                     int light, int overlay, int color, UvMapping uv, int outline, Operation<Void> original) {
        float a = tetraform$alpha(state);
        if (a < 0.999f) color = ARGB.multiply(color, ARGB.color(Math.round(a * 255), 255, 255, 255));
        original.call(collector, model, state, poseStack, renderType, light, overlay, color, uv, outline);
    }

    @WrapOperation(method = "submit", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/LivingEntityRenderer;shouldRenderLayers(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;)Z"))
    private boolean tetraform$layers(LivingEntityRenderer<?, ?, ?> self, LivingEntityRenderState state, Operation<Boolean> original) {
        return tetraform$alpha(state) >= 0.999f && original.call(self, state);
    }
}
