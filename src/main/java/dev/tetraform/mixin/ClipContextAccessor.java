package dev.tetraform.mixin;

import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ClipContext.class)
public interface ClipContextAccessor {
    @Accessor("block")
    ClipContext.Block tetraform$block();

    @Accessor("fluid")
    ClipContext.Fluid tetraform$fluid();

    @Accessor("collisionContext")
    CollisionContext tetraform$context();
}
