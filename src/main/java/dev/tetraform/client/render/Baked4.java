package dev.tetraform.client.render;

import dev.tetraform.world.BlockShapes4;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;

/**
 * A block state's real baked model, unpacked into plain arrays once so the mesher only copies numbers. Vertex z
 * stays in model units [0, 1]; the mesher stretches it over the piece of the block the slice cuts out.
 */
public final class Baked4 {
    /** NONE draws nothing, CUBE is a whole tesseract of face quads, MODEL any other shape, BOX a plain hyperbox (portals). */
    public static final int NONE = 0, CUBE = 1, MODEL = 2, BOX = 3;
    /** Model variants are picked by position, like vanilla's random textures (16 slots). */
    public static final int VARIANTS = 16;

    /** One quad of the model. */
    public static final class Quad {
        final TextureAtlasSprite sprite;
        final ChunkSectionLayer layer;
        /** ARGB: tint times directional shade, and the tint alone. */
        final int color, plain;
        final int emission;
        final float[] x = new float[4], y = new float[4], z = new float[4], u = new float[4], v = new float[4];
        /** Texture coordinate change from model z = 0 to z = 1 at each vertex's edge (whole cube faces only). */
        final float[] u0 = new float[4], v0 = new float[4], du = new float[4], dv = new float[4];
        final float nx, ny, nz;
        /** The face direction when the quad is flat on an axis, else null. */
        final Direction flat;

        Quad(BakedQuad q, BlockState s) {
            var mi = q.materialInfo();
            sprite = mi.sprite();
            layer = mi.layer();
            emission = mi.lightEmission();
            int tint = mi.tintIndex() >= 0 ? SpriteCache.tint(s, mi.tintIndex()) : -1;
            plain = 0xFF000000 | tint;
            Direction shadeDir = mi.shadeDirectionOverride() != null ? mi.shadeDirectionOverride() : q.direction();
            color = shade(tint, switch (shadeDir) {
                case UP -> 1.0f;
                case DOWN -> 0.5f;
                case NORTH, SOUTH -> 0.8f;
                default -> 0.6f;
            });
            var n = q.direction().getUnitVec3f();
            for (int i = 0; i < 4; i++) {
                var p = q.position(i);
                x[i] = p.x();
                y[i] = p.y();
                z[i] = p.z();
                long uv = q.packedUV(i);
                u[i] = net.minecraft.client.model.geom.builders.UVPair.unpackU(uv);
                v[i] = net.minecraft.client.model.geom.builders.UVPair.unpackV(uv);
            }
            nx = n.x();
            ny = n.y();
            nz = n.z();
            boolean fx = same(x), fy = same(y), fz = same(z);
            flat = switch (q.direction().getAxis()) {
                case X -> fx ? q.direction() : null;
                case Y -> fy ? q.direction() : null;
                default -> fz ? q.direction() : null;
            };
            // pair every vertex with the one across the face along z
            for (int i = 0; i < 4; i++) {
                int o = -1;
                for (int j = 0; j < 4; j++) if (j != i && Math.abs(x[i] - x[j]) + Math.abs(y[i] - y[j]) < 1.0E-4f && Math.abs(z[i] - z[j]) > 1.0E-4f) o = j;
                if (o < 0) {
                    u0[i] = u[i];
                    v0[i] = v[i];
                } else {
                    float dz = z[o] - z[i];
                    du[i] = (u[o] - u[i]) / dz;
                    dv[i] = (v[o] - v[i]) / dz;
                    u0[i] = u[i] - du[i] * z[i];
                    v0[i] = v[i] - dv[i] * z[i];
                }
            }
        }

        private static boolean same(float[] a) {
            return Math.abs(a[0] - a[1]) < 1.0E-4f && Math.abs(a[0] - a[2]) < 1.0E-4f && Math.abs(a[0] - a[3]) < 1.0E-4f;
        }
    }

    /** Quads by face: index = Direction.ordinal(), 6 = not tied to a face. */
    public static final class Variant {
        final Quad[][] faces = new Quad[7][];
    }

    public final int kind;
    final Variant[] variants;
    /** All variant slots hold the same model. */
    final boolean single;
    /** Vanilla nudges plants sideways by a position-based amount. */
    final boolean offset;
    final BlockState state;
    /** Light the block itself gives off. */
    public final int emission;

    private Baked4(BlockState state, int kind, Variant[] variants) {
        this.state = state;
        this.kind = kind;
        this.variants = variants;
        boolean one = true;
        if (variants != null) for (Variant v : variants) one &= v == variants[0];
        this.single = one;
        this.offset = state.hasOffsetFunction();
        this.emission = state.getLightEmission();
    }

    static int shade(int tint, float shade) {
        int r = (int) (((tint >> 16) & 255) * shade), g = (int) (((tint >> 8) & 255) * shade), b = (int) ((tint & 255) * shade);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    // ------------------------------------------------------------------ lookup

    private static volatile Baked4[] cache = new Baked4[0];
    private static volatile BlockStateModelSet cachedFor;

    /** True if resource packs were reloaded since the last call: everything built from the old models is stale. */
    public static boolean checkReload() {
        BlockStateModelSet set = Minecraft.getInstance().getModelManager().getBlockStateModelSet();
        if (set == cachedFor) return false;
        synchronized (Baked4.class) {
            if (set == cachedFor) return false;
            SpriteCache.checkReload();
            cache = new Baked4[Block.BLOCK_STATE_REGISTRY.size()];
            FLUIDS.clear();
            cachedFor = set;
        }
        return true;
    }

    static Baked4 get(BlockState s) {
        return get(Block.getId(s), s);
    }

    static Baked4 get(int id) {
        Baked4[] c = cache;
        Baked4 b = id < c.length ? c[id] : null;
        return b != null ? b : get(id, Block.stateById(id));
    }

    private static Baked4 get(int id, BlockState s) {
        Baked4[] c = cache;
        if (id >= c.length) {
            checkReload();
            c = cache;
        }
        Baked4 b = c[id];
        if (b == null) c[id] = b = bake(s);
        return b;
    }

    private static Baked4 bake(BlockState s) {
        if (s.isAir() || s.getBlock() instanceof LiquidBlock) return new Baked4(s, NONE, null);
        if (s.getRenderShape() != RenderShape.MODEL) {
            // drawn by code in vanilla: portals show as a box of their particle texture, the rest are invisible
            var b = s.getBlock();
            boolean box = b instanceof net.minecraft.world.level.block.EndPortalBlock || b instanceof net.minecraft.world.level.block.EndGatewayBlock;
            return new Baked4(s, box ? BOX : NONE, null);
        }
        var model = Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(s);
        List<List<BlockStateModelPart>> seen = new ArrayList<>();
        List<Variant> built = new ArrayList<>();
        Variant[] vs = new Variant[VARIANTS];
        boolean cube = BlockShapes4.fullShape(s);
        for (int i = 0; i < VARIANTS; i++) {
            List<BlockStateModelPart> parts = new ArrayList<>();
            try {
                model.collectParts(RandomSource.create(i * 7919L + 42), parts);
            } catch (Throwable t) {
                parts = List.of();
            }
            int k = seen.indexOf(parts);
            if (k < 0) {
                k = seen.size();
                seen.add(parts);
                Variant v = new Variant();
                for (int d = 0; d < 7; d++) {
                    Direction dir = d < 6 ? Direction.from3DDataValue(d) : null;
                    List<Quad> qs = new ArrayList<>();
                    for (BlockStateModelPart part : parts) for (BakedQuad q : part.getQuads(dir)) qs.add(new Quad(q, s));
                    v.faces[d] = qs.toArray(new Quad[0]);
                    if (d == 6 && !qs.isEmpty()) cube = false;
                    for (Quad q : qs) if (!wholeFace(q, dir)) cube = false;
                }
                built.add(v);
            }
            vs[i] = built.get(k);
        }
        boolean any = false;
        for (Variant v : built) for (Quad[] q : v.faces) any |= q.length > 0;
        return new Baked4(s, !any ? NONE : cube ? CUBE : MODEL, vs);
    }

    /** Is the quad flat on its cube face, with all corners at the block's corners? */
    private static boolean wholeFace(Quad q, Direction d) {
        if (d == null || q.flat != d) return false;
        float at = d.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 1 : 0;
        for (int i = 0; i < 4; i++) {
            float c = switch (d.getAxis()) { case X -> q.x[i]; case Y -> q.y[i]; default -> q.z[i]; };
            if (Math.abs(c - at) > 1.0E-4f || !corner(q.x[i]) || !corner(q.y[i]) || !corner(q.z[i])) return false;
        }
        return true;
    }

    private static boolean corner(float f) {
        return Math.abs(f) < 1.0E-4f || Math.abs(f - 1) < 1.0E-4f;
    }

    // ------------------------------------------------------------------ fluids

    record Fluid(ChunkSectionLayer layer, TextureAtlasSprite still, TextureAtlasSprite flowing, TextureAtlasSprite overlay, int tint) {}

    private static final java.util.concurrent.ConcurrentHashMap<net.minecraft.world.level.material.Fluid, Fluid> FLUIDS = new java.util.concurrent.ConcurrentHashMap<>();

    static Fluid fluid(BlockState s) {
        return FLUIDS.computeIfAbsent(s.getFluidState().getType(), t -> {
            FluidModel m = Minecraft.getInstance().getModelManager().getFluidStateModelSet().get(s.getFluidState());
            // there are no 3D biomes in a 4D world: water keeps the default blue
            boolean water = s.getFluidState().is(net.minecraft.tags.FluidTags.WATER);
            return new Fluid(m.layer(), m.stillMaterial().sprite(), m.flowingMaterial().sprite(),
                    m.overlayMaterial() == null ? null : m.overlayMaterial().sprite(), water ? 0xFF3F76E4 : -1);
        });
    }
}
