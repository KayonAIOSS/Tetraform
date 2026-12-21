package dev.tetraform.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.tetraform.world.Access4;
import net.minecraft.network.protocol.Packet;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;

/** Who is near enough to hear something in a sideways slice, where vanilla's z is W. */
@Mixin(PlayerList.class)
public abstract class PlayerListNear4Mixin {
    @WrapMethod(method = "broadcast")
    private void tetraform$near(Player except, double x, double y, double z, double range, ResourceKey<Level> dimension, Packet<?> packet, Operation<Void> original) {
        Access4.Mapper m = Access4.serverContext();
        original.call(except, x, y, m == null || Double.isNaN(m.sideways()) ? z : m.sideways() + 0.5, range, dimension, packet);
    }
}
