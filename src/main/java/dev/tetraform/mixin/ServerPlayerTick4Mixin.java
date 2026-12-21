package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.tetraform.Tetraform;
import dev.tetraform.world.Access4;
import dev.tetraform.world.ServerWorld4;
import dev.tetraform.world.ViewHooks4;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;

/** Vanilla ticks players' bodies with their connection, outside the entity loop: that runs in their layer as well. */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerTick4Mixin {
    @WrapMethod(method = "doTick")
    private void tetraform$tick(Operation<Void> original) {
        ServerPlayer self = (ServerPlayer) (Object) this;
        Access4.Mapper m = Access4.forEntity(self.level(), self);
        if (m == null) original.call();
        else Access4.run(m, () -> original.call());
    }

    /** Getting up looks for a place beside the bed, in the bed's layer. */
    @WrapMethod(method = "stopSleepInBed")
    private void tetraform$getUp(boolean force, boolean update, Operation<Void> original) {
        ServerPlayer self = (ServerPlayer) (Object) this;
        Access4.Mapper m = Access4.forEntity(self.level(), self);
        if (m == null) original.call(force, update);
        else Access4.run(m, () -> original.call(force, update));
    }

    /** The view tilts away from where the blow came from on screen. */
    @WrapMethod(method = "indicateDamage")
    private void tetraform$tilt(double xd, double zd, Operation<Void> original) {
        ServerPlayer self = (ServerPlayer) (Object) this;
        double dw = ViewHooks4.hitFromW;
        if (Double.isNaN(dw) || !Tetraform.is4D(self.level())) {
            original.call(xd, zd);
            return;
        }
        var f = ServerWorld4.state(self).frame;
        original.call(f.localX(xd, zd, dw), f.localZ(xd, zd, dw));
    }
}
