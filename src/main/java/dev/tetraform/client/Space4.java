package dev.tetraform.client;

import dev.tetraform.math.BlockPos4;
import dev.tetraform.math.Vec4;
import dev.tetraform.net.Net4;
import dev.tetraform.world.Access4;
import dev.tetraform.world.View4;
import dev.tetraform.world.ViewHooks4;
import dev.tetraform.world.W4;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * How vanilla's client code sees the 4D world: blocks through the view for the player, the camera, particles and other
 * mods; blocks in a W layer for other creatures; blocks the player just changed before the server has answered; and
 * sounds and particles that happen at a 4D place put where the player would hear and see them.
 */
public final class Space4 {
    private Space4() {}

    // ------------------------------------------------------------------ blocks through the view

    /** @param body answer for the cell the player stands in at exactly where they stand (their own tick) */
    private record ViewMapper(boolean body) implements Access4.Mapper {
        @Override
        public BlockPos4 at(int x, int y, int z) {
            View4 v = ClientState4.view();
            LocalPlayer p = body ? Minecraft.getInstance().player : null;
            if (p != null && x == (int) Math.floor(p.getX()) && z == (int) Math.floor(p.getZ())) return v.blockAt(p.getX(), y, p.getZ());
            BlockPos4 q = Pick4.pinned(x, y, z);
            return q != null ? q : v.cell(x, y, z);
        }

        @Override
        public BlockState get(int x, int y, int z) {
            return ClientState4.view().seen(ClientState4.LEVEL.getBlock(at(x, y, z)));
        }

        /** Only what the player does right now is shown before the server has done it. */
        @Override
        public boolean set(int x, int y, int z, BlockState state, int flags) {
            var level = Minecraft.getInstance().level;
            var now = level == null ? null : ((dev.tetraform.mixin.ClientLevelPrediction4Accessor) level).tetraform$prediction();
            return now != null && now.isPredicting() && predict(at(x, y, z), ClientState4.view().seen(state), now.currentSequence());
        }

        @Override
        public int surface(int x, int z) {
            BlockPos4 p = at(x, 0, z);
            return ClientState4.LEVEL.heightAt(p.x(), p.z(), p.w());
        }

        @Override
        public View4 view() {
            return ClientState4.view();
        }

        @Override
        public BlockEntity getBlockEntity(int x, int y, int z) {
            return Pick4.blockEntityAt(x, y, z);
        }
    }

    private static final Access4.Mapper VIEW = new ViewMapper(false), BODY = new ViewMapper(true);

    /** Blocks in one W layer ({@code sideways} NaN), or in a sideways one (vanilla z is W, at that z). */
    private record LayerMapper(double w, double sideways) implements Access4.Mapper {
        @Override
        public BlockPos4 at(int x, int y, int z) {
            return Double.isNaN(sideways) ? new BlockPos4(x, y, z, (int) Math.floor(w)) : new BlockPos4(x, y, (int) Math.floor(sideways), z);
        }

        @Override
        public Vec4 point(double x, double y, double z) {
            return Double.isNaN(sideways) ? new Vec4(x, y, z, w) : new Vec4(x, y, sideways + 0.5, z);
        }

        @Override
        public BlockState get(int x, int y, int z) {
            return Double.isNaN(sideways) ? ClientState4.LEVEL.getBlock(x, y, z, (int) Math.floor(w)) : ClientState4.LEVEL.getBlock(at(x, y, z));
        }

        @Override
        public boolean set(int x, int y, int z, BlockState state, int flags) {
            return false;
        }

        @Override
        public int surface(int x, int z) {
            BlockPos4 p = at(x, 0, z);
            return ClientState4.LEVEL.heightAt(p.x(), p.z(), p.w());
        }
    }

    static void install() {
        Access4.Hooks4Client.localPlayer = e -> e == Minecraft.getInstance().player;
        Access4.clientSlice = w -> ClientState4.active ? new LayerMapper(w, Double.NaN) : null;
        Access4.clientRender = () -> ClientState4.active ? BODY : null;
        // everything else on the render thread (mods such as Jade, particles, camera fluid checks, shadows)
        Access4.clientDefault = level -> {
            Minecraft mc = Minecraft.getInstance();
            return ClientState4.active && mc != null && level == mc.level && mc.isSameThread() ? VIEW : null;
        };
        View4.moving = (v, box, out) -> {
            if (v.level == ClientState4.LEVEL) MovingBlocks4.solids(v, box, out);
        };
        ViewHooks4.clientEntities = (box, out) -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null || mc.player == null) return;
            for (Entity e : mc.level.entitiesForRendering()) {
                if (e == mc.player || e.isRemoved() || e.isPassengerOfSameVehicle(mc.player) || EntityView4.alpha(e) < 0.999f) continue;
                var b = Pick4.drawnBox(e, 1, 1);
                if (b.intersects(box)) out.accept(e, b);
            }
            if (mc.player.getBoundingBox().intersects(box)) out.accept(mc.player, mc.player.getBoundingBox());
        };
        ViewHooks4.drawnInPlace = e -> {
            if (e == Minecraft.getInstance().player) return true;
            if (EntityView4.alpha(e) < 0.999f) return false;
            double[] r = SliceManager.toRender(new Vec4(e.getX(), e.getY(), e.getZ(), W4.get(e)));
            return Math.abs(r[0] - e.getX()) + Math.abs(r[2] - e.getZ()) < 0.05;
        };
        ViewHooks4.clientOffset = (a, b) -> {
            LocalPlayer me = Minecraft.getInstance().player;
            if (me == null || a != me && b != me) return null;
            double[] p = a == me ? new double[]{me.getX(), 0, me.getZ()} : SliceManager.toRender(new Vec4(a.getX(), 0, a.getZ(), W4.get(a)));
            double[] q = b == me ? new double[]{me.getX(), 0, me.getZ()} : SliceManager.toRender(new Vec4(b.getX(), 0, b.getZ(), W4.get(b)));
            return new double[]{q[0] - p[0], q[2] - p[2]};
        };
    }

    // ------------------------------------------------------------------ changes ahead of the server

    private record Held(BlockState server, int seq) {}

    private static final Map<BlockPos4, Held> HELD = new HashMap<>();

    private static boolean predict(BlockPos4 p, BlockState state, int seq) {
        BlockState old = ClientState4.LEVEL.getBlock(p);
        if (old == state) return false;
        Held h = HELD.get(p);
        HELD.put(p, new Held(h == null ? old : h.server, seq));
        ClientState4.LEVEL.setClient(p, state);
        return true;
    }

    /** The server's version of a block: shown at once, unless the player's own newer change there is still unanswered. */
    static void serverBlock(BlockPos4 p, BlockState state) {
        Held h = HELD.isEmpty() ? null : HELD.get(p);
        if (h != null) HELD.put(p, new Held(state, h.seq));
        else ClientState4.LEVEL.setClient(p, state);
    }

    /** Everything up to this action has been answered: show what the server has. */
    static void settle(int seq) {
        for (Iterator<Map.Entry<BlockPos4, Held>> it = HELD.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            if (e.getValue().seq > seq) continue;
            it.remove();
            ClientState4.LEVEL.setClient(e.getKey(), e.getValue().server);
        }
    }

    // ------------------------------------------------------------------ sounds, particles and cracks from a 4D place

    /** Handles a vanilla effect packet in the slice its coordinates are in. */
    @SuppressWarnings("unchecked")
    static void effect(Net4.Fx4S2C fx) {
        ClientPacketListener net = Minecraft.getInstance().getConnection();
        if (net == null || !ClientState4.active || !ClientState4.hasPos) return;
        Access4.run(new LayerMapper(fx.w(), fx.sideways()), () -> {
            ((Packet<ClientPacketListener>) (Packet<?>) fx.packet()).handle(net);
            return null;
        });
    }

    /** The layer the running code's coordinates are in, or null if they are view coordinates already. */
    public static Access4.Mapper layer() {
        if (!ClientState4.active) return null;
        Access4.Mapper m = Access4.entityContextOnly();
        return m instanceof LayerMapper ? m : null;
    }

    /** How far a place is from the slice on screen, along the hidden axis. */
    public static double offView(Vec4 p) {
        ClientState4.MeshParams m = ClientState4.mesh;
        return Math.abs(m.frame().depthOf(p) - m.depth());
    }

    /**
     * Where to play a sound made at a 4D place: in its direction on screen, at its true 4D distance, so that something
     * a few layers away sounds as far off as it is.
     */
    public static Vec3 hear(Vec4 p) {
        double[] r = SliceManager.toRender(p);
        Vec3 cam = Minecraft.getInstance().gameRenderer.mainCamera().position(), d = new Vec3(r[0], r[1], r[2]).subtract(cam);
        double off = ClientState4.FRAME.depthOf(p) - ClientState4.FRAME.depthOf(ClientState4.pos), flat = d.length(), far = Math.sqrt(flat * flat + off * off);
        return flat < 0.01 ? cam.add(0, far, 0) : cam.add(d.scale(far / flat));
    }

    /** A block being broken: how it is drawn is up to {@code EntityRenderer4}. */
    public record Crack(BlockPos4 pos, int stage, long since) {}

    public static final Map<Integer, Crack> CRACKS = new HashMap<>();

    public static void crack(int id, BlockPos cell, int stage) {
        var mc = Minecraft.getInstance();
        if (stage < 0 || stage > 9) {
            CRACKS.remove(id);
            return;
        }
        Access4.Mapper m = layer();
        BlockPos4 mine = Pick4.miningPos();
        BlockPos4 p = m != null ? m.at(cell.getX(), cell.getY(), cell.getZ())
                : mc.player != null && id == mc.player.getId() && mine != null && ClientState4.target != null ? ClientState4.target.pos() : VIEW.at(cell.getX(), cell.getY(), cell.getZ());
        CRACKS.put(id, new Crack(p, stage, mc.level == null ? 0 : mc.level.getGameTime()));
    }

    static void reset() {
        HELD.clear();
        CRACKS.clear();
        MovingBlocks4.clear();
        Pick4.reset();
        Movement4.stop();
    }
}
