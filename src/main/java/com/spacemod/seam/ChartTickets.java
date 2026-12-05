package com.spacemod.seam;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

/** Drops a player's chart tickets (chunks kept ticking across edges for them) when they leave. */
public final class ChartTickets {
    private ChartTickets() {}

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
