package dev.tetraform.mixin.sodium;

import dev.tetraform.client.render.SliceMesher;
import net.caffeinemc.mods.sodium.client.world.cloned.ChunkRenderContext;
import net.caffeinemc.mods.sodium.client.world.cloned.ClonedChunkSection;
import net.caffeinemc.mods.sodium.client.world.cloned.ClonedChunkSectionCache;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Before building a section, Sodium copies it and its 26 neighbours. In a 4D world these are all placeholders: the
 * picture comes from the slice. Sections the slice shows nothing in are finished on the spot, the others skip the copy.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.world.LevelSlice", remap = false)
public abstract class LevelSlice4Mixin {
    @Inject(method = "prepare", at = @At("HEAD"), cancellable = true, require = 0)
    private static void tetraform$prepare(Level level, SectionPos pos, ClonedChunkSectionCache cache, CallbackInfoReturnable<ChunkRenderContext> cir) {
        if (!SliceMesher.onlySlice(level, pos)) return;
        var renderers = net.neoforged.neoforge.client.ClientHooks.gatherAdditionalRenderers(pos.origin(), level);
        cir.setReturnValue(renderers.isEmpty() ? null : new ChunkRenderContext(pos, new ClonedChunkSection[0],
                new BoundingBox(pos.minBlockX() - 2, pos.minBlockY() - 2, pos.minBlockZ() - 2, pos.maxBlockX() + 2, pos.maxBlockY() + 2, pos.maxBlockZ() + 2), renderers));
    }
}
