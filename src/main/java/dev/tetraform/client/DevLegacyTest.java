package dev.tetraform.client;

import dev.tetraform.world.Column4;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Dev self-test: do columns saved by an older version still hold the same blocks? "legacy-write" notes them, "legacy-read" compares. */
final class DevLegacyTest {
    private DevLegacyTest() {}

    private static String name(BlockState s) {
        return BlockStateParser.serialize(s).replaceAll("along_w=\\d,?", "").replace(",]", "]").replace("[]", "");
    }

    static void run(boolean write) throws Exception {
        Path ref = Path.of("legacy-ref"), saves = Path.of("saves", "Test_0R", "tetraform4d");
        if (write) {
            Files.createDirectories(ref.resolve("columns"));
            List<String> ids = new ArrayList<>();
            for (int i = 0; i < Block.BLOCK_STATE_REGISTRY.size(); i++) ids.add(name(Block.stateById(i)));
            Files.write(ref.resolve("ids.txt"), ids);
            List<Path> files;
            try (var st = Files.walk(saves)) {
                files = st.filter(p -> p.getFileName().toString().startsWith("c.") && !p.toString().endsWith(".be") && !p.toString().endsWith(".tmp")).sorted().toList();
            }
            List<String> sums = new ArrayList<>();
            for (int i = 0; i < files.size(); i += Math.max(1, files.size() / 300)) {
                Path to = ref.resolve("columns").resolve(String.valueOf(i));
                Files.copy(files.get(i), to, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                sums.add(i + " " + sum(to));
            }
            Files.write(ref.resolve("sums.txt"), sums);
            DevSelfTest.log("LEGACY wrote " + ids.size() + " ids, " + sums.size() + " of " + files.size() + " columns");
            return;
        }
        List<String> now = new ArrayList<>(), then = Files.readAllLines(ref.resolve("ids.txt"));
        for (BlockState st : Block.BLOCK_STATE_REGISTRY) if (!dev.tetraform.world.AlongW.is(st)) now.add(name(st));
        int first = 0;
        while (first < Math.min(now.size(), then.size()) && now.get(first).equals(then.get(first))) first++;
        DevSelfTest.log("LEGACY " + (now.equals(then) ? "PASS" : "FAIL at " + first) + " ids " + now.size() + " of " + then.size() + ", today " + Block.BLOCK_STATE_REGISTRY.size());
        int bad = 0, n = 0;
        for (String l : Files.readAllLines(ref.resolve("sums.txt"))) {
            String[] a = l.split(" ");
            n++;
            Path at = ref.resolve("columns").resolve(a[0]);
            Column4 c = Column4.fromBytes(Files.readAllBytes(at));
            for (boolean file : new boolean[]{true, false}) {
                if (sum(Column4.fromBytes(c.toBytes(file))) != Long.parseLong(a[1])) DevSelfTest.log("LEGACY FAIL round trip " + a[0] + (file ? " file" : " packet"));
            }
            if (sum(ref.resolve("columns").resolve(a[0])) != Long.parseLong(a[1]) && bad++ < 5) DevSelfTest.log("LEGACY FAIL column " + a[0]);
        }
        DevSelfTest.log("LEGACY " + (bad == 0 ? "PASS" : "FAIL") + " columns " + (n - bad) + "/" + n);
    }

    private static long sum(Path p) throws Exception {
        return sum(Column4.fromBytes(Files.readAllBytes(p)));
    }

    private static long sum(Column4 c) {
        java.util.Map<BlockState, Integer> h = new java.util.IdentityHashMap<>();
        long s = 1469598103934665603L;
        for (int y = 0; y < Column4.HEIGHT; y++) for (int i = 0; i < 4096; i++) {
            s = (s ^ h.computeIfAbsent(c.get(i & 15, y, i >> 4 & 15, i >> 8), st -> name(st).hashCode())) * 1099511628211L;
        }
        return s;
    }
}
