package dev.tetraform.client;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Tetraform's own client settings ({@code config/tetraform-client.toml}). They can also be changed in game: Mods
 * &rarr; Tetraform &rarr; Config.
 */
public final class ClientConfig4 {
    private ClientConfig4() {}

    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.DoubleValue MOB_FADE_DISTANCE;
    public static final ModConfigSpec.DoubleValue PANEL_MEMORY;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        b.push("view");
        MOB_FADE_DISTANCE = b.comment("Creatures this many blocks off your slice (along the hidden axis, at any zw angle) still show,",
                        "fading out the further away they are. 0 shows only creatures your slice passes through.")
                .defineInRange("mobFadeDistance", 2.0, 0.0, 8.0);
        b.pop();
        b.push("performance");
        PANEL_MEMORY = b.comment("Memory (GB) for ready-made terrain that makes turning into W instant.",
                        "0 picks it from the memory given to the game: 8 GB gives 2 GB, 16 GB gives 6 GB.")
                .defineInRange("terrainCacheGb", 0.0, 0.0, 256.0);
        b.pop();
        SPEC = b.build();
    }

    /** The fade distance, or the default before the config has loaded. */
    public static double fadeDistance() {
        return SPEC.isLoaded() ? MOB_FADE_DISTANCE.get() : 2.0;
    }

    public static double panelMemory() {
        return SPEC.isLoaded() ? PANEL_MEMORY.get() : 0;
    }
}
