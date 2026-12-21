package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.tetraform.world.Actions4;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** Mining goes on in the slice of the block being mined. */
@Mixin(ServerPlayerGameMode.class)
public abstract class ServerPlayerGameMode4Mixin {
    @Shadow
    @Final
    protected ServerPlayer player;

    @WrapMethod(method = "tick")
    private void tetraform$tick(Operation<Void> original) {
        Actions4.inBreakSlice(player, () -> original.call());
    }
}
