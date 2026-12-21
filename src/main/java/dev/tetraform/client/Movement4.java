package dev.tetraform.client;

import dev.tetraform.math.SliceFrame;
import dev.tetraform.math.Vec4;
import dev.tetraform.mixin.ClientInputAccessor;
import dev.tetraform.mixin.EntityAccessor4;
import dev.tetraform.mixin.LocalPlayerInput4Accessor;
import dev.tetraform.net.Net4;
import dev.tetraform.world.View4;
import dev.tetraform.world.W4;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Direction;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

/**
 * The local player in 4D. What they see is an ordinary 3D space ({@link View4}), so vanilla's own code moves them
 * through it: walking, sprinting, swimming, ladders, elytra, effects and everything else are the real thing. This class
 * adds the one direction vanilla doesn't have, the hidden axis straight out of the view (ana and kata), with the same
 * acceleration and friction as the others, and keeps the true 4D position that the server is told.
 */
public final class Movement4 {
    private Movement4() {}

    /** Speed along the hidden axis, in blocks per tick. */
    private static double speed;
    /** This tick's ana/kata input, scaled the way vanilla scales walking input. */
    private static float input;
    private static double friction = 0.91;
    private static Vec3 stuck = Vec3.ZERO;
    /** The orientation the player's velocity is measured in. */
    private static SliceFrame axes = new SliceFrame();
    private static Vec4 lastSent;
    private static double lastSentZW;
    private static int sendTimer;

    private static boolean mine(Object e) {
        return ClientState4.active && e == Minecraft.getInstance().player;
    }

    /** Before anything ticks: turn the view, and see whether there is ground to stand on yet. */
    public static void preTick(LocalPlayer player) {
        Rotation4.tick(player);
        if (!ClientState4.hasPos) return;
        if (!axes.approxEquals(ClientState4.FRAME, 1.0E-12)) {
            // speed is a fact about the world: only the axes it is measured along have turned
            Vec3 v = player.getDeltaMovement();
            setWorldVelocity(player, axes.toWorld(v.x, v.y, v.z, speed));
        }
        Vec4 p = ClientState4.pos;
        ClientState4.waitingForTerrain = !ClientState4.LEVEL.isLoaded((int) Math.floor(p.x()), (int) Math.floor(p.z()), (int) Math.floor(p.w()));
        SliceManager.update();
        mirror(player);
    }

    /** The player's velocity in the 4D world. */
    public static Vec4 velocity(LocalPlayer player) {
        Vec3 v = player.getDeltaMovement();
        return axes.toWorld(v.x, v.y, v.z, speed);
    }

    private static void setWorldVelocity(LocalPlayer player, Vec4 v) {
        axes = ClientState4.FRAME.copy();
        player.setDeltaMovement(axes.localX(v.x(), v.z(), v.w()), v.y(), axes.localZ(v.x(), v.z(), v.w()));
        speed = axes.depthOf(v);
    }

    /** A push from the server (blasts, blows): 4D world directions. */
    public static void addImpulse(Vec4 v) {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p != null) setWorldVelocity(p, velocity(p).add(v));
    }

    /** A slime block on a piston: the speed along the way it moves becomes one block per tick. */
    static void launch(LocalPlayer p, dev.tetraform.math.Direction4 d) {
        Vec4 v = velocity(p);
        setWorldVelocity(p, new Vec4(d.axis == 0 ? d.sign : v.x(), d.axis == 1 ? d.sign : v.y(), d.axis == 2 ? d.sign : v.z(), d.axis == 3 ? d.sign : v.w()));
    }

    /** The server set the player's velocity (being hit): vanilla knows its x, y, z. */
    public static void setMotion(LocalPlayer player, Vec3 v) {
        setWorldVelocity(player, new Vec4(v.x, v.y, v.z, velocity(player).w()));
    }

    public static void stop() {
        speed = 0;
        input = 0;
        axes = ClientState4.FRAME.copy();
    }

    /** Ana and kata are walking keys too: together with the others they are no faster than one alone. */
    public static void onInput(LocalPlayer player, ClientInput in) {
        input = 0;
        int a = (Keys4.ANA.isDown() ? 1 : 0) - (Keys4.KATA.isDown() ? 1 : 0);
        if (a == 0 || !ClientState4.hasPos || player.isPassenger()) return;
        var k = in.keyPresses;
        int f = (k.forward() ? 1 : 0) - (k.backward() ? 1 : 0), s = (k.left() ? 1 : 0) - (k.right() ? 1 : 0), flat = f * f + s * s;
        // vanilla's rule for two keys at once, for up to three: each pushes as if alone, until together they reach 1
        float alone = ((LocalPlayerInput4Accessor) player).tetraform$modifyInput(new Vec2(0, 1)).y;
        double most = 1 / Math.sqrt(flat + 1.0), each = Math.min(alone, most);
        if (flat > 0 && alone > most) ((ClientInputAccessor) in).tetraform$setMoveVector(in.getMoveVector().scale((float) (most / alone)));
        input = (float) (a * each);
    }

    /** False freezes the player: the terrain they are in hasn't arrived yet. */
    public static boolean beforeTravel(LocalPlayer player) {
        if (!mine(player)) return true;
        if (!ClientState4.hasPos || ClientState4.waitingForTerrain) {
            player.setDeltaMovement(Vec3.ZERO);
            speed = 0;
            return false;
        }
        stuck = ((EntityAccessor4) player).tetraform$stuck();
        friction = friction(player);
        return true;
    }

    /** What vanilla multiplies x and z speed by after moving, for the medium the player is in. */
    private static double friction(LocalPlayer p) {
        boolean flying = p.getAbilities().flying;
        if (!flying && p.isInWater()) {
            double slow = p.isSprinting() ? 0.9 : 0.8, eff = p.getAttributeValue(Attributes.WATER_MOVEMENT_EFFICIENCY);
            if (!p.onGround()) eff *= 0.5;
            if (eff > 0) slow += (0.54600006 - slow) * eff;
            return p.hasEffect(MobEffects.DOLPHINS_GRACE) ? 0.96 : slow;
        }
        if (!flying && p.isInLava()) return 0.5;
        if (p.isFallFlying()) return 0.99;
        if (!p.onGround()) return 0.91;
        var below = p.getBlockPosBelowThatAffectsMyMovement();
        return 0.91 * p.level().getBlockState(below).getFriction(p.level(), below, p);
    }

    /** Vanilla just turned input into speed at this rate: the hidden axis gets the same. */
    public static void onAccelerate(Object e, float rate) {
        if (input != 0 && mine(e)) speed += input * rate;
    }

    /** Vanilla has moved the player within the view; now the step out of it. */
    public static void afterTravel(LocalPlayer player) {
        if (!mine(player) || !ClientState4.hasPos || ClientState4.waitingForTerrain) return;
        pull(player);
        double v = speed;
        if (stuck.lengthSqr() > 1.0E-7) {
            v *= stuck.x;
            speed = 0;
        }
        if (Math.abs(v) < 0.003 && input == 0) {
            speed = 0;
            return;
        }
        if (!step(player, v)) speed = 0;
        else speed *= friction * (player.getAbilities().flying ? 1 : ((EntityAccessor4) player).tetraform$speedFactor());
    }

    /** Moves along the hidden axis; false if something is in the way. */
    static boolean step(LocalPlayer player, double by) {
        SliceFrame f = ClientState4.FRAME;
        double depth = f.depthOf(ClientState4.pos), end = depth + by;
        boolean clear = true;
        while (depth != end) {
            double next = Math.abs(end - depth) <= 0.2 ? end : depth + Math.signum(by) * 0.2;
            double q0 = SliceManager.quantizeDepth(f, depth), q1 = SliceManager.quantizeDepth(f, next);
            // the slice is drawn at one depth until the next is nearer: entering that one is what can be blocked
            if (q0 != q1 && !enter(player, ClientState4.view().atDepth(q0), ClientState4.view().atDepth(q1))) {
                clear = false;
                break;
            }
            depth = next;
        }
        ClientState4.MeshParams m = ClientState4.mesh;
        Vec3 at = player.position();
        ClientState4.pos = f.toWorld(at.x - m.offX(), at.y, at.z - m.offZ(), depth);
        SliceManager.update();
        return clear;
    }

    private static boolean enter(LocalPlayer p, View4 from, View4 to) {
        if (p.noPhysics || p.isSpectator()) return true;
        AABB box = p.getBoundingBox().deflate(1.0E-5);
        boolean ground = p.onGround() && !p.getAbilities().flying;
        double step = p.maxUpStep();
        if (to.free(box)) {
            // sneaking keeps you from walking off an edge, along this axis as well
            return !(ground && p.isShiftKeyDown() && to.free(box.move(0, -step, 0)) && !from.free(box.move(0, -step, 0)));
        }
        if (!from.free(box)) return true; // already stuck in something: any way out is fine
        if (!ground) return false;
        double top = box.minY;
        AABB legs = new AABB(box.minX, box.minY, box.minZ, box.maxX, box.minY + step, box.maxZ);
        for (View4.Solid s : to.solids(CollisionContext.of(p), legs, false)) top = Math.max(top, s.shape().max(Direction.Axis.Y));
        double up = top - p.getY();
        if (up > step + 1.0E-6 || !to.free(box.move(0, up + 1.0E-5, 0)) || !from.free(box.expandTowards(0, up, 0))) return false;
        p.setPos(p.getX(), top, p.getZ());
        return true;
    }

    // ------------------------------------------------------------------ the 4D position and the one vanilla knows

    /** Takes over where vanilla has put the player in the view. */
    public static void pull(LocalPlayer player) {
        if (!ClientState4.hasPos || player.isPassenger()) return;
        ClientState4.MeshParams m = ClientState4.mesh;
        SliceFrame f = m.frame();
        Vec3 at = player.position();
        ClientState4.pos = f.toWorld(at.x - m.offX(), at.y, at.z - m.offZ(), f.depthOf(ClientState4.pos));
    }

    /** Puts vanilla's player where the 4D position is drawn; what it remembers of the last tick moves along. */
    public static void mirror(LocalPlayer player) {
        double[] r = SliceManager.toRender(ClientState4.pos);
        double dx = r[0] - player.getX(), dy = r[1] - player.getY(), dz = r[2] - player.getZ();
        if (dx * dx + dy * dy + dz * dz < 1.0E-16) return;
        player.setPos(r[0], r[1], r[2]);
        player.xo += dx;
        player.yo += dy;
        player.zo += dz;
        player.xOld += dx;
        player.yOld += dy;
        player.zOld += dz;
    }

    /** Sitting in something that moves in its own layer: be where it is. */
    public static void onRide(LocalPlayer player) {
        var v = player.getVehicle();
        if (!mine(player) || !ClientState4.hasPos || v == null) return;
        ClientState4.pos = new Vec4(player.getX(), player.getY(), player.getZ(), W4.get(v));
        speed = 0;
        SliceManager.update();
        double[] r = SliceManager.toRender(ClientState4.pos);
        player.setPos(r[0], r[1], r[2]);
        send(player);
    }

    /** Reports the 4D position; called whenever vanilla reports its own. */
    public static void send(LocalPlayer player) {
        Vec4 p = ClientState4.pos;
        if (lastSent != null && lastSent.distanceSqr(p) < 1.0E-8 && lastSentZW == ClientState4.zw && ++sendTimer < 20) return;
        sendTimer = 0;
        lastSent = p;
        lastSentZW = ClientState4.zw;
        ClientPacketDistributor.sendToServer(new Net4.Move4C2S(p.x(), p.y(), p.z(), p.w(), ClientState4.FRAME.values(), player.onGround(), ClientState4.teleportSeq));
    }

    public static void forceSend() {
        lastSent = null;
    }
}
