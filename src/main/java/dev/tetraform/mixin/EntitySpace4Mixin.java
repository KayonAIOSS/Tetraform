package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tetraform.Tetraform;
import dev.tetraform.world.Access4;
import dev.tetraform.world.ViewHooks4;
import dev.tetraform.world.W4;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityFluidInteraction;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.function.Predicate;

/** Fluids, walls, blocks and other entities around an entity in a 4D level (see {@link ViewHooks4}). */
@Mixin(Entity.class)
public abstract class EntitySpace4Mixin {
    @Shadow
    protected abstract void onInsideBlock(BlockState state);

    /** A player swims, drowns and burns in the water and lava of the slice they see. */
    @WrapOperation(method = "updateFluidInteraction", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/EntityFluidInteraction;update(Lnet/minecraft/world/entity/Entity;Ljava/util/function/Predicate;)Z"))
    private boolean tetraform$fluids(EntityFluidInteraction fluids, Entity e, Predicate<?> push, Operation<Boolean> original) {
        if (!ViewHooks4.is4DPlayer(e)) return original.call(fluids, e, push);
        return ViewHooks4.inView((ServerPlayer) e, () -> original.call(fluids, e, push));
    }

    @WrapMethod(method = "isInWall")
    private boolean tetraform$wall(Operation<Boolean> original) {
        Entity self = (Entity) (Object) this;
        if (!ViewHooks4.is4DPlayer(self)) return original.call();
        return ViewHooks4.inView((ServerPlayer) self, original::call);
    }

    @Inject(method = "checkInsideBlocks(Ljava/util/List;Lnet/minecraft/world/entity/InsideBlockEffectApplier$StepBasedCollector;)V", at = @At("HEAD"), cancellable = true)
    private void tetraform$inside(List<?> movements, InsideBlockEffectApplier.StepBasedCollector collector, CallbackInfo ci) {
        Entity self = (Entity) (Object) this;
        if (!ViewHooks4.is4DPlayer(self)) return;
        ci.cancel();
        ViewHooks4.insideBlocks((ServerPlayer) self, collector, this::onInsideBlock);
    }

    @Inject(method = "moveRelative", at = @At("TAIL"))
    private void tetraform$accelerated(float rate, net.minecraft.world.phys.Vec3 input, CallbackInfo ci) {
        dev.tetraform.Hooks4.accelerated((Entity) (Object) this, rate);
    }

    @Inject(method = "lerpMotion", at = @At("HEAD"), cancellable = true)
    private void tetraform$motion(net.minecraft.world.phys.Vec3 v, CallbackInfo ci) {
        if (dev.tetraform.Hooks4.motion((Entity) (Object) this, v)) ci.cancel();
    }

    /** Bodies only bump into each other when they are at the same W; the local player bumps into what it sees. */
    @Inject(method = "push(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true)
    private void tetraform$push(Entity other, CallbackInfo ci) {
        Entity self = (Entity) (Object) this;
        if (!Tetraform.is4D(self.level())) return;
        if (self.level().isClientSide()) {
            double[] d = ViewHooks4.clientOffset.apply(self, other);
            if (d == null) return;
            // one of the two is the local player, whose position is a view position: they are pushed along the screen
            ci.cancel();
            if (self.isPassengerOfSameVehicle(other) || self.noPhysics || other.noPhysics) return;
            double m = Math.max(Math.abs(d[0]), Math.abs(d[1]));
            if (m < 0.01) return;
            m = Math.sqrt(m);
            double k = Math.min(1, 1 / m) * 0.05 / m;
            Entity me = Access4.Hooks4Client.isLocalPlayer(self) ? self : other;
            if (me == self) k = -k;
            if (!me.isVehicle() && me.isPushable()) me.push(d[0] * k, 0, d[1] * k);
            return;
        }
        double gap = Math.abs(W4.get(self) - W4.get(other));
        if (gap > (self.getBbWidth() + other.getBbWidth()) / 2) ci.cancel();
    }
}
