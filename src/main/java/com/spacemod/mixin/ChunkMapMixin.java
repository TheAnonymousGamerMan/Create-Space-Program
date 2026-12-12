package com.spacemod.mixin;

import com.spacemod.SpaceMod;
import com.spacemod.planet.Planet;
import com.spacemod.seam.Cell;
import com.spacemod.seam.ChunkSwaps;
import com.spacemod.seam.ChartTrackingView;
import com.spacemod.seam.FoldableChunkTracker;
import com.spacemod.seam.PacketFolding;
import com.spacemod.seam.PlayerView;
import com.spacemod.seam.Seam;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.reflect.Field;
import java.util.List;

/**
 * Round planets: each player tracks chunks through their chart ({@link ChartTrackingView}).
 * Vanilla still decides real chunks to load and send; this mixin translates the view changes
 * into client coordinates and keeps the real chunks seen across seams/edges loaded.
 */
@Mixin(ChunkMap.class)
public abstract class ChunkMapMixin {

    @Shadow
    @Final
    ServerLevel level;

    @Shadow
    public abstract DistanceManager getDistanceManager();

    @Shadow
    abstract int getPlayerViewDistance(ServerPlayer player);

    @Shadow
    private void markChunkPendingToSend(ServerPlayer player, ChunkPos chunkPos) {
        throw new AssertionError();
    }

    @Shadow
    private static void dropChunk(ServerPlayer player, ChunkPos chunkPos) {
        throw new AssertionError();
    }

    @Shadow
    private void updateChunkTracking(ServerPlayer player) {
        throw new AssertionError();
    }

    /**
     * Make the player-distance trackers (player chunk tickets, mob-spawn range) wrap around the
     * band, so players near the east-west seam load the real chunks on the other side.
     * The ticket and ticking trackers must NOT wrap: they create chunk holders, and generating a
     * chunk needs holders for its real neighbours.
     */
    @Inject(method = "<init>", at = @At("TAIL"))
    private void spacemod$foldTrackers(CallbackInfo ci) {
        Planet planet = Seam.planet(this.level);
        if (planet == null) return;
        int chunks = planet.circumference() / 16;
        int bandHalf = planet.sphere().faceSize() / 32;
        DistanceManager manager = this.getDistanceManager();
        int count = 0;
        try {
            Class<?> playerDistance = Class.forName("net.minecraft.server.level.DistanceManager$FixedPlayerDistanceChunkTracker");
            for (Field f : DistanceManager.class.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                Object value = f.get(manager);
                if (playerDistance.isInstance(value) && value instanceof FoldableChunkTracker tracker) {
                    tracker.spacemod$setFold(chunks, bandHalf);
                    count++;
                }
            }
        } catch (ReflectiveOperationException e) {
            SpaceMod.LOGGER.error("[spacemod seam] could not wrap chunk loading for {}", this.level.dimension().location(), e);
        }
        SpaceMod.LOGGER.info("[spacemod seam] {}: player chunk loading wraps every {} chunks ({} trackers, expected 2)",
                this.level.dimension().location(), chunks, count);
    }

    @Redirect(method = "updateChunkTracking", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ChunkTrackingView;of(Lnet/minecraft/world/level/ChunkPos;I)Lnet/minecraft/server/level/ChunkTrackingView;"))
    private ChunkTrackingView spacemod$chartView(ChunkPos center, int viewDistance, ServerPlayer player) {
        PlayerView v = Seam.view(player);
        if (v == null) return ChunkTrackingView.of(center, viewDistance);
        // Vanilla calls this every tick, even when neither the chart nor the player moved.
        if (player.getChunkTrackingView() == v.current && !v.stale(viewDistance)
                && v.ticketsCoverAll == com.spacemod.flight.SpaceTickets.isSuppressed(player)) return v.current;
        return v.build(viewDistance);
    }

    /**
     * Vanilla pairs a player with the entities in a chunk only when one of them changes section or
     * the player moves; an entity is skipped while its chunk is still waiting to be sent. With
     * layouts that re-send chunks (a view change at a corner, an edge, the seam) a standing player
     * then didn't see entities there (e.g. a mob knocked over an edge vanished or froze until they
     * moved). Re-check after chunks were sent.
     */
    @Inject(method = "tick()V", at = @At("TAIL"))
    private void spacemod$pairAfterChunks(CallbackInfo ci) {
        if (Seam.CHUNKS_SENT.isEmpty()) return;
        for (ServerPlayer p : this.level.players()) {
            if (Seam.CHUNKS_SENT.remove(p)) ((net.minecraft.server.level.ChunkMap) (Object) this).move(p);
        }
    }

    /** After vanilla handles a move, rebuild the view if the player's chart or client chunk changed. */
    @Inject(method = "move", at = @At("TAIL"))
    private void spacemod$followChart(ServerPlayer player, CallbackInfo ci) {
        PlayerView v = Seam.existingView(player);
        if (v != null && (v.stale(this.getPlayerViewDistance(player))
                || v.ticketsCoverAll != com.spacemod.flight.SpaceTickets.isSuppressed(player))) {
            spacemod$why = v.staleReason(this.getPlayerViewDistance(player))
                    + (v.ticketsCoverAll != com.spacemod.flight.SpaceTickets.isSuppressed(player) ? " +tickets" : "");
            com.spacemod.flight.TickWatch.reason(spacemod$why);
            this.updateChunkTracking(player);
            spacemod$why = "other";
        }
    }

    @org.spongepowered.asm.mixin.Unique
    private static String spacemod$why = "other";

    @Inject(method = "applyChunkTrackingView", at = @At("HEAD"), cancellable = true)
    private void spacemod$applyChart(ServerPlayer player, ChunkTrackingView view, CallbackInfo ci) {
        ChunkTrackingView old = player.getChunkTrackingView();
        if (!(view instanceof ChartTrackingView) && !(old instanceof ChartTrackingView)) return;
        ci.cancel();
        if (player.level() != this.level || old == view) return;
        ChartTrackingView oldC = old instanceof ChartTrackingView c ? c : null;
        ChartTrackingView newC = view instanceof ChartTrackingView c ? c : null;
        PlayerView v = Seam.existingView(player);

        // 1. Where the client's chunk cache is centred (client coordinates).
        if (newC != null && (oldC == null || oldC.centerClient() != newC.centerClient())) {
            PacketFolding.sendRaw(player, new ClientboundSetChunkCacheCenterPacket(
                    ChunkPos.getX(newC.centerClient()), ChunkPos.getZ(newC.centerClient())));
        }

        // 2. Retire departing slots immediately. For a distant corner copy that
        // already has a ready replacement, send the forget and full data together.
        LongSet resend = new LongOpenHashSet();
        int forgotten = 0, changed = 0, fresh = 0;
        if (oldC != null) {
            boolean local = v != null && newC != null && ChunkSwaps.nearby(oldC.centerClient(), newC.centerClient())
                    && (newC.cells().size() > newC.byCanonical().size() || oldC.cells().size() > oldC.byCanonical().size());
            for (Cell c : oldC.cells().values()) {
                Cell n = newC == null ? null : newC.cells().get(c.clientChunk());
                if (n == null || n.canonicalChunk() != c.canonicalChunk() || !n.clientToHome().equals(c.clientToHome())) {
                    long slot = c.clientChunk();
                    boolean queued = v != null && v.extraCopies.remove(slot);
                    boolean held = v != null && v.swaps.waiting(slot);
                    if (queued && !held) continue; // no copy ever delivered
                    if (local && n != null && !ChunkSwaps.nearby(slot, newC.centerClient())
                            && (held || !player.connection.chunkSender.isPending(c.canonicalChunk()))
                            && level.getChunkSource().chunkMap.getChunkToSend(n.canonicalChunk()) != null) {
                        v.swaps.defer(slot, player.tickCount);
                        continue;
                    }
                    if (held) v.swaps.remove(slot);
                    PacketFolding.sendRaw(player, new ClientboundForgetLevelChunkPacket(new ChunkPos(c.clientChunk())));
                    forgotten++;
                }
            }
        }
        if (v != null && newC != null && v.swaps.size() != 0) {
            v.swaps.flush(player.tickCount, newC.centerClient(), slot ->
                    PacketFolding.sendRaw(player, new ClientboundForgetLevelChunkPacket(new ChunkPos(slot))));
        }
        if (newC != null) {
            for (Cell n : newC.cells().values()) {
                Cell c = oldC == null ? null : oldC.cells().get(n.clientChunk());
                if (c == null || c.canonicalChunk() != n.canonicalChunk() || !c.clientToHome().equals(n.clientToHome())) {
                    long real = n.canonicalChunk();
                    if (v != null && oldC != null && oldC.byCanonical().containsKey(real)
                            && !player.connection.chunkSender.isPending(real)) {
                        v.extraCopies.add(n.clientChunk());
                    } else {
                        resend.add(real);
                    }
                    if (c == null) fresh++; else changed++;
                }
            }
        }
        com.spacemod.flight.TickWatch.viewRebuilds++;
        com.spacemod.flight.TickWatch.chunksForgotten += forgotten;
        com.spacemod.flight.TickWatch.chunksResent += changed;
        com.spacemod.flight.TickWatch.chunksNew += fresh;
        com.spacemod.flight.TickWatch.biggestRebuild = Math.max(com.spacemod.flight.TickWatch.biggestRebuild, forgotten + changed + fresh);
        if (forgotten + changed + fresh > 100 && com.spacemod.flight.FlightConfig.DIAGNOSTICS.get()) {
            com.spacemod.SpaceMod.LOGGER.info("[view] {}: big view rebuild ({}): {} chunks forgotten, {} changed, {} new | chart {} | centre {} -> {} | player at {} {} {}, riding {}",
                    player.getGameProfile().getName(), spacemod$why, forgotten, changed, fresh,
                    v == null ? "-" : v.builtKeyString(),
                    oldC == null ? "-" : new ChunkPos(oldC.centerClient()), newC == null ? "-" : new ChunkPos(newC.centerClient()),
                    String.format("%.1f", player.getX()), String.format("%.1f", player.getY()), String.format("%.1f", player.getZ()),
                    player.getVehicle() == null ? "nothing" : player.getVehicle().getType().toShortString());
        }

        // 3. Vanilla bookkeeping on real chunks (its forget packets are dropped by the rewriter).
        if (v != null) v.current = newC;
        old.forEach(pos -> {
            if (!view.contains(pos)) dropChunk(player, pos);
        });
        view.forEach(pos -> {
            if (!old.contains(pos) || resend.contains(pos.toLong())) this.markChunkPendingToSend(player, pos);
        });
        player.setChunkTrackingView(view);

        // 4. Keep real chunks seen through a seam/edge loaded and ticking (vanilla only loads
        //    around the player's real position).
        if (v != null) spacemod$updateTickets(player, v, newC);

        // 5. Entities whose copy moved with the new layout are re-sent where they now are.
        if (v != null && oldC != null && newC != null) PacketFolding.refreshEntities(player, v);
    }

    private void spacemod$updateTickets(ServerPlayer player, PlayerView v, ChartTrackingView view) {
        // Real chunks seen across a seam or turned edge: their real position can be far from the
        // player on the plane, so vanilla's player tickets don't reach them. Within the simulation
        // distance (in the player's view) they must be entity-ticking (level 31, distance 2), or
        // mobs there freeze; further out block-ticking is enough (level 32, distance 1).
        // Entity-ticking ones also go into the ticking tracker (forceTicks), which is what
        // "ticking" checks read (DistanceManager.inBlockTickingRange: Sable keeps a ship loaded
        // only there; random ticks too).
        // A player high above a round planet holds no vanilla player tickets (SpaceTickets), so
        // then every chunk in their view gets a chart ticket, including the ones drawn where they are.
        boolean all = com.spacemod.flight.SpaceTickets.isSuppressed(player);
        v.ticketsCoverAll = all;
        it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap want = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
        int sim = this.level.getServer() == null ? 10 : this.level.getServer().getPlayerList().getSimulationDistance();
        int pcx = Math.floorDiv((int) Math.floor(v.clientX), 16), pcz = Math.floorDiv((int) Math.floor(v.clientZ), 16);
        if (view != null) {
            // An identity cell can be on the far side of a face change from the
            // server player. ChunkHolder.getChunkToSend requires a ticking chunk,
            // so a FULL-only ticket can leave it loaded but never deliverable.
            boolean folded = view.cells().values().stream().anyMatch(c -> !c.isIdentity());
            for (Cell c : view.cells().values()) {
                if (c.isIdentity() && !all) {
                    if (folded) want.putIfAbsent(c.canonicalChunk(), 1);
                    continue;
                }
                long cc = c.clientChunk();
                int d = Math.max(Math.abs(ChunkPos.getX(cc) - pcx), Math.abs(ChunkPos.getZ(cc) - pcz));
                int dist = d <= sim ? 2 : 1;
                want.merge(c.canonicalChunk(), dist, Math::max);
            }
        }
        var source = this.level.getChunkSource();
        for (var it = v.tickets.long2IntEntrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            long k = e.getLongKey();
            int now = want.getOrDefault(k, -1);
            if (now != e.getIntValue()) {
                source.removeRegionTicket(Seam.CHART_TICKET, new ChunkPos(k), e.getIntValue(), player.getId(), e.getIntValue() == 2);
                it.remove();
            }
        }
        for (var e : want.long2IntEntrySet()) {
            long k = e.getLongKey();
            if (!v.tickets.containsKey(k)) {
                source.addRegionTicket(Seam.CHART_TICKET, new ChunkPos(k), e.getIntValue(), player.getId(), e.getIntValue() == 2);
                v.tickets.put(k, e.getIntValue());
            }
        }
    }
}
