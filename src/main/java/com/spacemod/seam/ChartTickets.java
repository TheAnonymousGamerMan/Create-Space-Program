package com.spacemod.seam;

import com.spacemod.planet.ChartMotion;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

/** Drops a player's chart tickets (chunks kept ticking across edges for them) when they leave. */
public final class ChartTickets {
    private ChartTickets() {}

    // FULL only. Tickets expire even on a sudden stop, logout or dimension change.
    private static final TicketType<Integer> AHEAD = TicketType.create("spacemod_chart_ahead", Integer::compareTo, 12);

    private static void anticipate(ServerPlayer player, PlayerView v) {
        double dx = v.clientX - v.sampleX, dz = v.clientZ - v.sampleZ;
        v.sampleX = v.clientX;
        v.sampleZ = v.clientZ;
        v.predictedChunks = 0;
        if (v.current == null || v.ticketsCoverAll) return;
        int budget = ChunkBudget.ahead(player.server.getAverageTickTimeNanos() / 1e6);
        if (budget == 0) return;
        var target = ChartMotion.predict(v.chart, v.clientX, v.clientZ, dx, dz);
        if (target == null) return;
        int cx = (int) Math.floor(target.x() / 16), cz = (int) Math.floor(target.z() / 16);
        int radius = v.current.viewDistance();
        boolean sameLayout = target.chart().key().equals(v.builtKey);
        if (sameLayout && v.current.centerClient() == ChunkPos.asLong(cx, cz)) return;

        // Only warm the new leading strip. Visit the centre first and deduplicate
        // real chunks shared by two client positions near a corner.
        var queued = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        for (int i = 0; i <= 2 * (radius + 1); i++) {
            int x = cx + (i % 2 == 0 ? i / 2 : -(i + 1) / 2);
            for (int z = cz - radius - 1; z <= cz + radius + 1; z++) {
                if (!ChunkTrackingView.isWithinDistance(cx, cz, radius, x, z, true)) continue;
                if (sameLayout && v.current.cells().containsKey(ChunkPos.asLong(x, z))) continue;
                var placement = target.chart().placeChunk(x, z);
                if (!placement.resolved()) continue;
                var map = placement.clientToHome();
                int hx = v.atlas.toCanonicalChunkX(map.chunkX(x, z)), hz = map.chunkZ(x, z);
                if (!Seam.foldableZ(hz * 16.0) || v.current.contains(hx, hz)
                        || !queued.add(ChunkPos.asLong(hx, hz))) continue;
                v.level.getChunkSource().addRegionTicket(AHEAD, new ChunkPos(hx, hz), 0, player.getId());
                if (++v.predictedChunks >= budget) return;
            }
        }
    }

    public static void release(ServerPlayer player) {
        PlayerView v = Seam.existingView(player);
        if (v == null || v.tickets.isEmpty()) return;
        ServerLevel level = v.level;
        for (var e : v.tickets.long2IntEntrySet()) {
            level.getChunkSource().removeRegionTicket(Seam.CHART_TICKET, new ChunkPos(e.getLongKey()), e.getIntValue(), player.getId(), e.getIntValue() == 2);
        }
        v.tickets.clear();
    }

    /** Every server tick: players seated in a ship keep their chunk view following them (SableAdapter.followSeated). */
    @SubscribeEvent
    public static void onServerTick(net.neoforged.neoforge.event.tick.ServerTickEvent.Post event) {
        for (ServerPlayer p : event.getServer().getPlayerList().getPlayers()) {
            if (p.isPassenger()) com.spacemod.compat.SableAdapter.followSeated(p);
            PlayerView v = Seam.existingView(p);
            if (v == null) continue;
            if (v.swaps.size() != 0) {
                v.swaps.flush(p.tickCount, v.clientChunk(), slot -> PacketFolding.sendRaw(p,
                        new net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket(new ChunkPos(slot))));
            }
            if (p.tickCount % 4 == 0) anticipate(p, v);
        }
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer p) release(p);
    }

    @SubscribeEvent
    public static void onChangeDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        // the view of the old level is replaced; its tickets were on the old level
        if (event.getEntity() instanceof ServerPlayer p) release(p);
    }
}
