package dev.tetraform.mixin;

import dev.tetraform.Tetraform;
import dev.tetraform.net.Net4;
import dev.tetraform.world.Access4;
import dev.tetraform.world.ServerWorld4;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Effects sent to players in a 4D level carry the W layer they happen in; vanilla's 3D block updates mean nothing there. */
@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class ServerSend4Mixin {
    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;)V", at = @At("HEAD"), cancellable = true)
    private void tetraform$send(Packet<?> packet, CallbackInfo ci) {
        if (!((Object) this instanceof ServerGamePacketListenerImpl self) || self.player == null || !Tetraform.is4D(self.player.level())) return;
        if (packet instanceof ClientboundBlockUpdatePacket || packet instanceof ClientboundSectionBlocksUpdatePacket) {
            ci.cancel();
        } else if (Net4.Fx4S2C.wraps(packet)) {
            ci.cancel();
            Access4.Mapper m = Access4.serverContext(self.player.level());
            double own = ServerWorld4.state(self.player).pos.w(), w = m == null || Double.isNaN(m.w()) ? own : m.w(), side = m == null ? Double.NaN : m.sideways();
            if (Double.isNaN(side) && Math.abs(w - own) > 64) return;
            self.send(new ClientboundCustomPayloadPacket(new Net4.Fx4S2C(w, side, packet)));
        }
    }
}
