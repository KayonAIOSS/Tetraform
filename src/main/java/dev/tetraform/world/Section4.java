package dev.tetraform.world;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Arrays;

/**
 * A 16x16x16x16 tesseract of blocks (65,536 voxels). Storage is palette-compressed and bit-packed, the same way
 * vanilla stores 3D sections, so a typical terrain section costs 16-48 KiB.
 * <p>
 * Thread-safety: readers on mesh worker threads may race with the main thread writing; the palette+data pair is
 * swapped atomically through a single volatile reference so a reader never sees a palette/data mismatch.
 */
public final class Section4 {
    public static final int SIZE = 16;
    public static final int VOLUME = SIZE * SIZE * SIZE * SIZE;

    private static final class Storage {
        final BlockState[] palette;
        final int paletteSize;
        final int bits; // 0 = single value
        final long[] data;

        Storage(BlockState[] palette, int paletteSize, int bits, long[] data) {
            this.palette = palette;
            this.paletteSize = paletteSize;
            this.bits = bits;
            this.data = data;
        }
    }

    private volatile Storage storage;
    /** The storage is also used by a {@link #snapshot}: copy it before the next write. */
    private boolean shared;
    private int nonAir;
    private int opaque;
    private int emitters;

    public Section4() {
        this(Blocks.AIR.defaultBlockState());
    }

    public Section4(BlockState fill) {
        storage = new Storage(new BlockState[]{fill}, 1, 0, null);
        nonAir = fill.isAir() ? 0 : VOLUME;
        opaque = fill.canOcclude() ? VOLUME : 0;
        emitters = fill.getLightEmission() > 0 ? VOLUME : 0;
    }

    /** An independent copy that costs nothing until one of the two changes (they share the data until then). */
    public synchronized Section4 snapshot() {
        Section4 s = new Section4(storage);
        s.nonAir = nonAir;
        s.opaque = opaque;
        s.emitters = emitters;
        s.shared = shared = true;
        return s;
    }

    private Section4(Storage storage) {
        this.storage = storage;
    }

    public static int index(int x, int y, int z, int w) {
        return ((w & 15) << 12) | ((y & 15) << 8) | ((z & 15) << 4) | (x & 15);
    }

    public BlockState get(int x, int y, int z, int w) {
        return get(index(x, y, z, w));
    }

    public BlockState get(int idx) {
        Storage s = storage;
        if (s.bits == 0) return s.palette[0];
        int perLong = 64 / s.bits;
        long word = s.data[idx / perLong];
        int id = (int) ((word >>> ((idx % perLong) * s.bits)) & ((1L << s.bits) - 1));
        return id < s.paletteSize ? s.palette[id] : s.palette[0];
    }

    public boolean isEmpty() { return nonAir == 0; }

    /**
     * Sorts every voxel into bit rows: bit x of {@code out[c][(w << 8) | (y << 4) | z]} is set when the block's
     * class mask has bit c. Works on whole 64-bit words, and a word equal to the last one is copied, so a typical
     * 65,536-voxel section takes tens of microseconds. {@code out[c]} is left null if no block has class c.
     */
    public short[][] classify(java.util.function.ToIntFunction<BlockState> classes, int count) {
        Storage s = storage;
        short[][] out = new short[count][];
        int[] cls = new int[s.paletteSize];
        int any = 0;
        for (int i = 0; i < cls.length; i++) any |= cls[i] = classes.applyAsInt(s.palette[i]);
        for (int c = 0; c < count; c++) if ((any >> c & 1) != 0) out[c] = new short[VOLUME >> 4];
        if (any == 0) return out;
        if (s.bits == 0) {
            for (int c = 0; c < count; c++) if (out[c] != null) Arrays.fill(out[c], (short) -1);
            return out;
        }
        int bits = s.bits, perLong = 64 / bits;
        long idMask = (1L << bits) - 1;
        long[] acc = new long[count];
        long prev = 0;
        boolean have = false;
        for (int li = 0, base = 0; base < VOLUME; li++, base += perLong) {
            long word = s.data[li];
            if (!have || word != prev) {
                Arrays.fill(acc, 0);
                long wd = word;
                for (int i = 0; i < perLong; i++, wd >>>= bits) {
                    int id = (int) (wd & idMask);
                    int m = id < cls.length ? cls[id] : cls[0];
                    while (m != 0) {
                        int c = Integer.numberOfTrailingZeros(m);
                        m &= m - 1;
                        acc[c] |= 1L << i;
                    }
                }
                prev = word;
                have = true;
            }
            for (int c = 0; c < count; c++) {
                long a = acc[c];
                if (a == 0) continue;
                // perLong is 32, 16, 8 or 4 voxels, so a word never straddles a row boundary unevenly
                for (int i = 0; i < perLong; i += 16) out[c][(base + i) >> 4] |= (short) ((a >>> i & 0xFFFF) << ((base + i) & 15));
            }
        }
        return out;
    }

    /** Cheap palette check: could any block in this section match? */
    public boolean paletteAny(java.util.function.Predicate<BlockState> test) {
        Storage st = storage;
        for (int i = 0; i < st.paletteSize; i++) if (test.test(st.palette[i])) return true;
        return false;
    }
    public boolean isFullyOpaque() { return opaque == VOLUME; }
    public int emitterCount() { return emitters; }
    public boolean isUniform() { return storage.bits == 0; }

    public BlockState set(int x, int y, int z, int w, BlockState state) {
        return set(index(x, y, z, w), state);
    }

    public synchronized BlockState set(int idx, BlockState state) {
        Storage s = storage;
        BlockState old = get(idx);
        if (old == state) return old;
        if (shared) {
            storage = s = new Storage(s.palette.clone(), s.paletteSize, s.bits, s.data == null ? null : s.data.clone());
            shared = false;
        }
        int id = -1;
        for (int i = 0; i < s.paletteSize; i++) {
            if (s.palette[i] == state) { id = i; break; }
        }
        if (id < 0) {
            if (s.paletteSize >= (s.bits == 0 ? 1 : 1 << s.bits)) {
                s = grow(s);
            }
            BlockState[] pal = s.palette.length > s.paletteSize ? s.palette : Arrays.copyOf(s.palette, Math.max(4, s.palette.length * 2));
            pal[s.paletteSize] = state;
            id = s.paletteSize;
            s = new Storage(pal, s.paletteSize + 1, s.bits, s.data);
            storage = s;
        }
        int perLong = 64 / s.bits;
        int li = idx / perLong;
        int shift = (idx % perLong) * s.bits;
        long mask = ((1L << s.bits) - 1) << shift;
        s.data[li] = (s.data[li] & ~mask) | ((long) id << shift);
        if (old.isAir() != state.isAir()) nonAir += state.isAir() ? -1 : 1;
        if (old.canOcclude() != state.canOcclude()) opaque += state.canOcclude() ? 1 : -1;
        if ((old.getLightEmission() > 0) != (state.getLightEmission() > 0)) emitters += state.getLightEmission() > 0 ? 1 : -1;
        return old;
    }

    private Storage grow(Storage s) {
        int newBits = s.bits == 0 ? 2 : s.bits * 2 > 16 ? 16 : (s.bits < 4 ? 4 : s.bits * 2);
        if (newBits <= s.bits) newBits = s.bits + 1;
        int perLong = 64 / newBits;
        long[] data = new long[(VOLUME + perLong - 1) / perLong];
        if (s.bits != 0) {
            int oldPer = 64 / s.bits;
            long oldMask = (1L << s.bits) - 1;
            for (int i = 0; i < VOLUME; i++) {
                long id = (s.data[i / oldPer] >>> ((i % oldPer) * s.bits)) & oldMask;
                data[i / perLong] |= id << ((i % perLong) * newBits);
            }
        }
        Storage ns = new Storage(s.palette, s.paletteSize, newBits, data);
        storage = ns;
        return ns;
    }

    /** Fills a whole section quickly (used by worldgen). */
    public void fillUniform(BlockState state) {
        storage = new Storage(new BlockState[]{state}, 1, 0, null);
        shared = false;
        nonAir = state.isAir() ? 0 : VOLUME;
        opaque = state.canOcclude() ? VOLUME : 0;
        emitters = state.getLightEmission() > 0 ? VOLUME : 0;
    }

    /** Packs 65,536 palette ids (id 0 is air) starting at {@code off}; null if they are all air. */
    static Section4 pack(byte[] ids, int off, BlockState[] states, int n) {
        int[] count = new int[n];
        for (int i = 0; i < VOLUME; i++) count[ids[off + i]]++;
        if (count[0] == VOLUME) return null;
        int used = 0;
        long[] local = new long[n];
        BlockState[] pal = new BlockState[Math.max(4, n + 2)];
        // air first, so it keeps the all-zero bit pattern
        for (int i = 0; i < n; i++) if (count[i] > 0 || i == 0) {
            local[i] = used;
            pal[used++] = states[i];
        }
        int bits = used <= 4 ? 2 : used <= 16 ? 4 : 8, per = 64 / bits;
        long[] data = new long[VOLUME / per];
        for (int li = 0, p = off; li < data.length; li++) {
            long word = 0;
            for (int s = 0; s < 64; s += bits) word |= local[ids[p++]] << s;
            data[li] = word;
        }
        Section4 sec = new Section4(new Storage(pal, used, bits, data));
        for (int i = 0; i < n; i++) if (count[i] > 0) {
            if (!states[i].isAir()) sec.nonAir += count[i];
            if (states[i].canOcclude()) sec.opaque += count[i];
            if (states[i].getLightEmission() > 0) sec.emitters += count[i];
        }
        return sec;
    }

    // ---- serialization: palette as global state ids, then packed data ----

    /** {@code named}: for a file, with block names, which outlive changes to the list of blocks. Else with state numbers. */
    public void write(java.io.DataOutput out, boolean named) throws java.io.IOException {
        Storage s = storage;
        out.writeShort(s.paletteSize);
        for (int i = 0; i < s.paletteSize; i++) {
            if (named) out.writeUTF(States4.name(s.palette[i]));
            else out.writeInt(Block.getId(s.palette[i]));
        }
        out.writeByte(s.bits);
        if (s.bits != 0) {
            out.writeInt(s.data.length);
            for (long l : s.data) out.writeLong(l);
        }
    }

    /** {@code format}: 0 for files from before 0.3.12 (state numbers of that time), 1 names, 2 today's state numbers. */
    public static Section4 read(java.io.DataInput in, int format) throws java.io.IOException {
        int n = in.readShort();
        BlockState[] pal = new BlockState[Math.max(1, n)];
        for (int i = 0; i < n; i++) {
            pal[i] = format == 1 ? States4.byName(in.readUTF()) : format == 0 ? States4.old(in.readInt()) : Block.stateById(in.readInt());
        }
        int bits = in.readByte();
        Section4 sec = new Section4(pal[0]);
        if (bits != 0) {
            int len = in.readInt();
            long[] data = new long[len];
            for (int i = 0; i < len; i++) data[i] = in.readLong();
            sec.storage = new Storage(pal, n, bits, data);
            sec.recount();
        }
        return sec;
    }

    public void recount() {
        int na = 0, op = 0, em = 0;
        Storage s = storage;
        // count per palette entry, then multiply
        int[] counts = new int[s.paletteSize];
        if (s.bits == 0) {
            counts[0] = VOLUME;
        } else {
            int per = 64 / s.bits;
            long mask = (1L << s.bits) - 1;
            // runs of equal words (solid rock, open air) are counted once
            for (int li = 0, n = s.data.length; li < n; ) {
                long word = s.data[li], wd = word;
                int from = li++;
                while (li < n && s.data[li] == word) li++;
                for (int i = 0; i < per; i++, wd >>>= s.bits) {
                    int id = (int) (wd & mask);
                    if (id < counts.length) counts[id] += li - from;
                }
            }
        }
        for (int i = 0; i < s.paletteSize; i++) {
            BlockState st = s.palette[i];
            if (!st.isAir()) na += counts[i];
            if (st.canOcclude()) op += counts[i];
            if (st.getLightEmission() > 0) em += counts[i];
        }
        nonAir = na;
        opaque = op;
        emitters = em;
    }
}
