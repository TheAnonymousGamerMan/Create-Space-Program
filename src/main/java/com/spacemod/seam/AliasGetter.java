package com.spacemod.seam;

import com.spacemod.planet.Atlas;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;

import javax.annotation.Nullable;

/**
 * Collision view of an unused-area chunk: every block is the real block over the edge, turned
 * into this frame. Never loads chunks (unloaded = air, like vanilla collision).
 */
public final class AliasGetter implements BlockGetter {
    private final ServerLevel level;
    private final Atlas atlas;
    @Nullable
    private final PlayerView view;

    public AliasGetter(ServerLevel level, Atlas atlas, @Nullable PlayerView view) {
        this.level = level;
        this.atlas = atlas;
        this.view = view;
    }

    @Nullable
    private Alias.Hit hit(BlockPos pos) {
        return view != null ? Alias.forPlayer(view, pos.getX(), pos.getZ()) : Alias.resolve(atlas, pos.getX(), pos.getZ());
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        Alias.Hit h = hit(pos);
        if (h == null) return Blocks.AIR.defaultBlockState();
        LevelChunk chunk = level.getChunkSource().getChunkNow(h.x() >> 4, h.z() >> 4);
        if (chunk == null) return Blocks.AIR.defaultBlockState();
        return chunk.getBlockState(h.pos(pos.getY())).rotate(ChunkRotation.rotation(-h.turns()));
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return getBlockState(pos).getFluidState();
    }

    @Nullable
    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        Alias.Hit h = hit(pos);
        if (h == null) return null;
        LevelChunk chunk = level.getChunkSource().getChunkNow(h.x() >> 4, h.z() >> 4);
        return chunk == null ? null : chunk.getBlockEntity(h.pos(pos.getY()));
    }

    @Override
    public int getHeight() {
        return level.getHeight();
    }

    @Override
    public int getMinBuildHeight() {
        return level.getMinBuildHeight();
    }
}
