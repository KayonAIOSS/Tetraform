package dev.tetraform.mixin;

import dev.tetraform.Tetraform;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * In a 4D level vanilla's touch (picking up items, XP and arrows) looks around the player's vanilla position, which
 * is their on-screen one, not where they are in the world. ServerWorld4 touches entities around the 4D position
 * instead, so vanilla's own touch is switched off here.
 */
@Mixin(Player.class)
public abstract class PlayerTouchSliceMixin {
    @Inject(method = "touch", at = @At("HEAD"), cancellable = true)
    private void tetraform$slice(Entity entity, CallbackInfo ci) {
        Player self = (Player) (Object) this;
        if (Tetraform.is4D(self.level())) ci.cancel();
    }
}
