package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.tetraform.math.BlockPos4;
import dev.tetraform.world.Access4;
import dev.tetraform.world.Pistons4;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.SignalGetter;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.piston.PistonStructureResolver;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Pistons move what hangs together in all four directions ({@link Pistons4}). They also ask each side for power themselves; the two sides across their slice count as well. */
@Mixin(PistonBaseBlock.class)
public abstract class PistonBase4Mixin {
    @Shadow @Final private boolean isSticky;

    @WrapOperation(method = "checkIfExtend", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/piston/PistonStructureResolver;resolve()Z"))
    private boolean tetraform$resolve(PistonStructureResolver self, Operation<Boolean> original, @Local(argsOnly = true) Level level, @Local(argsOnly = true) BlockPos pos, @Local(argsOnly = true) BlockState state) {
        Access4.Mapper m = Access4.serverContext(level);
        return m == null ? original.call(self) : Pistons4.canPush(m, pos, state.getValue(PistonBaseBlock.FACING));
    }

    @WrapMethod(method = "moveBlocks")
    private boolean tetraform$move(Level level, BlockPos pos, Direction direction, boolean extending, Operation<Boolean> original) {
        Access4.Mapper m = Access4.serverContext(level);
        return m == null ? original.call(level, pos, direction, extending) : Pistons4.moveBlocks(m, pos, direction, extending, isSticky);
    }

    @Inject(method = "getNeighborSignal", at = @At("RETURN"), cancellable = true)
    private void tetraform$across(SignalGetter level, BlockPos pos, Direction push, CallbackInfoReturnable<Boolean> cir) {
        Access4.Mapper m = cir.getReturnValue() || !(level instanceof Level l) ? null : Access4.serverContext(l);
        if (m == null) return;
        BlockPos4 p = m.at(pos.getX(), pos.getY(), pos.getZ());
        var b = m.world().behaviors();
        boolean sideways = !Double.isNaN(m.sideways());
        if (b.poweredAcross(p, sideways) || b.poweredAcross(p.above(), sideways)) cir.setReturnValue(true);
    }
}
