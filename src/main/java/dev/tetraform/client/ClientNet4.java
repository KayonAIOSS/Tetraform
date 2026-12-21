package dev.tetraform.client;

import dev.tetraform.math.BlockPos4;
import dev.tetraform.math.SliceFrame;
import dev.tetraform.math.Vec4;
import dev.tetraform.net.Net4;
import dev.tetraform.world.Column4;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.block.Block;
import net.neoforged.neoforge.client.network.event.RegisterClientPayloadHandlersEvent;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ClientNet4 {
    private ClientNet4() {}

    /** Columns are inflated off-thread and installed on the main thread. */
    private static final ExecutorService DECODER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Tetraform-Column-Decoder");
        t.setDaemon(true);
        return t;
    });
    private static final ConcurrentLinkedQueue<Column4> DECODED = new ConcurrentLinkedQueue<>();
    private static volatile int generation;

    public static void register(RegisterClientPayloadHandlersEvent e) {
        e.register(Net4.ColumnS2C.TYPE, (p, ctx) -> {
            if (p.local()) {
                if (p.column() != null) DECODED.add(p.column());
                return;
            }
            int gen = generation;
            byte[] data = p.data();
            DECODER.execute(() -> {
                Column4 c = Column4.fromBytes(data);
                if (gen == generation) DECODED.add(c);
            });
        });
        e.register(Net4.UnloadColumnsS2C.TYPE, (p, ctx) -> {
            for (long k : p.keys()) {
                ClientState4.LEVEL.remove(k);
            }
        });
        e.register(Net4.BlockUpdatesS2C.TYPE, (p, ctx) -> {
            long[] pos = p.positions();
            int[] st = p.states();
            for (int i = 0; i < pos.length; i++) {
                BlockPos4 b = BlockPos4.of(pos[i]);
                Space4.serverBlock(b, Block.stateById(st[i]));
            }
        });
        e.register(Net4.Teleport4S2C.TYPE, (p, ctx) -> {
            if (p.reset()) {
                generation++;
                DECODED.clear();
                ClientState4.reset();
            }
            ClientState4.teleportSeq = p.seq();
            ClientState4.pos = new Vec4(p.x(), p.y(), p.z(), p.w());
            SliceFrame f = new SliceFrame(p.frame());
            f.orthonormalize();
            ClientState4.setZW(f.zwAngle());
            ClientState4.hasPos = true;
            SliceManager.forceRemesh();
            Movement4.forceSend();
            var player = Minecraft.getInstance().player;
            if (player != null) {
                player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
                Movement4.stop();
                Movement4.mirror(player);
            }
        });
        e.register(Net4.OpenCommandBlock4S2C.TYPE, (p, ctx) -> CommandBlockScreen4.open(p));
        e.register(Net4.Ack4S2C.TYPE, (p, ctx) -> Space4.settle(p.seq()));
        e.register(Net4.Piston4S2C.TYPE, (p, ctx) -> MovingBlocks4.start(p));
        e.register(Net4.Fx4S2C.TYPE, (p, ctx) -> Space4.effect(p));
        e.register(Net4.Impulse4S2C.TYPE, (p, ctx) -> Movement4.addImpulse(new Vec4(p.x(), p.y(), p.z(), p.w())));
    }

    /** Installs decoded columns; bounded per tick to avoid hitches. */
    public static void drain() {
        long deadline = System.nanoTime() + 3_000_000L;
        Column4 c;
        while ((c = DECODED.poll()) != null) {
            ClientState4.LEVEL.put(c);
            if (System.nanoTime() > deadline) break;
        }
    }

    public static void clearPending() {
        generation++;
        DECODED.clear();
    }
}
