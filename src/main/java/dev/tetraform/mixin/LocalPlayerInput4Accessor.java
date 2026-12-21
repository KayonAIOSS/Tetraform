package dev.tetraform.mixin;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec2;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LocalPlayer.class)
public interface LocalPlayerInput4Accessor {
    /** Sneaking, eating and drawing a bow slow walking down here. */
    @Invoker("modifyInput")
    Vec2 tetraform$modifyInput(Vec2 input);
}
