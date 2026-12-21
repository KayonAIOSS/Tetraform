package dev.tetraform.mixin.sodium;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.tetraform.client.SliceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Sodium spreads section rebuilds over many frames, about 10 ms of uploads each. After turning in 4D everything on
 * screen is replaced at once and its geometry is ready, so for those few frames it may take more at a time.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager", remap = false)
public abstract class RenderSectionManager4Mixin {
    @ModifyArg(method = "updateChunks", index = 0, require = 0,
            at = @At(value = "INVOKE", target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/estimation/LimitedResourceBudget;<init>(JJ)V"))
    private long tetraform$uploads(long nanos) {
        return SliceManager.turning() ? nanos * 4 : nanos;
    }

    @ModifyExpressionValue(method = "updateChunks", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkBuilder;getTotalRemainingDuration(J)J"))
    private long tetraform$building(long nanos) {
        return SliceManager.turning() ? nanos * 4 : nanos;
    }
}
