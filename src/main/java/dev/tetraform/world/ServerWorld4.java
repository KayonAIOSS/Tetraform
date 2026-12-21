package dev.tetraform.world;

import dev.tetraform.Config4;
import dev.tetraform.PlayerState4;
import dev.tetraform.Tetraform;
import dev.tetraform.math.AABB4;
import dev.tetraform.math.BlockPos4;
import dev.tetraform.math.Direction4;
import dev.tetraform.math.SliceFrame;
import dev.tetraform.math.Vec4;
import dev.tetraform.net.Net4;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

/**
 * The authoritative 4D world on the logical server: column streaming and persistence, block updates,
 * scheduled ticks (fluids, redstone, gravity), and 4D entities.
 */
public final class ServerWorld4 {
    private static final Map<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>, ServerWorld4> INSTANCES = new HashMap<>();

    private final MinecraftServer server;
    private final ServerLevel level;
    private final Level4 level4 = new Level4();
    private final TerrainGenerator4 generator;
    /** Overworld, Nether or End terrain. */
    public final Tetraform.Kind kind;
    /** The W layer the End's dragon fight (and the arrival platform) is in. */
    public static final double END_FIGHT_W = 0.5;
    private final ExecutorService workers;
    private final Path dir;
    private final Behaviors4 behaviors;
    private final RandomSource random = RandomSource.create();

    private final Map<Long, CompletableFuture<Column4>> loading = new HashMap<>();
    private final Map<UUID, Tracker> trackers = new HashMap<>();
    /** In the order they came, which is the order vanilla ticks them in (moving pistons depend on it). */
    private final Map<Long, BlockEntities4.BE4> blockEntities = new LinkedHashMap<>();
    private final Set<Long> changedBlocks = new LinkedHashSet<>();
    private final Queue4<Block> blockTicks = new Queue4<>();
    private final Queue4<net.minecraft.world.level.material.Fluid> fluidTicks = new Queue4<>();
    private long tick;

    /**
     * Scheduled ticks with vanilla's rules (its LevelTicks): one per place and block, by time, then priority, then the
     * order they were asked for; everything due in a tick is taken out first and then run.
     */
    private static final class Queue4<T> {
        private record Key(long pos, Object type) {}

        private record Entry(long at, int priority, long seq, Key key) implements Comparable<Entry> {
            public int compareTo(Entry o) {
                int c = Long.compare(at, o.at);
                if (c == 0) c = Integer.compare(priority, o.priority);
                return c != 0 ? c : Long.compare(seq, o.seq);
            }
        }

        private final PriorityQueue<Entry> queue = new PriorityQueue<>();
        private final Set<Key> keys = new HashSet<>();
        private final ArrayDeque<Entry> due = new ArrayDeque<>();
        private final Set<Key> dueKeys = new HashSet<>();
        private long seq;

        void add(long pos, T type, long at, int priority) {
            Key k = new Key(pos, type);
            if (keys.add(k)) queue.add(new Entry(at, priority, seq++, k));
        }

        boolean has(long pos, Object type) {
            return keys.contains(new Key(pos, type));
        }

        boolean due(long pos, Object type) {
            return dueKeys.contains(new Key(pos, type));
        }

        /** What is waiting in one column. */
        net.minecraft.nbt.ListTag save(long column, long now, java.util.function.Function<Object, String> name) {
            net.minecraft.nbt.ListTag out = new net.minecraft.nbt.ListTag();
            List<Entry> all = new ArrayList<>();
            for (Entry e : queue) {
                BlockPos4 p = BlockPos4.of(e.key.pos);
                if (Column4.key(p.x() >> 4, p.z() >> 4, p.w() >> 4) == column) all.add(e);
            }
            Collections.sort(all);
            for (Entry e : all) {
                CompoundTag t = new CompoundTag();
                t.putLong("pos", e.key.pos);
                t.putString("type", name.apply(e.key.type));
                t.putInt("in", (int) (e.at - now));
                t.putInt("priority", e.priority);
                out.add(t);
            }
            return out;
        }

        void drop(java.util.function.LongPredicate at) {
            queue.removeIf(e -> at.test(e.key.pos) && keys.remove(e.key));
        }

        /** At most 65536 a tick, like vanilla, and about 15 ms: a flood slows down rather than stalling the server. */
        @SuppressWarnings("unchecked")
        void run(long now, java.util.function.BiConsumer<BlockPos4, T> run) {
            long deadline = System.nanoTime() + 15_000_000L;
            while (!queue.isEmpty() && queue.peek().at <= now && due.size() < 65536) {
                Entry e = queue.poll();
                keys.remove(e.key);
                due.add(e);
                dueKeys.add(e.key);
            }
            for (int n = 0; !due.isEmpty() && ((++n & 63) != 0 || System.nanoTime() < deadline); ) {
                Entry e = due.poll();
                dueKeys.remove(e.key);
                run.accept(BlockPos4.of(e.key.pos), (T) e.key.type);
            }
            // out of time: the rest comes first next tick
            for (Entry e : due) if (keys.add(e.key)) queue.add(e);
            due.clear();
            dueKeys.clear();
        }
    }

    private static final class Tracker {
        final Set<Long> sent = new HashSet<>();
        /** Columns the player should have, most urgent first; the first activeCount are {@link Column4#active}. */
        long[] needed = new long[0];
        int activeCount, ready;
        Set<Long> neededSet = Set.of();
        Vec4 lastComputePos;
        double[] lastFrame;
        int recomputeIn;
    }

    private ServerWorld4(MinecraftServer server, ServerLevel level) {
        this.server = server;
        this.level = level;
        this.kind = Tetraform.kind(level);
        java.util.List<EndTerrain4.Spike> spikes = new java.util.ArrayList<>();
        if (kind == Tetraform.Kind.END) {
            for (var sp : net.minecraft.world.level.levelgen.feature.EndSpikeFeature.getSpikesForLevel(level)) {
                spikes.add(new EndTerrain4.Spike(sp.getCenterX(), sp.getCenterZ(), sp.getRadius(), sp.getHeight(), sp.isGuarded()));
            }
        }
        this.generator = new TerrainGenerator4(level.getSeed(), kind, spikes);
        this.generator.structures = new Structures4(server, generator, level.getSeed(), kind);
        int threads = Config4.GEN_THREADS.get();
        if (threads <= 0) threads = Math.max(1, Math.min(6, Runtime.getRuntime().availableProcessors() - 2));
        this.workers = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "Tetraform-4D-Worker");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        });
        var id = level.dimension().identifier();
        this.dir = server.getWorldPath(LevelResource.ROOT).resolve("tetraform4d").resolve(id.getNamespace()).resolve(id.getPath());
        boolean fresh = !Files.exists(dir);
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            Tetraform.LOGGER.error("Could not create 4D save directory", e);
        }
        if (fresh && kind == Tetraform.Kind.END && level.getDragonFight() != null) {
            // an End that was 3D until now: forget its old fight (dragon, exit portal) and start one in 4D
            var fight = net.minecraft.world.level.dimension.end.EnderDragonFight.createDefault();
            fight.init(level, level.getSeed(), net.minecraft.core.BlockPos.ZERO);
            level.getDataStorage().set(net.minecraft.world.level.dimension.end.EnderDragonFight.TYPE, fight);
            level.setDragonFight(fight);
        }
        this.behaviors = new Behaviors4(this);
    }

    /** The 4D world backing {@code level}, or null if that level is not four-dimensional. */
    public static ServerWorld4 get(ServerLevel level) {
        if (!Tetraform.is4D(level)) return null;
        ServerWorld4 w = INSTANCES.get(level.dimension());
        if (w == null || w.level != level) {
            if (w != null) w.close();
            w = new ServerWorld4(level.getServer(), level);
            INSTANCES.put(level.dimension(), w);
        }
        return w;
    }

    public static ServerWorld4 getIfLoaded(ServerLevel level) {
        ServerWorld4 w = INSTANCES.get(level.dimension());
        return w != null && w.level == level ? w : null;
    }

    /**
     * The 4D world a command or 3D player should go to: their own level if it is 4D, otherwise the overworld if
     * it is 4D, otherwise the tesseract dimension.
     */
    public static ServerWorld4 defaultFor(MinecraftServer server, ServerLevel current) {
        if (current != null && Tetraform.is4D(current)) return get(current);
        ServerLevel ow = server.overworld();
        if (Tetraform.is4D(ow)) return get(ow);
        ServerLevel t = server.getLevel(Tetraform.TESSERACT);
        return t == null ? null : get(t);
    }

    public static void shutdown() {
        for (ServerWorld4 w : INSTANCES.values()) w.close();
        Net4.ColumnS2C.clearHandover();
        INSTANCES.clear();
    }

    private void close() {
        saveAll(true);
        workers.shutdown();
        try {
            workers.awaitTermination(30, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    public Level4 level() { return level4; }
    public ServerLevel serverLevel() { return level; }
    public RandomSource random() { return random; }
    public TerrainGenerator4 generator() { return generator; }
    public long gameTick() { return tick; }
    public Behaviors4 behaviors() { return behaviors; }

    // ------------------------------------------------------------------ players

    public static PlayerState4 state(ServerPlayer p) {
        return p.getData(Tetraform.PLAYER4.get());
    }

    public Vec4 pos4(ServerPlayer p) {
        return state(p).pos;
    }

    public List<ServerPlayer> players() {
        return level.players();
    }

    public ServerPlayer nearestPlayer(Vec4 pos, double maxDist) {
        ServerPlayer best = null;
        double bd = maxDist * maxDist;
        for (ServerPlayer p : level.players()) {
            if (p.isSpectator() || !p.isAlive()) continue;
            double d = state(p).pos.add(0, 0.9, 0, 0).distanceSqr(pos);
            if (d < bd) { bd = d; best = p; }
        }
        return best;
    }

    /** Ensures the spawn columns exist and returns a safe surface position. */
    public Vec4 findSurface(double x, double z, double w) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z), bw = (int) Math.floor(w);
        Column4 c = loadNow(bx >> 4, bz >> 4, bw >> 4);
        int y = c.height(bx & 15, bz & 15, bw & 15);
        if (kind == Tetraform.Kind.NETHER) {
            // under the roof: the first open floor above the lava sea
            y = NetherTerrain4.LAVA_LEVEL + 1;
            while (y < NetherTerrain4.ROOF - 3 && !(BlockShapes4.fullOpaque(c.get(bx & 15, y - 1, bz & 15, bw & 15))
                    && c.get(bx & 15, y, bz & 15, bw & 15).isAir() && c.get(bx & 15, y + 1, bz & 15, bw & 15).isAir())) y++;
            return new Vec4(bx + 0.5, y, bz + 0.5, bw + 0.5);
        }
        while (y < Column4.HEIGHT - 2 && (!c.get(bx & 15, y, bz & 15, bw & 15).isAir() || !c.get(bx & 15, y + 1, bz & 15, bw & 15).isAir())) y++;
        return new Vec4(bx + 0.5, Math.max(y, TerrainGenerator4.SEA_LEVEL + 1), bz + 0.5, bw + 0.5);
    }

    public void onPlayerEnter(ServerPlayer p) {
        trackers.put(p.getUUID(), new Tracker());
        PlayerState4 st = state(p);
        String dim = level.dimension().identifier().toString();
        if (!st.initialized || !st.dimension.equals(dim)) {
            st.pos = findSurface(0.5, 0.5, 0.5);
            st.frame.setIdentity();
            st.initialized = true;
            st.dimension = dim;
        }
        sendTeleport(p, true);
    }

    public void onPlayerLeave(ServerPlayer p) {
        trackers.remove(p.getUUID());
    }

    public void sendTeleport(ServerPlayer p, boolean reset) {
        PlayerState4 st = state(p);
        st.lastUpdate = tick;
        // the server keeps players' vanilla positions in true world coordinates (x, y, z); W is separate
        W4.set(p, st.pos.w());
        if (p.level() == level) {
            OWN_TELEPORT.set(true);
            try {
                p.connection.teleport(st.pos.x(), st.pos.y(), st.pos.z(), p.getYRot(), p.getXRot());
            } finally {
                OWN_TELEPORT.set(false);
            }
        }
        st.teleportSeq++;
        PacketDistributor.sendToPlayer(p, new Net4.Teleport4S2C(st.pos.x(), st.pos.y(), st.pos.z(), st.pos.w(), st.frame.values(), reset, st.teleportSeq));
        Tracker t = trackers.get(p.getUUID());
        if (t != null) t.recomputeIn = 0;
    }

    private static final ThreadLocal<Boolean> OWN_TELEPORT = ThreadLocal.withInitial(() -> false);

    /**
     * Any other server-side teleport of a player in a 4D level (ender pearls, chorus fruit, /spreadplayers,
     * waystones and other mods' teleporters) moves the 4D position too, keeping the player's W.
     */
    public static void afterVanillaTeleport(ServerPlayer p) {
        if (OWN_TELEPORT.get() || !Tetraform.is4D(p.level())) return;
        ServerWorld4 w = get((ServerLevel) p.level());
        if (w == null) return;
        PlayerState4 st = state(p);
        if (p.level().getGameTime() < st.keep4DUntil || !st.initialized) return;
        Double pearlW = Projectiles4.TELEPORT_W.get();
        st.pos = new Vec4(p.getX(), p.getY(), p.getZ(), pearlW != null ? pearlW : st.pos.w());
        st.dimension = p.level().dimension().identifier().toString();
        w.loadNow((int) Math.floor(p.getX()) >> 4, (int) Math.floor(p.getZ()) >> 4, (int) Math.floor(st.pos.w()) >> 4);
        w.sendTeleport(p, false);
    }

    /** Moves a player to a 4D location, bringing them into the tesseract dimension first if needed. */
    public void teleport(ServerPlayer p, Vec4 target, SliceFrame frame) {
        teleport(p, target, frame, p.getYRot(), p.getXRot());
    }

    /** Teleport with an explicit view: vanilla yaw and pitch plus (via {@code frame}) the zw rotation. */
    public void teleport(ServerPlayer p, Vec4 target, SliceFrame frame, float yaw, float pitch) {
        p.setYRot(yaw);
        p.setXRot(pitch);
        p.setYHeadRot(yaw);
        PlayerState4 st = state(p);
        st.pos = target;
        st.initialized = true;
        st.dimension = level.dimension().identifier().toString();
        if (frame != null) st.frame.set(frame);
        loadNow((int) Math.floor(target.x()) >> 4, (int) Math.floor(target.z()) >> 4, (int) Math.floor(target.w()) >> 4);
        if (p.level() != level) {
            W4.set(p, st.pos.w());
            p.teleportTo(level, st.pos.x(), st.pos.y(), st.pos.z(), Set.of(), yaw, pitch, true);
            // onPlayerEnter is triggered by the dimension change event
        } else {
            sendTeleport(p, false);
        }
    }

    public static void handleMove(ServerPlayer p, Net4.Move4C2S m) {
        ServerWorld4 w = get(p.level());
        if (w == null) return;
        PlayerState4 st = state(p);
        if (!st.dimension.equals(p.level().dimension().identifier().toString())) return;
        if (m.teleportSeq() != st.teleportSeq) return; // sent before the client saw the latest teleport
        Vec4 np = new Vec4(m.x(), m.y(), m.z(), m.w());
        if (!Double.isFinite(np.lengthSqr())) return;
        double moved = np.distance(st.pos);
        long dt = Math.max(1, w.tick - st.lastUpdate);
        if (moved > 12 + dt * 4 && !p.isCreative() && !p.isSpectator()) {
            Tetraform.LOGGER.warn("{} moved too quickly in 4D ({} blocks)", p.getPlainTextName(), moved);
            w.sendTeleport(p, false);
            return;
        }
        // vanilla counts the walk through x and z (hunger, statistics); add what the step through W makes it longer
        double flat = Math.hypot(np.x() - st.pos.x(), np.z() - st.pos.z()), dw = np.w() - st.pos.w();
        if (dw != 0 && moved < 4 && !p.isPassenger()) p.checkMovementStatistics(Math.sqrt(flat * flat + dw * dw) - flat, 0, 0);
        st.pos = np;
        W4.set(p, np.w());
        SliceFrame f = new SliceFrame(m.frame());
        f.orthonormalize();
        st.frame.set(f);
        st.lastUpdate = w.tick;
    }

    // ------------------------------------------------------------------ columns

    private Path columnFile(long key) {
        return dir.resolve("c." + Column4.keyX(key) + "." + Column4.keyZ(key) + "." + Column4.keyW(key) + ".t4");
    }

    /** Time spent generating terrain and how many columns that made (self-test output). */
    public static final java.util.concurrent.atomic.LongAdder GEN_NANOS = new java.util.concurrent.atomic.LongAdder(), GEN_COUNT = new java.util.concurrent.atomic.LongAdder();

    /** Is this block in a column where the world runs, not one that is only loaded to be looked at? */
    public boolean isActive(int x, int z, int w) {
        Column4 c = level4.getColumnAt(x, z, w);
        return c != null && c.active;
    }

    private Column4 loadOrGenerate(int cx, int cz, int cw) {
        long key = Column4.key(cx, cz, cw);
        Path f = columnFile(key);
        if (Files.exists(f)) {
            try {
                Column4 c = Column4.fromBytes(Files.readAllBytes(f));
                c.setDirty(false);
                return c;
            } catch (Exception e) {
                Tetraform.LOGGER.error("Corrupt 4D column {}, regenerating", f, e);
            }
        }
        long t0 = System.nanoTime();
        Column4 c = generator.generate(cx, cz, cw);
        GEN_NANOS.add(System.nanoTime() - t0);
        GEN_COUNT.increment();
        return c;
    }

    /** Synchronously loads a column (used for spawn and teleports). */
    public Column4 loadNow(int cx, int cz, int cw) {
        Column4 c = level4.getColumn(cx, cz, cw);
        if (c != null) return c;
        long key = Column4.key(cx, cz, cw);
        CompletableFuture<Column4> f = loading.remove(key);
        c = f != null ? f.join() : loadOrGenerate(cx, cz, cw);
        level4.columns.put(key, c);
        indexPortals(c, true);
        c.lastAccess = tick;
        activate(c);
        return c;
    }

    /** A column that was only there to be seen joins the running world: block entities, fluids, villagers and animals. */
    private void activate(Column4 c) {
        if (c.active) return;
        c.active = true;
        loadBlockEntities(c);
        resumeFluids(c);
        spawnPending(c);
    }

    /** Spawns a newly generated column's structure entities (villagers, animals) exactly once. */
    private void spawnPending(Column4 c) {
        var list = c.pendingEntities;
        if (list == null) return;
        c.pendingEntities = null;
        for (Structures4.PendingEntity pe : list) {
            String id = pe.tag().getStringOr("id", "");
            var type = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getOptional(net.minecraft.resources.Identifier.tryParse(id));
            if (type.isEmpty()) continue;
            // never twice (a column generated again after a crash would otherwise duplicate its crystals, villagers...)
            Vec4 q = pe.pos();
            var near = new net.minecraft.world.phys.AABB(q.x() - 0.75, q.y() - 0.75, q.z() - 0.75, q.x() + 0.75, q.y() + 0.75, q.z() + 0.75);
            if (!level.getEntities(type.get(), near, e -> Math.abs(W4.get(e) - q.w()) < 0.5).isEmpty()) continue;
            CompoundTag tag = pe.tag().copy();
            tag.remove("Pos");
            tag.remove("UUID");
            net.minecraft.world.entity.Entity e = spawn(type.get(), pe.pos(), net.minecraft.world.entity.EntitySpawnReason.STRUCTURE, tag);
            if (e instanceof net.minecraft.world.entity.Mob m) m.setPersistenceRequired();
        }
    }

    private static boolean flowing(BlockState s) {
        return s.getBlock() instanceof net.minecraft.world.level.block.LiquidBlock
                && s.getValue(net.minecraft.world.level.block.LiquidBlock.LEVEL) != 0;
    }

    /** Flowing fluid in a column that joins the world gets to settle: the generator leaves some of it hanging. */
    private void resumeFluids(Column4 c) {
        for (int sy = 0; sy < Column4.SECTIONS; sy++) {
            Section4 sec = c.section(sy);
            if (sec == null || sec.isEmpty() || !sec.paletteAny(ServerWorld4::flowing)) continue;
            for (int i = 0; i < Section4.VOLUME; i++) {
                if (!flowing(sec.get(i))) continue;
                int lx = i & 15, lz = (i >> 4) & 15, ly = (i >> 8) & 15, lw = (i >> 12) & 15;
                scheduleFluid(new BlockPos4((c.cx << 4) + lx, sy * 16 + ly, (c.cz << 4) + lz, (c.cw << 4) + lw), sec.get(i).getFluidState().getType(), 5 + random.nextInt(10));
            }
        }
    }

    private void request(long key) {
        if (level4.columns.containsKey(key) || loading.containsKey(key)) return;
        if (loading.size() > 256) return;
        int cx = Column4.keyX(key), cz = Column4.keyZ(key), cw = Column4.keyW(key);
        loading.put(key, CompletableFuture.supplyAsync(() -> loadOrGenerate(cx, cz, cw), workers));
    }

    private void pollLoads() {
        if (loading.isEmpty()) return;
        Iterator<Map.Entry<Long, CompletableFuture<Column4>>> it = loading.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, CompletableFuture<Column4>> e = it.next();
            if (!e.getValue().isDone()) continue;
            it.remove();
            try {
                Column4 c = e.getValue().join();
                c.lastAccess = tick;
                if (level4.columns.putIfAbsent(e.getKey(), c) == null) indexPortals(c, true);
            } catch (Exception ex) {
                Tetraform.LOGGER.error("4D column generation failed", ex);
            }
        }
    }

    private void updateTracker(ServerPlayer p, Tracker t) {
        PlayerState4 st = state(p);
        Vec4 pos = st.pos;
        double[] fr = st.frame.values();
        boolean moved = t.lastComputePos == null || t.lastComputePos.distanceSqr(pos) > 16 || !Arrays.equals(fr, t.lastFrame);
        if (--t.recomputeIn <= 0 || moved) {
            t.recomputeIn = 20;
            t.lastComputePos = pos;
            t.lastFrame = fr;
            computeNeeded(t, pos, st.frame);
        }
        // singleplayer hands columns over as they are, so only the client's own bookkeeping limits the pace
        boolean local = p.connection.getConnection().isMemoryConnection();
        int budget = local ? 512 : Config4.COLUMNS_PER_TICK.get();
        long[] needed = t.needed;
        for (int i = 0; i < needed.length; i++) {
            long k = needed[i];
            boolean act = i < t.activeCount;
            Column4 c = level4.columns.get(k);
            if (c == null) {
                // terrain that is only for looking at never fills the queue ahead of terrain you are about to see
                if (act || loading.size() < 48) request(k);
                continue;
            }
            c.lastAccess = tick;
            if (act && !c.active) activate(c);
            if (budget <= 0 || !t.sent.add(k)) continue;
            PacketDistributor.sendToPlayer(p, new Net4.ColumnS2C(c.snapshot(), null, local));
            budget--;
        }
        // Unload columns well outside the needed set.
        if (tick % 20 == 0) {
            List<Long> drop = new ArrayList<>();
            int vr = Math.max(Config4.VIEW_RADIUS.get(), t.ready) + 2, keep = (t.ready + 2) * (t.ready + 2);
            int pcx = (int) Math.floor(pos.x()) >> 4, pcz = (int) Math.floor(pos.z()) >> 4, pcw = (int) Math.floor(pos.w()) >> 4;
            for (long k : t.sent) {
                if (t.neededSet.contains(k)) continue;
                int dx = Math.abs(Column4.keyX(k) - pcx), dz = Math.abs(Column4.keyZ(k) - pcz), dw = Math.abs(Column4.keyW(k) - pcw);
                if (dx > vr || dz > vr || dw > vr || dx * dx + dz * dz + dw * dw > keep && !nearSlice(k, st.frame, st.frame.depthOf(pos), 2.0)) drop.add(k);
            }
            if (!drop.isEmpty()) {
                drop.forEach(t.sent::remove);
                PacketDistributor.sendToPlayer(p, new Net4.UnloadColumnsS2C(drop.stream().mapToLong(Long::longValue).toArray()));
            }
        }
    }

    private static boolean nearSlice(long k, SliceFrame f, double depth, double slack) {
        double cx = Column4.keyX(k) * 16 + 8, cz = Column4.keyZ(k) * 16 + 8, cw = Column4.keyW(k) * 16 + 8;
        double h = 8 * (Math.abs(f.normalX()) + Math.abs(f.normalZ()) + Math.abs(f.normalW())) + slack;
        double s = f.normalX() * cx + f.normalZ() * cz + f.normalW() * cw - depth;
        return Math.abs(s) <= h;
    }

    private void computeNeeded(Tracker t, Vec4 pos, SliceFrame frame) {
        int vr = Config4.VIEW_RADIUS.get();
        int pr = Config4.PHYSICS_RADIUS.get();
        int rr = t.ready = Config4.readyRadius(server.isDedicatedServer()), max = Math.max(Math.max(vr, pr), rr);
        int pcx = (int) Math.floor(pos.x()) >> 4, pcz = (int) Math.floor(pos.z()) >> 4, pcw = (int) Math.floor(pos.w()) >> 4;
        double depth = frame.depthOf(pos);
        record Cand(long key, double order) {}
        List<Cand> list = new ArrayList<>();
        int active = 0;
        for (int dw = -max; dw <= max; dw++) for (int dz = -max; dz <= max; dz++) for (int dx = -max; dx <= max; dx++) {
            long k = Column4.key(pcx + dx, pcz + dz, pcw + dw);
            int d = dx * dx + dz * dz + dw * dw;
            boolean near = Math.abs(dx) <= pr && Math.abs(dz) <= pr && Math.abs(dw) <= pr;
            // around you, then the slice, then what the four snap views would show, then everything else
            if (near || d <= (vr + 0.5) * (vr + 0.5) && nearSlice(k, frame, depth, 1.0)) {
                list.add(new Cand(k, near ? -1 : d));
                active++;
            } else if (d <= (rr + 0.5) * (rr + 0.5)) {
                list.add(new Cand(k, (dz == 0 || dw == 0 ? 1000 : 2000) + d));
            }
        }
        list.sort(Comparator.comparingDouble(Cand::order));
        t.activeCount = active;
        t.needed = new long[list.size()];
        for (int i = 0; i < t.needed.length; i++) t.needed[i] = list.get(i).key;
        t.neededSet = new HashSet<>(list.size() * 2);
        for (Cand c : list) t.neededSet.add(c.key);
    }

    // ------------------------------------------------------------------ blocks

    public BlockState getBlock(BlockPos4 p) {
        return level4.getBlock(p);
    }

    /** Sets a block with full updates, or ({@code notify} false) silently. */
    public boolean setBlock(BlockPos4 p, BlockState state, boolean notify) {
        return setBlock(p, state, notify ? Block.UPDATE_ALL : Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE);
    }

    /** Vanilla's {@code Level.setBlock} with its update flags. */
    public boolean setBlock(BlockPos4 p, BlockState state, int flags) {
        if (p.y() < 0 || p.y() >= Column4.HEIGHT) return false;
        Column4 c = level4.getColumnAt(p.x(), p.z(), p.w());
        if (c == null) return false;
        if (!c.active) activate(c);
        BlockState old = c.set(p.x() & 15, p.y(), p.z() & 15, p.w() & 15, state);
        if (old == state) return false;
        changedBlocks.add(p.asLong());
        boolean glow = old.getLightEmission() != state.getLightEmission();
        if (glow) emitterCache.remove(c.key());
        if (glow || BlockShapes4.fullOpaque(old) != BlockShapes4.fullOpaque(state)) lightChanged(p);
        if (state.is(net.minecraft.world.level.block.Blocks.NETHER_PORTAL)) netherPortals.add(p.asLong());
        else if (old.is(net.minecraft.world.level.block.Blocks.NETHER_PORTAL)) netherPortals.remove(p.asLong());
        boolean keepEntity = old.getBlock() instanceof net.minecraft.world.level.block.CommandBlock
                && state.getBlock() instanceof net.minecraft.world.level.block.CommandBlock;
        BlockEntities4.BE4 cur = blockEntities.get(p.asLong());
        boolean sameType = cur instanceof BlockEntities4.Vanilla4 v && state.hasBlockEntity()
                && v.be.getType().isValid(state) && AlongW.is(old) == AlongW.is(state);
        if (sameType) {
            ((BlockEntities4.Vanilla4) cur).be.setBlockState(state); // e.g. a furnace lighting up keeps its contents
        } else if (old.getBlock() != state.getBlock() && !keepEntity || cur instanceof BlockEntities4.Vanilla4) {
            BlockEntities4.BE4 be = blockEntities.remove(p.asLong());
            if (be instanceof BlockEntities4.Container4 ct) {
                for (int i = 0; i < ct.inventory.getContainerSize(); i++) dropItem(p.center(), ct.inventory.getItem(i));
            } else if (be instanceof BlockEntities4.Vanilla4 v) {
                // vanilla drops container contents etc. here; it runs in the block's slice so drops get its W
                if ((flags & Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS) == 0) Access4.run(AlongW.slice(this, p, old), () -> {
                    v.be.preRemoveSideEffects(AlongW.pos(p, old), old);
                    return null;
                });
                v.be.setRemoved();
                tickersDirty = true;
            }
            if (BlockEntities4.needsEntity(state)) attach(BlockEntities4.create(p, state, level), c);
        }
        behaviors.onChanged(p, old, state, flags);
        return true;
    }

    // ------------------------------------------------------------------ light (server side, for spawning)

    /** Light sources by column; dropped when the column changes. */
    private final Map<Long, int[][]> emitterCache = new HashMap<>();

    /** Block light of the sections last asked for. */
    private final Map<Long, byte[]> lightCache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, byte[]> e) {
            return size() > 1024;
        }
    };

    private final Light4.Source lightSource = new Light4.Source() {
        @Override
        public Column4 column(int cx, int cz, int cw) {
            return level4.getColumn(cx, cz, cw);
        }

        @Override
        public short[] solid(Column4 c, int sy) {
            Section4 s = c.section(sy);
            return s == null || s.isEmpty() ? null : s.classify(b -> BlockShapes4.fullOpaque(b) ? 1 : 0, 1)[0];
        }

        @Override
        public int[][] emitters(Column4 c) {
            return emitterCache.computeIfAbsent(c.key(), k -> Light4.emitters(c));
        }
    };

    private static long lightKey(int cx, int sy, int cz, int cw) {
        return new BlockPos4(cx, sy, cz, cw).asLong();
    }

    /** Something opaque or bright came or went. */
    private void lightChanged(BlockPos4 p) {
        if (lightCache.isEmpty()) return;
        int cx = p.x() >> 4, sy = p.y() >> 4, cz = p.z() >> 4, cw = p.w() >> 4;
        for (int i = 0; i < 81; i++) lightCache.remove(lightKey(cx + i % 3 - 1, sy + i / 3 % 3 - 1, cz + i / 9 % 3 - 1, cw + i / 27 - 1));
    }

    /**
     * 4D sky light: full above the surface; under cover it leaks in from open columns within a few blocks (one
     * level per block, like vanilla), and is dark deeper inside.
     */
    public int skyLight(int x, int y, int z, int w) {
        if (y >= level4.heightAt(x, z, w)) return 15;
        int best = 0;
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] d : dirs) {
            // walk sideways through open space only; a wall stops the light
            for (int s = 1; s <= 4 && 15 - s > best; s++) {
                int nx = x + d[0] * s, nz = z + d[1] * s, nw = w + d[2] * s;
                if (BlockShapes4.blocksSky(level4.getBlock(nx, y, nz, nw))) break;
                if (y >= level4.heightAt(nx, nz, nw)) {
                    best = 15 - s;
                    break;
                }
            }
        }
        return best;
    }

    /** 4D block light, the same as on the client. */
    public int blockLight(int x, int y, int z, int w) {
        if (y < 0 || y >= Column4.HEIGHT) return 0;
        int cx = x >> 4, sy = y >> 4, cz = z >> 4, cw = w >> 4;
        long k = lightKey(cx, sy, cz, cw);
        byte[] l = lightCache.get(k);
        if (l == null) lightCache.put(k, l = Light4.flood(lightSource, cx, sy, cz, cw));
        return Light4.at(l, x & 15, y & 15, z & 15, w & 15);
    }

    // ------------------------------------------------------------------ portals and blocks players stand in

    /** Every nether portal block in loaded columns (vanilla keeps these as 3D POIs, which the 4D world has none of). */
    private final Set<Long> netherPortals = new HashSet<>();

    private void indexPortals(Column4 c, boolean add) {
        if (!add) {
            netherPortals.removeIf(k -> {
                BlockPos4 p = BlockPos4.of(k);
                return p.x() >> 4 == c.cx && p.z() >> 4 == c.cz && p.w() >> 4 == c.cw;
            });
            return;
        }
        for (int sy = 0; sy < Column4.SECTIONS; sy++) {
            Section4 sec = c.section(sy);
            if (sec == null || sec.isEmpty() || !sec.paletteAny(s -> s.is(net.minecraft.world.level.block.Blocks.NETHER_PORTAL))) continue;
            for (int i = 0; i < Section4.VOLUME; i++) {
                if (!sec.get(i).is(net.minecraft.world.level.block.Blocks.NETHER_PORTAL)) continue;
                netherPortals.add(new BlockPos4((c.cx << 4) + (i & 15), sy * 16 + ((i >> 8) & 15), (c.cz << 4) + ((i >> 4) & 15), (c.cw << 4) + ((i >> 12) & 15)).asLong());
            }
        }
    }

    /** The nearest nether portal block within {@code radius} along x, z and w of (x, y, z, w), or null. */
    public BlockPos4 nearestNetherPortal4(int x, int y, int z, int w, int radius) {
        BlockPos4 best = null;
        double bd = Double.MAX_VALUE;
        for (long k : netherPortals) {
            BlockPos4 p = BlockPos4.of(k);
            if (Math.abs(p.x() - x) > radius || Math.abs(p.z() - z) > radius || Math.abs(p.w() - w) > radius) continue;
            if (!getBlock(p).is(net.minecraft.world.level.block.Blocks.NETHER_PORTAL)) continue;
            double d = (double) (p.x() - x) * (p.x() - x) + (double) (p.y() - y) * (p.y() - y) + (double) (p.z() - z) * (p.z() - z) + (double) (p.w() - w) * (p.w() - w);
            if (d < bd) {
                bd = d;
                best = p;
            }
        }
        return best;
    }

    /** The nearest nether portal block in W layer {@code w} within a square of {@code radius} around {@code near}. */
    public Optional<net.minecraft.core.BlockPos> nearestNetherPortal(net.minecraft.core.BlockPos near, int radius, int w) {
        net.minecraft.core.BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (long k : netherPortals) {
            BlockPos4 p = BlockPos4.of(k);
            if (p.w() != w || Math.abs(p.x() - near.getX()) > radius || Math.abs(p.z() - near.getZ()) > radius) continue;
            if (!getBlock(p).is(net.minecraft.world.level.block.Blocks.NETHER_PORTAL)) continue;
            net.minecraft.core.BlockPos bp = new net.minecraft.core.BlockPos(p.x(), p.y(), p.z());
            double d = bp.distSqr(near);
            if (d < bd || d == bd && best != null && bp.getY() < best.getY()) {
                bd = d;
                best = bp;
            }
        }
        return Optional.ofNullable(best);
    }

    /**
     * Vanilla's "player touches nearby entities" (picking up items, XP orbs and arrows), done around the player's
     * true 4D position: their vanilla position is their on-screen one, which differs from the world position once
     * the view is turned into W. Reach is vanilla's: the body inflated by 1 sideways (here x, z and W) and 0.5 up
     * and down. Vanilla's own touch is switched off in 4D levels ({@code PlayerTouchSliceMixin}).
     */
    private void touchEntities(ServerPlayer p) {
        if (p.isSpectator() || !p.isAlive() || p.getHealth() <= 0) return;
        Vec4 c = state(p).pos;
        var box = new net.minecraft.world.phys.AABB(c.x() - 1.3, c.y() - 0.5, c.z() - 1.3, c.x() + 1.3, c.y() + p.getBbHeight() + 0.5, c.z() + 1.3);
        for (var e : level.getEntities(p, box)) {
            if (e.isRemoved() || Math.abs(W4.get(e) - c.w()) > 1.3 + Math.max(0, e.getBbWidth() / 2 - 0.3)) continue;
            e.playerTouch(p);
        }
    }

    // ------------------------------------------------------------------ open menus

    private final Map<UUID, Access4.Mapper> menuSlice = new HashMap<>();

    /** A menu opened from a 4D block: while it is open the player's vanilla context stays in that block's slice. */
    public void setMenuSlice(ServerPlayer p, BlockPos4 block) {
        menuSlice.put(p.getUUID(), AlongW.slice(this, block, getBlock(block)));
    }

    /** The slice the player's open menu belongs to, or null (and forgotten once the menu is closed). */
    public Access4.Mapper menuSlice(ServerPlayer p) {
        Access4.Mapper w = menuSlice.get(p.getUUID());
        if (w != null && p.containerMenu == p.inventoryMenu) {
            menuSlice.remove(p.getUUID());
            return null;
        }
        return w;
    }

    /** The vanilla block entity of a 4D block (chests, furnaces, spawners, modded machines...), or null. */
    public net.minecraft.world.level.block.entity.BlockEntity vanillaBlockEntity(BlockPos4 p) {
        return blockEntities.get(p.asLong()) instanceof BlockEntities4.Vanilla4 v ? v.be : null;
    }

    public BlockEntities4.BE4 blockEntity(BlockPos4 p) {
        return blockEntities.get(p.asLong());
    }

    /** The block entity at p, created on demand for blocks that need one (e.g. placed before this existed). */
    public BlockEntities4.BE4 blockEntityOrCreate(BlockPos4 p) {
        BlockEntities4.BE4 be = blockEntities.get(p.asLong());
        if (be == null && BlockEntities4.needsEntity(getBlock(p))) {
            Column4 c = level4.getColumnAt(p.x(), p.z(), p.w());
            if (c != null && !c.active) {
                activate(c);
                be = blockEntities.get(p.asLong());
                if (be != null) return be;
            }
            if (c != null) {
                be = BlockEntities4.create(p, getBlock(p), level);
                attach(be, c);
            }
        }
        return be;
    }

    /** Vanilla code stored a block entity in a slice (structure placement, some mods). */
    public void putVanillaBlockEntity(BlockPos4 p, net.minecraft.world.level.block.entity.BlockEntity be) {
        Column4 c = level4.getColumnAt(p.x(), p.z(), p.w());
        if (c == null) return;
        if (!c.active) activate(c);
        be.setLevel(level);
        BlockState s = getBlock(p);
        if (be.getType().isValid(s)) be.setBlockState(s);
        if (be instanceof net.minecraft.world.level.block.piston.PistonMovingBlockEntity m) Pistons4.started(this, p, m);
        attach(new BlockEntities4.Vanilla4(p, be), c);
    }

    public void removeVanillaBlockEntity(BlockPos4 p) {
        if (blockEntities.get(p.asLong()) instanceof BlockEntities4.Vanilla4 v) {
            blockEntities.remove(p.asLong());
            v.be.setRemoved();
            tickersDirty = true;
        }
    }

    private void attach(BlockEntities4.BE4 be, Column4 c) {
        if (be == null) return;
        be.onChange = () -> c.setDirty(true);
        blockEntities.put(be.pos.asLong(), be);
        if (be instanceof BlockEntities4.Vanilla4) tickersDirty = true;
        c.setDirty(true);
    }

    private Path entityFile(long key) {
        return dir.resolve("c." + Column4.keyX(key) + "." + Column4.keyZ(key) + "." + Column4.keyW(key) + ".be");
    }

    private void loadBlockEntities(Column4 c) {
        Path f = entityFile(c.key());
        if (!Files.exists(f)) {
            createMissingEntities(c);
            return;
        }
        try {
            net.minecraft.nbt.CompoundTag root = net.minecraft.nbt.NbtIo.readCompressed(f, net.minecraft.nbt.NbtAccounter.unlimitedHeap());
            loadTicks(root);
            net.minecraft.nbt.ListTag list = root.getListOrEmpty("entries");
            for (int i = 0; i < list.size(); i++) {
                net.minecraft.nbt.CompoundTag e = list.getCompoundOrEmpty(i);
                BlockPos4 p = BlockPos4.of(e.getLongOr("pos", 0));
                String type = e.getStringOr("type", "");
                net.minecraft.nbt.CompoundTag data = e.getCompoundOrEmpty("data");
                BlockState state = getBlock(p);
                BlockEntities4.BE4 be;
                if ("vanilla".equals(type)) {
                    var v = net.minecraft.world.level.block.entity.BlockEntity.loadStatic(
                            AlongW.pos(p, state), state, data, server.registryAccess());
                    if (v == null) continue;
                    v.setLevel(level);
                    be = new BlockEntities4.Vanilla4(p, v);
                } else if (type.startsWith("container")) {
                    be = migrateContainer(p, state, type, data);
                    if (be == null) continue;
                    c.setDirty(true);
                } else {
                    be = BlockEntities4.create(p, type);
                    if (be == null) continue;
                    be.load(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING,
                            server.registryAccess(), data));
                }
                be.onChange = () -> c.setDirty(true);
                blockEntities.put(p.asLong(), be);
            }
            tickersDirty = true;
        } catch (Exception ex) {
            Tetraform.LOGGER.error("Failed to load 4D block entities {}", f, ex);
        }
        createMissingEntities(c);
    }

    /** Old (0.1) chests, barrels, hoppers... become vanilla block entities with the same items. */
    private BlockEntities4.BE4 migrateContainer(BlockPos4 p, BlockState state, String type, net.minecraft.nbt.CompoundTag data) {
        BlockEntities4.BE4 old = BlockEntities4.create(p, type);
        if (!(old instanceof BlockEntities4.Container4 legacy)) return null;
        legacy.load(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING, server.registryAccess(), data));
        BlockEntities4.BE4 now = BlockEntities4.create(p, state, level);
        if (now instanceof BlockEntities4.Vanilla4 v && v.be instanceof net.minecraft.world.Container ct) {
            for (int i = 0; i < Math.min(ct.getContainerSize(), legacy.inventory.getContainerSize()); i++) ct.setItem(i, legacy.inventory.getItem(i));
            return now;
        }
        return null;
    }

    /**
     * Blocks that need a block entity but have none yet: structure chests and spawners, or blocks from before
     * this version. Structure chests get their vanilla loot table here (see {@link Structures4}).
     */
    private void createMissingEntities(Column4 c) {
        var pending = c.pendingBlockEntities;
        c.pendingBlockEntities = null;
        if (pending != null) {
            for (var e : pending.entrySet()) {
                BlockPos4 p = BlockPos4.of(e.getKey());
                BlockState state = getBlock(p);
                if (!state.hasBlockEntity() || blockEntities.containsKey(p.asLong())) continue;
                // template data has no type id: make the block's own entity, then load the data into it
                if (!(BlockEntities4.create(p, state, level) instanceof BlockEntities4.Vanilla4 v)) continue;
                v.be.loadWithComponents(net.minecraft.world.level.storage.TagValueInput.create(
                        net.minecraft.util.ProblemReporter.DISCARDING, server.registryAccess(), e.getValue()));
                attach(v, c);
            }
        }
        // any other block that should have a block entity (beds, bells, structure blocks without data...)
        for (int sy = 0; sy < Column4.SECTIONS; sy++) {
            Section4 sec = c.section(sy);
            if (sec == null || sec.isEmpty() || !sec.paletteAny(BlockState::hasBlockEntity)) continue;
            for (int i = 0; i < Section4.VOLUME; i++) {
                BlockState s = sec.get(i);
                if (!s.hasBlockEntity()) continue;
                BlockPos4 p = new BlockPos4((c.cx << 4) + (i & 15), sy * 16 + ((i >> 8) & 15), (c.cz << 4) + ((i >> 4) & 15), (c.cw << 4) + ((i >> 12) & 15));
                if (!blockEntities.containsKey(p.asLong())) attach(BlockEntities4.create(p, s, level), c);
            }
        }
    }

    /**
     * Vanilla random ticks in 4D: crops and saplings grow, grass spreads, leaves decay, ice and snow melt, all in
     * each block's own slice. A 16^4 section gets the gamerule's count of picks per 16^3, times 16.
     */
    private void randomTicks() {
        int speed = level.getGameRules().get(net.minecraft.world.level.gamerules.GameRules.RANDOM_TICK_SPEED);
        if (speed <= 0 || level.players().isEmpty()) return;
        List<Vec4> near = new ArrayList<>();
        for (ServerPlayer p : level.players()) near.add(state(p).pos);
        for (Column4 c : level4.columns.values()) {
            double cx = c.cx * 16 + 8, cz = c.cz * 16 + 8, cw = c.cw * 16 + 8;
            boolean close = false;
            if (!c.active) continue;
            for (Vec4 p : near) {
                double dx = p.x() - cx, dz = p.z() - cz, dw = p.w() - cw;
                if (dx * dx + dz * dz + dw * dw < 72 * 72) { close = true; break; }
            }
            if (!close) continue;
            for (int sy = 0; sy < Column4.SECTIONS; sy++) {
                Section4 sec = c.section(sy);
                if (sec == null || sec.isEmpty() || !sec.paletteAny(BlockState::isRandomlyTicking)) continue;
                for (int k = 0; k < speed * 16; k++) {
                    int i = random.nextInt(Section4.VOLUME);
                    BlockState s = sec.get(i);
                    if (!s.isRandomlyTicking() || Behaviors4.custom4D(s.getBlock())) continue;
                    int x = (c.cx << 4) + (i & 15), y = sy * 16 + ((i >> 8) & 15), z = (c.cz << 4) + ((i >> 4) & 15), w = (c.cw << 4) + ((i >> 12) & 15);
                    Access4.Mapper prev = Access4.push(Access4.server(this, w + 0.5));
                    try {
                        s.randomTick(level, new net.minecraft.core.BlockPos(x, y, z), random);
                    } catch (Throwable ex) {
                        Tetraform.LOGGER.debug("random tick failed at {} {} {} {}", x, y, z, w, ex);
                    } finally {
                        Access4.pop(prev);
                    }
                }
            }
        }
    }

    private net.minecraft.nbt.CompoundTag saveBlockEntities(Column4 c) {
        net.minecraft.nbt.ListTag list = new net.minecraft.nbt.ListTag();
        int bx = c.cx, bz = c.cz, bw = c.cw;
        for (BlockEntities4.BE4 be : blockEntities.values()) {
            if (be.pos.x() >> 4 != bx || be.pos.z() >> 4 != bz || be.pos.w() >> 4 != bw) continue;
            var out = net.minecraft.world.level.storage.TagValueOutput.createWithContext(net.minecraft.util.ProblemReporter.DISCARDING, server.registryAccess());
            be.save(out);
            net.minecraft.nbt.CompoundTag e = new net.minecraft.nbt.CompoundTag();
            e.putLong("pos", be.pos.asLong());
            e.putString("type", be.type());
            e.put("data", out.buildResult());
            list.add(e);
        }
        var bt = blockTicks.save(c.key(), tick, b -> net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey((Block) b).toString());
        var ft = fluidTicks.save(c.key(), tick, f -> net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey((net.minecraft.world.level.material.Fluid) f).toString());
        if (list.isEmpty() && bt.isEmpty() && ft.isEmpty()) return null;
        net.minecraft.nbt.CompoundTag root = new net.minecraft.nbt.CompoundTag();
        root.put("entries", list);
        root.put("block_ticks", bt);
        root.put("fluid_ticks", ft);
        return root;
    }

    /** Repeaters, buttons, sand and the like that were waiting when the column was saved go on waiting. */
    private void loadTicks(net.minecraft.nbt.CompoundTag root) {
        for (net.minecraft.nbt.Tag x : root.getListOrEmpty("block_ticks")) {
            if (!(x instanceof CompoundTag t)) continue;
            net.minecraft.core.registries.BuiltInRegistries.BLOCK.getOptional(net.minecraft.resources.Identifier.tryParse(t.getStringOr("type", "")))
                    .ifPresent(b -> blockTicks.add(t.getLongOr("pos", 0), b, tick + Math.max(1, t.getIntOr("in", 1)), t.getIntOr("priority", 0)));
        }
        for (net.minecraft.nbt.Tag x : root.getListOrEmpty("fluid_ticks")) {
            if (!(x instanceof CompoundTag t)) continue;
            net.minecraft.core.registries.BuiltInRegistries.FLUID.getOptional(net.minecraft.resources.Identifier.tryParse(t.getStringOr("type", "")))
                    .ifPresent(f -> fluidTicks.add(t.getLongOr("pos", 0), f, tick + Math.max(1, t.getIntOr("in", 1)), t.getIntOr("priority", 0)));
        }
    }

    private boolean hasVanillaEntities(Column4 c) {
        for (BlockEntities4.BE4 be : blockEntities.values()) {
            if (be instanceof BlockEntities4.Vanilla4 && be.pos.x() >> 4 == c.cx && be.pos.z() >> 4 == c.cz && be.pos.w() >> 4 == c.cw) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ vanilla block entity ticking

    private final List<BlockEntities4.Vanilla4> tickers = new ArrayList<>();
    private boolean tickersDirty;

    /** Furnaces smelt, hoppers move items, spawners spawn, modded machines run: each in its own W slice. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void tickBlockEntities() {
        if (tickersDirty) {
            tickersDirty = false;
            tickers.clear();
            for (BlockEntities4.BE4 be : blockEntities.values()) if (be instanceof BlockEntities4.Vanilla4 v) tickers.add(v);
        }
        for (BlockEntities4.Vanilla4 v : tickers) {
            if (v.be.isRemoved() || !level4.isLoaded(v.pos.x(), v.pos.z(), v.pos.w())) continue;
            BlockState s = v.be.getBlockState();
            net.minecraft.world.level.block.entity.BlockEntityTicker t = s.getTicker(level, (net.minecraft.world.level.block.entity.BlockEntityType) v.be.getType());
            if (t == null) continue;
            Access4.Mapper prev = Access4.push(AlongW.slice(this, v.pos, s));
            try {
                t.tick(level, v.be.getBlockPos(), s, v.be);
            } catch (Throwable ex) {
                Tetraform.LOGGER.error("4D block entity {} at {} failed to tick", v.be.getType(), v.pos, ex);
            } finally {
                Access4.pop(prev);
            }
        }
    }

    // ------------------------------------------------------------------ scheduled ticks from vanilla code

    private final class Ticks4<T> extends net.minecraft.world.ticks.LevelTicks<T> {
        private final Access4.Mapper m;
        private final boolean fluid;

        Ticks4(Access4.Mapper m, boolean fluid) {
            super(k -> true);
            this.m = m;
            this.fluid = fluid;
        }

        @Override
        public void schedule(net.minecraft.world.ticks.ScheduledTick<T> t) {
            long delay = t.triggerTick() - level.getGameTime();
            var p = m.at(t.pos().getX(), t.pos().getY(), t.pos().getZ());
            if (t.type() instanceof net.minecraft.world.level.material.Fluid f) fluidTicks.add(p.asLong(), f, tick + Math.max(1, delay), t.priority().getValue());
            else if (t.type() instanceof Block b) blockTicks.add(p.asLong(), b, tick + Math.max(1, delay), t.priority().getValue());
        }

        /** A chunk that comes or goes while a slice is running still belongs to the level's own scheduler. */
        @Override
        public void addContainer(net.minecraft.world.level.ChunkPos pos, net.minecraft.world.ticks.LevelChunkTicks<T> c) {
            own().addContainer(pos, c);
        }

        @Override
        public void removeContainer(net.minecraft.world.level.ChunkPos pos) {
            own().removeContainer(pos);
        }

        @SuppressWarnings("unchecked")
        private net.minecraft.world.ticks.LevelTicks<T> own() {
            Access4.Mapper prev = Access4.push(null);
            try {
                return (net.minecraft.world.ticks.LevelTicks<T>) (fluid ? level.getFluidTicks() : level.getBlockTicks());
            } finally {
                Access4.pop(prev);
            }
        }

        @Override
        public boolean hasScheduledTick(net.minecraft.core.BlockPos pos, T type) {
            return (fluid ? fluidTicks : blockTicks).has(m.at(pos.getX(), pos.getY(), pos.getZ()).asLong(), type);
        }

        @Override
        public boolean willTickThisTick(net.minecraft.core.BlockPos pos, T type) {
            return (fluid ? fluidTicks : blockTicks).due(m.at(pos.getX(), pos.getY(), pos.getZ()).asLong(), type);
        }
    }

    public net.minecraft.world.ticks.LevelTicks<net.minecraft.world.level.block.Block> ticks4(Access4.Mapper m) {
        return new Ticks4<>(m, false);
    }

    public net.minecraft.world.ticks.LevelTicks<net.minecraft.world.level.material.Fluid> fluidTicks4(Access4.Mapper m) {
        return new Ticks4<>(m, true);
    }

    public void scheduleFluid(BlockPos4 p, net.minecraft.world.level.material.Fluid f, int delay) {
        fluidTicks.add(p.asLong(), f, tick + Math.max(1, delay), 0);
    }

    public void schedule(BlockPos4 p, int delay) {
        blockTicks.add(p.asLong(), getBlock(p).getBlock(), tick + Math.max(1, delay), 0);
    }

    private void runScheduled() {
        blockTicks.run(tick, (p, b) -> {
            if (level4.isLoaded(p.x(), p.z(), p.w()) && getBlock(p).is(b)) behaviors.scheduledTick(p);
        });
        fluidTicks.run(tick, (p, f) -> {
            if (level4.isLoaded(p.x(), p.z(), p.w()) && getBlock(p).getFluidState().is(f)) behaviors.fluidTick(p);
        });
    }

    private void flushBlockUpdates() {
        if (changedBlocks.isEmpty()) return;
        long[] all = changedBlocks.stream().mapToLong(Long::longValue).toArray();
        changedBlocks.clear();
        for (ServerPlayer p : level.players()) {
            Tracker t = trackers.get(p.getUUID());
            if (t == null) continue;
            int n = 0;
            long[] pos = new long[all.length];
            int[] st = new int[all.length];
            for (long l : all) {
                BlockPos4 b = BlockPos4.of(l);
                if (!t.sent.contains(Column4.key(b.x() >> 4, b.z() >> 4, b.w() >> 4))) continue;
                pos[n] = l;
                st[n] = Block.getId(level4.getBlock(b));
                n++;
            }
            if (n > 0) PacketDistributor.sendToPlayer(p, new Net4.BlockUpdatesS2C(Arrays.copyOf(pos, n), Arrays.copyOf(st, n)));
        }
    }

    // ------------------------------------------------------------------ entities (vanilla entities with a W)

    /** Drops an item as a vanilla item entity at a 4D position. */
    public void dropItem(Vec4 pos, ItemStack stack) {
        if (stack.isEmpty()) return;
        net.minecraft.world.entity.item.ItemEntity e = new net.minecraft.world.entity.item.ItemEntity(level, pos.x(), pos.y(), pos.z(), stack.copy());
        W4.set(e, pos.w());
        e.setDefaultPickUpDelay();
        level.addFreshEntity(e);
    }

    /** Vanilla entities (not players) whose 4D box intersects {@code box}. */
    public List<net.minecraft.world.entity.Entity> entitiesIn(AABB4 box) {
        List<net.minecraft.world.entity.Entity> out = new ArrayList<>();
        net.minecraft.world.phys.AABB a3 = new net.minecraft.world.phys.AABB(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ());
        for (net.minecraft.world.entity.Entity e : Access4.anyW(() -> level.getEntities((net.minecraft.world.entity.Entity) null, a3, x -> true))) {
            double w = W4.get(e), hw = e.getBbWidth() / 2;
            if (w + hw > box.minW() && w - hw < box.maxW()) out.add(e);
        }
        return out;
    }

    public boolean anyEntityIn(AABB4 box) {
        for (net.minecraft.world.entity.Entity e : entitiesIn(box)) {
            if (e instanceof net.minecraft.world.entity.LivingEntity && !e.isSpectator()) return true;
        }
        for (ServerPlayer p : level.players()) {
            if (p.isSpectator()) continue;
            if (AABB4.ofCenterBottom(state(p).pos, 0.3, 1.8).intersects(box)) return true;
        }
        return false;
    }

    /** Creates a vanilla entity at a 4D position; mob spawn logic runs inside that entity's slice. */
    public net.minecraft.world.entity.Entity spawn(net.minecraft.world.entity.EntityType<?> type, Vec4 pos, net.minecraft.world.entity.EntitySpawnReason reason) {
        return spawn(type, pos, reason, null);
    }

    public net.minecraft.world.entity.Entity spawn(net.minecraft.world.entity.EntityType<?> type, Vec4 pos, net.minecraft.world.entity.EntitySpawnReason reason,
                                                   net.minecraft.nbt.CompoundTag nbt) {
        net.minecraft.world.entity.Entity e = type.create(level, reason);
        if (e == null) return null;
        if (nbt != null && !nbt.isEmpty()) {
            try (var reporter = new net.minecraft.util.ProblemReporter.ScopedCollector(org.slf4j.LoggerFactory.getLogger("tetraform"))) {
                e.load(net.minecraft.world.level.storage.TagValueInput.create(reporter, level.registryAccess(), nbt));
            }
        }
        e.snapTo(pos.x(), pos.y(), pos.z(), random.nextFloat() * 360f, 0f);
        W4.set(e, pos.w());
        Access4.Mapper prev = Access4.push(Access4.server(this, pos.w()));
        try {
            if (e instanceof net.minecraft.world.entity.Mob mob) {
                mob.finalizeSpawn(level, level.getCurrentDifficultyAt(e.blockPosition()), reason, null);
            }
            level.addFreshEntity(e);
        } finally {
            Access4.pop(prev);
        }
        return e;
    }

    // ------------------------------------------------------------------ creatures moving through W

    private final Map<net.minecraft.world.entity.Entity, Double> wTargets = new WeakHashMap<>();

    /**
     * Gives every vanilla mob a fourth degree of freedom: now and then a mob steps to a neighbouring W layer when
     * there is room there (feet and head clear, ground below), and a mob with a target lines its W up with it.
     */
    public void tickMobW(net.minecraft.world.entity.Mob mob) {
        if (mob.isNoAi() || mob.isPassenger()) return;
        double w = W4.get(mob);
        Double target = wTargets.get(mob);
        net.minecraft.world.entity.LivingEntity t = mob.getTarget();
        if (t != null && Math.abs(W4.get(t) - w) > 0.02) target = W4.get(t);
        if (t == null && mob instanceof net.minecraft.world.entity.animal.Animal animal) {
            Double sensed = animalWTarget(animal, w);
            if (sensed != null && Math.abs(sensed - w) > 0.02) target = sensed;
        }
        // villagers and golems stay with their village's layer; other creatures drift through W now and then
        boolean homebody = mob instanceof net.minecraft.world.entity.npc.villager.AbstractVillager || mob instanceof net.minecraft.world.entity.animal.golem.IronGolem;
        if (target == null && !homebody && mob.getNavigation().isDone() && random.nextInt(1200) == 0) {
            double nw = Math.floor(w) + 0.5 + (random.nextBoolean() ? 1 : -1);
            if (roomAt(mob, nw)) target = nw;
        }
        if (target == null) return;
        double step = Math.max(-0.1, Math.min(0.1, target - w));
        double nw = w + step;
        if (!roomAt(mob, nw)) {
            wTargets.remove(mob);
            return;
        }
        W4.set(mob, Math.abs(target - nw) < 1.0E-3 ? target : nw);
        if (Math.abs(target - nw) < 1.0E-3) wTargets.remove(mob);
        else wTargets.put(mob, target);
    }

    /**
     * The W an animal wants to move to: a mate's when it is in love, else that of a player within reach holding its
     * food. Animals sense these up to 2 blocks away along W (by W alone, not the player's slice: they're simple).
     */
    private Double animalWTarget(net.minecraft.world.entity.animal.Animal animal, double w) {
        if (animal.isInLove()) {
            net.minecraft.world.entity.animal.Animal best = null;
            double bd = Double.MAX_VALUE;
            for (var other : Access4.anyW(() -> level.getEntitiesOfClass(animal.getClass(), animal.getBoundingBox().inflate(8.0),
                    o -> o != animal && o.isInLove() && Math.abs(W4.get(o) - w) <= 2.5))) {
                double d = other.distanceToSqr(animal);
                if (d < bd) {
                    bd = d;
                    best = other;
                }
            }
            if (best != null) return W4.get(best);
        }
        for (ServerPlayer p : level.players()) {
            if (p.isSpectator()) continue;
            Vec4 pp = state(p).pos;
            if (Math.abs(pp.w() - w) > 2.5 || p.distanceToSqr(animal) > 10 * 10) continue;
            if (animal.isFood(p.getMainHandItem()) || animal.isFood(p.getOffhandItem())) return pp.w();
        }
        return null;
    }

    private boolean roomAt(net.minecraft.world.entity.Entity e, double w) {
        AABB4 box = new AABB4(e.getBoundingBox().minX, e.getBoundingBox().minY, e.getBoundingBox().minZ, w - e.getBbWidth() / 2,
                e.getBoundingBox().maxX, e.getBoundingBox().maxY, e.getBoundingBox().maxZ, w + e.getBbWidth() / 2);
        if (!level4.collisions(box.inflate(-0.01)).isEmpty()) return false;
        // something to stand on in the new layer
        BlockPos4 below = new Vec4(e.getX(), e.getY() - 0.5, e.getZ(), w).toBlockPos();
        return !e.onGround() || BlockShapes4.collision(level4.getBlock(below)) != null;
    }

    /** A TNT-like explosion ({@code Explosion4Mixin} makes vanilla's explosions four-dimensional). */
    public void explodeAt(Vec4 pos, float power) {
        Access4.inSlice(this, pos.w(), () -> level.explode(null, pos.x(), pos.y(), pos.z(), power, net.minecraft.world.level.Level.ExplosionInteraction.TNT));
    }

    // ------------------------------------------------------------------ block events (pistons, note blocks, chest lids)

    private record BlockEvent4(BlockPos4 pos, Block block, int a, int b) {}

    private final java.util.LinkedHashSet<BlockEvent4> blockEvents = new java.util.LinkedHashSet<>();

    public void blockEvent(BlockPos4 p, Block block, int a, int b) {
        blockEvents.add(new BlockEvent4(p, block, a, b));
    }

    private void runBlockEvents() {
        for (int left = 65536; !blockEvents.isEmpty() && left > 0; left--) {
            BlockEvent4 e = blockEvents.removeFirst();
            BlockPos4 p = e.pos;
            if (!level4.isLoaded(p.x(), p.z(), p.w())) continue;
            BlockState s = getBlock(p);
            if (!s.is(e.block)) continue;
            var bp = AlongW.pos(p, s);
            Access4.run(AlongW.slice(this, p, s), () -> {
                if (s.triggerEvent(level, bp, e.a, e.b)) {
                    server.getPlayerList().broadcast(null, bp.getX(), bp.getY(), bp.getZ(), 64, level.dimension(),
                            new net.minecraft.network.protocol.game.ClientboundBlockEventPacket(bp, e.block, e.a, e.b));
                }
                return null;
            });
        }
    }

    // ------------------------------------------------------------------ bodies pushed along W

    /** Speed along W, and whether the body was on the ground when it was last moved (vanilla brakes by that). */
    private record Push(double v, boolean ground) {}

    private final Map<net.minecraft.world.entity.Entity, Push> wPush = new java.util.WeakHashMap<>();

    /** Gives an entity speed along W: a blast or a blow from a neighbouring layer. */
    public void pushW(net.minecraft.world.entity.Entity e, double v) {
        if (Math.abs(v) < 1.0E-3) return;
        if (e instanceof ServerPlayer p) PacketDistributor.sendToPlayer(p, new Net4.Impulse4S2C(0, 0, 0, v));
        else if (e instanceof net.minecraft.world.entity.projectile.Projectile) {
            e.setData(Tetraform.PROJECTILE_VW.get(), (e.hasData(Tetraform.PROJECTILE_VW.get()) ? e.getData(Tetraform.PROJECTILE_VW.get()) : 0.0) + v);
        } else wPush.merge(e, new Push(v, e.onGround()), (a, b) -> new Push(a.v + b.v, b.ground));
    }

    /** Sets a body's speed along W (a slime block on a piston). */
    void throwW(net.minecraft.world.entity.Entity e, double v) {
        wPush.remove(e);
        pushW(e, v);
    }

    /** Moves a body along W at once, as far as there is room. */
    void slideW(net.minecraft.world.entity.Entity e, double by) {
        double w = W4.get(e);
        for (int i = 4; i > 0; i--) {
            double to = w + by * i / 4;
            if (!level4.collisions(box4(e, to).inflate(-0.01)).isEmpty()) continue;
            W4.set(e, to);
            return;
        }
    }

    /** Slides pushed bodies along W with the friction their x and z motion has, until they stop or meet a block. */
    private void tickPushes() {
        for (var it = wPush.entrySet().iterator(); it.hasNext(); ) {
            var en = it.next();
            var e = en.getKey();
            Push p = en.getValue();
            double v = p.v, w = W4.get(e);
            AABB4 box = box4(e, w + v);
            if (e.isRemoved() || e.level() != level || Math.abs(v) < 0.003 || !level4.collisions(box.inflate(-0.01)).isEmpty()) {
                it.remove();
                continue;
            }
            W4.set(e, w + v);
            en.setValue(new Push(v * (e.isInWater() ? 0.8 : p.ground ? 0.546 : 0.91), e.onGround()));
        }
    }

    private static AABB4 box4(net.minecraft.world.entity.Entity e, double w) {
        var b = e.getBoundingBox();
        return new AABB4(b.minX, b.minY, b.minZ, w - e.getBbWidth() / 2, b.maxX, b.maxY, b.maxZ, w + e.getBbWidth() / 2);
    }

    // ------------------------------------------------------------------ actions

    /** Saves edits from the command block screen (mode switches swap the block type but keep the command). */
    public static void handleSetCommandBlock(ServerPlayer p, Net4.SetCommandBlock4C2S m) {
        ServerWorld4 w = get(p.level());
        if (w == null || !p.canUseGameMasterBlocks()) return;
        BlockPos4 pos = BlockPos4.of(m.pos());
        if (state(p).pos.distance(pos.center()) > 10) return;
        BlockState old = w.getBlock(pos);
        if (!(old.getBlock() instanceof net.minecraft.world.level.block.CommandBlock)) return;
        var modes = net.minecraft.world.level.block.entity.CommandBlockEntity.Mode.values();
        var mode = modes[Math.floorMod(m.mode(), modes.length)];
        net.minecraft.world.level.block.Block nb = switch (mode) {
            case SEQUENCE -> net.minecraft.world.level.block.Blocks.CHAIN_COMMAND_BLOCK;
            case AUTO -> net.minecraft.world.level.block.Blocks.REPEATING_COMMAND_BLOCK;
            case REDSTONE -> net.minecraft.world.level.block.Blocks.COMMAND_BLOCK;
        };
        BlockState ns = nb.defaultBlockState()
                .setValue(net.minecraft.world.level.block.CommandBlock.FACING, old.getValue(net.minecraft.world.level.block.CommandBlock.FACING))
                .setValue(net.minecraft.world.level.block.CommandBlock.CONDITIONAL, m.conditional());
        if (!(w.blockEntityOrCreate(pos) instanceof BlockEntities4.CommandBlock4 cb)) return;
        w.setBlock(pos, ns, false);
        cb.commandBlock.setCommand(m.command());
        cb.commandBlock.setTrackOutput(m.trackOutput());
        if (!m.trackOutput()) cb.commandBlock.setLastOutput(null);
        cb.auto = m.auto();
        cb.markChanged();
        if (mode != net.minecraft.world.level.block.entity.CommandBlockEntity.Mode.SEQUENCE && (cb.auto || cb.powered)) w.schedule(pos, 1);
        if (!m.command().isEmpty()) {
            p.sendSystemMessage(net.minecraft.network.chat.Component.translatable("advMode.setCommand.success", m.command()));
        }
    }

    // ------------------------------------------------------------------ tick & save

    public void tick() {
        tick++;
        pollLoads();
        for (ServerPlayer p : level.players()) {
            Tracker t = trackers.computeIfAbsent(p.getUUID(), u -> new Tracker());
            updateTracker(p, t);
            touchEntities(p);
        }
        runScheduled();
        randomTicks();
        runBlockEvents();
        tickPushes();
        tickBlockEntities();
        Mobs4.tick(this, tick);
        flushBlockUpdates();
        if (tick % 200 == 0) unloadStale();
    }

    private void unloadStale() {
        Iterator<Map.Entry<Long, Column4>> it = level4.columns.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Column4> e = it.next();
            if (tick - e.getValue().lastAccess < 600) continue;
            saveColumn(e.getValue(), false);
            Column4 uc = e.getValue();
            blockEntities.values().removeIf(be -> be.pos.x() >> 4 == uc.cx && be.pos.z() >> 4 == uc.cz && be.pos.w() >> 4 == uc.cw);
            it.remove();
            java.util.function.LongPredicate gone = l -> {
                BlockPos4 q = BlockPos4.of(l);
                return q.x() >> 4 == uc.cx && q.z() >> 4 == uc.cz && q.w() >> 4 == uc.cw;
            };
            blockTicks.drop(gone);
            fluidTicks.drop(gone);
            emitterCache.remove(e.getKey());
            indexPortals(uc, false);
        }
    }

    private void saveColumn(Column4 c, boolean sync) {
        if (!c.active || !c.isDirty() && !hasVanillaEntities(c)) return; // untouched terrain is generated again instead
        c.setDirty(false);
        byte[] data = c.toBytes(true);
        Path f = columnFile(c.key());
        net.minecraft.nbt.CompoundTag bes = saveBlockEntities(c);
        Path bf = entityFile(c.key());
        Runnable write = () -> {
            try {
                if (bes != null) net.minecraft.nbt.NbtIo.writeCompressed(bes, bf);
                else Files.deleteIfExists(bf);
                Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
                Files.write(tmp, data);
                Files.move(tmp, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException ex) {
                Tetraform.LOGGER.error("Failed to save 4D column {}", f, ex);
            }
        };
        if (sync || workers.isShutdown()) write.run();
        else workers.execute(write);
    }

    public void saveAll(boolean sync) {
        for (Column4 c : level4.columns.values()) saveColumn(c, sync);
    }
}
