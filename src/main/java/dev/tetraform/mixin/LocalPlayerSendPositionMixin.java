package dev.tetraform.mixin;

import dev.tetraform.client.ClientState4;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The local player's vanilla position is in render space (the camera), but the server must see true world
 * (x, y, z) so vanilla mobs, tracking and spawning work. Positions are swapped to world coordinates only while
 * movement packets are built.
 */
@Mixin(LocalPlayer.class)
public abstract class LocalPlayerSendPositionMixin {
    @Unique
    private double tetraform$rx, tetraform$ry, tetraform$rz;
    @Unique
    private boolean tetraform$swapped;

    @Inject(method = "sendPosition", at = @At("HEAD"))
    private void tetraform$toWorld(CallbackInfo ci) {
        LocalPlayer self = (LocalPlayer) (Object) this;
        tetraform$swapped = ClientState4.active && ClientState4.hasPos;
        if (!tetraform$swapped) return;
        dev.tetraform.client.Movement4.pull(self);
        dev.tetraform.client.Movement4.send(self);
        tetraform$rx = self.getX();
        tetraform$ry = self.getY();
        tetraform$rz = self.getZ();
        self.setPosRaw(ClientState4.pos.x(), ClientState4.pos.y(), ClientState4.pos.z());
    }

    @Inject(method = "sendPosition", at = @At("RETURN"))
    private void tetraform$toRender(CallbackInfo ci) {
        if (!tetraform$swapped) return;
        ((LocalPlayer) (Object) this).setPosRaw(tetraform$rx, tetraform$ry, tetraform$rz);
        tetraform$swapped = false;
    }

    @Inject(method = "rideTick", at = @At("TAIL"))
    private void tetraform$ride(CallbackInfo ci) {
        dev.tetraform.client.Movement4.onRide((LocalPlayer) (Object) this);
    }

    /** The server answers a click on a 4D command block with what is in it; the client has only a stand-in. */
    @Inject(method = "openCommandBlock", at = @At("HEAD"), cancellable = true)
    private void tetraform$commandBlock(CallbackInfo ci) {
        if (ClientState4.active) ci.cancel();
    }

    /**
     * Vanilla nudges you out of a block when the grid cell at a corner of your body has one in it. In a tilted view
     * blocks don't sit on that grid: one can reach into the cell without touching you, and the nudge would never end.
     * So here the body itself has to be in the block (at quarter turns that is the same thing).
     */
    @com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod(method = "moveTowardsClosestSpace")
    private void tetraform$nudge(double x, double z, com.llamalad7.mixinextras.injector.wrapoperation.Operation<Void> original) {
        LocalPlayer self = (LocalPlayer) (Object) this;
        if (!ClientState4.active || self.level().collidesWithSuffocatingBlock(self, self.getBoundingBox().deflate(1.0E-7))) original.call(x, z);
    }
}
