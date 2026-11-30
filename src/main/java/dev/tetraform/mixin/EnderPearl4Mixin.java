package dev.tetraform.mixin;

import dev.tetraform.world.Projectiles4;
import dev.tetraform.world.W4;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** An ender pearl takes its owner to the W it landed at, too (vanilla's teleport only carries x, y, z). */
@Mixin(ThrownEnderpearl.class)
public abstract class EnderPearl4Mixin {
    @Inject(method = "onHit", at = @At("HEAD"))
    private void tetraform$w(HitResult hit, CallbackInfo ci) {
        ThrownEnderpearl self = (ThrownEnderpearl) (Object) this;
        if (W4.has(self)) Projectiles4.TELEPORT_W.set(W4.get(self));
    }

    @Inject(method = "onHit", at = @At("RETURN"))
    private void tetraform$done(HitResult hit, CallbackInfo ci) {
        Projectiles4.TELEPORT_W.remove();
    }
}
