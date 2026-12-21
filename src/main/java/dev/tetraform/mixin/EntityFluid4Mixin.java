package dev.tetraform.mixin;

import dev.tetraform.Tetraform;
import dev.tetraform.world.Access4;
import net.minecraft.world.entity.EntityFluidInteraction;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Vanilla first asks the 3D chunk sections whether there is any fluid near an entity. In a 4D level those are empty, so
 * nothing would ever be in water; the blocks themselves are read from the 4D world.
 */
@Mixin(EntityFluidInteraction.class)
public abstract class EntityFluid4Mixin {
    @Inject(method = "hasFluidAndLoaded", at = @At("HEAD"), cancellable = true)
    private static void tetraform$loaded(Level level, int x0, int y0, int z0, int x1, int y1, int z1, CallbackInfoReturnable<Boolean> cir) {
        if (Tetraform.is4D(level) && Access4.current(level) != null) cir.setReturnValue(true);
    }
}
