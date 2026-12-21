package dev.tetraform.mixin;

import dev.tetraform.client.ClientState4;
import dev.tetraform.client.Space4;
import dev.tetraform.math.Vec4;
import dev.tetraform.world.W4;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractSoundInstance;
import net.minecraft.client.resources.sounds.EntityBoundSoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A creature's voice comes from where it is drawn, as far away as it is in 4D. */
@Mixin(EntityBoundSoundInstance.class)
public abstract class EntitySound4Mixin extends AbstractSoundInstance {
    @Shadow
    @Final
    private Entity entity;

    private EntitySound4Mixin(SoundEvent e, SoundSource s, RandomSource r) {
        super(e, s, r);
    }

    @Inject(method = {"<init>", "tick"}, at = @At("RETURN"))
    private void tetraform$place(CallbackInfo ci) {
        if (!ClientState4.active || !ClientState4.hasPos || entity == Minecraft.getInstance().player) return;
        var p = Space4.hear(new Vec4(entity.getX(), entity.getY(), entity.getZ(), W4.get(entity)));
        this.x = p.x;
        this.y = p.y;
        this.z = p.z;
    }
}
