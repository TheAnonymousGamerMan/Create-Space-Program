package com.spacemod.flight;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import org.joml.Vector3dc;

import java.util.Comparator;

/**
 * Keeps a piloted spacecraft's own chunks loaded and ticking.
 *
 * A seated player's position is in the ship's plot (Sable), so vanilla's player tickets sit far
 * from the ship's real position and don't cover it. Sable puts away any ship whose chunk is not in
 * the ticking tracker (DistanceManager.inBlockTickingRange), which dismounts the pilot. While a
 * pilot is sending input (they are seated at the flight computer), the ship holds one ticking
 * region ticket on the chunk under its centre (5 x 5 chunks ticking). It follows the ship and is
 * dropped as soon as nobody pilots it, so unmanned orbiters still get put away and nothing along
 * the route stays loaded.
 */
public final class PilotTickets {
    private PilotTickets() {}

    public static final TicketType<ChunkPos> TICKET = TicketType.create("spacemod_pilot", Comparator.comparingLong(ChunkPos::toLong));
    private static final int DISTANCE = 3;
    /** Input packets arrive every client tick while seated; this long without one means no pilot. */
    private static final int PILOT_TIMEOUT_TICKS = 40;

    static void update(ServerLevel level, Craft c, Vector3dc pos, long now, boolean seated) {
        boolean piloted = seated || c.pilot != null && now - c.lastInputTick <= PILOT_TIMEOUT_TICKS;
        long want = piloted ? ChunkPos.asLong((int) Math.floor(pos.x()) >> 4, (int) Math.floor(pos.z()) >> 4) : Long.MIN_VALUE;
        if (want == c.ticketChunk) return;
        if (FlightConfig.DIAGNOSTICS.get() && (c.ticketChunk == Long.MIN_VALUE) != (want == Long.MIN_VALUE)) {
            com.spacemod.SpaceMod.LOGGER.info("[flight] pilot ticket {} at chunk {} {}", piloted ? "on" : "off",
                    piloted ? ChunkPos.getX(want) : ChunkPos.getX(c.ticketChunk), piloted ? ChunkPos.getZ(want) : ChunkPos.getZ(c.ticketChunk));
        }
        release(level, c);
        if (piloted) {
            ChunkPos cp = new ChunkPos(want);
            level.getChunkSource().addRegionTicket(TICKET, cp, DISTANCE, cp, true);
            c.ticketChunk = want;
        }
    }

    static void release(ServerLevel level, Craft c) {
        if (c.ticketChunk == Long.MIN_VALUE) return;
        ChunkPos cp = new ChunkPos(c.ticketChunk);
        level.getChunkSource().removeRegionTicket(TICKET, cp, DISTANCE, cp, true);
        c.ticketChunk = Long.MIN_VALUE;
    }
}
