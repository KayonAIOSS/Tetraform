package dev.tetraform.client.render;

import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.tetraform.client.ClientLevel4;
import dev.tetraform.client.ClientState4;
import dev.tetraform.client.TurnStats;
import dev.tetraform.math.Direction4;
import dev.tetraform.math.Slicer;
import dev.tetraform.world.BlockShapes4;
import dev.tetraform.world.Column4;
import dev.tetraform.world.Section4;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.event.AddSectionGeometryEvent;

/**
 * Turns the viewer's 3D cross-section of the 4D world into ordinary chunk-section geometry.
 * <p>
 * For each vanilla render section the slice's {@link SliceLine line} is walked through the z-w plane, and the
 * angle-free {@link Panels4 panel} of every square it runs through is copied out, stretched over the piece of line in
 * that square. That is all a turn costs: no block is looked at again. The faces go through the normal section
 * buffers, so vanilla, Sodium and Iris treat them as regular terrain (culling, translucency sorting, shader packs).
 */
public final class SliceMesher {
    private SliceMesher() {}

    public static void onAddSectionGeometry(AddSectionGeometryEvent event) {
        if (!ClientState4.active || !ClientState4.hasPos) return;
        Minecraft mc = Minecraft.getInstance();
        if (event.getLevel() != mc.level) return;
        BlockPos origin = event.getSectionOrigin();
        ClientLevel4 level = ClientState4.LEVEL;
        if (origin.getY() < 0 || origin.getY() >= level.maxY()) return;
        if (Baked4.checkReload()) level.dropMeshes();
        ClientState4.MeshParams params = ClientState4.mesh;
        int ox = origin.getX(), oy = origin.getY(), oz = origin.getZ();
        if (!couldShow(level, params, ox, oy >> 4, oz)) {
            if (TurnStats.ENABLED) TurnStats.section(origin.immutable(), params.version(), true, 0, 0);
            return;
        }
        event.addRenderer(ctx -> {
            try {
                long t0 = TurnStats.ENABLED ? System.nanoTime() : 0;
                int quads = Out.get().fill(ctx, ox, oy, oz, params, level);
                if (TurnStats.ENABLED) TurnStats.section(new BlockPos(ox, oy, oz), params.version(), true, quads, System.nanoTime() - t0);
            } catch (Throwable t) {
                dev.tetraform.Tetraform.LOGGER.error("4D slice meshing failed for section {} {} {}", ox, oy, oz, t);
            }
        });
    }

    /**
     * Is this render section, in the 4D world on screen, made of nothing but the placeholder block that vanilla chunks
     * of 4D worlds are filled with? Then all there is to see comes from {@link #onAddSectionGeometry}.
     */
    public static boolean onlySlice(net.minecraft.world.level.Level level, net.minecraft.core.SectionPos pos) {
        if (!ClientState4.active || !ClientState4.hasPos || level != Minecraft.getInstance().level) return false;
        var sections = level.getChunk(pos.getX(), pos.getZ()).getSections();
        int i = level.getSectionIndexFromSectionY(pos.getY());
        return i >= 0 && i < sections.length && !sections[i].maybeHas(s -> !(s.getBlock() instanceof dev.tetraform.SliceAnchorBlock));
    }

    private static final ThreadLocal<SliceLine> LINE = ThreadLocal.withInitial(SliceLine::new);

    /** Quick check on the render thread: a section with only air, or only panels known to be empty, needs no task. */
    private static boolean couldShow(ClientLevel4 level, ClientState4.MeshParams p, int ox, int sy, int oz) {
        SliceLine l = LINE.get();
        l.set(p.frame(), p.depth());
        double lo = oz - p.offZ();
        l.walk(lo, lo + 16);
        Column4 col = null;
        for (int i = 0; i < l.count; i++) {
            int cz = l.z[i] >> 4, cw = l.w[i] >> 4;
            if (col == null || col.cz != cz || col.cw != cw) col = level.getColumn(ox >> 4, cz, cw);
            if (col == null) continue;
            Section4 sec = col.section(sy);
            if (sec == null || sec.isEmpty()) continue;
            long[] known = ColumnMesh.of(col).secs[sy].panels.get((l.w[i] & 15) << 4 | l.z[i] & 15);
            if (known == null || known.length > 0) return true;
        }
        return false;
    }

    /** Per-thread output state. */
    private static final class Out implements Slicer.FaceSink {
        private static final ThreadLocal<Out> LOCAL = ThreadLocal.withInitial(Out::new);

        static Out get() {
            return LOCAL.get();
        }

        final SliceLine line = new SliceLine();
        final float[] x = new float[4], y = new float[4], z = new float[4], u = new float[4], v = new float[4];
        AddSectionGeometryEvent.SectionRenderingContext ctx;
        ChunkSectionLayer layer;
        VertexConsumer vc;
        QuadTarget direct;
        int quads;
        BlockState block, layerFor;
        ChunkSectionLayer override;
        /** Leave out the darker sides (the shader pack does its own). */
        boolean flat;
        boolean fluid;
        int cx, cy, cz;

        private int shade(int tint, float s) {
            return Baked4.shade(tint, flat ? 1f : s);
        }

        void quad(ChunkSectionLayer l, TextureAtlasSprite sprite, int color, int light, int facing, float nx, float ny, float nz, boolean reverse) {
            if (block != layerFor) {
                layerFor = block;
                override = IrisCompat.layer(block);
            }
            if (override != null) l = override;
            if (l != layer) {
                layer = l;
                vc = ctx.getOrCreateChunkBuffer(l);
                direct = vc instanceof QuadTarget t ? t : null;
            }
            quads++;
            if (reverse) {
                // keep the first corner: some of vanilla's quads (and translucency sorting) care which one it is
                swap(x); swap(y); swap(z); swap(u); swap(v);
            }
            if (direct != null) {
                direct.tetraform$quad(x, y, z, u, v, color, light, facing, sprite, block, fluid, cx, cy, cz);
                return;
            }
            for (int i = 0; i < 4; i++) vc.addVertex(x[i], y[i], z[i], color, u[i], v[i], 0, light, nx, ny, nz);
        }

        private static void swap(float[] a) {
            float t = a[1];
            a[1] = a[3];
            a[3] = t;
        }

        int fill(AddSectionGeometryEvent.SectionRenderingContext ctx, int ox, int oy, int oz, ClientState4.MeshParams p, ClientLevel4 level) {
            this.ctx = ctx;
            layer = null;
            vc = null;
            direct = null;
            layerFor = null;
            override = null;
            flat = IrisCompat.unshaded();
            quads = 0;
            int sy = oy >> 4;
            line.set(p.frame(), p.depth());
            double lo = oz - p.offZ();
            line.walk(lo, lo + 16);
            boolean mirrored = line.mirrored(), alongZ = line.alongZ();
            Column4 col = null;
            for (int i = 0; i < line.count; i++) {
                int pz = line.z[i], pw = line.w[i], ccz = pz >> 4, ccw = pw >> 4;
                if (col == null || col.cz != ccz || col.cw != ccw) col = level.getColumn(ox >> 4, ccz, ccw);
                if (col == null) continue;
                long[] panel = Panels4.get(level, col, sy, pz, pw);
                if (panel.length == 0) continue;
                float u0 = (float) (line.u0[i] - lo), u1 = (float) (line.u1[i] - lo);
                float t0 = line.across(i, line.u0[i]), t1 = line.across(i, line.u1[i]);
                cz = Mth.clamp((int) Math.floor((u0 + u1) * 0.5f), 0, 15);
                for (int k = 0; k < panel.length; k++) {
                    long r = panel[k];
                    int kind = (int) (r >>> Panels4.KIND_SHIFT) & 3;
                    int bx = (int) r & 15, by = (int) (r >> 4) & 15;
                    int light = LightCoordsUtil.pack((int) (r >>> Panels4.BLOCK_SHIFT) & 15, (int) (r >>> Panels4.SKY_SHIFT) & 15);
                    cx = bx;
                    cy = by;
                    if (kind == Panels4.KIND_FACE) {
                        int d = (int) (r >>> Panels4.DIR_SHIFT) & 7;
                        // z and w sides show only where the line comes in or goes out through them
                        if (d >= 4 && d - 4 != line.in[i] && d - 4 != line.out[i]) continue;
                        Baked4 b = Baked4.get((int) (r >>> Panels4.STATE_SHIFT) & 0xFFFFF);
                        block = b.state;
                        face(b, d, bx, by, ox, oy, pz, pw, light, u0, u1, t0, t1, d - 4 == line.in[i], mirrored);
                    } else if (kind == Panels4.KIND_MODEL) {
                        Baked4 b = Baked4.get((int) (r >>> Panels4.STATE_SHIFT) & 0xFFFFF);
                        block = b.state;
                        model(b, (int) (r >>> Panels4.MASK_SHIFT) & 0xFF, bx, by, ox, oy, pz, pw, light, u0, u1, alongZ, mirrored);
                    } else if (kind == Panels4.KIND_FLUID) {
                        block = net.minecraft.world.level.block.Block.stateById((int) (r >>> Panels4.STATE_SHIFT) & 0xFFFFF);
                        fluid = true;
                        fluid(r, panel[k + 1], panel[k + 2], bx, by, light, i, u0, u1);
                        fluid = false;
                        k += 2;
                    } else {
                        box(Baked4.get((int) (r >>> Panels4.STATE_SHIFT) & 0xFFFFF), bx, by, ox, oy, oz, pz, pw, light, p);
                    }
                }
            }
            this.ctx = null;
            vc = null;
            direct = null;
            return quads;
        }

        /** The same block always gets the same random model variant, whatever the angle. */
        private static int variant(Baked4 b, int x, int y, int z, int w) {
            if (b.single) return 0;
            long h = Mth.getSeed(x, y, z) ^ w * 0x9E3779B97F4A7C15L;
            h = (h ^ h >>> 29) * 0xBF58476D1CE4E5B9L;
            return (int) (h >>> 60);
        }

        /**
         * One side of a whole block. Sides along x and y are cut to the piece [u0, u1] and show the matching part of
         * the texture; a z or w side is a full upright square standing where the line crosses it.
         */
        private void face(Baked4 b, int d, int bx, int by, int ox, int oy, int pz, int pw, int light, float u0, float u1, float t0, float t1,
                          boolean entry, boolean mirrored) {
            Direction d3 = Panels4.to3(d);
            Baked4.Quad[] qs = b.variants[variant(b, ox + bx, oy + by, pz, pw)].faces[d3.ordinal()];
            if (d < 4) {
                float ua = mirrored ? u1 : u0, ub = mirrored ? u0 : u1, ta = mirrored ? t1 : t0, tb = mirrored ? t0 : t1;
                for (Baked4.Quad q : qs) {
                    for (int i = 0; i < 4; i++) {
                        float mz = q.z[i], t = ta + (tb - ta) * mz;
                        x[i] = bx + q.x[i];
                        y[i] = by + q.y[i];
                        z[i] = ua + (ub - ua) * mz;
                        u[i] = q.u0[i] + q.du[i] * t;
                        v[i] = q.v0[i] + q.dv[i] * t;
                    }
                    int facing = d == 0 ? 3 : d == 1 ? 0 : d == 2 ? 4 : 1;
                    quad(q.layer, q.sprite, flat ? q.plain : q.color, glowing(light, q.emission), facing, q.nx, q.ny, 0, mirrored);
                }
                return;
            }
            float at = entry ? u0 : u1;
            // north-type models face -z': that is outward where the line comes in, and must be turned over where it leaves
            boolean over = (d3 == Direction.NORTH) != entry;
            for (Baked4.Quad q : qs) {
                for (int i = 0; i < 4; i++) {
                    x[i] = bx + q.x[i];
                    y[i] = by + q.y[i];
                    z[i] = at;
                    u[i] = q.u[i];
                    v[i] = q.v[i];
                }
                quad(q.layer, q.sprite, flat ? q.plain : q.color, glowing(light, q.emission), entry ? 5 : 2, 0, 0, entry ? -1 : 1, over);
            }
        }

        private static int glowing(int light, int emission) {
            return emission > 0 ? LightCoordsUtil.pack(Math.max(emission, light >> 4 & 15), light >> 20 & 15) : light;
        }

        /**
         * Any other shape (plants, torches, slabs, stairs...) with its real vanilla model: x and y unchanged, model z
         * spread over the piece of line that crosses the block's z-w square.
         */
        private void model(Baked4 b, int hidden, int bx, int by, int ox, int oy, int pz, int pw, int light, float u0, float u1, boolean alongZ, boolean mirrored) {
            float ua = mirrored ? u1 : u0, len = mirrored ? u0 - u1 : u1 - u0;
            float px = bx, py = by;
            if (b.offset) {
                var o = b.state.getOffset(BlockShapes4.offsetPos(ox + bx, oy + by, pz, pw));
                px += (float) o.x;
                py += (float) o.y;
                ua += (float) o.z * len;
            }
            Baked4.Variant vr = b.variants[variant(b, ox + bx, oy + by, pz, pw)];
            for (int f = 0; f < 7; f++) {
                Baked4.Quad[] qs = vr.faces[f];
                if (qs.length == 0) continue;
                if (f < 6) {
                    int d4 = switch (Direction.from3DDataValue(f)) {
                        case WEST -> 0;
                        case EAST -> 1;
                        case DOWN -> 2;
                        case UP -> 3;
                        case NORTH -> alongZ ? 4 : 6;
                        case SOUTH -> alongZ ? 5 : 7;
                    };
                    if ((hidden >> d4 & 1) != 0) continue;
                }
                for (Baked4.Quad q : qs) {
                    for (int i = 0; i < 4; i++) {
                        x[i] = px + q.x[i];
                        y[i] = py + q.y[i];
                        z[i] = ua + q.z[i] * len;
                        u[i] = q.u[i];
                        v[i] = q.v[i];
                    }
                    float nz = mirrored ? -q.nz : q.nz;
                    int facing = q.flat == null ? 6 : switch (q.flat) {
                        case EAST -> 0;
                        case UP -> 1;
                        case SOUTH -> mirrored ? 5 : 2;
                        case WEST -> 3;
                        case DOWN -> 4;
                        case NORTH -> mirrored ? 2 : 5;
                    };
                    quad(q.layer, q.sprite, flat ? q.plain : q.color, glowing(light, q.emission), facing, q.nx, q.ny, nz, mirrored);
                }
            }
        }

        // -------------------------------------------------------------- fluids

        private void corner(int i, float px, float py, float pz, float pu, float pv) {
            x[i] = px;
            y[i] = py;
            z[i] = pz;
            u[i] = pu;
            v[i] = pv;
        }

        /** Vanilla's FluidRenderer, with the slice's two ends standing in for north and south. */
        private void fluid(long r, long heights, long flow, int bx, int by, int light, int i, float u0, float u1) {
            Baked4.Fluid f = Baked4.fluid(block);
            int mask = (int) (r >>> Panels4.MASK_SHIFT) & 0xFF, over = (int) (r >>> Panels4.OVERLAY_SHIFT) & 0xFF;
            int in = line.in[i], out = line.out[i];
            float eps = 0.001f;
            float h00 = height(heights, in), h10 = height(heights, 4 + in), h01 = height(heights, out), h11 = height(heights, 4 + out);
            float X0 = bx, X1 = bx + 1, Y = by;
            boolean top = (mask >> 3 & 1) != 0, bottom = (mask >> 2 & 1) != 0;
            float yb = Y + (bottom ? eps : 0);
            if (top) {
                h00 -= eps;
                h01 -= eps;
                h10 -= eps;
                h11 -= eps;
                double fx = (short) flow, fz = line.c * (short) (flow >> 16) + line.s * (short) (flow >> 32);
                TextureAtlasSprite sp;
                float a00, b00, a01, b01, a11, b11, a10, b10;
                if (Math.abs(fx) + Math.abs(fz) < 1) {
                    sp = f.still();
                    a00 = sp.getU0(); b00 = sp.getV0();
                    a01 = a00; b01 = sp.getV1();
                    a11 = sp.getU1(); b11 = b01;
                    a10 = a11; b10 = b00;
                } else {
                    sp = f.flowing();
                    float angle = (float) Mth.atan2(fz, fx) - (float) (Math.PI / 2);
                    float s = Mth.sin(angle) * 0.25f, c = Mth.cos(angle) * 0.25f;
                    a00 = sp.getU(0.5f + (-c - s)); b00 = sp.getV(0.5f + (-c + s));
                    a01 = sp.getU(0.5f + (-c + s)); b01 = sp.getV(0.5f + (c + s));
                    a11 = sp.getU(0.5f + (c + s)); b11 = sp.getV(0.5f + (c - s));
                    a10 = sp.getU(0.5f + (c - s)); b10 = sp.getV(0.5f + (-c - s));
                }
                for (int side = 0; side < (r >>> Panels4.BACK_SHIFT & 1) + 1; side++) {
                    corner(0, X0, Y + h00, u0, a00, b00);
                    corner(1, X0, Y + h01, u1, a01, b01);
                    corner(2, X1, Y + h11, u1, a11, b11);
                    corner(3, X1, Y + h10, u0, a10, b10);
                    boolean flat = h00 == h01 && h00 == h10 && h00 == h11;
                    quad(f.layer(), sp, shade(f.tint(), 1f), light, flat ? side == 0 ? 1 : 4 : 6, 0, side == 0 ? 1 : -1, 0, side == 1);
                }
            }
            if (bottom) {
                TextureAtlasSprite sp = f.still();
                int l = (int) (flow >>> 48) & 0xFF;
                corner(0, X0, yb, u0, sp.getU0(), sp.getV0());
                corner(1, X1, yb, u0, sp.getU1(), sp.getV0());
                corner(2, X1, yb, u1, sp.getU1(), sp.getV1());
                corner(3, X0, yb, u1, sp.getU0(), sp.getV1());
                quad(f.layer(), sp, shade(f.tint(), 0.5f), LightCoordsUtil.pack(l & 15, l >> 4), 4, 0, -1, 0, false);
            }
            if ((mask >> 4 + in & 1) != 0) side(f, over >> 4 + in & 1, light, 0.8f, X0, h00, u0 + eps, X1, h10, u0 + eps, Y, yb, 5, 0, -1);
            if ((mask >> 4 + out & 1) != 0) side(f, over >> 4 + out & 1, light, 0.8f, X1, h11, u1 - eps, X0, h01, u1 - eps, Y, yb, 2, 0, 1);
            if ((mask & 1) != 0) side(f, over & 1, light, 0.6f, X0 + eps, h01, u1, X0 + eps, h00, u0, Y, yb, 3, -1, 0);
            if ((mask & 2) != 0) side(f, over >> 1 & 1, light, 0.6f, X1 - eps, h10, u0, X1 - eps, h11, u1, Y, yb, 0, 1, 0);
        }

        private static float height(long heights, int i) {
            return (heights >>> i * 8 & 0xFF) / 255f;
        }

        private void side(Baked4.Fluid f, int overlay, int light, float shade, float xa, float ha, float za, float xb, float hb, float zb, float Y, float yb,
                          int facing, float nx, float nz) {
            boolean glass = overlay != 0 && f.overlay() != null;
            TextureAtlasSprite sp = glass ? f.overlay() : f.flowing();
            float ua = sp.getU(0f), ub = sp.getU(0.5f), va = sp.getV((1f - ha) * 0.5f), vb = sp.getV((1f - hb) * 0.5f), v1 = sp.getV(0.5f);
            for (int k = 0; k < (glass ? 1 : 2); k++) {
                corner(0, xa, Y + ha, za, ua, va);
                corner(1, xb, Y + hb, zb, ub, vb);
                corner(2, xb, yb, zb, ub, v1);
                corner(3, xa, yb, za, ua, v1);
                quad(f.layer(), sp, shade(f.tint(), shade), light, k == 0 ? facing : (facing + 3) % 6, k == 0 ? nx : -nx, 0, k == 0 ? nz : -nz, k == 1);
            }
        }

        // -------------------------------------------------------------- plain boxes (end portals)

        private Slicer slicer;
        private SpriteCache.Faces boxFaces;
        private int boxLight, boxY;

        private void box(Baked4 b, int bx, int by, int ox, int oy, int oz, int pz, int pw, int light, ClientState4.MeshParams p) {
            if (slicer == null) slicer = new Slicer();
            slicer.setPlane(p.frame(), p.depth(), ox - p.offX(), oz - p.offZ());
            block = b.state;
            boxFaces = SpriteCache.get(b.state);
            boxLight = light;
            boxY = oy;
            double[] q = BlockShapes4.render(b.state);
            int wx = ox + bx, wy = oy + by;
            slicer.slice(wx + q[0], wy + q[1], pz + q[2], pw + q[3], wx + q[4], wy + q[5], pz + q[6], pw + q[7], 0xFF, wx, wy, pz, pw, this);
        }

        @Override
        public void face(Direction4 dir, int n, float[] pos, float[] uv, float nx, float ny, float nz) {
            for (SpriteCache.Layer l : boxFaces.layers()[dir.ordinal()]) {
                for (int start = 1; start < n - 1; start += 2) {
                    int[] idx = {0, start, start + 1, Math.min(start + 2, n - 1)};
                    for (int i = 0; i < 4; i++) {
                        int k = idx[i];
                        corner(i, pos[k * 3], pos[k * 3 + 1] - boxY, pos[k * 3 + 2], l.sprite().getU(Mth.clamp(uv[k * 2], 0f, 1f)), l.sprite().getV(Mth.clamp(uv[k * 2 + 1], 0f, 1f)));
                    }
                    quad(l.layer(), l.sprite(), shade(l.tint(), 1f), glowing(boxLight, l.emission()), 6, nx, ny, nz, false);
                }
            }
        }
    }

    // ------------------------------------------------------------------ shared helpers

    /**
     * Interval [u0, u1] on the local z' axis that the slice cuts through the unit z-w square at (z, w), for a
     * zw frame whose local z' axis is (zc, zs) in (z, w). Returns null if the slice misses the square.
     */
    public static double[] cut(double zc, double zs, double depth, int z, int w) {
        double nz = -zs, nw = zc;
        double u0 = Double.MAX_VALUE, u1 = -Double.MAX_VALUE;
        int found = 0;
        if (Math.abs(nw) > 1.0E-9) for (int k = 0; k < 2; k++) {
            double zz = z + k, ww = (depth - nz * zz) / nw;
            if (ww >= w - 1.0E-9 && ww <= w + 1 + 1.0E-9) { double u = zc * zz + zs * ww; u0 = Math.min(u0, u); u1 = Math.max(u1, u); found++; }
        }
        if (Math.abs(nz) > 1.0E-9) for (int k = 0; k < 2; k++) {
            double ww = w + k, zz = (depth - nw * ww) / nz;
            if (zz >= z - 1.0E-9 && zz <= z + 1 + 1.0E-9) { double u = zc * zz + zs * ww; u0 = Math.min(u0, u); u1 = Math.max(u1, u); found++; }
        }
        return found >= 2 && u1 - u0 > 1.0E-5 ? new double[]{u0, u1} : null;
    }
}
