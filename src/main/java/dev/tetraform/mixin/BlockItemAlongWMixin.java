package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tetraform.Tetraform;
import dev.tetraform.world.Access4;
import dev.tetraform.world.AlongW;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** What is placed while looking along W lies along W. */
@Mixin(BlockItem.class)
public abstract class BlockItemAlongWMixin {
    @WrapOperation(method = "place", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/item/BlockItem;getPlacementState(Lnet/minecraft/world/item/context/BlockPlaceContext;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState tetraform$alongW(BlockItem self, BlockPlaceContext ctx, Operation<BlockState> original) {
        BlockState s = original.call(self, ctx);
        if (s == null || !AlongW.can(s)) return s;
        Access4.Mapper m = Tetraform.is4D(ctx.getLevel()) ? Access4.current(ctx.getLevel()) : null;
        if (m == null) return s;
        return !Double.isNaN(m.sideways()) || m.view() != null && !m.view().alongZ ? AlongW.placed(s) : s;
    }
}
