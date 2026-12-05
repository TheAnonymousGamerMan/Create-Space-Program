package com.spacemod.planet;

import com.spacemod.SpaceMod;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Portal;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.EntityTravelToDimensionEvent;
import net.neoforged.neoforge.event.level.BlockEvent;

/**
 * No Nether portals (Dec 5): the Nether is a planet now, reached by ship. Lighting an obsidian
 * frame makes ordinary fire, not a portal (vanilla's portal check, through NeoForge's portal
 * spawn event, is refused), and any nether portal block left over from an older world takes
 * nobody anywhere (the trip to or from the Nether through it is cancelled). End portals are
 * untouched.
 */
public final class NetherRules {
    private NetherRules() {}

    /** Portals off: kept as a constant so the test can say what it expects. */
    public static final boolean PORTALS = false;

    @SubscribeEvent
    public static void onPortalSpawn(BlockEvent.PortalSpawnEvent event) {
        if (!PORTALS) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onTravel(EntityTravelToDimensionEvent event) {
        if (PORTALS) return;
        Entity e = event.getEntity();
        boolean nether = event.getDimension().equals(Level.NETHER) || e.level().dimension().equals(Level.NETHER);
        if (nether && byNetherPortal(e)) {
            event.setCanceled(true);
            if (e.tickCount % 100 == 0) SpaceMod.LOGGER.info("[nether] {}: nether portals take nobody anywhere now (the Nether is a planet: fly there)", e.getName().getString());
        }
    }

    /** Whether the entity is going through a nether portal (not a hand-off, a command or an End portal). */
    static boolean byNetherPortal(Entity e) {
        var p = e.portalProcess;
        return p != null && p.isSamePortal((Portal) Blocks.NETHER_PORTAL);
    }
}
