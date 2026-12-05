package com.spacemod.seam;

/** Implemented on ChunkTracker by a mixin: makes chunk loading propagate around the band. */
public interface FoldableChunkTracker {
    /**
     * @param chunks         band length in chunks; 0 disables folding
     * @param bandHalfChunks only chunk rows Z in [-bandHalfChunks, bandHalfChunks) wrap
     */
    void spacemod$setFold(int chunks, int bandHalfChunks);
}
