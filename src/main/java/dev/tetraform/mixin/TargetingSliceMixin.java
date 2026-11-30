package dev.tetraform.mixin;

import dev.tetraform.Tetraform;
import dev.tetraform.world.W4;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.animal.Animal;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A creature only perceives entities in its own W slice: step out of its slice and you vanish from its view.
 * Animals are the exception for peaceful things (food held out to them, a mate): they notice those up to
 * {@link #ANIMAL_SENSE_W} blocks away along W, and then move through W toward them (see {@code ServerWorld4.tickMobW}).
 */
@Mixin(TargetingConditions.class)
public abstract class TargetingSliceMixin {
    private static final double ANIMAL_SENSE_W = 2.0;

    @Shadow @Final private boolean isCombat;

    @Inject(method = "test", at = @At("RETURN"), cancellable = true)
    private void tetraform$slice(ServerLevel level, LivingEntity targeter, LivingEntity target, CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ() || targeter == null || !Tetraform.is4D(level)) return;
        double dw = Math.abs(W4.get(targeter) - W4.get(target));
        boolean seen = !isCombat && targeter instanceof Animal ? dw <= ANIMAL_SENSE_W + 0.5 : W4.sameSlice(targeter, target);
        if (!seen) cir.setReturnValue(false);
    }
}
