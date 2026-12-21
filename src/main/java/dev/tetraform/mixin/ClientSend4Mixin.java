package dev.tetraform.mixin;

import dev.tetraform.client.Pick4;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Packets that name a block are preceded by which 4D block that is. */
@Mixin(ClientCommonPacketListenerImpl.class)
public abstract class ClientSend4Mixin {
    @Inject(method = "send", at = @At("HEAD"))
    private void tetraform$aim(Packet<?> packet, CallbackInfo ci) {
        Pick4.beforeSend(packet);
    }
}
