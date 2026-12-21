package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.tetraform.world.Access4;
import dev.tetraform.world.Actions4;
import dev.tetraform.world.ServerWorld4;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPickItemFromBlockPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;

import dev.tetraform.Tetraform;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A player's vanilla position in the tesseract is their 4D position expressed in their own slice frame. Rotating
 * the slice moves that position instantly and legitimately, so the vanilla speed check is skipped there; the 4D
 * position has its own server-side sanity check instead.
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerMixin {
    @Shadow
    public ServerPlayer player;

    @Inject(method = "shouldCheckPlayerMovement", at = @At("HEAD"), cancellable = true)
    private void tetraform$noMoveCheck(boolean isFallFlying, CallbackInfoReturnable<Boolean> cir) {
        if (Tetraform.is4D(this.player.level())) cir.setReturnValue(false);
    }

    /**
     * Using an item in the air (eating, bows, boats, buckets, ender pearls, eyes of ender, modded items) runs in
     * the player's own W slice, so its ray traces and block changes see the 4D world.
     */
    @org.spongepowered.asm.mixin.injection.Redirect(method = "handleUseItem", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerPlayerGameMode;useItem(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;"))
    private net.minecraft.world.InteractionResult tetraform$useItemInSlice(net.minecraft.server.level.ServerPlayerGameMode gameMode, ServerPlayer p,
                                                                           net.minecraft.world.level.Level level, net.minecraft.world.item.ItemStack stack,
                                                                           net.minecraft.world.InteractionHand hand) {
        dev.tetraform.world.Access4.Mapper m = dev.tetraform.world.Access4.forEntity(level, p);
        if (m == null) return gameMode.useItem(p, level, stack, hand);
        dev.tetraform.world.Access4.Mapper prev = dev.tetraform.world.Access4.push(m);
        try {
            return gameMode.useItem(p, level, stack, hand);
        } finally {
            dev.tetraform.world.Access4.pop(prev);
        }
    }

    /**
     * Every menu packet (clicking a slot, the recipe book, buttons, renaming, trading) first asks vanilla whether the
     * menu is still valid, which looks at the menu's block: in a 4D level that has to happen in the block's slice,
     * or the crafting table, chest or furnace isn't found and the click is thrown away.
     */
    @com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation(method = "*", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;stillValid(Lnet/minecraft/world/entity/player/Player;)Z"))
    private boolean tetraform$menuInSlice(net.minecraft.world.inventory.AbstractContainerMenu menu, net.minecraft.world.entity.player.Player p,
                                          com.llamalad7.mixinextras.injector.wrapoperation.Operation<Boolean> original) {
        dev.tetraform.world.Access4.Mapper m = dev.tetraform.world.Access4.forEntity(this.player.level(), this.player);
        if (m == null) return original.call(menu, p);
        dev.tetraform.world.Access4.Mapper prev = dev.tetraform.world.Access4.push(m);
        try {
            return original.call(menu, p);
        } finally {
            dev.tetraform.world.Access4.pop(prev);
        }
    }

    @Inject(method = "teleport(Lnet/minecraft/world/entity/PositionMoveRotation;Ljava/util/Set;)V", at = @At("RETURN"))
    private void tetraform$teleport4(net.minecraft.world.entity.PositionMoveRotation dest, java.util.Set<net.minecraft.world.entity.Relative> rel, CallbackInfo ci) {
        dev.tetraform.world.ServerWorld4.afterVanillaTeleport(this.player);
    }

    @Inject(method = "forceSendPlayerSupportBlocks", at = @At("HEAD"), cancellable = true)
    private void tetraform$noSupportSpam(CallbackInfo ci) {
        if (Tetraform.is4D(this.player.level())) ci.cancel();
    }

    // ------------------------------------------------------------------ packets that name a block (see Actions4)

    @Shadow
    private int ackBlockChangesUpTo;

    @Shadow
    public abstract void ackBlockChangesUpTo(int seq);

    @WrapMethod(method = "handleUseItemOn")
    private void tetraform$useOn(ServerboundUseItemOnPacket packet, Operation<Void> original) {
        Actions4.at(player, packet.hitResult().getBlockPos(), () -> original.call(packet), () -> ackBlockChangesUpTo(packet.sequence()));
    }

    @WrapOperation(method = "handleUseItemOn", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/network/protocol/game/ServerboundUseItemOnPacket;hitResult()Lnet/minecraft/world/phys/BlockHitResult;"))
    private BlockHitResult tetraform$useHit(ServerboundUseItemOnPacket packet, Operation<BlockHitResult> original) {
        var a = Actions4.current();
        return a == null ? original.call(packet) : Actions4.hit(player);
    }

    @WrapOperation(method = "handleUseItemOn", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerPlayerGameMode;useItemOn(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;"))
    private InteractionResult tetraform$useFacing(ServerPlayerGameMode mode, ServerPlayer p, Level level, ItemStack stack, InteractionHand hand, BlockHitResult hit,
                                                  Operation<InteractionResult> original) {
        if (Actions4.openCommandBlock(p)) return InteractionResult.SUCCESS;
        InteractionResult r = Actions4.facingModel(p, () -> original.call(mode, p, level, stack, hand, hit));
        // a menu that was opened stays in this block's slice until it is closed
        var a = Actions4.current();
        var w = a == null ? null : ServerWorld4.getIfLoaded(p.level());
        if (w != null && p.containerMenu != p.inventoryMenu) w.setMenuSlice(p, a.pos());
        return r;
    }

    @WrapMethod(method = "handlePlayerAction")
    private void tetraform$action(ServerboundPlayerActionPacket packet, Operation<Void> original) {
        switch (packet.getAction()) {
            case START_DESTROY_BLOCK, STOP_DESTROY_BLOCK, CHANGE_DESTROY_DIRECTION, ABORT_DESTROY_BLOCK -> Actions4.at(player, packet.getPos(), () -> {
                if (packet.getAction() == ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK) Actions4.breaking(player);
                original.call(packet);
            }, () -> ackBlockChangesUpTo(packet.getSequence()));
            default -> original.call(packet);
        }
    }

    @WrapOperation(method = "handlePlayerAction", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/network/protocol/game/ServerboundPlayerActionPacket;getPos()Lnet/minecraft/core/BlockPos;"))
    private BlockPos tetraform$actionPos(ServerboundPlayerActionPacket packet, Operation<BlockPos> original) {
        var a = Actions4.current();
        return a == null ? original.call(packet) : Actions4.hit(player).getBlockPos();
    }

    @WrapOperation(method = "handlePlayerAction", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/network/protocol/game/ServerboundPlayerActionPacket;getDirection()Lnet/minecraft/core/Direction;"))
    private Direction tetraform$actionSide(ServerboundPlayerActionPacket packet, Operation<Direction> original) {
        var a = Actions4.current();
        return a == null ? original.call(packet) : Actions4.hit(player).getDirection();
    }

    @WrapMethod(method = "handlePickItemFromBlock")
    private void tetraform$pick(ServerboundPickItemFromBlockPacket packet, Operation<Void> original) {
        Actions4.at(player, packet.pos(), () -> original.call(packet), () -> {});
    }

    @WrapOperation(method = "handlePickItemFromBlock", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/network/protocol/game/ServerboundPickItemFromBlockPacket;pos()Lnet/minecraft/core/BlockPos;"))
    private BlockPos tetraform$pickPos(ServerboundPickItemFromBlockPacket packet, Operation<BlockPos> original) {
        var a = Actions4.current();
        return a == null ? original.call(packet) : Actions4.hit(player).getBlockPos();
    }

    /** The answer to the client's own block changes, sent after this tick's 4D block updates. */
    @Inject(method = "tick", at = @At("HEAD"))
    private void tetraform$ack(CallbackInfo ci) {
        if (ackBlockChangesUpTo > -1 && Tetraform.is4D(player.level())) {
            net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player, new dev.tetraform.net.Net4.Ack4S2C(ackBlockChangesUpTo));
        }
    }

    // ------------------------------------------------------------------ position packets

    /**
     * The client has already moved the player through the slice they see, so the server takes the position as it is, but
     * with the blocks of their layer at hand: what they stand on, landing on slime, hay or water.
     */
    @WrapMethod(method = "handleMovePlayer")
    private void tetraform$move(ServerboundMovePlayerPacket packet, Operation<Void> original) {
        ServerWorld4 w = player.level().getServer().isSameThread() && Tetraform.is4D(player.level()) ? ServerWorld4.getIfLoaded(player.level()) : null;
        if (w == null) {
            original.call(packet);
            return;
        }
        Access4.run(Access4.server(w, ServerWorld4.state(player).pos.w(), true), () -> original.call(packet));
    }

    /** Only used to throw out players who float; a tilted slice's ground is not under their world position. */
    @Inject(method = "noBlocksAround", at = @At("HEAD"), cancellable = true)
    private void tetraform$floating(net.minecraft.world.entity.Entity e, CallbackInfoReturnable<Boolean> cir) {
        if (Tetraform.is4D(e.level())) cir.setReturnValue(false);
    }
}
