package com.spacemod.mixin.sable;

import com.spacemod.compat.SableAdapter;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Sable skips uploading an all-air section to physics. Past a turned edge the section's own blocks
 * don't matter (the real blocks across the edge are used), so those are always uploaded.
 */
@Mixin(targets = "dev.ryanhcode.sable.physics.impl.rapier.RapierPhysicsPipeline", remap = false)
public abstract class RapierPhysicsPipelineMixin {
    @Shadow @Final private ServerLevel level;

    @Redirect(method = "handleChunkSectionAddition", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/LevelChunkSection;hasOnlyAir()Z"))
    private boolean spacemod$uploadAliases(LevelChunkSection section, LevelChunkSection arg, int x, int y, int z, boolean upload) {
        return section.hasOnlyAir() && !SableAdapter.aliasedChunk(this.level, x, z);
    }
}
