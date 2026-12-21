package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.tetraform.world.Access4;
import dev.tetraform.world.Pistons4;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import org.spongepowered.asm.mixin.Mixin;

/** Bodies in the way of a piston in a 4D level: see {@link Pistons4}. */
@Mixin(PistonMovingBlockEntity.class)
public abstract class PistonMoving4Mixin {
    @WrapMethod(method = "moveCollidedEntities")
    private static void tetraform$push(Level level, BlockPos pos, float progress, PistonMovingBlockEntity self, Operation<Void> original) {
        Access4.Mapper m = Access4.serverContext(level);
        if (m == null) original.call(level, pos, progress, self);
        else Pistons4.push(m, pos, progress, self);
    }

    @WrapMethod(method = "moveStuckEntities")
    private static void tetraform$carry(Level level, BlockPos pos, float progress, PistonMovingBlockEntity self, Operation<Void> original) {
        Access4.Mapper m = Access4.serverContext(level);
        if (m == null) original.call(level, pos, progress, self);
        else Pistons4.carry(m, pos, progress, self);
    }
}
