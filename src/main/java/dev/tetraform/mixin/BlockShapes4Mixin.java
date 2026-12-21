package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.tetraform.math.BlockPos4;
import dev.tetraform.world.Access4;
import dev.tetraform.world.AlongW;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;

/** A block that a piston sets down looks at its neighbours in the slice it lies in, not the piston's. */
@Mixin(Block.class)
public abstract class BlockShapes4Mixin {
    @WrapMethod(method = "updateFromNeighbourShapes")
    private static BlockState tetraform$ownSlice(BlockState state, LevelAccessor level, BlockPos pos, Operation<BlockState> original) {
        Access4.Mapper m = level instanceof Level l ? Access4.serverContext(l) : null;
        if (m == null || AlongW.is(state) == !Double.isNaN(m.sideways())) return original.call(state, level, pos);
        BlockPos4 p = m.at(pos.getX(), pos.getY(), pos.getZ());
        return Access4.run(AlongW.slice(m.world(), p, state), () -> original.call(state, level, AlongW.pos(p, state)));
    }
}
