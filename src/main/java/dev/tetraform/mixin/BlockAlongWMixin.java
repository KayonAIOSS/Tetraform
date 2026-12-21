package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tetraform.world.AlongW;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Pistons, repeaters and their kin can lie along W (see {@link AlongW}). */
@Mixin(Block.class)
public abstract class BlockAlongWMixin {
    @WrapOperation(method = "<init>", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/Block;createBlockStateDefinition(Lnet/minecraft/world/level/block/state/StateDefinition$Builder;)V"))
    private void tetraform$alongW(Block self, StateDefinition.Builder<Block, BlockState> builder, Operation<Void> original) {
        original.call(self, builder);
        if (AlongW.can(self)) builder.add(AlongW.PROPERTY);
    }
}
