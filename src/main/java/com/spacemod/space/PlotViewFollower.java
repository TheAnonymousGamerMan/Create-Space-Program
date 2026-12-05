package com.spacemod.space;

import net.minecraft.server.level.ServerPlayer;

/** Implemented by ChunkMap (ChunkMapPlotGuardMixin): keep a seated player's view on their ship. */
public interface PlotViewFollower {
    void spacemod$follow(ServerPlayer player);
}
