package dev.tetraform;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/** Side-neutral hook points used by mixins; the client installs its implementation at startup. */
public final class Hooks4 {
    public interface Local {
        /** False keeps the player where they are this tick. */
        boolean beforeTravel(Player player);

        void afterTravel(Player player);

        void accelerated(Entity e, float rate);

        /** A velocity from the server for the local player; false if {@code e} isn't them. */
        boolean motion(Entity e, Vec3 v);
    }

    public static volatile Local local;

    private Hooks4() {}

    public static boolean beforeTravel(Player p) {
        Local l = local;
        return l == null || !p.level().isClientSide() || l.beforeTravel(p);
    }

    public static void afterTravel(Player p) {
        Local l = local;
        if (l != null && p.level().isClientSide()) l.afterTravel(p);
    }

    public static void accelerated(Entity e, float rate) {
        Local l = local;
        if (l != null && e.level().isClientSide()) l.accelerated(e, rate);
    }

    public static boolean motion(Entity e, Vec3 v) {
        Local l = local;
        return l != null && e.level().isClientSide() && l.motion(e, v);
    }
}
