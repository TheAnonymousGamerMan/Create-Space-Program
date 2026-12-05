package com.spacemod.seam;

import com.spacemod.SpaceMod;
import com.spacemod.planet.Atlas;
import com.spacemod.planet.Frames;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;

/**
 * No mobs in the filler (the unused land beside turned edges, generated only so the terrain over
 * the edge continues smoothly). Nov 29, life test: four chickens 130 blocks into the filler beside
 * E1, from terrain generation's animal step (ChunkGenerator.spawnOriginalMobs). EdgeDecoration
 * only catches entities added during decoration, so these were never moved or dropped; the margin
 * pregeneration had just made thousands of filler chunks.
 *  - Terrain generation: a mob placed in the filler is refused (after EdgeDecoration has recorded
 *    any that decoration adds, which it re-creates on the real face). The real face's own chunks
 *    get their own animals.
 *  - Loading: a mob saved deep in the filler (more than 16 blocks in) that isn't persistent is not
 *    added back. Name-tagged or otherwise persistent mobs are kept (and logged).
 */
public final class FillerMobs {
    private FillerMobs() {}

    private static int dropped, refused;

    /** WorldGenRegion.addFreshEntity: true = don't add it. */
    public static boolean refuse(WorldGenRegion region, Entity e) {
        if (!(e instanceof Mob) || e.getVehicle() != null) return false;
        Atlas a = Alias.atlas(region.getLevel());
        if (a == null || !Alias.unused(a, e.getBlockX(), e.getBlockZ())) return false;
        if (++refused % 50 == 1) SpaceMod.LOGGER.info("[filler mobs] refused {} generated in the filler at {} {} ({} so far)",
                e.getType().toShortString(), e.getBlockX(), e.getBlockZ(), refused);
        return true;
    }

    @SubscribeEvent
    public static void onJoin(EntityJoinLevelEvent event) {
        if (!event.loadedFromDisk() || event.getLevel().isClientSide() || !(event.getEntity() instanceof Mob m)) return;
        Level level = event.getLevel();
        Atlas a = Alias.atlas(level);
        if (a == null || !Alias.unused(a, m.getBlockX(), m.getBlockZ())) return;
        double[] depth = new double[1];
        Frames.toReal(a, m.getX(), m.getZ(), depth);
        if (depth[0] <= 16) return; // near an edge: the alias rules move it onto the face
        if (m.isPersistenceRequired()) {
            SpaceMod.LOGGER.info("[filler mobs] kept persistent {} {} blocks into the filler at {} {}", m.getType().toShortString(), Math.round(depth[0]), m.getBlockX(), m.getBlockZ());
            return;
        }
        event.setCanceled(true);
        if (++dropped % 20 == 1) SpaceMod.LOGGER.info("[filler mobs] dropped {} saved {} blocks into the filler at {} {} ({} so far)",
                m.getType().toShortString(), Math.round(depth[0]), m.getBlockX(), m.getBlockZ(), dropped);
    }
}
