package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.tetraform.world.Actions4;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import org.spongepowered.asm.mixin.Mixin;

/** Placing blocks against sides that look along W, and laying them the way the player's view runs (see {@link Actions4}). */
@Mixin(ItemStack.class)
public abstract class ItemStackUse4Mixin {
    @WrapMethod(method = "useOn")
    private InteractionResult tetraform$useOn(UseOnContext context, Operation<InteractionResult> original) {
        return Actions4.useOn(((ItemStack) (Object) this).getItem(), context, c -> original.call(c));
    }
}
