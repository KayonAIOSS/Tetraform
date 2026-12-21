package dev.tetraform.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(FlowingFluid.class)
public interface FlowingFluidAccessor {
    @Invoker("getDropOff")
    int tetraform$dropOff(LevelReader level);

    @Invoker("getSlopeFindDistance")
    int tetraform$slopeFindDistance(LevelReader level);

    @Invoker("getSpreadDelay")
    int tetraform$spreadDelay(Level level, BlockPos pos, FluidState old, FluidState now);

    @Invoker("spreadTo")
    void tetraform$spreadTo(LevelAccessor level, BlockPos pos, BlockState state, Direction direction, FluidState target);

    @Invoker("canPassThroughWall")
    static boolean tetraform$throughWall(Direction direction, BlockGetter level, BlockPos sourcePos, BlockState source, BlockPos targetPos, BlockState target) {
        throw new AssertionError();
    }
}
