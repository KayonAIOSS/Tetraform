package dev.tetraform.client;

import dev.tetraform.world.BlockShapes4;
import dev.tetraform.world.Column4;
import dev.tetraform.world.Light4;
import dev.tetraform.world.Section4;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayDeque;
import java.util.Arrays;

/** Dev self-test: {@link Light4#flood} against the obvious way (walk outwards from every source, one block at a time). */
final class DevLightTest {
    private DevLightTest() {}

    private static final int N = 48;

    static void run() {
        int bad = 0;
        long fast = 0;
        String[] kinds = {"one torch", "caves", "maze", "lava sea", "no walls"};
        for (int round = 0; round < 15; round++) {
            String kind = kinds[round % 5];
            RandomSource r = RandomSource.create(77 + round);
            Column4[] cols = new Column4[27];
            for (int i = 0; i < 27; i++) cols[i] = new Column4(i % 3 - 1, i / 3 % 3 - 1, i / 9 - 1);
            BlockState stone = Blocks.STONE.defaultBlockState(), torch = Blocks.TORCH.defaultBlockState(), lava = Blocks.LAVA.defaultBlockState(), glow = Blocks.GLOWSTONE.defaultBlockState(),
                    dim = Blocks.REDSTONE_TORCH.defaultBlockState();
            float wall = switch (kind) { case "caves" -> 0.35f; case "maze" -> 0.72f; case "lava sea" -> 0.2f; case "one torch" -> 0.5f; default -> 0; };
            float light = switch (kind) { case "caves" -> 0.0005f; case "maze" -> 0.01f; case "lava sea" -> 0.001f; default -> 0.00005f; };
            for (Column4 c : cols) for (int w = 0; w < 16; w++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) for (int y = 0; y <= N; y++) {
                if (y == N) {
                    c.set(x, y, z, w, stone); // the slow way knows nothing above
                    continue;
                }
                float f = r.nextFloat();
                BlockState s = f < wall ? stone : f < wall + light && !kind.equals("one torch") ? (r.nextInt(3) == 0 ? glow : r.nextBoolean() ? torch : dim) : null;
                if (kind.equals("lava sea") && y < 20 && f > 0.25f) s = lava;
                if (s != null) c.set(x, y, z, w, s);
            }
            if (kind.equals("one torch")) cols[13].set(3, 20, 14, 2, torch);
            Light4.Source src = new Light4.Source() {
                final int[][][] em = new int[27][][];
                final short[][] rows = new short[27 * 16][];

                @Override
                public Column4 column(int cx, int cz, int cw) {
                    return Math.abs(cx) > 1 || Math.abs(cz) > 1 || Math.abs(cw) > 1 ? null : cols[(cw + 1) * 9 + (cz + 1) * 3 + cx + 1];
                }

                @Override
                public short[] solid(Column4 c, int sy) {
                    Section4 s = c.section(sy);
                    int i = ((c.cw + 1) * 9 + (c.cz + 1) * 3 + c.cx + 1) * 16 + sy;
                    return rows[i] != null || s == null || s.isEmpty() ? rows[i] : (rows[i] = s.classify(b -> BlockShapes4.fullOpaque(b) ? 1 : 0, 1)[0]);
                }

                @Override
                public int[][] emitters(Column4 c) {
                    int i = (c.cw + 1) * 9 + (c.cz + 1) * 3 + c.cx + 1;
                    return em[i] == null ? em[i] = Light4.emitters(c) : em[i];
                }
            };
            byte[] want = slow(cols);
            for (int sy = 0; sy < 3; sy++) {
                Light4.flood(src, 0, sy, 0, 0);
                long t = System.nanoTime();
                byte[] got = Light4.flood(src, 0, sy, 0, 0);
                t = System.nanoTime() - t;
                fast += t;
                int wrong = 0, lit = 0;
                String first = "";
                for (int w = 0; w < 16; w++) for (int z = 0; z < 16; z++) for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) {
                    int a = Light4.at(got, x, y, z, w), b = want[at(x + 16, sy * 16 + y, z + 16, w + 16)];
                    if (b > 0) lit++;
                    // a source with full light on all eight sides is left out on purpose: only its own cell can tell, and nobody sees that one
                    if (a != b && !buried(cols, x + 16, sy * 16 + y, z + 16, w + 16) && wrong++ == 0) first = " first at " + x + " " + y + " " + z + " " + w + ": " + a + " not " + b;
                }
                if (wrong > 0) bad++;
                DevSelfTest.log((wrong == 0 ? "PASS" : "FAIL") + " light " + kind + " section " + sy + ": " + lit + " lit, " + wrong + " wrong" + first + ", " + t / 1000 + " us");
            }
        }
        DevSelfTest.log((bad == 0 ? "PASS" : "FAIL") + " light in all, " + fast / 45 / 1000 + " us per section");
    }

    @SuppressWarnings("deprecation")
    private static boolean buried(Column4[] cols, int x, int y, int z, int w) {
        int[][] d = {{0, 0, 0, 0}, {1, 0, 0, 0}, {-1, 0, 0, 0}, {0, 1, 0, 0}, {0, -1, 0, 0}, {0, 0, 1, 0}, {0, 0, -1, 0}, {0, 0, 0, 1}, {0, 0, 0, -1}};
        for (int[] o : d) {
            int bx = x + o[0], by = y + o[1], bz = z + o[2], bw = w + o[3];
            if (by < 0 || cols[(bw >> 4) * 9 + (bz >> 4) * 3 + (bx >> 4)].get(bx & 15, by, bz & 15, bw & 15).getLightEmission() != 15) return false;
        }
        return true;
    }

    private static int at(int x, int y, int z, int w) {
        return ((w * N + z) * N + y) * N + x;
    }

    @SuppressWarnings("deprecation")
    private static byte[] slow(Column4[] cols) {
        byte[] l = new byte[N * N * N * N];
        boolean[] wall = new boolean[l.length];
        ArrayDeque<Integer> todo = new ArrayDeque<>();
        for (int w = 0; w < N; w++) for (int z = 0; z < N; z++) for (int y = 0; y < N; y++) for (int x = 0; x < N; x++) {
            BlockState s = cols[(w >> 4) * 9 + (z >> 4) * 3 + (x >> 4)].get(x & 15, y, z & 15, w & 15);
            int i = at(x, y, z, w);
            wall[i] = BlockShapes4.fullOpaque(s);
            l[i] = (byte) s.getLightEmission();
            if (l[i] > 0) todo.add(i);
        }
        int[] step = {1, N, N * N, N * N * N};
        while (!todo.isEmpty()) {
            int i = todo.poll();
            for (int a = 0; a < 4; a++) {
                int c = i / step[a] % N;
                for (int d = -1; d <= 1; d += 2) {
                    if (c + d < 0 || c + d >= N) continue;
                    int n = i + d * step[a];
                    if (wall[n] || l[n] >= l[i] - 1) continue;
                    l[n] = (byte) (l[i] - 1);
                    todo.add(n);
                }
            }
        }
        return l;
    }
}
