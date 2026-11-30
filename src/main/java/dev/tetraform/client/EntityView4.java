package dev.tetraform.client;

import dev.tetraform.math.SliceFrame;
import dev.tetraform.world.W4;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * Client-side placement of vanilla entities in a 4D level. Entities keep their true (x, y, z) plus a synced W;
 * each viewer sees them at their position inside its own slice. An entity whose 4D body crosses the slice is drawn
 * normally. A creature a little off the slice (measured along the slice's normal, so it works at any zw angle) is
 * drawn see-through, fainter the further off it is, up to {@link ClientConfig4#fadeDistance()} blocks away; other
 * entities (items, arrows, boats) only show while they cross the slice. Facing is left untouched: turning your view
 * into W doesn't make anyone else appear to turn.
 */
public final class EntityView4 {
    private EntityView4() {}

    private static boolean applies(Entity e) {
        Minecraft mc = Minecraft.getInstance();
        return ClientState4.active && ClientState4.hasPos && e != mc.player && e.level() == mc.level;
    }

    /**
     * How far {@code e}'s 4D body is from the viewer's slice, along the slice normal: 0 if the slice passes through
     * it, otherwise the gap between the body and the slice.
     */
    private static double offSlice(Entity e, double x, double z) {
        ClientState4.MeshParams mp = ClientState4.mesh;
        SliceFrame f = mp.frame();
        double w = W4.get(e);
        double hw = Math.max(0.2, e.getBbWidth() / 2);
        double depth = f.depthOf(ClientState4.pos);
        if (f.isAxisAligned()) depth = mp.depth();
        double h = hw * (Math.abs(f.normalX()) + Math.abs(f.normalZ()) + Math.abs(f.normalW()));
        double s = f.normalX() * x + f.normalZ() * z + f.normalW() * w - depth;
        return Math.max(0, Math.abs(s) - h - 1.0E-3);
    }

    /** Opacity for an entity {@code gap} blocks off the slice: 1 on it, then from 0.75 fading to nothing at the fade distance. */
    private static float alphaFor(Entity e, double gap) {
        if (gap <= 0) return 1.0f;
        double fade = e instanceof LivingEntity ? ClientConfig4.fadeDistance() : 0;
        if (gap >= fade) return 0.0f;
        return (float) (0.75 * (1 - gap / fade));
    }

    /** How opaque {@code e} is drawn right now (1 on the slice, less off it, 0 hidden). */
    public static float alpha(Entity e) {
        if (!applies(e)) return 1.0f;
        return alphaFor(e, offSlice(e, e.getX(), e.getZ()));
    }

    /** null = not a 4D case (use vanilla logic). */
    public static Boolean visible(Entity e, float pt) {
        if (!applies(e)) return null;
        ClientState4.MeshParams mp = ClientState4.mesh;
        double x = Mth.lerp(pt, e.xOld, e.getX()), z = Mth.lerp(pt, e.zOld, e.getZ()), w = W4.get(e);
        if (alphaFor(e, offSlice(e, x, z)) < 0.02f) return false;
        // close enough to the camera (render distance), measured in render space
        double rx = mp.renderX(x, z, w) - Minecraft.getInstance().player.getX();
        double rz = mp.renderZ(x, z, w) - Minecraft.getInstance().player.getZ();
        double max = Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0;
        return rx * rx + rz * rz < max * max;
    }

    public static void transform(Entity e, EntityRenderState state) {
        if (state == null || !applies(e)) return;
        ClientState4.MeshParams mp = ClientState4.mesh;
        double w = W4.get(e);
        double x = state.x, z = state.z;
        float alpha = alphaFor(e, offSlice(e, x, z));
        ((Fade4) state).tetraform$setAlpha(alpha);
        if (alpha < 1) state.shadowRadius *= alpha;
        state.x = mp.renderX(x, z, w);
        state.z = mp.renderZ(x, z, w);
    }
}
