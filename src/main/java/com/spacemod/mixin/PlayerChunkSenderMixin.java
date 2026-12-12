package com.spacemod.mixin;

import com.spacemod.seam.Seam;
import com.spacemod.seam.ChunkBudget;
import com.spacemod.seam.PlayerView;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.Redirect;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;

/** Schedule real chunks by the closest pending client copy, including turned faces. */
@Mixin(PlayerChunkSender.class)
public abstract class PlayerChunkSenderMixin {

    @Shadow @Final private LongSet pendingChunks;
    @Shadow private float batchQuota;
    @Shadow private List<LevelChunk> collectChunksToSend(ChunkMap map, ChunkPos center) {
        throw new AssertionError();
    }

    @Redirect(method = "sendNextChunks", at = @At(value = "INVOKE",
            target = "Lit/unimi/dsi/fastutil/longs/LongSet;isEmpty()Z"))
    private boolean spacemod$empty(LongSet pending, ServerPlayer player) {
        if (!pending.isEmpty()) return false;
        PlayerView v = Seam.existingView(player);
        return v == null || v.current == null || v.extraCopies.isEmpty();
    }

    // Keep vanilla batch framing and acknowledgement handling. Only change selection.
    @Redirect(method = "sendNextChunks", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/network/PlayerChunkSender;collectChunksToSend(Lnet/minecraft/server/level/ChunkMap;Lnet/minecraft/world/level/ChunkPos;)Ljava/util/List;"))
    private List<LevelChunk> spacemod$nearest(PlayerChunkSender sender, ChunkMap map, ChunkPos center, ServerPlayer player) {
        PlayerView v = Seam.existingView(player);
        if (v == null || v.current == null) return collectChunksToSend(map, center);
        double tickMs = player.server.getAverageTickTimeNanos() / 1e6;
        int ordinary = ChunkBudget.batch(tickMs, batchQuota, 0);
        LongSet candidates = new LongOpenHashSet(pendingChunks);
        for (long client : v.extraCopies) {
            var cell = v.current.cells().get(client);
            if (cell != null) candidates.add(cell.canonicalChunk());
        }
        // Sorting by the real server coordinates puts adjacent faces last.
        // A face change can queue both new real chunks and copies of terrain
        // already tracked. Count their union when allocating the spare quota.
        boolean corner = v.current.cells().size() > v.current.byCanonical().size();
        double cost = player.tickCount - v.lastBatchTick <= 10 ? v.microsPerChunk : 0;
        int limit = corner ? ChunkBudget.catchUp(tickMs, batchQuota, candidates.size(), cost) : ordinary;
        long[] ordered = candidates.toLongArray();
        long[] priorities = new long[ordered.length];
        for (int i = 0; i < ordered.length; i++)
            priorities[i] = v.priority(ordered[i], !pendingChunks.contains(ordered[i]), player.tickCount);
        it.unimi.dsi.fastutil.longs.LongArrays.quickSort(priorities, ordered);
        v.sendingCopies.clear();
        int paced = ChunkBudget.paced(limit, com.spacemod.flight.TickWatch.elapsedMs(), cost);
        List<LevelChunk> ready = new ArrayList<>(limit);
        for (int i = 0; i < ordered.length && ready.size() < limit; i++) {
            if (ready.size() >= paced && !ChunkBudget.urgent(priorities[i])) break;
            if (ready.size() >= ordinary && !ChunkBudget.spareEligible(priorities[i])) break;
            long real = ordered[i];
            LevelChunk chunk = map.getChunkToSend(real);
            if (chunk == null) continue;
            if (!pendingChunks.remove(real)) v.sendingCopies.add(real);
            ready.add(chunk);
        }
        v.batchSize = ready.size();
        v.sendStart = System.nanoTime();
        return ready;
    }

    @Inject(method = "sendNextChunks", at = @At("RETURN"))
    private void spacemod$measureBatch(ServerPlayer player, CallbackInfo ci) {
        PlayerView v = Seam.existingView(player);
        if (v == null || v.batchSize == 0) return;
        double cost = (System.nanoTime() - v.sendStart) / (1000.0 * v.batchSize);
        // React to expensive turns immediately and recover gradually.
        v.microsPerChunk = Math.max(cost, 0.75 * v.microsPerChunk + 0.25 * cost);
        v.lastBatchTick = player.tickCount;
        v.batchSize = 0;
    }

    @Inject(method = "sendChunk", at = @At("TAIL"))
    private static void spacemod$noteSent(ServerGamePacketListenerImpl listener, ServerLevel level, LevelChunk chunk, CallbackInfo ci) {
        if (Seam.planet(level) != null) Seam.CHUNKS_SENT.add(listener.player);
    }
}
