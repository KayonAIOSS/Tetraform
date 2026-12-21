package dev.tetraform.world;

import dev.tetraform.math.BlockPos4;
import dev.tetraform.math.Vec4;
import dev.tetraform.net.Net4;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Vanilla's explosion with a fourth axis: rays leave the centre through the surface of a hypercube, lose strength in
 * every block they cross, and break what they still have the strength for; everything alive within twice the radius is
 * hurt and pushed by its 4D distance and by how much of it the blast can see.
 * <p>
 * Vanilla's 16 rays per edge would be 27,000 rays here. Neighbouring rays cross the same blocks near the centre, so
 * each block's resistance is looked up once and kept in a flat array, and 12 per edge are close enough together for
 * the distance an explosion reaches.
 */
public final class Blast4 {
    private Blast4() {}

    private static final int EDGE = 12;
    /** One step (0.3 blocks) along every ray, as x, y, z, w. */
    private static final double[] RAYS = rays();

    private static double[] rays() {
        List<double[]> out = new ArrayList<>();
        int n = EDGE - 1;
        for (int a = 0; a <= n; a++) for (int b = 0; b <= n; b++) for (int c = 0; c <= n; c++) for (int d = 0; d <= n; d++) {
            if (a != 0 && a != n && b != 0 && b != n && c != 0 && c != n && d != 0 && d != n) continue;
            double x = a * 2.0 / n - 1, y = b * 2.0 / n - 1, z = c * 2.0 / n - 1, w = d * 2.0 / n - 1;
            double k = 0.3 / Math.sqrt(x * x + y * y + z * z + w * w);
            out.add(new double[]{x * k, y * k, z * k, w * k});
        }
        double[] r = new double[out.size() * 4];
        for (int i = 0; i < out.size(); i++) System.arraycopy(out.get(i), 0, r, i * 4, 4);
        return r;
    }

    public static List<BlockPos4> blocks(ServerExplosion ex, ServerWorld4 world, Vec3 at, double w, ExplosionDamageCalculator calc) {
        ServerLevel level = ex.level();
        // the furthest a ray gets: at most 1.3 times the radius, losing 0.225 per step even in air
        int reach = Math.min(28, (int) Math.ceil(ex.radius() * 1.3 / 0.225 * 0.3) + 1), n = reach * 2 + 1;
        int ox = (int) Math.floor(at.x) - reach, oy = (int) Math.floor(at.y) - reach, oz = (int) Math.floor(at.z) - reach, ow = (int) Math.floor(w) - reach;
        float[] loss = new float[n * n * n * n];
        Arrays.fill(loss, Float.NaN);
        boolean[] broken = new boolean[loss.length];
        List<BlockPos4> out = new ArrayList<>();
        Access4.Mapper[] slices = new Access4.Mapper[n];
        double sx = at.x - ox, sy = at.y - oy, sz = at.z - oz, sw = w - ow;
        var random = world.random();
        for (int i = 0; i < RAYS.length; i += 4) {
            float power = ex.radius() * (0.7F + random.nextFloat() * 0.6F);
            double x = sx, y = sy, z = sz, u = sw;
            while (power > 0) {
                int cx = (int) x, cy = (int) y, cz = (int) z, cw = (int) u, by = oy + cy;
                if (cx < 0 || cy < 0 || cz < 0 || cw < 0 || cx >= n || cy >= n || cz >= n || cw >= n) break;
                if (by < 0 || by >= Column4.HEIGHT) break;
                int k = ((cw * n + cz) * n + cy) * n + cx;
                float l = loss[k];
                if (l != l) {
                    BlockState s = world.level().getBlock(ox + cx, by, oz + cz, ow + cw);
                    if (slices[cw] == null) slices[cw] = Access4.server(world, ow + cw + 0.5);
                    BlockPos p = new BlockPos(ox + cx, by, oz + cz);
                    l = s.isAir() ? 0 : Access4.run(slices[cw], () -> calc.getBlockExplosionResistance(ex, level, p, s, s.getFluidState()))
                            .map(r -> (r + 0.3F) * 0.3F).orElse(0F);
                    loss[k] = l;
                    // nothing there: no need to ask again whether it breaks (vanilla lists air too, only for its fire)
                }
                power -= l;
                if (power > 0 && !broken[k]) {
                    BlockPos p = new BlockPos(ox + cx, by, oz + cz);
                    BlockState s = world.level().getBlock(ox + cx, by, oz + cz, ow + cw);
                    float left = power;
                    if (Access4.run(slices[cw], () -> calc.shouldBlockExplode(ex, level, p, s, left))) {
                        broken[k] = true;
                        out.add(new BlockPos4(p.getX(), by, p.getZ(), ow + cw));
                    }
                }
                x += RAYS[i];
                y += RAYS[i + 1];
                z += RAYS[i + 2];
                u += RAYS[i + 3];
                power -= 0.22500001F;
            }
        }
        return out;
    }

    /** {@link #seen}, for the self-test. */
    public static float exposure(ServerWorld4 world, Vec4 at, Entity e, double w) {
        return seen(world, at, e, w);
    }

    /** The share of a body the blast can see, as vanilla samples it. */
    private static float seen(ServerWorld4 world, Vec4 at, Entity e, double w) {
        AABB b = e.getBoundingBox();
        double xs = 1 / ((b.maxX - b.minX) * 2 + 1), ys = 1 / ((b.maxY - b.minY) * 2 + 1), zs = 1 / ((b.maxZ - b.minZ) * 2 + 1);
        double xo = (1 - Math.floor(1 / xs) * xs) / 2, zo = (1 - Math.floor(1 / zs) * zs) / 2;
        int hits = 0, count = 0;
        for (double x = 0; x <= 1; x += xs) for (double y = 0; y <= 1; y += ys) for (double z = 0; z <= 1; z += zs) {
            Vec4 from = new Vec4(b.minX + (b.maxX - b.minX) * x + xo, b.minY + (b.maxY - b.minY) * y, b.minZ + (b.maxZ - b.minZ) * z + zo, w);
            if (clear(world, from, at)) hits++;
            count++;
        }
        return count == 0 ? 0 : (float) hits / count;
    }

    /**
     * Is there nothing solid on the straight line between two points? As in vanilla, a line that only touches a block
     * (runs along its face, or starts or ends on it, like the blast of a creeper standing on the floor) isn't blocked.
     */
    static boolean clear(ServerWorld4 world, Vec4 a, Vec4 b) {
        Vec4 d = b.sub(a);
        double len = Math.sqrt(d.lengthSqr());
        if (len < 1.0E-6) return true;
        Vec4 dir = d.scale(1 / len);
        double[] o = {a.x(), a.y(), a.z(), a.w()}, v = {dir.x(), dir.y(), dir.z(), dir.w()};
        int[] cell = new int[4];
        double[] next = new double[4], step = new double[4];
        for (int i = 0; i < 4; i++) {
            cell[i] = (int) Math.floor(o[i]);
            step[i] = Math.abs(v[i]) < 1.0E-12 ? Double.POSITIVE_INFINITY : Math.abs(1 / v[i]);
            next[i] = Double.isInfinite(step[i]) ? step[i] : (v[i] > 0 ? cell[i] + 1 - o[i] : o[i] - cell[i]) * step[i];
        }
        for (double t = 0; t < len; ) {
            BlockState s = world.level().getBlock(cell[0], cell[1], cell[2], cell[3]);
            double[] c = s.isAir() ? null : BlockShapes4.collision(s);
            if (c != null) {
                double t0 = 0, t1 = len;
                for (int i = 0; i < 4 && t0 <= t1; i++) {
                    double lo = cell[i] + c[i] - o[i], hi = cell[i] + c[i + 4] - o[i];
                    if (Math.abs(v[i]) < 1.0E-12) {
                        if (lo >= -TOUCH || hi <= TOUCH) t1 = -1;
                        continue;
                    }
                    double p = lo / v[i], q = hi / v[i];
                    t0 = Math.max(t0, Math.min(p, q));
                    t1 = Math.min(t1, Math.max(p, q));
                }
                if (t0 < t1 - TOUCH && t0 < len - TOUCH && t1 > TOUCH) return false;
            }
            int k = 0;
            for (int i = 1; i < 4; i++) if (next[i] < next[k]) k = i;
            t = next[k];
            next[k] += step[k];
            cell[k] += v[k] > 0 ? 1 : -1;
        }
        return true;
    }

    private static final double TOUCH = 1.0E-7;

    /** Vanilla's damage at a distance. */
    private static double amount(double dist, double reach, float exposure) {
        double pow = (1 - dist / reach) * exposure;
        return (pow * pow + pow) / 2 * 7 * reach + 1;
    }

    public static void hurt(ServerExplosion ex, ServerWorld4 world, Vec3 at, double w, Entity source, DamageSource damage, ExplosionDamageCalculator calc,
                            Map<Integer, List<BlockPos>> layers) {
        float reach = ex.radius() * 2;
        if (reach < 2.0E-5F) return;
        ServerLevel level = ex.level();
        Vec4 c = new Vec4(at.x, at.y, at.z, w);
        List<Entity> near = new ArrayList<>(Access4.anyW(() -> level.getEntities(source, new AABB(at, at).inflate(reach + 1), e -> Math.abs(W4.get(e) - w) <= reach + 1)));
        // rules and mods that spare blocks or creatures from explosions edit these lists in place
        if (layers.isEmpty()) EventHooks.onExplosionDetonate(level, ex, near, new ArrayList<>());
        boolean first = true;
        for (var layer : layers.entrySet()) {
            List<Entity> who = first ? near : new ArrayList<>();
            first = false;
            Access4.inSlice(world, layer.getKey() + 0.5, () -> EventHooks.onExplosionDetonate(level, ex, who, layer.getValue()));
        }
        List<BlockPos> own = layers.getOrDefault((int) Math.floor(w), List.of());
        for (Entity e : near) {
            if (e.ignoreExplosion(ex)) continue;
            double ew = W4.get(e);
            Vec4 body = new Vec4(e.getX(), e.getY(), e.getZ(), ew);
            double dist = body.distance(c);
            if (dist > reach) continue;
            Vec4 push = (e instanceof PrimedTnt ? body : body.add(0, e.getEyeHeight(), 0, 0)).sub(c);
            double len = Math.sqrt(push.lengthSqr());
            Vec4 dir = len < 1.0E-5 ? Vec4.ZERO : push.scale(1 / len);
            boolean hurts = calc.shouldDamageEntity(ex, e);
            float knock = calc.getKnockbackMultiplier(e);
            float exposure = !hurts && knock == 0 ? 0 : seen(world, c, e, ew);
            Access4.inSlice(world, ew, () -> {
                if (hurts && (source == null || source.doTeamsAllowDamage(e))) {
                    // vanilla's formula knows only x, y and z: put the 4D distance in its place
                    double usual = amount(Math.sqrt(e.distanceToSqr(at)), reach, exposure);
                    e.hurtServer(level, damage, (float) (calc.getEntityDamageAmount(ex, e, exposure) * amount(dist, reach, exposure) / usual));
                }
                double resist = e instanceof LivingEntity le ? le.getAttributeValue(Attributes.EXPLOSION_KNOCKBACK_RESISTANCE) : 0;
                double k = (1 - dist / reach) * exposure * knock * (1 - resist);
                Vec3 v = EventHooks.getExplosionKnockback(level, ex, e, new Vec3(dir.x() * k, dir.y() * k, dir.z() * k), own);
                e.pushFromExplosion(v);
                if (e instanceof Projectile pr && e.is(EntityTypeTags.REDIRECTABLE_PROJECTILE)) {
                    pr.setOwner(damage.getEntity());
                } else if (e instanceof ServerPlayer p) {
                    if (!p.isSpectator() && (!p.isCreative() || !p.getAbilities().flying)) {
                        PacketDistributor.sendToPlayer(p, new Net4.Impulse4S2C(v.x, v.y, v.z, dir.w() * k));
                    }
                }
                if (!(e instanceof ServerPlayer)) world.pushW(e, dir.w() * k);
                e.onExplosionHit(source);
            });
        }
    }
}
