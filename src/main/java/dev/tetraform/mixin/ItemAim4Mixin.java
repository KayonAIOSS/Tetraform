package dev.tetraform.mixin;

import dev.tetraform.world.Access4;
import dev.tetraform.world.ViewHooks4;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Items that look for a block themselves (buckets, bottles, boats, lily pads, spawn eggs) look along the 4D line of sight. */
@Mixin(Item.class)
public abstract class ItemAim4Mixin {
    @Inject(method = "getPlayerPOVHitResult", at = @At("HEAD"), cancellable = true)
    private static void tetraform$aim(Level level, Player player, ClipContext.Fluid fluid, CallbackInfoReturnable<BlockHitResult> cir) {
        if (!(player instanceof ServerPlayer sp) || !ViewHooks4.is4DPlayer(sp) || Access4.serverContext(level) == null) return;
        BlockHitResult r = ViewHooks4.aim(sp, fluid);
        if (r != null) cir.setReturnValue(r);
    }
}
