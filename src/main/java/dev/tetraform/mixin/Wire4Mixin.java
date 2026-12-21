package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.tetraform.world.Access4;
import dev.tetraform.world.AlongW;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.DiodeBlock;
import net.minecraft.world.level.block.ObserverBlock;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;

/** Dust doesn't run towards a repeater or observer that points out of its slice. */
@Mixin(RedstoneWireBlock.class)
public abstract class Wire4Mixin {
    @WrapMethod(method = "shouldConnectTo(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)Z")
    private static boolean tetraform$inSlice(BlockState s, BlockGetter level, BlockPos pos, Direction d, Operation<Boolean> original) {
        if (d != null && d.getAxis() == Direction.Axis.Z && AlongW.is(s) && (s.getBlock() instanceof DiodeBlock || s.getBlock() instanceof ObserverBlock)) {
            Access4.Mapper m = level instanceof Level l ? Access4.serverContext(l) : null;
            if (m != null && Double.isNaN(m.sideways())) return false;
        }
        return original.call(s, level, pos, d);
    }
}
