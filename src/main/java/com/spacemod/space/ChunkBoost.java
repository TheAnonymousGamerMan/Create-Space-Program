package com.spacemod.space;

import com.spacemod.SpaceMod;
import com.spacemod.seam.Seam;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * Faster chunk sending when a player needs many new chunks at once.
 *
 * Vanilla's PlayerChunkSender starts at 9 chunks a tick with one batch in flight and only speeds
 * up as the client reports how fast it copes.
 * - After a hand-off down to a planet, the ~625 chunks under an arriving ship took seconds and
 *   the ground showed holes (Nov 28). The destination chunks are already loaded on the server
 *   (HandOff prepares them), so for a few seconds after the move the sender runs at vanilla's own
 *   ceiling: 64 chunks a tick, several batches in flight.
 * - Flying fast low over a round planet (orbital speed, about 130 m/s here) crosses a new row of
 *   chunks every few ticks (Nov 28: "chunks don't really load fast enough at orbital speed"). While
 *   a player moves faster than FAST m/s the sender is kept up the same way.
 *
 * Every 5 s, for a fast player, a line says where chunks wait:
 * - not yet loaded on the server (generation or disk);
 * - loaded but not yet sent (sending rate);
 * - otherwise the client (see ChunkWatchClient's line: chunks received but not yet built).
 */
public final class ChunkBoost {
    private ChunkBoost() {}

    private static final double FAST = 30.0; // m/s
    private static final Map<UUID, Integer> LEFT = new HashMap<>();
    private static Field desired, maxBatches, pending;
    private static boolean failed;

    public static void boost(ServerPlayer p, int ticks) {
        LEFT.merge(p.getUUID(), ticks, Math::max);
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Pre event) {
        long now = event.getServer().getTickCount();
        if (now % 100 == 0) dropLeftoverPlayerTickets(event.getServer());
        if (now % 20 == 0) {
            for (ServerPlayer p : event.getServer().getPlayerList().getPlayers()) {
                var view = Seam.existingView(p);
                if (view == null) continue;
                double v = view.sampleTravel(p.getY());
                if (v > FAST) {
                    boost(p, 40);
                    if (now % 100 == 0) report(p, v);
                }
            }
        }
        if (LEFT.isEmpty() || failed) return;
        Iterator<Map.Entry<UUID, Integer>> it = LEFT.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Integer> e = it.next();
            ServerPlayer p = event.getServer().getPlayerList().getPlayer(e.getKey());
            if (p == null || e.getValue() <= 0) {
                it.remove();
                continue;
            }
            e.setValue(e.getValue() - 1);
            try {
                Object sender = p.connection.chunkSender;
                fields(sender);
                // the client's acknowledgements set the rate back each batch: set it again every tick
                if (desired.getFloat(sender) < 64.0F) desired.setFloat(sender, 64.0F);
                if (maxBatches.getInt(sender) < 8) maxBatches.setInt(sender, 8);
            } catch (ReflectiveOperationException | RuntimeException ex) {
                failed = true;
                SpaceMod.LOGGER.warn("[chunks] chunk send boost unavailable: {}", ex.toString());
            }
        }
    }

    private static void fields(Object sender) throws ReflectiveOperationException {
        if (desired != null) return;
        Class<?> c = sender.getClass();
        desired = c.getDeclaredField("desiredChunksPerTick");
        desired.setAccessible(true);
        maxBatches = c.getDeclaredField("maxUnacknowledgedBatches");
        maxBatches.setAccessible(true);
        pending = c.getDeclaredField("pendingChunks");
        pending.setAccessible(true);
    }

    private static Field playersPerChunk;

    /**
     * Vanilla keeps, per level, which players stand in which chunk (DistanceManager.playersPerChunk);
     * that is what its player tickets grow from. Nov 28 20:21-20:28: with the only player on the Moon
     * or in space, the Overworld still held 68 player tickets (3,692 chunks loaded), and after leaving
     * the Moon it kept 3 (999 chunks): entries left behind by a hand-off. They add up over a session
     * (12,575 Overworld chunks loaded, Nov 28 20:09). Every 5 s, a player listed in a level they are
     * not in is taken out of it the vanilla way.
     */
    @SuppressWarnings("unchecked")
    private static void dropLeftoverPlayerTickets(net.minecraft.server.MinecraftServer server) {
        try {
            if (playersPerChunk == null) {
                playersPerChunk = net.minecraft.server.level.DistanceManager.class.getDeclaredField("playersPerChunk");
                playersPerChunk.setAccessible(true);
            }
            for (ServerLevel level : server.getAllLevels()) {
                var dm = level.getChunkSource().chunkMap.getDistanceManager();
                var map = (it.unimi.dsi.fastutil.longs.Long2ObjectMap<? extends java.util.Set<ServerPlayer>>) playersPerChunk.get(dm);
                java.util.List<Object[]> stale = new java.util.ArrayList<>();
                for (var e : map.long2ObjectEntrySet()) {
                    for (ServerPlayer p : e.getValue()) if (p.level() != level || p.isRemoved() && server.getPlayerList().getPlayer(p.getUUID()) != p) stale.add(new Object[]{e.getLongKey(), p});
                }
                for (Object[] x : stale) {
                    long k = (Long) x[0];
                    ServerPlayer p = (ServerPlayer) x[1];
                    dm.removePlayer(net.minecraft.core.SectionPos.of(new ChunkPos(k), 0), p);
                }
                if (!stale.isEmpty()) SpaceMod.LOGGER.info("[chunks] {}: took out {} leftover player entr{} ({}) for players no longer there",
                        level.dimension().location(), stale.size(), stale.size() == 1 ? "y" : "ies",
                        stale.stream().map(x -> ((ServerPlayer) x[1]).getScoreboardName()).distinct().toList());
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            SpaceMod.LOGGER.warn("[chunks] leftover player ticket check failed: {}", e.toString());
            playersPerChunk = null;
        }
    }

    /** How many chunks a level still lists the player in (vanilla's playersPerChunk), for tests. */
    @SuppressWarnings("unchecked")
    public static int entriesFor(ServerLevel level, UUID player) {
        try {
            if (playersPerChunk == null) {
                playersPerChunk = net.minecraft.server.level.DistanceManager.class.getDeclaredField("playersPerChunk");
                playersPerChunk.setAccessible(true);
            }
            var map = (it.unimi.dsi.fastutil.longs.Long2ObjectMap<? extends java.util.Set<ServerPlayer>>) playersPerChunk.get(level.getChunkSource().chunkMap.getDistanceManager());
            int n = 0;
            for (var set : map.values()) for (ServerPlayer p : set) if (p.getUUID().equals(player)) n++;
            return n;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return -1;
        }
    }

    private static java.lang.reflect.Method visible;

    /**
     * For the chunks in view that aren't ready: how far each has got, counted by (ticket level,
     * latest status). Level 33 or lower means something asked for the whole chunk; "no holder" means
     * nothing has asked yet; a status short of "full" is loading or generation still going.
     */
    private static String notReadyDetail(ServerPlayer p, ServerLevel level) {
        try {
            if (visible == null) {
                visible = net.minecraft.server.level.ChunkMap.class.getDeclaredMethod("getVisibleChunkIfPresent", long.class);
                visible.setAccessible(true);
            }
            Map<String, Integer> kinds = new java.util.TreeMap<>();
            Object map = level.getChunkSource().chunkMap;
            java.util.List<ChunkPos> todo = new java.util.ArrayList<>();
            p.getChunkTrackingView().forEach(cp -> { if (level.getChunkSource().getChunkNow(cp.x, cp.z) == null) todo.add(cp); });
            for (ChunkPos cp : todo) {
                Object h = visible.invoke(map, cp.toLong());
                String k;
                if (!(h instanceof net.minecraft.server.level.ChunkHolder ch)) k = "no holder";
                else {
                    var st = ch.getLatestStatus();
                    k = "level " + ch.getTicketLevel() + " " + (st == null ? "nothing yet" : st.toString());
                }
                kinds.merge(k, 1, Integer::sum);
            }
            return kinds.isEmpty() ? "" : " | not ready: " + kinds;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return " | not-ready detail failed: " + e;
        }
    }

    private static void report(ServerPlayer p, double v) {
        try {
            ServerLevel level = p.serverLevel();
            int[] n = new int[3]; // in view, not FULL, FULL but not sendable
            p.getChunkTrackingView().forEach(cp -> {
                n[0]++;
                if (level.getChunkSource().getChunkNow(cp.x, cp.z) == null) n[1]++;
                else if (level.getChunkSource().chunkMap.getChunkToSend(cp.toLong()) == null) n[2]++;
            });
            Object sender = p.connection.chunkSender;
            fields(sender);
            int waiting = ((java.util.Collection<?>) pending.get(sender)).size();
            var view = com.spacemod.seam.Seam.existingView(p);
            String detail = (view == null ? "" : " | ahead tickets " + view.predictedChunks
                    + " | waiting copies " + view.extraCopies.size() + " | repeat copies avoided " + view.copiesSkipped
                    + " | swaps waiting " + view.swaps.size() + ", paired " + view.swaps.paired
                    + ", expired " + view.swaps.expired + ", nearby clears " + view.swaps.approached + " | send us/chunk " + Math.round(view.microsPerChunk)
                    + " | rotation hits " + com.spacemod.seam.ChunkRotation.cacheHits()
                    + ", misses " + com.spacemod.seam.ChunkRotation.cacheMisses()) + notReadyDetail(p, level);
            ChunkPos at = p.chunkPosition();
            SpaceMod.LOGGER.info("[chunks] {} {} m/s over {} at chunk {} {}: {} chunks in view, {} not loaded on the server yet, {} loaded but not sendable, {} pending in sender (target {} a tick, {} batches in flight max){}",
                    p.getScoreboardName(), Math.round(v), level.dimension().location(), at.x, at.z, n[0], n[1], n[2], waiting,
                    desired.getFloat(sender), maxBatches.getInt(sender), LEFT.containsKey(p.getUUID()) ? ", boosted" : "");
            SpaceMod.LOGGER.info("[chunks]   server tick {} ms (average){}", String.format("%.1f", level.getServer().getAverageTickTimeNanos() / 1e6), detail);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            SpaceMod.LOGGER.info("[chunks] report failed: {}", ex.toString());
        }
    }
}
