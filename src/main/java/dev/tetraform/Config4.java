package dev.tetraform;

import net.neoforged.neoforge.common.ModConfigSpec;

public final class Config4 {
    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.IntValue VIEW_RADIUS;
    public static final ModConfigSpec.IntValue PHYSICS_RADIUS;
    public static final ModConfigSpec.IntValue READY_RADIUS;
    public static final ModConfigSpec.IntValue COLUMNS_PER_TICK;
    public static final ModConfigSpec.IntValue GEN_THREADS;
    public static final ModConfigSpec.IntValue HOSTILE_CAP;
    public static final ModConfigSpec.IntValue PASSIVE_CAP;
    public static final ModConfigSpec.DoubleValue PASSIVE_GROUP_SCALE;
    public static final ModConfigSpec.DoubleValue CREEPER_DAMAGE;
    public static final ModConfigSpec.BooleanValue SPAWN_MOBS;
    public static final ModConfigSpec.BooleanValue THROTTLE_FAR_MOBS;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        b.push("world");
        VIEW_RADIUS = b.comment("Radius, in 16^4 columns, of the visible slice that is streamed to each player.").defineInRange("sliceRadius", 8, 2, 16);
        PHYSICS_RADIUS = b.comment("Radius, in columns, of the full 4D neighbourhood around each player where the world is active",
                "in every direction (x, z and w): mobs spawn, crops grow, machines run. The visible slice is always active.")
                .defineInRange("preloadRadius", 3, 1, 6);
        READY_RADIUS = b.comment("Radius, in columns, of the 4D ball of terrain kept loaded around each player so that turning into W",
                "never has to wait for it. 0 picks it from the memory given to the game: 5 (about 500 columns) at 8 GB,",
                "8 (about 2100, every angle completely) at 16 GB.")
                .defineInRange("readyRadius", 0, 0, 12);
        COLUMNS_PER_TICK = b.comment("Maximum columns sent to one player over a network per tick (singleplayer has no limit).").defineInRange("columnSendRate", 12, 1, 64);
        GEN_THREADS = b.comment("Worker threads for 4D terrain generation and disk IO (0 = automatic).").defineInRange("genThreads", 0, 0, 32);
        b.pop();
        b.push("mobs");
        SPAWN_MOBS = b.define("spawnMobs", true);
        HOSTILE_CAP = b.comment("Most hostile mobs within 128 blocks (4D distance) of a player before natural spawning stops.",
                "Default 350 is vanilla's 70 times 5.").defineInRange("hostileCap", 350, 0, 100000);
        PASSIVE_CAP = b.comment("Most passive animals within 128 blocks (4D distance) of a player before natural spawning stops.",
                "Default 100 is vanilla's 10 times 10.").defineInRange("passiveCap", 100, 0, 100000);
        PASSIVE_GROUP_SCALE = b.comment("Passive animals spawn in groups up to this many times vanilla's largest group.")
                .defineInRange("passiveGroupScale", 2.0, 1.0, 8.0);
        CREEPER_DAMAGE = b.comment("Creeper explosion damage multiplier (applies everywhere, 4D or not).",
                "Whether creepers break blocks is the gamerule tetraform:creepers_spare_terrain (on by default).")
                .defineInRange("creeperDamage", 0.5, 0.0, 1.0);
        THROTTLE_FAR_MOBS = b.comment("Tick mobs that are far from every player (in 4D) less often: every 2nd tick past 48 blocks,",
                "every 4th past 96. Keeps big 4D mob counts affordable.").define("throttleFarMobs", true);
        b.pop();
        SPEC = b.build();
    }

    /** {@link #READY_RADIUS}, or its automatic value. A dedicated server serves many players over a network, so it stays modest. */
    public static int readyRadius(boolean dedicated) {
        int r = READY_RADIUS.get();
        if (r > 0) return r;
        double gb = Runtime.getRuntime().maxMemory() / (double) (1L << 30);
        int auto = gb < 5 ? 3 : gb < 7 ? 4 : gb < 10 ? 5 : gb < 12 ? 6 : gb < 14 ? 7 : Math.max(8, VIEW_RADIUS.get());
        return dedicated ? Math.min(auto, 5) : auto;
    }

    private Config4() {}
}
