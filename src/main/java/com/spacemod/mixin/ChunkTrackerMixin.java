package com.spacemod.mixin;

import com.spacemod.seam.FoldableChunkTracker;
import com.spacemod.seam.Seam;
import net.minecraft.server.level.ChunkTracker;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Chunk loading levels spread from chunk to neighbouring chunk. In the planet's east-west band the
 * chunk east of the last column is the first column, so neighbours are wrapped: loading spreads
 * around the band and the real chunks across the seam load (instead of junk chunks past the edge).
 */
@Mixin(ChunkTracker.class)
public abstract class ChunkTrackerMixin implements FoldableChunkTracker {

    @Unique
    private int spacemod$foldChunks;

    @Unique
    private int spacemod$bandHalfChunks;

    @Override
    public void spacemod$setFold(int chunks, int bandHalfChunks) {
        this.spacemod$foldChunks = chunks;
        this.spacemod$bandHalfChunks = bandHalfChunks;
    }

    @Redirect(method = {"checkNeighborsAfterUpdate", "getComputedLevel"},
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/ChunkPos;asLong(II)J"))
    private long spacemod$wrapNeighbour(int x, int z) {
        int n = this.spacemod$foldChunks;
        if (n > 0 && z >= -this.spacemod$bandHalfChunks && z < this.spacemod$bandHalfChunks) {
            x = Seam.wrapChunkX(x, n);
        }
        return ChunkPos.asLong(x, z);
    }
}
