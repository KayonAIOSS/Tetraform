package dev.tetraform.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.tetraform.client.ClientState4;
import dev.tetraform.client.Space4;
import dev.tetraform.math.BlockPos4;
import dev.tetraform.world.BlockShapes4;
import dev.tetraform.world.View4;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * The outline of the block under the crosshair and the cracks of blocks being mined, drawn on the block's own shape where
 * the slice shows it. Vanilla would draw both on the whole cell.
 */
public final class EntityRenderer4 {
    private EntityRenderer4() {}

    /** Cracks nobody has updated for this long are over (vanilla's rule). */
    private static final int CRACK_LIFE = 400;

    public static void onSubmit(SubmitCustomGeometryEvent event) {
        if (!ClientState4.active || !ClientState4.hasPos) return;
        Vec3 cam = event.getLevelRenderState().cameraRenderState.pos;
        View4 view = ClientState4.view();
        outline(event, view, cam);
        cracks(event, view, cam);
    }

    /** A block's outline shape as the boxes it is drawn as. */
    private static List<AABB> drawn(View4 v, BlockPos4 p, BlockState s) {
        double[] r = new double[2];
        v.range(p.z(), p.w(), r);
        List<AABB> out = new ArrayList<>();
        if (r[1] - r[0] < 1.0E-7) return out;
        VoxelShape shape = s.getShape(EmptyBlockGetter.INSTANCE, BlockShapes4.offsetPos(p.x(), p.y(), p.z(), p.w()), CollisionContext.of(Minecraft.getInstance().player));
        v.place(shape.isEmpty() ? Shapes.block() : shape, p.x(), p.y(), r[0], r[1], out);
        return out;
    }

    private static void outline(SubmitCustomGeometryEvent event, View4 v, Vec3 cam) {
        var hit = ClientState4.target;
        if (hit == null) return;
        BlockState s = ClientState4.LEVEL.getBlock(hit.pos());
        if (s.isAir()) return;
        VoxelShape shape = Shapes.empty();
        // near zero, so that the shape's own rounding stays small
        double ox = Math.floor(cam.x), oy = Math.floor(cam.y), oz = Math.floor(cam.z);
        for (AABB b : drawn(v, hit.pos(), s)) shape = Shapes.or(shape, Shapes.create(b.move(-ox, -oy, -oz)));
        if (shape.isEmpty()) return;
        PoseStack ps = event.getPoseStack();
        ps.pushPose();
        ps.translate(ox - cam.x, oy - cam.y, oz - cam.z);
        float width = Minecraft.getInstance().gameRenderer.gameRenderState().windowRenderState.appropriateLineWidth;
        event.getSubmitNodeCollector().submitShapeOutline(ps, shape, RenderTypes.linesTranslucent(), 0x66000000, width > 0 ? width : 2.5f, false);
        ps.popPose();
    }

    private static void cracks(SubmitCustomGeometryEvent event, View4 v, Vec3 cam) {
        if (Space4.CRACKS.isEmpty()) return;
        long now = Minecraft.getInstance().level.getGameTime();
        Space4.CRACKS.values().removeIf(c -> now - c.since() > CRACK_LIFE);
        for (Space4.Crack c : Space4.CRACKS.values()) {
            BlockPos4 p = c.pos();
            BlockState s = ClientState4.LEVEL.getBlock(p);
            if (s.isAir()) continue;
            List<AABB> boxes = drawn(v, p, s);
            if (boxes.isEmpty()) continue;
            double[] r = new double[2];
            v.range(p.z(), p.w(), r);
            double x0 = p.x() + v.offX, z0 = r[0] + v.offZ, len = r[1] - r[0];
            RenderType rt = RenderTypes.crumbling(Identifier.withDefaultNamespace("textures/block/destroy_stage_" + c.stage() + ".png"));
            event.getSubmitNodeCollector().submitCustomGeometry(event.getPoseStack(), rt, (pose, buf) -> {
                for (AABB b : boxes) box(pose, buf, b, cam, x0, p.y(), z0, len);
            });
        }
    }

    private static void box(PoseStack.Pose pose, VertexConsumer buf, AABB b, Vec3 cam, double bx, double by, double bz, double len) {
        float u0 = (float) (b.minX - bx), u1 = (float) (b.maxX - bx), v0 = (float) (by + 1 - b.maxY), v1 = (float) (by + 1 - b.minY);
        float w0 = (float) ((b.minZ - bz) / len), w1 = (float) ((b.maxZ - bz) / len);
        double e = 0.002;
        float x0 = (float) (b.minX - e - cam.x), x1 = (float) (b.maxX + e - cam.x), y0 = (float) (b.minY - e - cam.y), y1 = (float) (b.maxY + e - cam.y);
        float z0 = (float) (b.minZ - e - cam.z), z1 = (float) (b.maxZ + e - cam.z);
        quad(pose, buf, 0, 0, -1, x1, y1, z0, 1 - u1, v0, x1, y0, z0, 1 - u1, v1, x0, y0, z0, 1 - u0, v1, x0, y1, z0, 1 - u0, v0);
        quad(pose, buf, 0, 0, 1, x0, y1, z1, u0, v0, x0, y0, z1, u0, v1, x1, y0, z1, u1, v1, x1, y1, z1, u1, v0);
        quad(pose, buf, -1, 0, 0, x0, y1, z0, w0, v0, x0, y0, z0, w0, v1, x0, y0, z1, w1, v1, x0, y1, z1, w1, v0);
        quad(pose, buf, 1, 0, 0, x1, y1, z1, 1 - w1, v0, x1, y0, z1, 1 - w1, v1, x1, y0, z0, 1 - w0, v1, x1, y1, z0, 1 - w0, v0);
        quad(pose, buf, 0, 1, 0, x0, y1, z0, u0, w0, x0, y1, z1, u0, w1, x1, y1, z1, u1, w1, x1, y1, z0, u1, w0);
        quad(pose, buf, 0, -1, 0, x0, y0, z1, u0, 1 - w1, x0, y0, z0, u0, 1 - w0, x1, y0, z0, u1, 1 - w0, x1, y0, z1, u1, 1 - w1);
    }

    /** Four corners as x, y, z, u, v. */
    private static void quad(PoseStack.Pose pose, VertexConsumer buf, float nx, float ny, float nz, float... c) {
        for (int i = 0; i < 20; i += 5) {
            buf.addVertex(pose, c[i], c[i + 1], c[i + 2]).setColor(0xFFFFFFFF).setUv(c[i + 3], c[i + 4]).setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(LightCoordsUtil.pack(15, 15)).setNormal(pose, nx, ny, nz);
        }
    }
}
