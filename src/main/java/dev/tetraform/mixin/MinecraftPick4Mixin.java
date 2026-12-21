package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tetraform.client.ClientState4;
import dev.tetraform.client.Pick4;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The crosshair looks through the 4D view (see {@link Pick4}), every frame, like vanilla's. */
@Mixin(Minecraft.class)
public abstract class MinecraftPick4Mixin {
    @WrapOperation(method = "pick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/player/LocalPlayer;raycastHitResult(FLnet/minecraft/world/entity/Entity;)Lnet/minecraft/world/phys/HitResult;"))
    private HitResult tetraform$pick4(LocalPlayer player, float pt, Entity camera, Operation<HitResult> original) {
        return ClientState4.active && ClientState4.hasPos ? Pick4.pick(player, camera, pt) : original.call(player, pt, camera);
    }
}
