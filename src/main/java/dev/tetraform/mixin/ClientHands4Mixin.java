package dev.tetraform.mixin;

import dev.tetraform.client.Pick4;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Moving the crosshair to another 4D block starts mining that one, even where both are drawn in one cell. */
@Mixin(MultiPlayerGameMode.class)
public abstract class ClientHands4Mixin {
    @Inject(method = "sameDestroyTarget", at = @At("HEAD"), cancellable = true)
    private void tetraform$same(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (!Pick4.stillMining()) cir.setReturnValue(false);
    }
}
