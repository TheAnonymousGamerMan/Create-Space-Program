package com.spacemod.flight;

import com.spacemod.SpaceMod;
import com.spacemod.planet.Planets;
import com.spacemod.seam.PlayerView;
import com.spacemod.seam.Seam;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Chunk loading while flying high: every 5 s, while a player on a round planet is above
 * spaceViewY, logs what the server loads and generates, and what each such player is sent,
 * so the reduced view in space can be checked on the server side.
 */
public final class ChunkStats {
    private ChunkStats() {}

    private static final Map<ServerLevel, int[]> COUNTS = new ConcurrentHashMap<>(); // {loaded, generated}

    @SubscribeEvent
    public static void onChunkLoad(ChunkEvent.Load event) {
        if (!(event.getLevel() instanceof ServerLevel level) || Planets.round(level.dimension()) == null) return;
        int[] c = COUNTS.computeIfAbsent(level, k -> new int[2]);
        c[0]++;
        if (event.isNewChunk()) c[1]++;
    }

    static void tick(ServerLevel level) {
        if (level.getGameTime() % 100 != 0) return;
        int[] c = COUNTS.computeIfAbsent(level, k -> new int[2]);
        StringBuilder players = new StringBuilder();
        double spaceY = FlightConfig.SPACE_VIEW_Y.get();
        for (ServerPlayer p : level.players()) {
            double y = Flight.worldY(p);
            if (y <= spaceY) continue;
            PlayerView v = Seam.existingView(p);
            int cells = v == null || v.current == null ? -1 : v.current.cells().size();
            int tickets = v == null ? -1 : v.tickets.size();
            players.append(String.format(" | %s at Y %.0f: chunks in their view %d, chart tickets %d, vanilla player tickets %s",
                    p.getGameProfile().getName(), y, cells, tickets, SpaceTickets.isSuppressed(p) ? "suppressed" : "active"));
        }
        if (!players.isEmpty()) {
            SpaceMod.LOGGER.info("[flight chunks] last 5 s: {} chunks loaded ({} newly generated); level has {} loaded; server view distance {}, space view distance {}{}",
                    c[0], c[1], level.getChunkSource().getLoadedChunksCount(), level.getServer().getPlayerList().getViewDistance(),
                    FlightConfig.SPACE_VIEW_DISTANCE.get(), players);
        }
        c[0] = c[1] = 0;
    }
}
