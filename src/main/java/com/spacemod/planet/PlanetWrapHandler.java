package com.spacemod.planet;

import com.spacemod.seam.Alias;
import com.spacemod.seam.Seam;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

/**
 * Keeps every non-player entity at its one real place on the cube sphere.
 *
 *  - Past the east-west seam: moved one lap (X +- circumference).
 *  - Past a turned cube edge or a corner (into an unused area of the plane): moved onto the real
 *    face it walked onto, turned 90/180/270 degrees, using the same rule as collisions there.
 *    Riders move with it.
 *  - Spawned or loaded inside an unused area (filler terrain beside the edges, e.g. a mob from a
 *    filler structure): removed, it was never on real land. (Anything older there, e.g. a mob
 *    that stepped off a ship straddling an edge, is moved to its real place instead.)
 *  - Riding a Sable ship: left alone, it is in the ship's frame and moves with the ship.
 *
 * Every player sees the move as continuous motion: positions sent to them are drawn in their own
 * view. Players themselves (and anything carrying one) are moved silently when their movement
 * packets arrive (seam/PacketFolding), so they are skipped here.
 */
public final class PlanetWrapHandler {
    private PlanetWrapHandler() {}

    @SubscribeEvent
    public static void onEntityTick(EntityTickEvent.Post event) {
        Entity entity = event.getEntity();
        if (entity.isPassenger() || !(entity.level() instanceof ServerLevel level)) return;
        if (entity instanceof ServerPlayer || Seam.carriesPlayer(entity)) return;
        if (com.spacemod.compat.SableAdapter.aboard(entity)) return; // moves with its ship (see SableAdapter)
        Planet planet = Planets.round(level.dimension());
        if (planet == null || !Seam.foldableZ(entity.getZ())) return;
        Atlas atlas = Atlas.of(planet.circumference());

        int bx = (int) Math.floor(entity.getX()), bz = (int) Math.floor(entity.getZ());
        if (Alias.unused(atlas, bx, bz)) {
            Alias.Hit h = Alias.resolve(atlas, bx, bz);
            if (h == null) {
                // Deep in the unused area: nothing real it could belong to.
                if (entity.tickCount <= 2 && Alias.unused(atlas, (int) Math.floor(entity.xo), (int) Math.floor(entity.zo))) {
                    if (entity instanceof net.minecraft.world.entity.Mob) {
                        com.spacemod.SpaceMod.LOGGER.debug("[spacemod entities] {} #{} appeared deep in the unused area at {} {} and was removed",
                                entity.getType().toShortString(), entity.getId(), String.format("%.2f", entity.getX()), String.format("%.2f", entity.getZ()));
                    }
                    entity.discard();
                }
                return;
            }
            // Next to a turned edge (also something just placed or spawned there, e.g. by a spawn
            // egg used across the edge): move it onto the real face like anything walking across.
            // keep the exact offset inside the block
            double fx = entity.getX() - (bx + 0.5), fz = entity.getZ() - (bz + 0.5);
            RigidMap rot = new RigidMap(h.turns(), 0, 0);
            double tx = h.x() + 0.5 + rot.dx(fx, fz), tz = h.z() + 0.5 + rot.dz(fx, fz);
            // The real chunk across the edge can be far from here on the plane, so nothing may hold
            // it loaded for entities: moving the entity in then unloads it at once (it vanishes) or
            // leaves it frozen. Load it first (short ticket) and cross once it is ready.
            net.minecraft.world.level.ChunkPos dest = new net.minecraft.world.level.ChunkPos(
                    net.minecraft.core.BlockPos.containing(tx, entity.getY(), tz));
            if (!level.areEntitiesLoaded(dest.toLong())
                    || !level.getChunkSource().chunkMap.getDistanceManager().inEntityTickingRange(dest.toLong())) {
                level.getChunkSource().addRegionTicket(com.spacemod.seam.Seam.CROSSING_TICKET, dest, 2, dest);
                if (entity instanceof net.minecraft.world.entity.Mob && entity.tickCount % 20 == 0) {
                    com.spacemod.SpaceMod.LOGGER.debug("[spacemod entities] {} #{} waits at the edge for chunk {} (entities loaded {}, ticking {})",
                            entity.getType().toShortString(), entity.getId(), dest, level.areEntitiesLoaded(dest.toLong()),
                            level.getChunkSource().chunkMap.getDistanceManager().inEntityTickingRange(dest.toLong()));
                }
                return;
            }
            if (entity instanceof net.minecraft.world.entity.Mob) {
                com.spacemod.SpaceMod.LOGGER.debug("[spacemod entities] {} #{} crossed an edge: {} {} -> {} {} (turns {}), speed {}",
                        entity.getType().toShortString(), entity.getId(), String.format("%.2f", entity.getX()), String.format("%.2f", entity.getZ()),
                        String.format("%.2f", tx), String.format("%.2f", tz), h.turns(), entity.getDeltaMovement());
            }
            Seam.transfer(entity, entity.getX(), entity.getZ(), tx, tz, h.turns());
            if (entity instanceof net.minecraft.world.entity.Mob) {
                com.spacemod.seam.MobWatch.CROSSED.put(entity.getId(), level.players().isEmpty() ? 0 : level.players().get(0).tickCount);
                if (entity.isRemoved()) com.spacemod.SpaceMod.LOGGER.debug("[spacemod entities] #{} was removed by the crossing: {}", entity.getId(), entity.getRemovalReason());
            }
            replan(entity);
            return;
        }

        double dx = shiftIntoRange(entity.getX(), planet.circumference());
        if (dx != 0.0 && planet.sphere().inBand(entity.getZ())) {
            Seam.transfer(entity, entity.getX(), entity.getZ(), entity.getX() + dx, entity.getZ(), 0);
            replan(entity);
        }
    }

    /** A mob's path is in the coordinates it just left: drop it so its AI plans again from here. */
    private static void replan(Entity entity) {
        if (entity instanceof net.minecraft.world.entity.Mob mob) mob.getNavigation().stop();
        // Shulker bullets steer along block axes in the frame they left: pick a new heading here.
        if (entity instanceof net.minecraft.world.entity.projectile.ShulkerBullet b && !entity.isRemoved()) {
            ((com.spacemod.mixin.ShulkerBulletInvoker) b).spacemod$selectNextMoveDirection(null);
        }
    }

    /** The shift that brings an X back into [-C/2, C/2), or 0 if it is already inside. */
    static double shiftIntoRange(double x, int circumference) {
        double half = circumference / 2.0;
        if (x >= -half && x < half) return 0.0;
        return -circumference * Math.floor((x + half) / circumference);
    }
}
