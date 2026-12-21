package dev.tetraform.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Entity.class)
public interface EntityAccessor4 {
    @Accessor("position")
    void tetraform$setPosition(Vec3 v);

    @Accessor("blockPosition")
    void tetraform$setBlockPosition(BlockPos v);

    @Accessor("bb")
    void tetraform$setBox(AABB v);

    @Accessor("stuckSpeedMultiplier")
    Vec3 tetraform$stuck();

    @Invoker("getBlockSpeedFactor")
    float tetraform$speedFactor();
}
