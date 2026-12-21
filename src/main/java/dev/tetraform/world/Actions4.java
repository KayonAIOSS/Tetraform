package dev.tetraform.world;

import dev.tetraform.PlayerState4;
import dev.tetraform.Tetraform;
import dev.tetraform.math.BlockPos4;
import dev.tetraform.net.Net4;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ArmorStandItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.FireChargeItem;
import net.minecraft.world.item.FlintAndSteelItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.CandleCakeBlock;
import net.minecraft.world.level.block.CommandBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Players' hands on the server. Breaking, using and placing run vanilla's own code (progress, tools, drops, events,
 * menus, sounds); this only translates the cell a client's packet names into the 4D block the player pointed at, and
 * runs the rest in that block's slice. The client sends an {@link Aim4} just ahead of each such packet.
 */
public final class Actions4 {
    private Actions4() {}

    private static final int REMEMBER = 24;
    private static final ThreadLocal<Aim4> USING = new ThreadLocal<>();

    public static void aim(ServerPlayer p, Aim4 a) {
        var aims = ServerWorld4.state(p).aims;
        aims.remove(a.cell());
        aims.put(a.cell(), a);
        while (aims.size() > REMEMBER) aims.remove(aims.keySet().iterator().next());
    }

    /** The 4D world the player's packet is about, or null: a 3D level, or still on the network thread. */
    private static ServerWorld4 world(ServerPlayer p) {
        if (!p.level().getServer().isSameThread() || !Tetraform.is4D(p.level())) return null;
        return ServerWorld4.getIfLoaded(p.level());
    }

    /** Runs a packet handler that names a cell, in the slice of the block meant; {@code unknown} runs if it isn't known. */
    public static void at(ServerPlayer p, BlockPos cell, Runnable run, Runnable unknown) {
        ServerWorld4 w = world(p);
        if (w == null) {
            run.run();
            return;
        }
        Aim4 a = ServerWorld4.state(p).aims.get(cell);
        if (a == null) {
            unknown.run();
            return;
        }
        Aim4 prev = USING.get();
        USING.set(a);
        try {
            Access4.run(AlongW.slice(w, a.pos(), w.getBlock(a.pos())), () -> {
                run.run();
                return null;
            });
        } finally {
            if (prev == null) USING.remove();
            else USING.set(prev);
        }
    }

    /** The block meant by the packet being handled, or null outside {@link #at}. */
    public static Aim4 current() {
        return USING.get();
    }

    /** The hit as vanilla would report it in the slice that is running. */
    public static BlockHitResult hit(ServerPlayer p) {
        Aim4 a = USING.get();
        Access4.Mapper m = Access4.serverContext(p.level());
        return m != null && !Double.isNaN(m.sideways()) ? a.sideways() : a.inLayer();
    }

    /** Command blocks are the 4D world's own; their screen is filled from here. */
    public static boolean openCommandBlock(ServerPlayer p) {
        Aim4 a = USING.get();
        ServerWorld4 w = a == null ? null : world(p);
        if (w == null || p.isSecondaryUseActive() && !(p.getMainHandItem().isEmpty() && p.getOffhandItem().isEmpty())) return false;
        BlockState s = w.getBlock(a.pos());
        if (!(s.getBlock() instanceof CommandBlock) || !p.canUseGameMasterBlocks() || !(w.blockEntityOrCreate(a.pos()) instanceof BlockEntities4.CommandBlock4 cb)) return false;
        var last = cb.lastOutput();
        PacketDistributor.sendToPlayer(p, new Net4.OpenCommandBlock4S2C(a.pos().asLong(), Block.getId(s), cb.commandBlock.getCommand(),
                cb.commandBlock.isTrackOutput(), last == null ? "" : last.getString(), cb.auto));
        return true;
    }

    /** With the player facing the way the block's model is laid out, so that what they place faces them. */
    public static <T> T facingModel(ServerPlayer p, Supplier<T> s) {
        Aim4 a = USING.get();
        if (a == null || !a.mirrored()) return s.get();
        float yaw = p.getYRot(), head = p.getYHeadRot();
        p.setYRot(a.modelYaw(yaw));
        p.setYHeadRot(a.modelYaw(head));
        try {
            return s.get();
        } finally {
            p.setYRot(yaw);
            p.setYHeadRot(head);
        }
    }

    // ------------------------------------------------------------------ breaking

    /** Mining goes on for many ticks after the packet that started it: its slice is remembered. */
    public static void breaking(ServerPlayer p) {
        Aim4 a = USING.get();
        if (a != null) ServerWorld4.state(p).breaking = a.pos();
    }

    public static void inBreakSlice(ServerPlayer p, Runnable r) {
        ServerWorld4 w = world(p);
        PlayerState4 st = w == null ? null : ServerWorld4.state(p);
        if (st == null || st.breaking == null) r.run();
        else Access4.run(AlongW.slice(w, st.breaking, w.getBlock(st.breaking)), () -> {
            r.run();
            return null;
        });
    }

    // ------------------------------------------------------------------ using an item on a block

    /**
     * Items that put something down. Blocks are placed in the slice their model is laid along: its north-south line is
     * world z or W, whichever the player's view runs along, so stairs, torches and beds come out the way they were seen.
     */
    public static InteractionResult useOn(Item item, UseOnContext ctx, Function<UseOnContext, InteractionResult> vanilla) {
        Aim4 a = USING.get();
        if (a == null || !(ctx.getPlayer() instanceof ServerPlayer p)) return vanilla.apply(ctx);
        ServerWorld4 w = world(p);
        if (w == null) return vanilla.apply(ctx);
        BlockPos4 q = a.pos();
        if (item instanceof BlockItem) {
            if (a.crossways() && !w.getBlock(q).canBeReplaced()) q = q.relative(a.face());
            boolean beside = !q.equals(a.pos());
            int third = a.alongZ() ? q.z() : q.w();
            BlockPos at = new BlockPos(q.x(), q.y(), third);
            UseOnContext c = new UseOnContext(p, ctx.getHand(),
                    new BlockHitResult(new Vec3(q.x() + a.fx(), q.y() + a.fy(), third + a.fz()), a.side(), at, a.inside()));
            Access4.Mapper m = a.alongZ() ? Access4.server(w, q.w() + 0.5) : Access4.swapped(w, q.z());
            return Access4.run(m, () -> beside && !ctx.getLevel().getBlockState(at).canBeReplaced(new BlockPlaceContext(c))
                    ? InteractionResult.FAIL : vanilla.apply(c));
        }
        if (a.face().axis != 3) return vanilla.apply(ctx);
        // the W side of a block: what goes "next to it" goes into the next layer
        if (item instanceof FlintAndSteelItem || item instanceof FireChargeItem) {
            BlockState s = w.getBlock(q);
            if (CampfireBlock.canLight(s) || CandleBlock.canLight(s) || CandleCakeBlock.canLight(s)) return vanilla.apply(ctx);
            ViewHooks4.Placed n = ViewHooks4.beside(w, q, a.face(), Direction.UP);
            return Access4.inSlice(w, n.pos().w() + 0.5, () -> vanilla.apply(new UseOnContext(p, ctx.getHand(),
                    new BlockHitResult(Vec3.atCenterOf(n.clicked()), n.side(), n.clicked(), false))));
        }
        if (item instanceof SpawnEggItem || item instanceof ArmorStandItem) {
            BlockPos4 n = q.relative(a.face());
            BlockPos at = new BlockPos(n.x(), n.y(), n.z());
            return Access4.inSlice(w, n.w() + 0.5, () -> vanilla.apply(new UseOnContext(p, ctx.getHand(),
                    new BlockHitResult(Vec3.atCenterOf(at), Direction.UP, at, false))));
        }
        return vanilla.apply(ctx);
    }
}
