package dev.tetraform.mixin;

import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(PistonMovingBlockEntity.class)
public interface PistonMovingAccessor {
    @Accessor("movedState")
    void tetraform$setMovedState(BlockState s);

    @Accessor("progress")
    float tetraform$progress();
}
