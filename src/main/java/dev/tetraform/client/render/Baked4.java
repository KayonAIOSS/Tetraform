package dev.tetraform.client.render;

import dev.tetraform.world.AlongW;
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
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DiodeBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.piston.PistonHeadBlock;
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
            pair();
        }

        /** The same picture on another flat rectangle facing d. */
        Quad(Quad q, Direction d, TextureAtlasSprite to, float[] x, float[] y, float[] z, float[] u, float[] v) {
            sprite = to;
            layer = q.layer;
            emission = q.emission;
            plain = q.plain;
            color = shade(q.plain, switch (d) {
                case UP -> 1.0f;
                case DOWN -> 0.5f;
                case NORTH, SOUTH -> 0.8f;
                default -> 0.6f;
            });
            for (int i = 0; i < 4; i++) {
                this.x[i] = x[i];
                this.y[i] = y[i];
                this.z[i] = z[i];
                this.u[i] = to.getU((u[i] - q.sprite.getU0()) / (q.sprite.getU1() - q.sprite.getU0()));
                this.v[i] = to.getV((v[i] - q.sprite.getV0()) / (q.sprite.getV1() - q.sprite.getV0()));
            }
            nx = d.getStepX();
            ny = d.getStepY();
            nz = d.getStepZ();
            flat = d;
            pair();
        }

        private void pair() {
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

    /** Self-test: what smooth light costs. */
    private static final boolean FLAT = dev.tetraform.client.TurnStats.ENABLED && new java.io.File("flat.flag").exists();

    /** Smooth light, as vanilla decides it: not for glowing blocks, plants, torches... */
    final boolean smooth;
    /** By direction, for smooth light: 0 no flat side, 1 a side at the block's surface, 2 one further in (a slab's top). */
    final byte[] sides = new byte[6];

    private Baked4(BlockState state, int kind, Variant[] variants, boolean smooth) {
        this.state = state;
        this.kind = kind;
        this.variants = variants;
        boolean one = true;
        if (variants != null) for (Variant v : variants) one &= v == variants[0];
        this.single = one;
        this.offset = state.hasOffsetFunction();
        this.emission = state.getLightEmission();
        this.cut = variants != null && AlongW.cut(state);
        this.turned = AlongW.is(state);
        this.smooth = smooth && !FLAT;
        if (smooth && kind == MODEL) for (Quad[] qs : variants[0].faces) for (Quad q : qs) {
            if (q.flat == null) continue;
            float at = switch (q.flat.getAxis()) { case X -> q.x[0]; case Y -> q.y[0]; default -> q.z[0]; };
            if (q.flat.getAxisDirection() == Direction.AxisDirection.NEGATIVE) at = 1 - at;
            int i = q.flat.ordinal();
            if (at > 0.999f) sides[i] = 1;
            else if (sides[i] == 0) sides[i] = 2;
        }
    }

    // ------------------------------------------------------------------ cut across

    private volatile Baked4 across;
    /** Looks different from the side than from the end, and points along its model's z. */
    final boolean cut;
    final boolean turned;

    /** The model as a slice that runs across the way the block points shows it: the same all along that slice. */
    Baked4 across() {
        Baked4 a = across;
        if (a == null) across = a = cutAcross();
        return a;
    }

    private static TextureAtlasSprite spriteOf(BlockState s, Direction d) {
        for (Quad q : get(s).variants[0].faces[d.ordinal()]) return q.sprite;
        return null;
    }

    /** A picture that shows which way the block points is replaced: from the end that can't be seen. */
    private static TextureAtlasSprite plain(TextureAtlasSprite s) {
        TextureAtlasSprite r = switch (s.contents().name().getPath()) {
            case "block/piston_side" -> spriteOf(Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, Direction.UP), Direction.DOWN);
            case "block/observer_top" -> spriteOf(Blocks.OBSERVER.defaultBlockState(), Direction.EAST);
            case "block/repeater", "block/repeater_on", "block/comparator", "block/comparator_on" -> spriteOf(Blocks.SMOOTH_STONE.defaultBlockState(), Direction.UP);
            default -> s;
        };
        return r == null ? s : r;
    }

    private Baked4 cutAcross() {
        boolean diode = state.getBlock() instanceof DiodeBlock, head = state.getBlock() instanceof PistonHeadBlock;
        Variant[] vs = new Variant[variants.length];
        boolean any = false;
        for (int i = 0; i < vs.length; i++) {
            if (single && i > 0) {
                vs[i] = vs[0];
                continue;
            }
            List<List<Quad>> out = new ArrayList<>();
            for (int d = 0; d < 7; d++) out.add(new ArrayList<>());
            for (int d = 0; d < 7; d++) for (Quad q : variants[i].faces[d]) {
                if (q.flat == null || q.flat.getAxis() == Direction.Axis.Z) continue;
                float z0 = min(q.z), z1 = max(q.z);
                // a repeater's torches are left out, only its plate runs the whole length
                if (diode ? z0 > 0.001f || z1 < 0.999f : z0 > 0.5f || z1 < 0.5f) continue;
                float[] z = new float[4];
                for (int k = 0; k < 4; k++) z[k] = (q.z[k] - z0) / (z1 - z0);
                TextureAtlasSprite to = head ? q.sprite : plain(q.sprite);
                Quad n = new Quad(q, q.flat, to, q.x, q.y, z, q.u, q.v);
                out.get(d).add(n);
                any = true;
                if (q.flat == Direction.EAST) caps(n, west(variants[i], q), out);
            }
            vs[i] = new Variant();
            for (int d = 0; d < 7; d++) vs[i].faces[d] = out.get(d).toArray(new Quad[0]);
        }
        return any ? new Baked4(state, kind, vs, smooth) : this;
    }

    private static float min(float[] a) { return Math.min(Math.min(a[0], a[1]), Math.min(a[2], a[3])); }

    private static float max(float[] a) { return Math.max(Math.max(a[0], a[1]), Math.max(a[2], a[3])); }

    /** The x of the side opposite to an east side: how far the block's cross-section reaches. */
    private static float west(Variant v, Quad east) {
        float best = 0;
        for (Quad[] f : v.faces) for (Quad q : f) {
            if (q.flat == Direction.WEST && Math.abs(min(q.y) - min(east.y)) < 1.0E-3f && Math.abs(max(q.y) - max(east.y)) < 1.0E-3f && q.x[0] < east.x[0]) best = Math.max(best, q.x[0]);
        }
        return best;
    }

    /** The two ends of the cut, with the picture of the side. */
    private static void caps(Quad q, float x0, List<List<Quad>> out) {
        float x1 = q.x[0], y0 = min(q.y), y1 = max(q.y);
        // texture at the side's corners: top left, bottom left, bottom right, top right (left is z = 1 seen from the east)
        float[] u = new float[4], v = new float[4];
        for (int c = 0; c < 4; c++) {
            boolean top = c == 0 || c == 3, left = c < 2;
            for (int k = 0; k < 4; k++) if ((q.y[k] > (y0 + y1) / 2) == top && (q.z[k] > 0.5f) == left) {
                u[c] = q.u[k];
                v[c] = q.v[k];
            }
        }
        float[] y = {y1, y0, y0, y1};
        out.get(Direction.SOUTH.ordinal()).add(new Quad(q, Direction.SOUTH, q.sprite, new float[]{x0, x0, x1, x1}, y, new float[]{1, 1, 1, 1}, u, v));
        out.get(Direction.NORTH.ordinal()).add(new Quad(q, Direction.NORTH, q.sprite, new float[]{x1, x1, x0, x0}, y, new float[]{0, 0, 0, 0}, u, v));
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
        if (s.isAir() || s.getBlock() instanceof LiquidBlock) return new Baked4(s, NONE, null, false);
        if (s.getRenderShape() != RenderShape.MODEL) {
            // drawn by code in vanilla: portals show as a box of their particle texture, the rest are invisible
            var b = s.getBlock();
            boolean box = b instanceof net.minecraft.world.level.block.EndPortalBlock || b instanceof net.minecraft.world.level.block.EndGatewayBlock;
            return new Baked4(s, box ? BOX : NONE, null, false);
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
        boolean smooth = !seen.getFirst().isEmpty() && switch (seen.getFirst().getFirst().ambientOcclusion()) {
            case TRUE -> true;
            case DEFAULT -> s.getLightEmission() == 0;
            case FALSE -> false;
        };
        return new Baked4(s, !any ? NONE : cube ? CUBE : MODEL, vs, smooth);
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
