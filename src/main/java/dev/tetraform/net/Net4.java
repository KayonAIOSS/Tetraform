package dev.tetraform.net;

import dev.tetraform.Tetraform;
import dev.tetraform.world.ServerWorld4;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * All Tetraform packets. Client-bound handlers are registered from the client-only side
 * ({@code dev.tetraform.client.ClientNet4}) so that no client class is touched on a dedicated server.
 */
public final class Net4 {
    private Net4() {}

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> typeOf(String name) {
        return new CustomPacketPayload.Type<>(Tetraform.id(name));
    }

    // ---------------------------------------------------------------- client-bound

    /**
     * One 16x256x16x16 column. Over a network it is deflated, on the network thread. In singleplayer ({@code local})
     * only a ticket is written, and the client picks the column itself up with it: it is a snapshot that shares its
     * data with the server until one side edits it.
     */
    public record ColumnS2C(dev.tetraform.world.Column4 column, byte[] data, boolean local) implements CustomPacketPayload {
        public static final Type<ColumnS2C> TYPE = typeOf("column");
        public static final StreamCodec<RegistryFriendlyByteBuf, ColumnS2C> CODEC = StreamCodec.of(
                (buf, v) -> {
                    if (v.local) {
                        int ticket = ColumnS2C.NEXT.incrementAndGet();
                        ColumnS2C.HANDOVER.put(ticket, v.column);
                        buf.writeVarInt(0);
                        buf.writeInt(ticket);
                    } else {
                        byte[] d = v.column.toBytes(false);
                        buf.writeVarInt(d.length);
                        buf.writeBytes(d);
                    }
                },
                buf -> {
                    int n = buf.readVarInt();
                    if (n == 0) return new ColumnS2C(ColumnS2C.HANDOVER.remove(buf.readInt()), null, true);
                    if (n < 0 || n > 1 << 22) throw new io.netty.handler.codec.DecoderException("column of " + n + " bytes");
                    byte[] d = new byte[n];
                    buf.readBytes(d);
                    return new ColumnS2C(null, d, false);
                });
        private static final java.util.concurrent.atomic.AtomicInteger NEXT = new java.util.concurrent.atomic.AtomicInteger();
        private static final java.util.concurrent.ConcurrentHashMap<Integer, dev.tetraform.world.Column4> HANDOVER = new java.util.concurrent.ConcurrentHashMap<>();

        /** Drops columns nobody picked up (the world was closed). */
        public static void clearHandover() {
            HANDOVER.clear();
        }

        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record UnloadColumnsS2C(long[] keys) implements CustomPacketPayload {
        public static final Type<UnloadColumnsS2C> TYPE = typeOf("unload_columns");
        public static final StreamCodec<RegistryFriendlyByteBuf, UnloadColumnsS2C> CODEC = StreamCodec.of(
                (buf, v) -> writeLongs(buf, v.keys), buf -> new UnloadColumnsS2C(readLongs(buf)));
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /** Batched block changes: packed BlockPos4 longs plus global block state ids. */
    public record BlockUpdatesS2C(long[] positions, int[] states) implements CustomPacketPayload {
        public static final Type<BlockUpdatesS2C> TYPE = typeOf("block_updates");
        public static final StreamCodec<RegistryFriendlyByteBuf, BlockUpdatesS2C> CODEC = StreamCodec.of(
                (buf, v) -> {
                    writeLongs(buf, v.positions);
                    for (int s : v.states) buf.writeVarInt(s);
                },
                buf -> {
                    long[] p = readLongs(buf);
                    int[] s = new int[p.length];
                    for (int i = 0; i < s.length; i++) s[i] = buf.readVarInt();
                    return new BlockUpdatesS2C(p, s);
                });
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /** Authoritative 4D position (and optionally frame) from the server: teleports, respawn, entering. */
    public record Teleport4S2C(double x, double y, double z, double w, double[] frame, boolean reset, int seq) implements CustomPacketPayload {
        public static final Type<Teleport4S2C> TYPE = typeOf("teleport4");
        public static final StreamCodec<RegistryFriendlyByteBuf, Teleport4S2C> CODEC = StreamCodec.of(
                (buf, v) -> {
                    buf.writeDouble(v.x); buf.writeDouble(v.y); buf.writeDouble(v.z); buf.writeDouble(v.w);
                    for (int i = 0; i < 9; i++) buf.writeDouble(v.frame[i]);
                    buf.writeBoolean(v.reset);
                    buf.writeVarInt(v.seq);
                },
                buf -> {
                    double x = buf.readDouble(), y = buf.readDouble(), z = buf.readDouble(), w = buf.readDouble();
                    double[] f = new double[9];
                    for (int i = 0; i < 9; i++) f[i] = buf.readDouble();
                    boolean reset = buf.readBoolean();
                    return new Teleport4S2C(x, y, z, w, f, reset, buf.readVarInt());
                });
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /** A 4D velocity impulse (knockback, explosions) applied by the client-side physics. */
    public record Impulse4S2C(double x, double y, double z, double w) implements CustomPacketPayload {
        public static final Type<Impulse4S2C> TYPE = typeOf("impulse4");
        public static final StreamCodec<RegistryFriendlyByteBuf, Impulse4S2C> CODEC = StreamCodec.of(
                (buf, v) -> { buf.writeDouble(v.x); buf.writeDouble(v.y); buf.writeDouble(v.z); buf.writeDouble(v.w); },
                buf -> new Impulse4S2C(buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble()));
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /** Opens the vanilla command block screen for a 4D command block. */
    public record OpenCommandBlock4S2C(long pos, int state, String command, boolean trackOutput, String lastOutput, boolean auto) implements CustomPacketPayload {
        public static final Type<OpenCommandBlock4S2C> TYPE = typeOf("open_command_block");
        public static final StreamCodec<RegistryFriendlyByteBuf, OpenCommandBlock4S2C> CODEC = StreamCodec.of(
                (buf, v) -> {
                    buf.writeLong(v.pos); buf.writeVarInt(v.state); buf.writeUtf(v.command, 32767);
                    buf.writeBoolean(v.trackOutput); buf.writeUtf(v.lastOutput, 32767); buf.writeBoolean(v.auto);
                },
                buf -> new OpenCommandBlock4S2C(buf.readLong(), buf.readVarInt(), buf.readUtf(32767), buf.readBoolean(), buf.readUtf(32767), buf.readBoolean()));
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /** Every block change the client predicted up to this action is settled: show what the server has. */
    public record Ack4S2C(int seq) implements CustomPacketPayload {
        public static final Type<Ack4S2C> TYPE = typeOf("ack4");
        public static final StreamCodec<RegistryFriendlyByteBuf, Ack4S2C> CODEC = StreamCodec.of(
                (buf, v) -> buf.writeVarInt(v.seq), buf -> new Ack4S2C(buf.readVarInt()));
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /**
     * A vanilla sound, particle, level event, explosion, block event or crack packet, together with the slice its
     * coordinates are in: at W {@code w}, or ({@code sideways} not NaN) with vanilla z standing for W at that z.
     */
    public record Fx4S2C(double w, double sideways, net.minecraft.network.protocol.Packet<?> packet) implements CustomPacketPayload {
        public static final Type<Fx4S2C> TYPE = typeOf("fx4");

        private record Kind(Class<?> of, StreamCodec<? super RegistryFriendlyByteBuf, ? extends net.minecraft.network.protocol.Packet<?>> codec) {}

        private static final java.util.List<Kind> KINDS = java.util.List.of(
                new Kind(net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket.class, net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket.STREAM_CODEC),
                new Kind(net.minecraft.network.protocol.game.ClientboundLevelEventPacket.class, net.minecraft.network.protocol.game.ClientboundLevelEventPacket.STREAM_CODEC),
                new Kind(net.minecraft.network.protocol.game.ClientboundSoundPacket.class, net.minecraft.network.protocol.game.ClientboundSoundPacket.STREAM_CODEC),
                new Kind(net.minecraft.network.protocol.game.ClientboundExplodePacket.class, net.minecraft.network.protocol.game.ClientboundExplodePacket.STREAM_CODEC),
                new Kind(net.minecraft.network.protocol.game.ClientboundBlockEventPacket.class, net.minecraft.network.protocol.game.ClientboundBlockEventPacket.STREAM_CODEC),
                new Kind(net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket.class, net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket.STREAM_CODEC));

        private static int kind(Object packet) {
            for (int i = 0; i < KINDS.size(); i++) if (KINDS.get(i).of == packet.getClass()) return i;
            return -1;
        }

        public static boolean wraps(Object packet) {
            return kind(packet) >= 0;
        }

        @SuppressWarnings("unchecked")
        public static final StreamCodec<RegistryFriendlyByteBuf, Fx4S2C> CODEC = StreamCodec.of(
                (buf, v) -> {
                    int k = kind(v.packet);
                    buf.writeDouble(v.w);
                    buf.writeDouble(v.sideways);
                    buf.writeByte(k);
                    ((StreamCodec<RegistryFriendlyByteBuf, Object>) (StreamCodec<?, ?>) KINDS.get(k).codec).encode(buf, v.packet);
                },
                buf -> {
                    double w = buf.readDouble(), z = buf.readDouble();
                    return new Fx4S2C(w, z, KINDS.get(buf.readByte()).codec.decode(buf));
                });
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /** A block starts to move on a piston: the client shows it moving and pushes its own player. */
    public record Piston4S2C(long pos, int state, int facing, boolean extending, boolean source) implements CustomPacketPayload {
        public static final Type<Piston4S2C> TYPE = typeOf("piston4");
        public static final StreamCodec<RegistryFriendlyByteBuf, Piston4S2C> CODEC = StreamCodec.of(
                (buf, v) -> {
                    buf.writeLong(v.pos); buf.writeVarInt(v.state); buf.writeByte(v.facing | (v.extending ? 8 : 0) | (v.source ? 16 : 0));
                },
                buf -> {
                    long p = buf.readLong();
                    int s = buf.readVarInt(), b = buf.readByte();
                    return new Piston4S2C(p, s, b & 7, (b & 8) != 0, (b & 16) != 0);
                });
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    // ---------------------------------------------------------------- server-bound

    public record SetCommandBlock4C2S(long pos, String command, int mode, boolean trackOutput, boolean conditional, boolean auto) implements CustomPacketPayload {
        public static final Type<SetCommandBlock4C2S> TYPE = typeOf("set_command_block");
        public static final StreamCodec<RegistryFriendlyByteBuf, SetCommandBlock4C2S> CODEC = StreamCodec.of(
                (buf, v) -> {
                    buf.writeLong(v.pos); buf.writeUtf(v.command, 32767); buf.writeVarInt(v.mode);
                    buf.writeBoolean(v.trackOutput); buf.writeBoolean(v.conditional); buf.writeBoolean(v.auto);
                },
                buf -> new SetCommandBlock4C2S(buf.readLong(), buf.readUtf(32767), buf.readVarInt(), buf.readBoolean(), buf.readBoolean(), buf.readBoolean()));
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record Move4C2S(double x, double y, double z, double w, double[] frame, boolean onGround, int teleportSeq) implements CustomPacketPayload {
        public static final Type<Move4C2S> TYPE = typeOf("move4");
        public static final StreamCodec<RegistryFriendlyByteBuf, Move4C2S> CODEC = StreamCodec.of(
                (buf, v) -> {
                    buf.writeDouble(v.x); buf.writeDouble(v.y); buf.writeDouble(v.z); buf.writeDouble(v.w);
                    for (int i = 0; i < 9; i++) buf.writeDouble(v.frame[i]);
                    buf.writeBoolean(v.onGround);
                    buf.writeVarInt(v.teleportSeq);
                },
                buf -> {
                    double x = buf.readDouble(), y = buf.readDouble(), z = buf.readDouble(), w = buf.readDouble();
                    double[] f = new double[9];
                    for (int i = 0; i < 9; i++) f[i] = buf.readDouble();
                    boolean onGround = buf.readBoolean();
                    return new Move4C2S(x, y, z, w, f, onGround, buf.readVarInt());
                });
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /**
     * The 4D block under the client's crosshair and the vanilla (render-space) cell it is shown at. Lets the server
     * answer mods that ask about "the block at this position" from the client's view (Jade's server data).
     */
    public record Look4C2S(boolean has, int rx, int ry, int rz, int x, int y, int z, int w) implements CustomPacketPayload {
        public static final Type<Look4C2S> TYPE = typeOf("look4");
        public static final StreamCodec<RegistryFriendlyByteBuf, Look4C2S> CODEC = StreamCodec.of(
                (buf, v) -> {
                    buf.writeBoolean(v.has);
                    buf.writeVarInt(v.rx); buf.writeVarInt(v.ry); buf.writeVarInt(v.rz);
                    buf.writeVarInt(v.x); buf.writeVarInt(v.y); buf.writeVarInt(v.z); buf.writeVarInt(v.w);
                },
                buf -> new Look4C2S(buf.readBoolean(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(),
                        buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt()));
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /** Sent just before each vanilla packet that names a block: which 4D block the player means (see {@code Actions4}). */
    public record Aim4C2S(dev.tetraform.world.Aim4 aim) implements CustomPacketPayload {
        public static final Type<Aim4C2S> TYPE = typeOf("aim4");
        public static final StreamCodec<RegistryFriendlyByteBuf, Aim4C2S> CODEC = StreamCodec.of(
                (buf, v) -> v.aim.write(buf), buf -> new Aim4C2S(dev.tetraform.world.Aim4.read(buf)));
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    // ---------------------------------------------------------------- helpers

    static void writeLongs(ByteBuf buf, long[] a) {
        net.minecraft.network.VarInt.write(buf, a.length);
        for (long l : a) buf.writeLong(l);
    }

    static long[] readLongs(ByteBuf buf) {
        int n = net.minecraft.network.VarInt.read(buf);
        if (n > (1 << 20)) throw new IllegalArgumentException("too many entries: " + n);
        long[] a = new long[n];
        for (int i = 0; i < n; i++) a[i] = buf.readLong();
        return a;
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar r = event.registrar("1");
        r.playToClient(ColumnS2C.TYPE, ColumnS2C.CODEC);
        r.playToClient(UnloadColumnsS2C.TYPE, UnloadColumnsS2C.CODEC);
        r.playToClient(BlockUpdatesS2C.TYPE, BlockUpdatesS2C.CODEC);
        r.playToClient(Teleport4S2C.TYPE, Teleport4S2C.CODEC);
        r.playToClient(Impulse4S2C.TYPE, Impulse4S2C.CODEC);
        r.playToClient(OpenCommandBlock4S2C.TYPE, OpenCommandBlock4S2C.CODEC);
        r.playToClient(Ack4S2C.TYPE, Ack4S2C.CODEC);
        r.playToClient(Fx4S2C.TYPE, Fx4S2C.CODEC);
        r.playToClient(Piston4S2C.TYPE, Piston4S2C.CODEC);
        r.playToServer(SetCommandBlock4C2S.TYPE, SetCommandBlock4C2S.CODEC, (p, ctx) -> {
            if (ctx.player() instanceof ServerPlayer sp) ServerWorld4.handleSetCommandBlock(sp, p);
        });
        r.playToServer(Move4C2S.TYPE, Move4C2S.CODEC, (p, ctx) -> {
            if (ctx.player() instanceof ServerPlayer sp) ServerWorld4.handleMove(sp, p);
        });
        r.playToServer(Look4C2S.TYPE, Look4C2S.CODEC, (p, ctx) -> {
            if (ctx.player() instanceof ServerPlayer sp) {
                var st = ServerWorld4.state(sp);
                st.lookRender = p.has() ? new net.minecraft.core.BlockPos(p.rx(), p.ry(), p.rz()) : null;
                st.look4 = p.has() ? new dev.tetraform.math.BlockPos4(p.x(), p.y(), p.z(), p.w()) : null;
            }
        });
        r.playToServer(Aim4C2S.TYPE, Aim4C2S.CODEC, (p, ctx) -> {
            if (ctx.player() instanceof ServerPlayer sp) dev.tetraform.world.Actions4.aim(sp, p.aim());
        });
    }
}
