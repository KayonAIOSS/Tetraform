package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.tetraform.Tetraform;
import dev.tetraform.math.Vec4;
import dev.tetraform.world.Access4;
import dev.tetraform.world.ServerWorld4;
import dev.tetraform.world.W4;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Going to bed takes you to the bed's own W layer; the server decides whether the bed is still there. */
@Mixin(LivingEntity.class)
public abstract class Sleep4Mixin {
    @WrapMethod(method = "startSleeping")
    private boolean tetraform$sleep(BlockPos bed, Operation<Boolean> original) {
        LivingEntity self = (LivingEntity) (Object) this;
        boolean ok = original.call(bed);
        if (!ok || !Tetraform.is4D(self.level())) return ok;
        Access4.Mapper m = Access4.serverContext(self.level());
        if (m == null || Double.isNaN(m.w())) return true;
        double w = Math.floor(m.w()) + 0.5;
        if (self instanceof ServerPlayer p) {
            var w4 = ServerWorld4.getIfLoaded(p.level());
            if (w4 != null) w4.teleport(p, new Vec4(p.getX(), p.getY(), p.getZ(), w), null);
        } else {
            W4.set(self, w);
        }
        return true;
    }

    /** The bed's position is a world position, which the local player's own view of the world can't look up. */
    @Inject(method = "setPosToBed(Lnet/minecraft/core/BlockPos;)Z", at = @At("HEAD"), cancellable = true)
    private void tetraform$stay(BlockPos bed, CallbackInfoReturnable<Boolean> cir) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (Tetraform.is4D(self.level()) && Access4.Hooks4Client.isLocalPlayer(self)) cir.setReturnValue(true);
    }

    @Inject(method = "checkBedExists", at = @At("HEAD"), cancellable = true)
    private void tetraform$exists(CallbackInfoReturnable<Boolean> cir) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (Tetraform.is4D(self.level()) && Access4.Hooks4Client.isLocalPlayer(self)) cir.setReturnValue(true);
    }
}
