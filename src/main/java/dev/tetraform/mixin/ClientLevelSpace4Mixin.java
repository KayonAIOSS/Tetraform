package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.tetraform.client.ClientState4;
import dev.tetraform.client.Pick4;
import dev.tetraform.client.SliceManager;
import dev.tetraform.client.Space4;
import dev.tetraform.math.Vec4;
import dev.tetraform.world.Access4;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * Particles and sounds made by something in a W layer (another creature's tick, an effect sent by the server) are in
 * that layer's coordinates: they are moved to where the player sees and hears that place.
 */
@Mixin(ClientLevel.class)
public abstract class ClientLevelSpace4Mixin {
    @WrapMethod(method = "doAddParticle")
    private void tetraform$particle(ParticleOptions particle, boolean overrideLimiter, boolean always, double x, double y, double z,
                                    double xd, double yd, double zd, Operation<Void> original) {
        Access4.Mapper m = Space4.layer();
        if (m == null) {
            original.call(particle, overrideLimiter, always, x, y, z, xd, yd, zd);
            return;
        }
        Vec4 p = m.point(x, y, z);
        if (Space4.offView(p) > (overrideLimiter ? 3 : 0.8)) return;
        double[] r = SliceManager.toRender(p);
        var f = ClientState4.mesh.frame();
        boolean sideways = !Double.isNaN(m.sideways());
        original.call(particle, overrideLimiter, always, r[0], r[1], r[2], xd, yd, f.localZ(0, sideways ? 0 : zd, sideways ? zd : 0));
    }

    @WrapMethod(method = "playSound(DDDLnet/minecraft/sounds/SoundEvent;Lnet/minecraft/sounds/SoundSource;FFZJ)V")
    private void tetraform$sound(double x, double y, double z, SoundEvent sound, SoundSource source, float volume, float pitch, boolean delay, long seed,
                                 Operation<Void> original) {
        Access4.Mapper m = Space4.layer();
        if (m == null) {
            original.call(x, y, z, sound, source, volume, pitch, delay, seed);
            return;
        }
        Vec3 p = Space4.hear(m.point(x, y, z));
        original.call(p.x, p.y, p.z, sound, source, volume, pitch, delay, seed);
    }

    /** Cracks are drawn on the 4D block (see {@code EntityRenderer4}). */
    @Inject(method = "destroyBlockProgress", at = @At("HEAD"), cancellable = true)
    private void tetraform$crack(int id, BlockPos pos, int progress, CallbackInfo ci) {
        if (!ClientState4.active) return;
        ci.cancel();
        Space4.crack(id, pos, progress);
    }

    /** Creatures push the player where they are drawn. */
    @Inject(method = "getPushableEntities", at = @At("HEAD"), cancellable = true)
    private void tetraform$pushable(Entity pusher, AABB box, CallbackInfoReturnable<List<Entity>> cir) {
        var me = Minecraft.getInstance().player;
        if (!ClientState4.active || me == null) return;
        boolean touch = pusher != me && dev.tetraform.client.EntityView4.alpha(pusher) >= 0.999f && Pick4.drawnBox(pusher, 1, 1).intersects(me.getBoundingBox())
                && EntitySelector.pushableBy(pusher).test(me);
        cir.setReturnValue(touch ? List.of(me) : List.of());
    }
}
