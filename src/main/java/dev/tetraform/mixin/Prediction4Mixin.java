package dev.tetraform.mixin;

import dev.tetraform.client.ClientState4;
import net.minecraft.client.multiplayer.prediction.BlockStatePredictionHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** In 4D levels {@code Space4} remembers what the server has where the player's own changes are shown first. */
@Mixin(BlockStatePredictionHandler.class)
public abstract class Prediction4Mixin {
    @Inject(method = {"retainKnownServerState", "retainSnapshot"}, at = @At("HEAD"), cancellable = true)
    private void tetraform$retain(CallbackInfo ci) {
        if (ClientState4.active) ci.cancel();
    }
}
