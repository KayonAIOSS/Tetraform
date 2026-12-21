package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.tetraform.Tetraform;
import dev.tetraform.math.Vec4;
import dev.tetraform.world.ServerWorld4;
import dev.tetraform.world.ViewHooks4;
import dev.tetraform.world.W4;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Knockback away from the attacker in all four directions: vanilla's push is as strong as ever, but the part of it that
 * points along W goes there. A player's blow pushes the way they look, which in a turned view is along W.
 */
@Mixin(LivingEntity.class)
public abstract class Knockback4Mixin {
    @WrapMethod(method = "dealDefaultKnockback")
    private void tetraform$away(DamageSource source, float damage, boolean blocked, Operation<Void> original) {
        LivingEntity self = (LivingEntity) (Object) this;
        Entity by = source.getDirectEntity();
        if (self.level().isClientSide()) {
            original.call(source, damage, blocked);
            return;
        }
        double was = ViewHooks4.hitFromW;
        ViewHooks4.hitFromW = 0;
        if (by != null && Tetraform.is4D(self.level())) {
            if (!(by instanceof Projectile)) ViewHooks4.hitFromW = W4.get(by) - W4.get(self);
            else if (by.hasData(Tetraform.PROJECTILE_VW.get())) ViewHooks4.hitFromW = -by.getData(Tetraform.PROJECTILE_VW.get());
        }
        try {
            original.call(source, damage, blocked);
        } finally {
            ViewHooks4.hitFromW = was;
        }
    }

    @WrapMethod(method = "knockback(DDDLnet/minecraft/world/damagesource/DamageSource;FZ)V")
    private void tetraform$push(double power, double xd, double zd, DamageSource source, float damage, boolean effect, Operation<Void> original) {
        LivingEntity self = (LivingEntity) (Object) this;
        ServerWorld4 w = self.level() instanceof net.minecraft.server.level.ServerLevel l && Tetraform.is4D(l) ? ServerWorld4.getIfLoaded(l) : null;
        double dw = ViewHooks4.hitFromW;
        if (w != null && Double.isNaN(dw) && source != null && source.getDirectEntity() instanceof ServerPlayer p && p.level() == self.level()) {
            // along the player's own look, which is measured in their view
            Vec4 v = ServerWorld4.state(p).frame.toWorld(xd, 0, zd, 0);
            xd = v.x();
            zd = v.z();
            dw = v.w();
        }
        double flat = Math.sqrt(xd * xd + zd * zd), all = Math.sqrt(xd * xd + zd * zd + dw * dw);
        if (w == null || Double.isNaN(dw) || Math.abs(dw) < 0.01 * all || all < 1.0E-3) {
            original.call(power, xd, zd, source, damage, effect);
            return;
        }
        Vec3 before = self.getDeltaMovement();
        original.call(power, xd, zd, source, damage, effect);
        Vec3 after = self.getDeltaMovement();
        if (after.equals(before)) return; // resisted, or cancelled by another mod
        double ax = after.x - before.x / 2, az = after.z - before.z / 2, strength = Math.sqrt(ax * ax + az * az), share = flat / all;
        self.setDeltaMovement(before.x / 2 + ax * share, after.y, before.z / 2 + az * share);
        w.pushW(self, -dw / all * strength);
    }
}
