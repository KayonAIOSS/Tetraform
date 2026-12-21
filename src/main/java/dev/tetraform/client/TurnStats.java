package dev.tetraform.client;

import dev.tetraform.math.SliceFrame;
import dev.tetraform.math.Vec4;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Development aid (self-test only): measures how long a turn of the slice takes to fill the screen. Every render
 * section that finishes for the new slice is logged with its time; the report gives the time by which 50 / 90 /
 * 99 / 100 % of the sections (weighted by what they show) were complete, and when the last column arrived.
 */
public final class TurnStats {
    private TurnStats() {}

    public static final boolean ENABLED = DevSelfTest.ENABLED;

    private record Done(long at, int quads, boolean near) {}

    private static long start;
    private static int version = -1;
    private static final Map<BlockPos, Done> DONE = new HashMap<>();
    private static int fills, incomplete;
    private static long fillNanos;
    private static long columnsAt;
    private static int columnsMissingAtStart = -1;
    private static long frames, lastFrame, worstFrame;

    static synchronized void begin(int v) {
        if (!ENABLED) return;
        start = System.nanoTime();
        version = v;
        DONE.clear();
        fills = incomplete = 0;
        fillNanos = 0;
        columnsAt = 0;
        columnsMissingAtStart = -1;
        frames = 0;
        lastFrame = 0;
        worstFrame = 0;
    }

    public static synchronized void section(BlockPos origin, int v, boolean complete, int quads, long nanos) {
        if (v != version) return;
        fills++;
        fillNanos += nanos;
        if (!complete) {
            incomplete++;
            DONE.remove(origin);
            return;
        }
        double[] r = SliceManager.toRender(ClientState4.pos);
        double dx = origin.getX() + 8 - r[0], dz = origin.getZ() + 8 - r[2];
        Done old = DONE.get(origin);
        if (old == null || old.quads != quads) DONE.put(origin, new Done(System.nanoTime(), quads, dx * dx + dz * dz < 64 * 64));
    }

    static synchronized void frame() {
        if (version < 0) return;
        long now = System.nanoTime();
        if (lastFrame != 0) worstFrame = Math.max(worstFrame, now - lastFrame);
        lastFrame = now;
        frames++;
        if (columnsAt != 0) return;
        int missing = missingColumns();
        if (columnsMissingAtStart < 0) columnsMissingAtStart = missing;
        if (missing == 0) columnsAt = now;
    }

    /** Columns within 8 of the player that the slice passes through and that the client doesn't have yet. */
    static int missingColumns() {
        SliceFrame f = ClientState4.FRAME;
        Vec4 p = ClientState4.pos;
        double depth = f.depthOf(p);
        int cx = (int) Math.floor(p.x()) >> 4, cz = (int) Math.floor(p.z()) >> 4, cw = (int) Math.floor(p.w()) >> 4, n = 0;
        double h = 8 * (Math.abs(f.normalX()) + Math.abs(f.normalZ()) + Math.abs(f.normalW()));
        for (int dw = -8; dw <= 8; dw++) for (int dz = -8; dz <= 8; dz++) for (int dx = -8; dx <= 8; dx++) {
            if (dx * dx + dz * dz + dw * dw > 64) continue;
            double s = f.normalX() * ((cx + dx) * 16 + 8) + f.normalZ() * ((cz + dz) * 16 + 8) + f.normalW() * ((cw + dw) * 16 + 8) - depth;
            if (Math.abs(s) < h && ClientState4.LEVEL.getColumn(cx + dx, cz + dz, cw + dw) == null) n++;
        }
        return n;
    }

    private static final Map<String, Integer> CHANGES = new HashMap<>();

    static synchronized void change(net.minecraft.world.level.block.state.BlockState old, net.minecraft.world.level.block.state.BlockState now, boolean heights, boolean glow) {
        CHANGES.merge(old.getBlock().getDescriptionId().replace("block.minecraft.", "") + ">" + now.getBlock().getDescriptionId().replace("block.minecraft.", "")
                + (heights ? " H" : "") + (glow ? " L" : ""), 1, Integer::sum);
    }

    private static final java.util.concurrent.atomic.LongAdder PANELS = new java.util.concurrent.atomic.LongAdder(), PANEL_NANOS = new java.util.concurrent.atomic.LongAdder(),
            LIT = new java.util.concurrent.atomic.LongAdder(), UNLIT = new java.util.concurrent.atomic.LongAdder(), LIGHT_NANOS = new java.util.concurrent.atomic.LongAdder();

    public static void panel(long nanos) {
        PANELS.increment();
        PANEL_NANOS.add(nanos);
    }

    public static void light(long nanos, boolean any) {
        (any ? LIT : UNLIT).increment();
        LIGHT_NANOS.add(nanos);
    }

    /** What building panels has cost so far. */
    static String panels() {
        long n = Math.max(1, PANELS.sum()), ns = PANEL_NANOS.sum(), l = LIGHT_NANOS.sum();
        return n + " panels in " + ns / 1_000_000 + " ms (" + ns / n + " ns each), of that light " + l / 1_000_000 + " ms for " + LIT + " lit and " + UNLIT + " dark sections";
    }

    static synchronized String report() {

        String s = "columns missing at start " + columnsMissingAtStart + ", all there after " + ms(columnsAt)
                + "; section fills " + fills + " (" + incomplete + " incomplete), avg " + (fills == 0 ? 0 : fillNanos / fills / 1000) + " us; near: "
                + curve(true) + "; all: " + curve(false) + "; frames " + frames + " worst " + worstFrame / 1_000_000 + " ms";
        version = -1;
        List<String> c = new ArrayList<>();
        CHANGES.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(8).forEach(e -> c.add(e.getKey() + " x" + e.getValue()));
        CHANGES.clear();
        return s + "; changes " + c;
    }

    private static String ms(long at) {
        return at == 0 ? "never" : (at - start) / 1_000_000 + " ms";
    }

    private static String curve(boolean near) {
        List<Done> l = new ArrayList<>();
        long total = 0;
        for (Done d : DONE.values()) if ((d.near || !near) && d.quads > 0) { l.add(d); total += d.quads; }
        l.sort((a, b) -> Long.compare(a.at, b.at));
        StringBuilder sb = new StringBuilder(l.size() + " sections " + total + " quads ");
        double[] marks = {0.02, 0.5, 0.9, 1.0};
        long sum = 0;
        int m = 0;
        long[] at = new long[4];
        for (Done d : l) {
            sum += d.quads;
            while (m < 4 && sum >= marks[m] * total - 0.5) at[m++] = d.at;
        }
        for (int i = 0; i < 4; i++) sb.append((int) (marks[i] * 100)).append("%@").append(ms(at[i])).append(i < 3 ? " " : "");
        return sb.toString();
    }
}
