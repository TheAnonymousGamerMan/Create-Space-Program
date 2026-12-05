package com.spacemod.planet;

import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.CanContinueSleepingEvent;
import net.neoforged.neoforge.event.entity.player.CanPlayerSleepEvent;
import net.neoforged.neoforge.event.entity.player.PlayerSpawnPhantomsEvent;

/**
 * Beds under the local night (Nov 29). On a round planet you can lie down when the Sun is down
 * where the bed is (not when vanilla's world clock says night), and you wake when it rises there.
 * When everyone sleeps nothing is skipped (user's choice: the Sun and the planets run on the
 * game's tick count, so skipping would move every orbit): you wake up, still at night. Beds still
 * set your spawn and reset phantoms' insomnia.
 */
public final class LocalBeds {
    private LocalBeds() {}

    @SubscribeEvent
    public static void onTrySleep(CanPlayerSleepEvent event) {
        var player = event.getEntity();
        Boolean day = LocalSun.isDayAt(player.level(), event.getPos().getX() + 0.5, event.getPos().getZ() + 0.5);
        if (day == null) return;
        Player.BedSleepingProblem now = event.getProblem();
        if (day) {
            // also over vanilla's "monsters nearby" (world clock at night): the reason is the Sun
            if (now == null || now == Player.BedSleepingProblem.NOT_SAFE) event.setProblem(Player.BedSleepingProblem.NOT_POSSIBLE_NOW);
        } else if (now == Player.BedSleepingProblem.NOT_POSSIBLE_NOW) {
            // vanilla stopped at "day" before its monster check: do that one here
            Vec3 c = Vec3.atBottomCenterOf(event.getPos());
            boolean monsters = !player.isCreative() && !player.level().getEntitiesOfClass(Monster.class,
                    new AABB(c.x - 8, c.y - 5, c.z - 8, c.x + 8, c.y + 5, c.z + 8), m -> m.isPreventingPlayerRest(player)).isEmpty();
            event.setProblem(monsters ? Player.BedSleepingProblem.NOT_SAFE : null);
        }
    }

    @SubscribeEvent
    public static void onKeepSleeping(CanContinueSleepingEvent event) {
        var e = event.getEntity();
        Boolean day = LocalSun.isDayAt(e.level(), e.getX(), e.getZ());
        if (day != null) event.setContinueSleeping(!day);
    }

    /** Phantoms only come where it is dark (local darkening 5 or more); vanilla's sky check still applies. */
    @SubscribeEvent
    public static void onPhantoms(PlayerSpawnPhantomsEvent event) {
        var p = event.getEntity();
        if (Planets.round(p.level().dimension()) == null) return;
        if (LocalSun.skyDarken(p.level(), p.getX(), p.getZ()) < 5) event.setResult(PlayerSpawnPhantomsEvent.Result.DENY);
    }
}
