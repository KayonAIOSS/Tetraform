package dev.tetraform.mixin;

import dev.tetraform.world.Access4;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.state.BlockBehaviour;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Blocks that announce their new shape themselves (pistons do) tell all eight neighbours. */
@Mixin(BlockBehaviour.BlockStateBase.class)
public abstract class NeighbourShapes4Mixin {
    @Inject(method = "updateNeighbourShapes(Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/core/BlockPos;II)V", at = @At("RETURN"))
    private void tetraform$across(LevelAccessor level, BlockPos pos, int flags, int limit, CallbackInfo ci) {
        Access4.Mapper m = level instanceof Level l ? Access4.serverContext(l) : null;
        if (m != null) m.world().behaviors().shapesAcross(m, pos, flags);
    }
}
