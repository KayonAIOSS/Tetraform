package dev.tetraform.mixin;

import dev.tetraform.math.BlockPos4;
import dev.tetraform.world.Access4;
import dev.tetraform.world.Blast4;
import dev.tetraform.world.W4;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Explosions in a 4D level reach along W as far as along x, y and z (see {@link Blast4}). */
@Mixin(ServerExplosion.class)
public abstract class Explosion4Mixin {
    @Shadow @Final private ServerLevel level;
    @Shadow @Final private Vec3 center;
    @Shadow @Final private Entity source;
    @Shadow @Final private boolean fire;
    @Shadow @Final private DamageSource damageSource;
    @Shadow @Final private ExplosionDamageCalculator damageCalculator;

    @Shadow
    private void interactWithBlocks(List<BlockPos> blocks) {}

    @Shadow
    private void createFire(List<BlockPos> blocks) {}

    @Shadow
    private boolean interactsWithBlocks() {
        return false;
    }

    @Inject(method = "explode", at = @At("HEAD"), cancellable = true)
    private void tetraform$explode(CallbackInfoReturnable<Integer> cir) {
        Access4.Mapper m = Access4.serverContext(level);
        if (m == null || Double.isNaN(m.w())) return;
        ServerExplosion self = (ServerExplosion) (Object) this;
        double w = source != null ? W4.get(source) : m.w();
        level.gameEvent(source, GameEvent.EXPLODE, center);
        List<BlockPos4> hit = Blast4.blocks(self, m.world(), center, w, damageCalculator);
        Map<Integer, List<BlockPos>> layers = new TreeMap<>();
        for (BlockPos4 p : hit) layers.computeIfAbsent(p.w(), k -> new ArrayList<>()).add(new BlockPos(p.x(), p.y(), p.z()));
        Blast4.hurt(self, m.world(), center, w, source, damageSource, damageCalculator, layers);
        boolean blocks = interactsWithBlocks();
        layers.forEach((lw, list) -> Access4.inSlice(m.world(), lw + 0.5, () -> {
            if (blocks) interactWithBlocks(list);
            if (fire) createFire(list);
        }));
        cir.setReturnValue(hit.size());
    }
}
