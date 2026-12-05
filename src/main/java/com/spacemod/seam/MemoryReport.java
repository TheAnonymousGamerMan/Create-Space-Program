package com.spacemod.seam;

import com.spacemod.SpaceMod;
import com.spacemod.worldgen.PendingWorldgen;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Once a minute on round planets: memory, chunk and queue counts, so a slow leak (or simply
 * running out of memory while flying fast over new land) shows up in the log before the game
 * runs out. When memory runs out, Minecraft's lighting worker can die without a crash and new
 * terrain stops loading, which looks like black chunks on the map.
 */
public final class MemoryReport {
    private MemoryReport() {}

    private static boolean warned;

    /**
     * What holds chunks loaded: tickets counted by type (with how many chunks carry one), plus the
     * unload queues. Nov 28: Overworld chunk holders grew 3,534 -> 12,575 in 7 min of low orbit with
     * one player (313 view chunks), and the Moon kept 2,641 with nobody there.
     */
    static String tickets(ServerLevel level) {
        try {
            Object cm = level.getChunkSource().chunkMap;
            Object dm = field(net.minecraft.server.level.ChunkMap.class, cm, "distanceManager");
            Object all = field(net.minecraft.server.level.DistanceManager.class, dm, "tickets");
            java.util.Map<String, int[]> byType = new java.util.TreeMap<>();
            if (all instanceof java.util.Map<?, ?> m) {
                for (Object set : m.values()) {
                    if (!(set instanceof Iterable<?> it)) continue;
                    for (Object t : it) {
                        String type = t instanceof net.minecraft.server.level.Ticket<?> tk ? tk.getType().toString() + "@" + tk.getTicketLevel() : String.valueOf(t);
                        byType.computeIfAbsent(type, k -> new int[1])[0]++;
                    }
                }
            }
            StringBuilder b = new StringBuilder();
            byType.forEach((k, v) -> b.append(k).append('=').append(v[0]).append(' '));
            for (String f : new String[]{"toDrop", "pendingUnloads"}) {
                Object o = field(net.minecraft.server.level.ChunkMap.class, cm, f);
                int n = o instanceof java.util.Collection<?> c ? c.size() : o instanceof java.util.Map<?, ?> mm ? mm.size()
                        : o instanceof it.unimi.dsi.fastutil.longs.LongSet ls ? ls.size() : -1;
                b.append("| ").append(f).append(' ').append(n).append(' ');
            }
            return b.toString().trim();
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "couldn't read: " + e;
        }
    }

    private static Object field(Class<?> c, Object o, String name) throws ReflectiveOperationException {
        java.lang.reflect.Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        int tick = event.getServer().getTickCount();
        if (tick % 1200 != 0) return;
        Runtime rt = Runtime.getRuntime();
        long used = (rt.totalMemory() - rt.freeMemory()) >> 20, max = rt.maxMemory() >> 20;
        StringBuilder sb = new StringBuilder();
        for (ServerLevel level : event.getServer().getAllLevels()) {
            if (Seam.planet(level) == null) continue;
            int tickets = 0;
            for (ServerPlayer p : level.players()) {
                PlayerView v = Seam.existingView(p);
                if (v != null) tickets += v.tickets.size();
            }
            PendingWorldgen pending = PendingWorldgen.existing(level);
            sb.append(String.format(" | %s: %d chunks loaded, %d chunk holders, %d view tickets, %d edge items waiting",
                    level.dimension().location(), level.getChunkSource().getLoadedChunksCount(),
                    level.getChunkSource().chunkMap.size(), tickets, pending == null ? 0 : pending.size()));
        }
        if (sb.isEmpty()) return;
        SpaceMod.LOGGER.info("[spacemod memory] heap {} / {} MB{}", used, max, sb);
        for (ServerLevel level : event.getServer().getAllLevels()) {
            if (Seam.planet(level) != null) SpaceMod.LOGGER.info("[spacemod memory]   {} tickets: {}", level.dimension().location(), tickets(level));
        }
        if (used > max * 0.85) {
            if (!warned) {
                SpaceMod.LOGGER.warn("[spacemod memory] memory nearly full: if terrain stops loading, give the game more memory (-Xmx)");
                warned = true;
            }
        } else {
            warned = false;
        }
    }
}
