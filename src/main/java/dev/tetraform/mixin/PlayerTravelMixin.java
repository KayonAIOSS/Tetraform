package dev.tetraform.mixin;

import dev.tetraform.Hooks4;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Around vanilla's own movement of the local player: the hidden axis, which vanilla doesn't know, moves along with it. */
@Mixin(Player.class)
public abstract class PlayerTravelMixin {
    @Inject(method = "travel", at = @At("HEAD"), cancellable = true)
    private void tetraform$before(Vec3 input, CallbackInfo ci) {
        if (!Hooks4.beforeTravel((Player) (Object) this)) ci.cancel();
    }

    @Inject(method = "travel", at = @At("TAIL"))
    private void tetraform$after(Vec3 input, CallbackInfo ci) {
        Hooks4.afterTravel((Player) (Object) this);
    }
}
