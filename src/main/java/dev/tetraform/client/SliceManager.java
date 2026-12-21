package dev.tetraform.client;

import dev.tetraform.client.render.PanelWarmer;
import dev.tetraform.math.SliceFrame;
import dev.tetraform.math.Vec4;
import dev.tetraform.world.Column4;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;

import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * Keeps the terrain meshes in step with the viewer's hyperplane. A remesh happens only when the hyperplane
 * changes: the zw angle changes, or the viewer crosses a step along the normal. Walking within the slice and
 * mouse look never trigger one. Block and column changes dirty only the sections the slice shows them in.
 * <p>
 * The geometry itself comes from {@link dev.tetraform.client.render.Panels4}, which don't depend on the slice, so a
 * remesh is a copy; {@link PanelWarmer} has them ready before you turn.
 */
public final class SliceManager {
    private SliceManager() {}

    private static boolean dirtyAll;
    /** Render sections to rebuild this tick, and ones that can wait until a burst of arriving columns is over. */
    private static final LongOpenHashSet DIRTY = new LongOpenHashSet(), LATER = new LongOpenHashSet();
    private static int laterQuiet, laterAge;

    /** Depth step for slices that aren't axis-aligned: finer looks smoother when walking, coarser rebuilds less. */
    public static final double OBLIQUE_DEPTH_STEP = 0.25;

    /** Depth used for meshing. Axis-aligned slices only change when crossing a whole block. */
    public static double quantizeDepth(SliceFrame f, double depth) {
        if (f.isAxisAligned()) return Math.floor(depth) + 0.5;
        return Math.round(depth / OBLIQUE_DEPTH_STEP) * OBLIQUE_DEPTH_STEP + 1.0E-4;
    }

    private static int stableTicks;

    /** Call each tick; schedules a full remesh if the hyperplane moved. */
    public static void update() {
        ClientState4.MeshParams m = ClientState4.mesh;
        SliceFrame f = ClientState4.FRAME;
        Vec4 p = ClientState4.pos;
        double depth = quantizeDepth(f, f.depthOf(p));
        boolean frameChanged = !m.frame().approxEquals(f, 1.0E-12);
        if (frameChanged || Math.abs(depth - m.depth()) > 1.0E-9) {
            double offX = m.offX(), offZ = m.offZ();
            if (frameChanged) {
                // keep the player's render-space position fixed so rotating never moves the camera
                offX = m.renderX(p.x(), p.z(), p.w()) - f.localX(p.x(), p.z(), p.w());
                offZ = m.renderZ(p.x(), p.z(), p.w()) - f.localZ(p.x(), p.z(), p.w());
                // back at zw = 0, render space is world space again (vanilla systems line up exactly)
                if (Math.abs(f.zwAngle()) < 1.0E-9) { offX = 0; offZ = 0; }
                // straight views line up with whole cells, so that vanilla's cells are exactly the blocks
                else if (f.isAxisAligned()) { offX = Math.rint(offX); offZ = Math.rint(offZ); }
            }
            publish(new ClientState4.MeshParams(f.copy(), depth, offX, offZ, m.version() + 1, frameChanged));
        } else {
            stableTicks++;
        }
        flush();
        PanelWarmer.tick(ClientState4.LEVEL, stableTicks);
    }

    /** Fresh mapping after a teleport: offsets reset to zero (matches the server's view of the player). */
    public static void forceRemesh() {
        ClientState4.MeshParams m = ClientState4.mesh;
        SliceFrame f = ClientState4.FRAME;
        publish(new ClientState4.MeshParams(f.copy(), quantizeDepth(f, f.depthOf(ClientState4.pos)), 0, 0, m.version() + 1, true));
    }

    private static void publish(ClientState4.MeshParams next) {
        ClientState4.mesh = next;
        if (TurnStats.ENABLED && next.loadVisibly()) TurnStats.begin(next.version());
        dirtyAll = true;
        stableTicks = 0;
        framesSince = 0;
    }

    private static int framesSince = 1000;

    /** Is the picture being replaced right now? */
    public static boolean turning() {
        return framesSince < 15 && ClientState4.active;
    }

    /** Called each rendered frame. */
    public static void onFrame() {
        framesSince++;
        if (TurnStats.ENABLED && ClientState4.active) TurnStats.frame();
    }

    public static void reset() {
        DIRTY.clear();
        LATER.clear();
        PanelWarmer.reset();
    }

    // ------------------------------------------------------------------ mapping and edits

    /** Render-space position (vanilla coordinates) of a 4D point under the current mesh mapping. */
    public static double[] toRender(Vec4 p) {
        ClientState4.MeshParams m = ClientState4.mesh;
        return new double[]{m.renderX(p.x(), p.z(), p.w()), p.y(), m.renderZ(p.x(), p.z(), p.w())};
    }

    /** Rebuilds the render sections in which the slice shows any of these blocks (inclusive block coordinates). */
    public static void markBox(int x0, int x1, int y0, int y1, int z0, int z1, int w0, int w1) {
        mark(DIRTY, x0, x1, y0, y1, z0, z1, w0, w1);
    }

    /** Like {@link #markBox}, once no more columns have arrived for a moment (each would dirty the same edges again). */
    public static void markBoxLater(int x0, int x1, int y0, int y1, int z0, int z1, int w0, int w1) {
        mark(LATER, x0, x1, y0, y1, z0, z1, w0, w1);
        laterQuiet = 0;
    }

    private static void mark(LongOpenHashSet set, int x0, int x1, int y0, int y1, int z0, int z1, int w0, int w1) {
        if (dirtyAll) return;
        ClientState4.MeshParams m = ClientState4.mesh;
        // clip the slice's line (z = c u - s d, w = s u + c d) to the z-w rectangle
        double c = m.frame().get(1, 1), s = m.frame().get(2, 1), d = m.depth();
        double lo = -1.0E9, hi = 1.0E9;
        double[] dir = {c, s}, at = {-s * d, c * d}, a = {z0, w0}, b = {z1 + 1, w1 + 1};
        for (int i = 0; i < 2; i++) {
            if (Math.abs(dir[i]) < 1.0E-9) {
                if (at[i] < a[i] || at[i] > b[i]) return;
                continue;
            }
            double t0 = (a[i] - at[i]) / dir[i], t1 = (b[i] - at[i]) / dir[i];
            lo = Math.max(lo, Math.min(t0, t1));
            hi = Math.min(hi, Math.max(t0, t1));
        }
        if (lo > hi) return;
        // a square belongs to the section its centre is in, up to 0.71 from any point of the line inside it
        int sz0 = (int) Math.floor(lo + m.offZ() - 0.75) >> 4, sz1 = (int) Math.floor(hi + m.offZ() + 0.75) >> 4;
        int ox = (int) Math.round(m.offX()), sy0 = Math.max(0, y0 >> 4), sy1 = Math.min(Column4.SECTIONS - 1, y1 >> 4);
        for (int x = x0 + ox >> 4; x <= x1 + ox >> 4; x++) for (int z = sz0; z <= sz1; z++) for (int y = sy0; y <= sy1; y++) set.add(SectionPos.asLong(x, y, z));
    }

    private static void flush() {
        ClientLevel level = Minecraft.getInstance().level;
        var player = Minecraft.getInstance().player;
        if (level == null || player == null) return;
        int rd = Minecraft.getInstance().options.getEffectiveRenderDistance() + 1;
        int sx = player.blockPosition().getX() >> 4, sz = player.blockPosition().getZ() >> 4;
        if (dirtyAll) {
            dirtyAll = false;
            DIRTY.clear();
            LATER.clear();
            int top = Math.min(Column4.SECTIONS - 1, ClientState4.LEVEL.maxY() >> 4);
            level.setSectionRangeDirty(sx - rd, 0, sz - rd, sx + rd, top, sz + rd);
            return;
        }
        if (!LATER.isEmpty() && (++laterQuiet > 4 || ++laterAge > 20)) {
            laterAge = 0;
            DIRTY.addAll(LATER);
            LATER.clear();
        }
        if (DIRTY.isEmpty()) return;
        for (LongIterator it = DIRTY.iterator(); it.hasNext(); ) {
            long k = it.nextLong();
            int x = SectionPos.x(k), y = SectionPos.y(k), z = SectionPos.z(k);
            if (Math.abs(x - sx) <= rd && Math.abs(z - sz) <= rd) level.setSectionRangeDirty(x, y, z, x, y, z);
        }
        DIRTY.clear();
    }
}
