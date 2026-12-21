package dev.tetraform.world;

import net.minecraft.world.level.block.state.BlockState;

import java.util.Arrays;

/**
 * A whole 16 x 256 x 16 x 16 column as plain bytes, for terrain generation. Filling a {@link Section4} voxel by voxel
 * searches its palette and repacks its bits every time; here a write is one store, and the sections are packed once
 * at the end.
 */
final class GenBuffer4 {
    private static final ThreadLocal<GenBuffer4> LOCAL = ThreadLocal.withInitial(GenBuffer4::new);

    /** Same layout as {@link Section4#index} with the section number above it; 0 is air. */
    final byte[] ids = new byte[Column4.HEIGHT << 12];
    private BlockState[] palette;
    private int size, top;

    /** This thread's buffer, empty, for the given states (index 0 must be air). */
    static GenBuffer4 take(BlockState... palette) {
        GenBuffer4 b = LOCAL.get();
        b.palette = palette;
        b.size = palette.length;
        b.top = -1;
        return b;
    }

    static int index(int lx, int y, int lz, int lw) {
        return (y >> 4) << 16 | lw << 12 | (y & 15) << 8 | lz << 4 | lx;
    }

    void set(int lx, int y, int lz, int lw, int id) {
        if (y > top) top = y;
        ids[index(lx, y, lz, lw)] = (byte) id;
    }

    int get(int lx, int y, int lz, int lw) {
        return ids[index(lx, y, lz, lw)];
    }

    /** Fills section sy with one state. */
    void fill(int sy, int id) {
        top = Math.max(top, sy * 16 + 15);
        Arrays.fill(ids, sy << 16, (sy + 1) << 16, (byte) id);
    }

    /** Packs everything into the column's sections and empties the buffer. */
    void flush(Column4 col) {
        for (int sy = 0; sy <= top >> 4; sy++) {
            Section4 s = Section4.pack(ids, sy << 16, palette, size);
            if (s != null) col.setSection(sy, s);
            Arrays.fill(ids, sy << 16, (sy + 1) << 16, (byte) 0);
        }
        top = -1;
    }
}
