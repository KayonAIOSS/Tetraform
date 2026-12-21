package dev.tetraform.world;

import dev.tetraform.Tetraform;
import dev.tetraform.math.SliceFrame;
import dev.tetraform.math.Vec4;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;

/**
 * Projectiles fired through a turned slice. A player's vanilla position (and so where vanilla spawns their arrows,
 * snowballs, pearls and tridents, and which way it throws them) is expressed in the player's own slice frame. Here
 * the projectile is moved to its true 4D position and its velocity turned into 4D: the x, y, z part stays vanilla
 * motion, and the W part moves it along W each tick with vanilla's drag, stopping at blocks in its way.
 */
public final class Projectiles4 {
    private Projectiles4() {}

    /** W an ender pearl landed at: the owner's teleport keeps it (vanilla only knows x, y, z). */
    public static final ThreadLocal<Double> TELEPORT_W = new ThreadLocal<>();

    /** Converts a projectile a player just fired; true if it was (its W is then set). */
    static boolean fromTurnedSlice(Projectile pr, ServerPlayer owner) {
        if (pr instanceof net.minecraft.world.entity.projectile.FishingHook || pr instanceof net.minecraft.world.entity.projectile.FireworkRocketEntity) return false;
        var st = ServerWorld4.state(owner);
        SliceFrame f = st.frame;
        if (f.approxEquals(new SliceFrame(), 1.0E-9)) return false;
        // The owner's vanilla position is their on-screen one (slice-frame axes plus a client-side offset), so
        // convert where the projectile starts relative to them, along the frame's axes, from their 4D position.
        Vec3 rel = pr.position().subtract(owner.position());
        Vec4 p = st.pos.add(f.toWorld(rel.x, rel.y, rel.z, 0));
        Vec3 v = pr.getDeltaMovement();
        Vec4 v4 = f.toWorld(v.x, v.y, v.z, 0);
        pr.setPos(p.x(), p.y(), p.z());
        pr.setDeltaMovement(v4.x(), v4.y(), v4.z());
        W4.set(pr, p.w());
        if (Math.abs(v4.w()) > 1.0E-6) pr.setData(Tetraform.PROJECTILE_VW.get(), v4.w());
        return true;
    }

    /** While set, projectiles' "only hit things in my own W layer" rule is off (the W sweep checks layers itself). */
    public static final ThreadLocal<Boolean> ANY_LAYER = new ThreadLocal<>();

    private static boolean canHit(dev.tetraform.mixin.ProjectileAccessor acc, net.minecraft.world.entity.Entity e) {
        ANY_LAYER.set(true);
        try {
            return acc.tetraform$canHit(e);
        } finally {
            ANY_LAYER.remove();
        }
    }

    @SubscribeEvent
    public static void onTick(net.neoforged.neoforge.event.tick.EntityTickEvent.Post event) {
        if (!(event.getEntity() instanceof Projectile pr) || !(pr.level() instanceof ServerLevel level) || !Tetraform.is4D(level)) return;
        if (pr.isRemoved() || !pr.hasData(Tetraform.PROJECTILE_VW.get())) return;
        double vw = pr.getData(Tetraform.PROJECTILE_VW.get());
        if (vw == 0) return;
        ServerWorld4 w = ServerWorld4.getIfLoaded(level);
        if (w == null) return;
        // stuck in a block, or stopped: no more W motion
        if (pr instanceof net.minecraft.world.entity.projectile.arrow.AbstractArrow a && ((dev.tetraform.mixin.ArrowAccessor) a).tetraform$inGround()) {
            pr.removeData(Tetraform.PROJECTILE_VW.get());
            return;
        }
        double w0 = W4.get(pr), w1 = w0 + vw;
        int bx = (int) Math.floor(pr.getX()), by = (int) Math.floor(pr.getY()), bz = (int) Math.floor(pr.getZ());
        int cw0 = (int) Math.floor(w0), cw1 = (int) Math.floor(w1), step = vw > 0 ? 1 : -1;
        // creatures in the way along W (vanilla only looks along the x, y, z part of the motion)
        net.minecraft.world.entity.Entity target = null;
        double best = Double.MAX_VALUE;
        var near = pr.getBoundingBox().inflate(0.3);
        var acc = (dev.tetraform.mixin.ProjectileAccessor) pr;
        double lo = Math.min(w0, w1), hi = Math.max(w0, w1);
        for (var e : Access4.anyW(() -> level.getEntities(pr, near, x -> x.isPickable() && !x.isSpectator()))) {
            double ew = W4.get(e), hw = Math.max(0.3, e.getBbWidth() / 2);
            if (ew + hw < lo || ew - hw > hi || !canHit(acc, e)) continue;
            double d = Math.abs((ew - hw * step) - w0);
            if (d < best) {
                best = d;
                target = e;
            }
        }
        for (int cw = cw0 + step; step > 0 ? cw <= cw1 : cw >= cw1; cw += step) {
            var s = w.level().getBlock(bx, by, bz, cw);
            if (s.isAir() || BlockShapes4.collision(s) == null) continue;
            if (target != null && best <= Math.abs(cw + (step > 0 ? 0 : 1) - w0)) break;
            // a block along W: stop just inside it and let vanilla's own block hit run in that slice
            double hitW = cw + (step > 0 ? 0.02 : 0.98);
            W4.set(pr, hitW);
            pr.removeData(Tetraform.PROJECTILE_VW.get());
            var hit = new net.minecraft.world.phys.BlockHitResult(pr.position(), net.minecraft.core.Direction.UP,
                    new net.minecraft.core.BlockPos(bx, by, bz), false);
            Access4.inSlice(w, hitW, () -> ((dev.tetraform.mixin.ProjectileAccessor) pr).tetraform$onHit(hit));
            return;
        }
        if (target != null) {
            // move into the creature's layer and let vanilla's own entity hit run (damage, knockback, effects)
            final var t = target;
            double tw = W4.get(t);
            W4.set(pr, tw);
            pr.removeData(Tetraform.PROJECTILE_VW.get());
            // vanilla sets damage from the projectile's speed, of which it only sees the x, y, z part: count the W
            // part too for the impact (folded into the horizontal direction it already has, or z)
            Vec3 v = pr.getDeltaMovement();
            double h = Math.sqrt(v.x * v.x + v.z * v.z), full = Math.sqrt(h * h + vw * vw);
            pr.setDeltaMovement(h > 1.0E-4 ? new Vec3(v.x / h * full, v.y, v.z / h * full) : new Vec3(0, v.y, full));
            Access4.inSlice(w, tw, () -> acc.tetraform$onHit(new net.minecraft.world.phys.EntityHitResult(t)));
            return;
        }
        W4.set(pr, w1);
        double drag = pr.isInWater() ? (pr instanceof net.minecraft.world.entity.projectile.arrow.AbstractArrow ? 0.6 : 0.8) : 0.99;
        pr.setData(Tetraform.PROJECTILE_VW.get(), vw * drag);
    }
}
