package com.spacemod.flight;

import com.spacemod.planet.Planets;
import net.minecraft.server.level.ServerPlayer;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Vanilla loads (and generates) the server's whole view distance around every player through
 * DistanceManager's player tickets, whatever is sent to that player. High above a round planet
 * (spaceViewY), players are left out of those tickets (DistanceManagerMixin); the chunks their
 * planet view shows still load through its own chart tickets (sized by the reduced view).
 *
 * DistanceManager.addPlayer / removePlayer always come in pairs (old section out, new section
 * in), so a player skipped on the way in is skipped on the way out.
 */
public final class SpaceTickets {
    private SpaceTickets() {}

    private static final Map<ServerPlayer, Boolean> SUPPRESSED = Collections.synchronizedMap(new WeakHashMap<>());

    /** DistanceManager.addPlayer: true to skip it. */
    public static boolean skipAdd(ServerPlayer player) {
        boolean skip = FlightConfig.SPACE_SUPPRESS_PLAYER_TICKETS.get()
                && Planets.round(player.level().dimension()) != null
                && Flight.worldY(player) > FlightConfig.SPACE_VIEW_Y.get();
        if (skip) SUPPRESSED.put(player, Boolean.TRUE);
        else SUPPRESSED.remove(player);
        return skip;
    }

    /** DistanceManager.removePlayer: true to skip it (the player was never added). */
    public static boolean skipRemove(ServerPlayer player) {
        return SUPPRESSED.remove(player) != null;
    }

    public static boolean isSuppressed(ServerPlayer player) {
        return SUPPRESSED.containsKey(player);
    }
}
