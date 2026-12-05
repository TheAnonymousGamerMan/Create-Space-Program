package com.spacemod.mixin;

import com.spacemod.SpaceMod;
import com.spacemod.seam.Seam;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.joml.Vector3d;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Never centre a player's chunk view inside Sable's ship storage (the "plots", far out at
 * ~20,000,000). A seated player's server position is the seat's storage position. Vanilla then
 * centred their view there, sent plot chunks the vanilla way and later told the client to forget
 * them, and Sable's client throws on that ("Cannot drop chunks in plot"): the crash after moving a
 * ship with a seated player to the Moon dimension (Nov 27). Instead, centre the view on where the
 * player really is (projected out of the ship), and follow the ship as it moves
 * ({@link #spacemod$follow}, called every tick by SpaceBubbles for non-round dimensions).
 *
 * Round planets don't need this: their players track chunks through their chart (ChunkMapMixin).
 */
@Mixin(ChunkMap.class)
public abstract class ChunkMapPlotGuardMixin implements com.spacemod.space.PlotViewFollower {
    @Shadow
    @Final
    ServerLevel level;

    @Shadow
    abstract int getPlayerViewDistance(ServerPlayer player);

    @Shadow
    private void applyChunkTrackingView(ServerPlayer player, ChunkTrackingView view) {
        throw new AssertionError();
    }

    @Unique
    private static long spacemod$lastLog;

    @Inject(method = "updateChunkTracking", at = @At("HEAD"), cancellable = true)
    private void spacemod$notInPlot(ServerPlayer player, CallbackInfo ci) {
        ChunkPos real = spacemod$realChunk(this.level, player);
        if (real == null) return;
        ci.cancel();
        this.applyChunkTrackingView(player, ChunkTrackingView.of(real, this.getPlayerViewDistance(player)));
        long now = System.currentTimeMillis();
        if (now - spacemod$lastLog > 10000) {
            spacemod$lastLog = now;
            SpaceMod.LOGGER.info("[transfer] {} is at a ship-storage position in {}: chunk view centred on their real chunk {} {}",
                    player.getScoreboardName(), this.level.dimension().location(), real.x, real.z);
        }
    }

    /** The chunk a player in a ship's storage really is in (non-round dimensions), else null. */
    @Unique
    private static ChunkPos spacemod$realChunk(ServerLevel level, ServerPlayer player) {
        if (Seam.existingView(player) != null) return null;
        SubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null || !container.inBounds(player.chunkPosition())) return null;
        Vector3d w = Sable.HELPER.projectOutOfSubLevel(level, new Vector3d(player.getX(), player.getY(), player.getZ()), new Vector3d());
        ChunkPos c = new ChunkPos((int) Math.floor(w.x) >> 4, (int) Math.floor(w.z) >> 4);
        return container.inBounds(c) ? null : c;
    }

    /** Re-centre a seated player's view when their ship has carried them into another chunk. */
    @Override
    public void spacemod$follow(ServerPlayer player) {
        ChunkPos real = spacemod$realChunk(this.level, player);
        if (real == null) return;
        if (player.getChunkTrackingView() instanceof ChunkTrackingView.Positioned p && p.center().equals(real)) return;
        this.applyChunkTrackingView(player, ChunkTrackingView.of(real, this.getPlayerViewDistance(player)));
    }
}
