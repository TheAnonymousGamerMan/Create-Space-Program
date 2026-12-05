package com.spacemod.seam;

import com.spacemod.SpaceMod;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * Debugging mobs near edges: every 2 s, the mobs within about 24 blocks of each player (in their
 * view), with their real position and where they are sent in the player's view. The client logs
 * its own list (CornerRender.watchMobs) to compare.
 */
public final class MobWatch {
    private MobWatch() {}

    /** Mobs that crossed an edge, with the tick (of the first player seen) they did. */
    private static int traces;

    public static final java.util.Map<Integer, Integer> CROSSED = new java.util.concurrent.ConcurrentHashMap<>();

    @SubscribeEvent
    public static void onLeave(net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide() || !CROSSED.containsKey(event.getEntity().getId())) return;
        net.minecraft.world.entity.Entity e = event.getEntity();
        SpaceMod.LOGGER.debug("[mob watch] #{} {} left the level at {} {} {}: {}", e.getId(), e.getType().toShortString(),
                String.format("%.1f", e.getX()), String.format("%.1f", e.getY()), String.format("%.1f", e.getZ()), e.getRemovalReason());
        if (traces++ < 5) SpaceMod.LOGGER.debug("[mob watch] (who removed it)", new Throwable());
    }

    @SubscribeEvent
    public static void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || player.tickCount % 40 != 0) return;
        PlayerView v = Seam.existingView(player);
        if (v == null || v.current == null) return;
        int pcx = Math.floorDiv((int) Math.floor(v.clientX), 16), pcz = Math.floorDiv((int) Math.floor(v.clientZ), 16);
        List<String> out = new ArrayList<>();
        java.util.Set<Long> done = new java.util.HashSet<>();
        for (Cell c : v.current.cells().values()) {
            long cc = c.clientChunk();
            if (Math.abs(ChunkPos.getX(cc) - pcx) > 2 || Math.abs(ChunkPos.getZ(cc) - pcz) > 2) continue;
            if (!done.add(ChunkPos.asLong(c.canonicalX(), c.canonicalZ()))) continue;
            AABB box = new AABB(c.canonicalX() * 16.0, -64, c.canonicalZ() * 16.0, c.canonicalX() * 16.0 + 16, 320, c.canonicalZ() * 16.0 + 16);
            for (Mob m : player.serverLevel().getEntitiesOfClass(Mob.class, box)) {
                Cell drawn = PacketFolding.cellOrOwn(v, m.getX(), m.getZ());
                double cx = drawn.clientX(v.atlas, m.getX(), m.getZ()), cz = drawn.clientZ(v.atlas, m.getX(), m.getZ());
                if (Math.hypot(cx - v.clientX, cz - v.clientZ) > 24) continue;
                out.add(String.format("#%d %s real %.1f %.1f -> client %.1f %.1f%s", m.getId(), m.getType().toShortString(),
                        m.getX(), m.getZ(), cx, cz, v.entityMaps.containsKey(m.getId()) ? "" : " (never sent to the player)"));
            }
        }
        // chunks right around the player (in their view) that mobs can't tick in
        List<String> cold = new ArrayList<>();
        var dm = player.serverLevel().getChunkSource().chunkMap.getDistanceManager();
        for (Cell c : v.current.cells().values()) {
            long cc = c.clientChunk();
            if (Math.abs(ChunkPos.getX(cc) - pcx) > 2 || Math.abs(ChunkPos.getZ(cc) - pcz) > 2) continue;
            long real = ChunkPos.asLong(c.canonicalX(), c.canonicalZ());
            boolean ticking = dm.inEntityTickingRange(real), loaded = player.serverLevel().areEntitiesLoaded(real);
            if (!ticking || !loaded) cold.add(new ChunkPos(real) + "(" + c.face() + (ticking ? "" : " not ticking") + (loaded ? "" : " entities not loaded")
                    + (v.tickets.containsKey(real) ? " ticket " + v.tickets.get(real) : " no ticket") + ")");
        }
        if (!cold.isEmpty()) SpaceMod.LOGGER.debug("[mob watch] chunks next to the player where mobs freeze: {}", String.join(", ", cold));
        // mobs that crossed an edge recently: where are they now?
        for (var it = CROSSED.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            if (player.tickCount - e.getValue() > 200) { it.remove(); continue; }
            net.minecraft.world.entity.Entity m = player.serverLevel().getEntity(e.getKey());
            SpaceMod.LOGGER.debug("[mob watch] crossed #{}: {}", e.getKey(), m == null ? "gone from the level (unloaded or removed)"
                    : String.format("at %.1f %.1f, removed %s, chunk ticking %s", m.getX(), m.getZ(), m.getRemovalReason(),
                    dm.inEntityTickingRange(m.chunkPosition().toLong())));
        }
        if (!out.isEmpty()) SpaceMod.LOGGER.debug("[mob watch] server: player client {} {}: {}",
                String.format("%.1f", v.clientX), String.format("%.1f", v.clientZ), String.join("; ", out));
    }
}
