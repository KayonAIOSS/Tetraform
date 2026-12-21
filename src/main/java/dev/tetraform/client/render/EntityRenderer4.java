package dev.tetraform.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.tetraform.client.ClientState4;
import dev.tetraform.client.MovingBlocks4;
import dev.tetraform.client.Space4;
import dev.tetraform.math.BlockPos4;
import dev.tetraform.world.BlockShapes4;
import dev.tetraform.world.Pistons4;
import dev.tetraform.world.View4;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.piston.PistonHeadBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.PistonType;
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
        moving(event, view, cam);
    }

    /** A block's outline shape as the boxes it is drawn as. */
    private static List<AABB> drawn(View4 v, BlockPos4 p, BlockState s) {
        double[] r = new double[2];
        v.range(p.z(), p.w(), r);
        List<AABB> out = new ArrayList<>();
        if (r[1] - r[0] < 1.0E-7) return out;
        VoxelShape shape = s.getShape(EmptyBlockGetter.INSTANCE, BlockShapes4.offsetPos(p.x(), p.y(), p.z(), p.w()), CollisionContext.of(Minecraft.getInstance().player));
        v.place(shape.isEmpty() ? Shapes.block() : v.seenShape(s, shape), p.x(), p.y(), r[0], r[1], out);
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

    /** Blocks on their way with a piston (vanilla's PistonHeadRenderer). */
    private static void moving(SubmitCustomGeometryEvent event, View4 v, Vec3 cam) {
        if (MovingBlocks4.ALL.isEmpty()) return;
        float pt = Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false);
        for (MovingBlocks4.Moving m : MovingBlocks4.ALL) {
            float progress = m.progress(pt);
            double[] at = m.at(m.offset(progress));
            BlockPos4 p = m.pos;
            var level = ClientState4.LEVEL;
            int light = LightCoordsUtil.pack(level.blockLight(p.x(), p.y(), p.z(), p.w()), level.skyLight(p.x(), p.y(), p.z(), p.w()));
            if (m.state.getBlock() instanceof PistonHeadBlock) {
                block(event, v, cam, m.state.setValue(PistonHeadBlock.SHORT, m.extending == progress <= 0.5f), at, light);
            } else if (m.source && !m.extending) {
                BlockState head = Pistons4.pushing(m.state, false, true).setValue(PistonHeadBlock.SHORT, progress >= 0.5f)
                        .setValue(PistonHeadBlock.TYPE, m.state.is(Blocks.STICKY_PISTON) ? PistonType.STICKY : PistonType.DEFAULT);
                block(event, v, cam, head, at, light);
                block(event, v, cam, m.state.setValue(PistonBaseBlock.EXTENDED, true), m.at(0), light);
            } else {
                block(event, v, cam, m.state, at, light);
            }
        }
    }

    private static void block(SubmitCustomGeometryEvent event, View4 v, Vec3 cam, BlockState s, double[] at, int light) {
        double[] r = new double[2];
        v.rangeAt(at[2], at[3], r);
        if (r[1] - r[0] < 1.0E-6) return;
        Baked4 b = Baked4.get(s);
        if (b.variants == null) return;
        Baked4 model = b.cut && b.turned == v.alongZ ? b.across() : b;
        double x0 = at[0] + v.offX - cam.x, y0 = at[1] - cam.y, z0 = (v.mirrored ? r[1] : r[0]) + v.offZ - cam.z, len = v.mirrored ? r[0] - r[1] : r[1] - r[0];
        event.getSubmitNodeCollector().submitCustomGeometry(event.getPoseStack(), RenderTypes.cutoutMovingBlock(), (pose, buf) -> {
            for (Baked4.Quad[] face : model.variants[0].faces) for (Baked4.Quad q : face) {
                for (int k = 0; k < 4; k++) {
                    int i = v.mirrored ? 3 - k : k;
                    buf.addVertex(pose, (float) (x0 + q.x[i]), (float) (y0 + q.y[i]), (float) (z0 + q.z[i] * len)).setColor(q.color).setUv(q.u[i], q.v[i])
                            .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(pose, q.nx, q.ny, v.mirrored ? -q.nz : q.nz);
                }
            }
        });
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
