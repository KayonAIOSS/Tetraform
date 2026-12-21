package dev.tetraform.mixin;

import dev.tetraform.Tetraform;
import dev.tetraform.math.Vec4;
import dev.tetraform.world.Access4;
import dev.tetraform.world.ServerWorld4;
import dev.tetraform.world.W4;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Vanilla's reach checks (keeping a crafting table, chest or furnace open, trading, attacking, using blocks)
 * measure from the player's vanilla eye position, which in a 4D level is their on-screen position, not where they
 * are in the world. On the server they are measured from the player's true 4D eye instead, along W too where the
 * other side's W is known.
 */
@Mixin(Player.class)
public abstract class PlayerReach4Mixin {
    /** The player's 4D eye on the server in a 4D level, or null. */
    private Vec4 tetraform$eye() {
        Player self = (Player) (Object) this;
        if (!(self instanceof ServerPlayer sp) || !(sp.level() instanceof ServerLevel level) || !Tetraform.is4D(level)) return null;
        return ServerWorld4.state(sp).pos.add(0, sp.getEyeHeight(), 0, 0);
    }

    /** Moves a box so that its offset from the vanilla eye equals its offset from the 4D eye. */
    private AABB tetraform$shift(AABB box, Vec4 eye) {
        Vec3 v = ((Player) (Object) this).getEyePosition();
        return box.move(v.x - eye.x(), v.y - eye.y(), v.z - eye.z());
    }

    private static double tetraform$gap(double w, double lo, double hi) {
        return w < lo ? lo - w : w > hi ? w - hi : 0;
    }

    @Inject(method = "isWithinBlockInteractionRange", at = @At("HEAD"), cancellable = true)
    private void tetraform$block(BlockPos pos, double buffer, CallbackInfoReturnable<Boolean> cir) {
        Vec4 eye = tetraform$eye();
        if (eye == null) return;
        Player self = (Player) (Object) this;
        // the block's W: the slice being worked in (a block use, an open menu), else the player's own layer
        Access4.Mapper m = Access4.serverContext(self.level());
        var q = m == null ? null : m.at(pos.getX(), pos.getY(), pos.getZ());
        double cw = q != null ? q.w() : Math.floor(eye.w());
        if (q != null) pos = new BlockPos(q.x(), q.y(), q.z());
        double range = self.blockInteractionRange() + buffer;
        double d2 = tetraform$shift(new AABB(pos), eye).distanceToSqr(self.getEyePosition());
        double g = tetraform$gap(eye.w(), cw, cw + 1);
        cir.setReturnValue(d2 + g * g < range * range);
    }

    @Inject(method = "isWithinEntityInteractionRange(Lnet/minecraft/world/entity/Entity;D)Z", at = @At("HEAD"), cancellable = true)
    private void tetraform$entity(Entity entity, double buffer, CallbackInfoReturnable<Boolean> cir) {
        Vec4 eye = tetraform$eye();
        if (eye == null) return;
        Player self = (Player) (Object) this;
        if (entity.isRemoved()) {
            cir.setReturnValue(false);
            return;
        }
        double range = self.entityInteractionRange() + buffer;
        double d2 = tetraform$shift(entity.getBoundingBox(), eye).distanceToSqr(self.getEyePosition());
        double w = W4.get(entity), hw = entity.getBbWidth() / 2;
        double g = Double.isNaN(w) ? 0 : tetraform$gap(eye.w(), w - hw, w + hw);
        cir.setReturnValue(d2 + g * g < range * range);
    }

    @Inject(method = "isWithinEntityInteractionRange(Lnet/minecraft/world/phys/AABB;D)Z", at = @At("HEAD"), cancellable = true)
    private void tetraform$box(AABB box, double buffer, CallbackInfoReturnable<Boolean> cir) {
        Vec4 eye = tetraform$eye();
        if (eye == null) return;
        Player self = (Player) (Object) this;
        double range = self.entityInteractionRange() + buffer;
        cir.setReturnValue(tetraform$shift(box, eye).distanceToSqr(self.getEyePosition()) < range * range);
    }

    @Inject(method = "isWithinAttackRange", at = @At("HEAD"), cancellable = true)
    private void tetraform$attack(ItemStack weapon, AABB box, double buffer, CallbackInfoReturnable<Boolean> cir) {
        Vec4 eye = tetraform$eye();
        if (eye == null) return;
        Player self = (Player) (Object) this;
        cir.setReturnValue(self.getAttackRangeWith(weapon).isInRange(self, tetraform$shift(box, eye), buffer));
    }
}
