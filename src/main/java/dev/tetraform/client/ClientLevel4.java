package dev.tetraform.client;

import dev.tetraform.client.render.ColumnMesh;
import dev.tetraform.math.BlockPos4;
import dev.tetraform.world.BlockShapes4;
import dev.tetraform.world.Column4;
import dev.tetraform.world.Level4;
import dev.tetraform.world.Section4;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Client copy of the 4D world. What the mesher derives from it (visible faces, light) hangs off each column as a
 * {@link ColumnMesh}; this class knows how far each kind of change reaches and forgets exactly that much.
 */
public final class ClientLevel4 extends Level4 {
    private volatile int maxY = 0;
    /** Bumped whenever any block or column changes. */
    private volatile long epoch;

    public long epoch() {
        return epoch;
    }

    /** Columns touched by a change reaching r blocks past the box: each neighbour forgets only the panels in reach. */
    private void invalidate(int x0, int x1, int y0, int y1, int z0, int z1, int w0, int w1, int r, boolean heights, boolean emitters) {
        for (int cw = w0 - r >> 4; cw <= w1 + r >> 4; cw++) for (int cz = z0 - r >> 4; cz <= z1 + r >> 4; cz++) for (int cx = x0 - r >> 4; cx <= x1 + r >> 4; cx++) {
            Column4 c = getColumn(cx, cz, cw);
            if (c == null || !(c.clientData instanceof ColumnMesh m)) continue;
            m.invalidate(y0 >> 4, y1 >> 4, Math.max(0, z0 - r - cz * 16), Math.min(15, z1 + r - cz * 16),
                    Math.max(0, w0 - r - cw * 16), Math.min(15, w1 + r - cw * 16), false, heights, emitters);
        }
    }

    public void put(Column4 c) {
        Column4 old = columns.put(c.key(), c);
        if (old != null && old.clientData instanceof ColumnMesh m) m.free();
        epoch++;
        int top = -1, bottom = Column4.SECTIONS;
        for (int sy = 0; sy < Column4.SECTIONS; sy++) {
            Section4 s = c.section(sy);
            if (s != null && !s.isEmpty()) { top = sy; bottom = Math.min(bottom, sy); }
        }
        if ((top + 1) * 16 > maxY) maxY = (top + 1) * 16;
        arrived(c, top);
        epoch++; // whoever looked in between may have seen the old light
    }

    /** A column came or went: next to it faces appear or disappear, sky light changes 4 blocks in, block light 15. */
    private void arrived(Column4 c, int top) {
        int x = c.cx * 16, z = c.cz * 16, w = c.cw * 16;
        boolean glow = c.hasEmitters();
        int r = glow ? 14 : ColumnMesh.SKY_SPREAD + 1, yTop = Math.min(Column4.HEIGHT - 1, Math.max(0, top + 1) * 16 + 15);
        invalidate(x, x + 15, 0, yTop, z, z + 15, w, w + 15, r, true, glow);
        if (!glow) {
            boolean relit = false;
            for (int i = 0; i < 27; i++) {
                int cz = c.cz + i / 3 % 3 - 1, cw = c.cw + i / 9 - 1;
                Column4 n = i == 13 ? null : getColumn(c.cx + i % 3 - 1, cz, cw);
                if (n == null || !(n.clientData instanceof ColumnMesh m)) continue;
                relit |= m.relight(this, Math.max(0, z - 14 - cz * 16), Math.min(15, z + 29 - cz * 16), Math.max(0, w - 14 - cw * 16), Math.min(15, w + 29 - cw * 16));
            }
            if (relit) r = 14;
        }
        for (int sy = 0; sy <= top; sy++) {
            Section4 s = c.section(sy);
            if (s != null && !s.isEmpty()) SliceManager.markBox(x, x + 15, sy * 16, sy * 16 + 15, z, z + 15, w, w + 15);
        }
        if (top >= 0) SliceManager.markBoxLater(x - r, x + 15 + r, 0, top * 16 + 15, z - r, z + 15 + r, w - r, w + 15 + r);
    }

    public void remove(long key) {
        Column4 c = columns.remove(key);
        if (c == null) return;
        epoch++;
        if (c.clientData instanceof ColumnMesh m) m.free();
        int top = -1;
        for (int sy = 0; sy < Column4.SECTIONS; sy++) if (c.section(sy) != null && !c.section(sy).isEmpty()) top = sy;
        arrived(c, top);
        epoch++; // whoever looked in between may have seen the old light
    }

    public void clear() {
        dropMeshes();
        columns.clear();
        epoch++;
        maxY = 0;
    }

    /** Forgets every panel (resource packs were reloaded). */
    public void dropMeshes() {
        for (Column4 c : columns.values()) {
            if (c.clientData instanceof ColumnMesh m) m.free();
        }
        epoch++;
    }

    public int maxY() {
        return maxY;
    }

    @SuppressWarnings("deprecation")
    public BlockState setClient(BlockPos4 p, BlockState s) {
        Column4 c = getColumnAt(p.x(), p.z(), p.w());
        if (c == null || p.y() < 0 || p.y() >= Column4.HEIGHT) return AIR;
        int lx = p.x() & 15, lz = p.z() & 15, lw = p.w() & 15, h0 = c.height(lx, lz, lw);
        BlockState old = setBlockRaw(p, s);
        if (old == s) return old;
        epoch++;
        int h1 = c.height(lx, lz, lw);
        int l0 = old.getLightEmission(), l1 = s.getLightEmission();
        // light under overhangs depends on solid blocks only; water, leaves and glass just shade what is right below
        boolean heights = ColumnMesh.stopsSky(old) != ColumnMesh.stopsSky(s), shade = heights || h0 != h1;
        boolean glow = l0 != l1;
        if (TurnStats.ENABLED) TurnStats.change(old, s, shade, glow);
        // a wall more or less changes the light around it, as far as there is any
        int reach = glow ? Math.max(l0, l1) : 0;
        if (BlockShapes4.fullOpaque(old) != BlockShapes4.fullOpaque(s)) {
            reach = Math.max(reach, knownLight(p));
            for (dev.tetraform.math.Direction4 d : dev.tetraform.math.Direction4.VALUES) reach = Math.max(reach, knownLight(p.relative(d)));
        }
        // the block's own column forgets its rows here (and its light sources or heights if they changed)
        ColumnMesh.of(c).invalidate(p.y() >> 4, p.y() >> 4, 0, -1, 0, -1, true, heights, glow);
        int r = 1, y0 = p.y() - 1, y1 = p.y() + 1;
        if (shade) {
            // the lit band moves with the surface
            if (heights) r = ColumnMesh.SKY_SPREAD + 1;
            y0 = Math.max(0, Math.min(p.y() - 1, Math.min(h0, h1) - 8));
            y1 = Math.max(p.y() + 1, Math.max(h0, h1) + 1);
        }
        mark(p, y0, y1, r, heights, false);
        if (reach > 0) mark(p, p.y() - reach, p.y() + reach, reach, false, true);
        epoch++; // again: whoever looked in between may have seen old rows or old light
        if (!s.isAir() && p.y() + 1 > maxY) maxY = Math.min(Column4.HEIGHT, (p.y() + 16) & ~15);
        return old;
    }

    private int knownLight(BlockPos4 p) {
        Column4 c = getColumnAt(p.x(), p.z(), p.w());
        return c == null || p.y() < 0 || p.y() >= Column4.HEIGHT ? 0 : ColumnMesh.of(c).knownLight(this, p.x(), p.y(), p.z(), p.w());
    }

    private void mark(BlockPos4 p, int y0, int y1, int r, boolean heights, boolean glow) {
        invalidate(p.x(), p.x(), Math.max(0, y0), Math.min(Column4.HEIGHT - 1, y1), p.z(), p.z(), p.w(), p.w(), r, heights, glow);
        SliceManager.markBox(p.x() - r, p.x() + r, y0, y1, p.z() - r, p.z() + r, p.w() - r, p.w() + r);
    }

    /** Sky light (0-15) at a block. */
    public int skyLight(int x, int y, int z, int w) {
        Column4 c = getColumnAt(x, z, w);
        return c == null ? 15 : ColumnMesh.skyLight(this, c, x, y, z, w);
    }

    /** Light from blocks (0-15) at a block. */
    public int blockLight(int x, int y, int z, int w) {
        Column4 c = getColumnAt(x, z, w);
        return c == null || y < 0 || y >= Column4.HEIGHT ? 0 : ColumnMesh.blockLight(this, c, x, y, z, w);
    }
}
