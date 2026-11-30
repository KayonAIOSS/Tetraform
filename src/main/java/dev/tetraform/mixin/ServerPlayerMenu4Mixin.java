package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tetraform.world.Access4;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Vanilla closes an open menu every tick unless its block is still there and in reach ({@code stillValid}). In a
 * 4D level that check runs in the slice of the block the menu was opened from, so it sees the crafting table, chest
 * or furnace instead of the empty 3D chunk underneath.
 */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerMenu4Mixin {
    @WrapOperation(method = {"tick", "doTick"}, require = 1, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;stillValid(Lnet/minecraft/world/entity/player/Player;)Z"))
    private boolean tetraform$inSlice(AbstractContainerMenu menu, Player player, Operation<Boolean> original) {
        ServerPlayer self = (ServerPlayer) (Object) this;
        Access4.Mapper m = Access4.forEntity(self.level(), self);
        if (m == null) return original.call(menu, player);
        Access4.Mapper prev = Access4.push(m);
        try {
            return original.call(menu, player);
        } finally {
            Access4.pop(prev);
        }
    }
}
