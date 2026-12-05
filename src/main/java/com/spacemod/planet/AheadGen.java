package com.spacemod.planet;

import com.spacemod.SpaceMod;
import com.spacemod.flight.Flight;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.PlanetFrame;
import com.spacemod.planet.CubeSphere.Face;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Generates the ground ahead of fast craft first (Nov 29). Making new land runs at about 17-45
 * chunks a second here, while a low orbit crosses well over 100 a second of view, so over land
 * not yet generated the chunks came too late. The planet-wide pregeneration (Pregen) gets there
 * eventually, in its own order; this makes the land under where you are going first.
 *
 * Once a second, for every player over a round planet moving faster than FAST (riding a ship or
 * not), their path for the next LOOKAHEAD seconds is predicted as a free fall (Kepler, from where
 * they are and how they moved over the last second: an orbit or a ballistic arc; thrust shows up
 * on the next update), across cube faces. The chunks within RADIUS of the path's ground track are
 * queued, soonest first, and generated a few at a time with a ticket (Pregen's way), which is
 * dropped once each is done (it is saved and loads from disk when you get there). While this has
 * work, Pregen waits.
 *
 * Only land not made yet is queued: what pregeneration has done (Pregen.done) and anything loaded
 * this session is left to the normal loading, which keeps up from disk (chunk test, Nov 29). The
 * first version also loaded chunks already on disk early: 470 a second while orbiting, most of them
 * unloaded again at once, which filled the unload queue (4,000) and slowed every tick to 45 ms.
 */
public final class AheadGen {
    private AheadGen() {}

    public static final TicketType<ChunkPos> TICKET = TicketType.create("spacemod_ahead", Comparator.comparingLong(ChunkPos::toLong));
    private static final double FAST = 30.0, LOOKAHEAD = 45.0, STEP = 1.0;
    private static final int RADIUS = 6, TIMEOUT_TICKS = 600;

    private static final Map<UUID, Vec3> LAST = new HashMap<>();
    /** Chunks seen loaded this session (so they exist), per level. */
    private static final Map<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>, it.unimi.dsi.fastutil.longs.LongOpenHashSet> SEEN = new HashMap<>();

    @SubscribeEvent
    public static void onChunkLoad(net.neoforged.neoforge.event.level.ChunkEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel l && Planets.round(l.dimension()) != null)
            SEEN.computeIfAbsent(l.dimension(), k -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet()).add(event.getChunk().getPos().toLong());
    }

    /** True if this chunk may still have to be generated. */
    private static boolean notMade(ServerLevel l, long c) {
        var seen = SEEN.get(l.dimension());
        if (seen != null && seen.contains(c)) return false;
        Boolean done = Pregen.done(l, c);
        return done != null && !done;
    }
    /** Wanted chunks, soonest first (rebuilt each second). */
    private static final it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet QUEUE = new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet();
    private static final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap IN_FLIGHT = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
    private static ServerLevel level;
    private static int tick;
    /** For the chunk test and the log: done since the start, and in the last report window. */
    public static int done, made, timedOut;

    /** True while chunks ahead of a fast craft are queued or being made (Pregen holds back). */
    public static boolean busy() {
        return !QUEUE.isEmpty() || !IN_FLIGHT.isEmpty();
    }

    public static String status() {
        return String.format("ahead of fast craft: %d queued, %d in flight, %d done", QUEUE.size(), IN_FLIGHT.size(), done);
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        tick++;
        if (tick % 20 == 0) plan(server);
        work();
    }

    /** The paths of fast players, as chunks to make. */
    private static void plan(MinecraftServer server) {
        QUEUE.clear();
        ServerLevel planLevel = null;
        java.util.List<long[]> wanted = new java.util.ArrayList<>(); // {chunk, time step}
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            Vec3 at = p.position();
            Vec3 was = LAST.put(p.getUUID(), at);
            ServerLevel lvl = p.serverLevel();
            Planet planet = Planets.round(lvl.dimension());
            if (planet == null || was == null) continue;
            Vec3 v = at.subtract(was); // blocks in the last second
            double speed = Math.hypot(v.x, v.z);
            if (speed < FAST || v.length() > 2000) continue; // slow, or a seam / teleport
            PlanetFrame pf = Flight.frame(lvl);
            if (pf == null) continue;
            Atlas atlas = pf.atlas;
            Face face = null;
            for (Face f : Face.values()) if (atlas.contains(f, atlas.toHomeX(f, at.x), at.z)) { face = f; break; }
            if (face == null) continue;
            double t = Flight.time(lvl, 0);
            Kepler.State s0;
            try {
                s0 = pf.toInertial(face, atlas.toHomeX(face, at.x), at.y, at.z, v.x, v.y, v.z, t);
            } catch (RuntimeException e) {
                continue;
            }
            if (planLevel == null) planLevel = lvl;
            if (lvl != planLevel) continue; // one planet at a time (the first fast player's)
            for (double dt = STEP; dt <= LOOKAHEAD; dt += STEP) {
                Kepler.State s = Kepler.propagate(pf.mu, s0.r(), s0.v(), dt);
                if (s.r().length() < pf.radius - 64) break; // under the ground: it lands before
                PlanetFrame.Local l = pf.fromInertial(s.r(), s.v(), t + dt, null);
                int cx = (int) Math.floor(atlas.toCanonicalX(l.x()) / 16.0), cz = (int) Math.floor(l.z() / 16.0);
                for (int dx = -RADIUS; dx <= RADIUS; dx++)
                    for (int dz = -RADIUS; dz <= RADIUS; dz++)
                        if (dx * dx + dz * dz <= RADIUS * RADIUS)
                            wanted.add(new long[]{ChunkPos.asLong(atlas.toCanonicalChunkX(cx + dx), cz + dz), (long) (dt * 1000)});
            }
        }
        if (planLevel == null) {
            if (level != null && IN_FLIGHT.isEmpty()) level = null;
            return;
        }
        if (level != null && level != planLevel) release();
        level = planLevel;
        wanted.sort(Comparator.comparingLong(w -> w[1]));
        for (long[] w : wanted) {
            if (IN_FLIGHT.containsKey(w[0]) || QUEUE.contains(w[0])) continue;
            if (!notMade(level, w[0])) continue; // made already: loads from disk in time
            QUEUE.add(w[0]);
        }
    }

    private static void work() {
        if (level == null) return;
        var source = level.getChunkSource();
        var it = IN_FLIGHT.long2IntEntrySet().iterator();
        while (it.hasNext()) {
            var e = it.next();
            long c = e.getLongKey();
            boolean ready = source.getChunkNow(ChunkPos.getX(c), ChunkPos.getZ(c)) != null;
            boolean late = !ready && tick - e.getIntValue() > TIMEOUT_TICKS;
            if (ready || late) {
                ChunkPos cp = new ChunkPos(c);
                source.removeRegionTicket(TICKET, cp, 0, cp);
                it.remove();
                if (ready) {
                    done++;
                    if (source.getChunkNow(cp.x, cp.z) instanceof net.minecraft.world.level.chunk.LevelChunk lc) MapSurvey.record(level, lc);
                } else timedOut++;
            }
        }
        int parallel = com.spacemod.flight.FlightConfig.PREGEN_PARALLEL.get();
        while (IN_FLIGHT.size() < parallel && !QUEUE.isEmpty()) {
            long c = QUEUE.removeFirstLong();
            if (source.getChunkNow(ChunkPos.getX(c), ChunkPos.getZ(c)) != null) continue;
            ChunkPos cp = new ChunkPos(c);
            source.addRegionTicket(TICKET, cp, 0, cp);
            IN_FLIGHT.put(c, tick);
        }
        if (tick % 200 == 0 && busy()) SpaceMod.LOGGER.info("[ahead] {} ({} timed out)", status(), timedOut);
    }

    private static void release() {
        if (level == null) return;
        var source = level.getChunkSource();
        for (long c : IN_FLIGHT.keySet()) {
            ChunkPos cp = new ChunkPos(c);
            source.removeRegionTicket(TICKET, cp, 0, cp);
        }
        IN_FLIGHT.clear();
        QUEUE.clear();
    }

    @SubscribeEvent
    public static void onServerStopping(net.neoforged.neoforge.event.server.ServerStoppingEvent event) {
        release();
        level = null;
        LAST.clear();
        SEEN.clear();
        done = made = timedOut = 0;
    }
}
