package dev.tetraform.client.render;

import dev.tetraform.client.ClientLevel4;
import dev.tetraform.client.ClientState4;
import dev.tetraform.math.Vec4;
import dev.tetraform.world.Column4;
import dev.tetraform.world.Section4;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Works out panels before they are needed. Panels don't depend on the angle, so there is no guessing which way you
 * will turn: first the two lines the X / Z / C / B views look along (a quarter turn lands on one of them whatever
 * you do), then every other panel around you, nearest first. Once those are in, <em>every</em> angle is ready.
 * <p>
 * How far that goes depends on the memory given to the game: see {@link #limit()}. Over the limit, the columns
 * furthest from you are dropped first.
 */
public final class PanelWarmer {
    private PanelWarmer() {}

    private static final int THREADS = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 4));

    private record Job(Column4 col, int sy, boolean lines) {}

    private static volatile Job[] jobs = new Job[0];
    private static final AtomicInteger NEXT = new AtomicInteger();
    private static volatile int pz, pw;
    /** Set while a new slice is being drawn: the chunk builders get the processor to themselves. */
    private static volatile boolean paused;
    private static boolean started;
    private static long lastPlan;
    private static long plannedEpoch = -1;
    private static int plannedX, plannedZ, plannedW;
    private static final Object LOCK = new Object();

    /**
     * Memory for panels: about what the old per-angle cache used at 8 GB (a quarter of the heap), and half of
     * everything past that. 4 GB: 0.5 GB, 8 GB: 2 GB, 16 GB: 6 GB, 32 GB: 14 GB.
     */
    public static long limit() {
        long max = Runtime.getRuntime().maxMemory(), gb = 1L << 30;
        double configured = dev.tetraform.client.ClientConfig4.panelMemory();
        if (configured > 0) return (long) (configured * gb);
        return Math.max(max / 8, (max - 4 * gb) / 2);
    }

    /** Called every tick on the main thread. */
    public static void tick(ClientLevel4 level, int stableTicks) {
        paused = stableTicks < 6;
        long now = System.nanoTime();
        if (paused || now - lastPlan < 500_000_000L) return;
        lastPlan = now;
        if (ColumnMesh.BYTES.get() > limit()) evict(level);
        Vec4 p = ClientState4.pos;
        int x = (int) Math.floor(p.x()) >> 4, z = (int) Math.floor(p.z()), w = (int) Math.floor(p.w());
        long e = level.epoch();
        if (e == plannedEpoch && x == plannedX && z >> 2 == plannedZ && w >> 2 == plannedW) return;
        plannedEpoch = e;
        plannedX = x;
        plannedZ = z >> 2;
        plannedW = w >> 2;
        plan(level, x, z, w);
    }

    private static void plan(ClientLevel4 level, int cx, int z, int w) {
        record Cand(Column4 col, double dist, boolean line) {}
        List<Cand> cands = new ArrayList<>();
        int cz = z >> 4, cw = w >> 4;
        for (Column4 c : level.columns()) {
            double dx = c.cx - cx, dz = c.cz - cz, dw = c.cw - cw, d = dx * dx + dz * dz + dw * dw;
            if (dz == 0 || dw == 0) cands.add(new Cand(c, d - 10000, true));
            cands.add(new Cand(c, d, false));
        }
        cands.sort((a, b) -> Double.compare(a.dist, b.dist));
        List<Job> out = new ArrayList<>(cands.size() * 5);
        for (Cand c : cands) {
            for (int sy = Column4.SECTIONS - 1; sy >= 0; sy--) {
                Section4 s = c.col.section(sy);
                if (s == null || s.isEmpty()) continue;
                if (!c.line && ColumnMesh.of(c.col).secs[sy].built >= 256) continue;
                out.add(new Job(c.col, sy, c.line));
            }
        }
        pz = z;
        pw = w;
        jobs = out.toArray(new Job[0]);
        NEXT.set(0);
        synchronized (LOCK) {
            if (!started) {
                started = true;
                for (int i = 0; i < THREADS; i++) {
                    Thread t = new Thread(PanelWarmer::work, "Tetraform panels " + i);
                    t.setDaemon(true);
                    t.setPriority(Thread.MIN_PRIORITY + 1);
                    t.start();
                }
            }
            LOCK.notifyAll();
        }
    }

    private static void work() {
        while (true) {
            Job[] js = jobs;
            int i = NEXT.getAndIncrement();
            if (i >= js.length || !ClientState4.active) {
                synchronized (LOCK) {
                    if (js == jobs) try {
                        LOCK.wait(1000);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                continue;
            }
            try {
                run(js, js[i]);
            } catch (Throwable t) {
                dev.tetraform.Tetraform.LOGGER.error("4D panel building failed", t);
            }
        }
    }

    private static void run(Job[] plan, Job j) throws InterruptedException {
        ClientLevel4 level = ClientState4.LEVEL;
        Column4 c = j.col;
        if (level.getColumn(c.cx, c.cz, c.cw) != c) return;
        boolean overBudget = ColumnMesh.BYTES.get() > limit();
        if (overBudget && !j.lines) return;
        for (int w = 0; w < 16; w++) for (int z = 0; z < 16; z++) {
            int az = c.cz * 16 + z, aw = c.cw * 16 + w;
            if (j.lines && Math.abs(az - pz) > 4 && Math.abs(aw - pw) > 4) continue;
            while (paused) {
                if (plan != jobs) return;
                Thread.sleep(5);
            }
            if (plan != jobs) return;
            Panels4.get(level, c, j.sy, az, aw);
        }
    }

    /** Frees the columns furthest from the player until there is a tenth of the limit to spare. */
    private static void evict(ClientLevel4 level) {
        Vec4 p = ClientState4.pos;
        double x = p.x() / 16, z = p.z() / 16, w = p.w() / 16;
        List<Column4> cols = new ArrayList<>(level.columns());
        cols.sort((a, b) -> Double.compare(dist(b, x, z, w), dist(a, x, z, w)));
        long goal = limit() / 10 * 9;
        for (Column4 c : cols) {
            if (ColumnMesh.BYTES.get() <= goal) break;
            if (c.clientData instanceof ColumnMesh m) m.free();
        }
    }

    private static double dist(Column4 c, double x, double z, double w) {
        double dx = c.cx + 0.5 - x, dz = c.cz + 0.5 - z, dw = c.cw + 0.5 - w;
        return dx * dx + dz * dz + dw * dw;
    }

    /** Sections still to look at (for F3 and the self-test). */
    public static int queued() {
        return Math.max(0, jobs.length - NEXT.get());
    }

    public static void reset() {
        jobs = new Job[0];
        plannedEpoch = -1;
    }
}
