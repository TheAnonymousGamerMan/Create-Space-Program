package com.spacemod.planet;

import com.spacemod.SpaceMod;
import com.spacemod.planet.CubeSphere.Face;
import it.unimi.dsi.fastutil.longs.Long2IntLinkedOpenHashMap;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import javax.annotation.Nullable;
import java.util.Comparator;
import java.util.function.Consumer;

/**
 * Generates every chunk of a round planet ahead of time (/spacemod pregen), so a ship crossing
 * the world at orbital speed only reads chunks from disk instead of generating terrain.
 *
 * Only real face chunks are visited (six faces of size/16 x size/16 chunks), not the unused gap
 * areas of the flat layout. A few chunks are kept in flight at once, each held by a ticket at
 * FULL level until it is generated, then released so it saves and unloads as usual. Progress is
 * saved (overworld data "spacemod_pregen"), so a stopped or interrupted run resumes where it was.
 */
public final class Pregen {
    private Pregen() {}

    public static final TicketType<ChunkPos> TICKET = TicketType.create("spacemod_pregen", Comparator.comparingLong(ChunkPos::toLong));
    private static final int TIMEOUT_TICKS = 1200;

    private static Job job;

    /** Progress bar shown to everyone while a planet is being generated. */
    private static ServerBossEvent bar;

    /**
     * Automatic pregeneration (config autoPregen): when the server starts (a new world, or one not
     * finished yet), generate each round planet's surface in the background, one planet after the
     * other, with a progress bar. Stopped by hand with /spacemod pregen stop: then not restarted
     * automatically for that planet until /spacemod pregen start.
     */
    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        autoNext(event.getServer());
    }

    /**
     * The round planets in the order automatic pregeneration takes them: the Sun last (Dec 6: it is
     * pregenerated too now, since its map is what the Sun shows in the sky and on the map; it is
     * four times the Overworld's area, so it waits for every planet). Was left out (Nov 30).
     */
    public static java.util.List<ServerLevel> autoOrder(MinecraftServer server) {
        java.util.List<ServerLevel> levels = new java.util.ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) if (Planets.round(level.dimension()) != null) levels.add(level);
        levels.sort(java.util.Comparator.comparingInt(l -> Planets.isSun(l.dimension()) ? 1 : 0));
        return levels;
    }

    /** How far the planet's automatic pregeneration has got: {chunks done, chunks in all}. */
    public static int[] progress(ServerLevel level) {
        Planet planet = Planets.round(level.dimension());
        if (planet == null) return new int[]{0, 0};
        return new int[]{Progress.get(level.getServer()).index(key(level, planet)), pregenChunks(Atlas.of(planet.circumference())).length};
    }

    private static void autoNext(MinecraftServer server) {
        if (!com.spacemod.flight.FlightConfig.AUTO_PREGEN.get() || job != null) return;
        Progress p = Progress.get(server);
        for (ServerLevel level : autoOrder(server)) {
            Planet planet = Planets.round(level.dimension());
            String key = key(level, planet);
            if (p.stoppedByHand(key)) continue;
            int total = faceChunks(Atlas.of(planet.circumference())).length;
            int all = pregenChunks(Atlas.of(planet.circumference())).length;
            if (p.index(key) >= total) {
                // generated before pregen recorded the map (MapSurvey, Nov 28): read it once
                String sk = key + SURVEY;
                if (p.index(sk) < total && !p.stoppedByHand(sk)) {
                    if (MapSurvey.regionKeys(server, level.dimension()).length > 0 && p.index(sk) == 0) {
                        p.set(sk, total); // already has a map (pregenerated with it)
                    } else {
                        job = new Job(level, faceChunks(Atlas.of(planet.circumference())), p.index(sk), PARALLEL_SURVEY,
                                c -> server.getPlayerList().broadcastSystemMessage(c, false), true);
                        SpaceMod.LOGGER.info("[pregen] {}: already generated but has no map; reading its {} chunks to make one (from {})", key, total, p.index(sk));
                        return;
                    }
                }
                if (p.index(key) >= all) continue; // faces and edge margins done
            }
            String msg = start(level, com.spacemod.flight.FlightConfig.PREGEN_PARALLEL.get(),
                    c -> server.getPlayerList().broadcastSystemMessage(c, false));
            SpaceMod.LOGGER.info("[pregen] automatic: {}", msg);
            return;
        }
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (bar != null && event.getEntity() instanceof ServerPlayer p) bar.addPlayer(p);
    }

    private static void updateBar() {
        Job j = job;
        if (j == null) return;
        if (bar == null) {
            bar = new ServerBossEvent(Component.empty(), BossEvent.BossBarColor.BLUE, BossEvent.BossBarOverlay.PROGRESS);
            for (ServerPlayer p : j.level.getServer().getPlayerList().getPlayers()) bar.addPlayer(p);
        }
        Planet planet = Planets.round(j.level.dimension());
        int done = j.saveIndex();
        double rate = j.recentRate();
        bar.setProgress((float) done / j.chunks.length);
        bar.setName(Component.literal(String.format((j.survey ? "Mapping" : "Generating") + " %s's surface: %.0f%%%s", planet == null ? "the planet" : planet.name(),
                100.0 * done / j.chunks.length, rate > 0 ? ", about " + duration((j.chunks.length - done) / rate) + " left" : "")));
    }

    private static void removeBar() {
        if (bar != null) { bar.removeAllPlayers(); bar = null; }
    }

    private static final class Job {
        final ServerLevel level;
        final long[] chunks;
        final int parallel;
        final Consumer<Component> report;
        final Long2IntLinkedOpenHashMap inFlight = new Long2IntLinkedOpenHashMap(); // chunk -> index
        final Long2IntLinkedOpenHashMap since = new Long2IntLinkedOpenHashMap();    // chunk -> tick added
        int next;
        int done;
        int skipped;
        int ticks;
        final long startedAt = System.currentTimeMillis();
        /** (time ms, done) samples for the recent rate, oldest first, about a minute's worth */
        final java.util.ArrayDeque<long[]> recent = new java.util.ArrayDeque<>();

        /** Chunks per second over the last minute (the whole run while it is younger). */
        double recentRate() {
            long now = System.currentTimeMillis();
            if (recent.isEmpty() || now - recent.peekLast()[0] >= 1000) recent.addLast(new long[]{now, done});
            while (recent.size() > 2 && now - recent.peekFirst()[0] > 60_000) recent.removeFirst();
            long[] first = recent.peekFirst();
            double secs = (now - first[0]) / 1000.0;
            if (secs < 5) { double all = (now - startedAt) / 1000.0; return all > 0 ? done / all : 0; }
            return (done - first[1]) / secs;
        }
        final int startIndex;

        /** Only reading chunks already made, to record the map (MapSurvey) of a planet generated without it. */
        final boolean survey;

        Job(ServerLevel level, long[] chunks, int start, int parallel, Consumer<Component> report, boolean survey) {
            this.survey = survey;
            this.level = level;
            this.chunks = chunks;
            this.next = start;
            this.startIndex = start;
            this.parallel = parallel;
            this.report = report;
        }

        int saveIndex() {
            int min = next;
            for (int i : inFlight.values()) min = Math.min(min, i);
            return min;
        }
    }

    /** Side of a pregen tile in chunks. */
    static final int TILE = 16;

    /**
     * Every real face chunk of a planet, in a fixed order: face by face, in 16x16-chunk tiles, row
     * by row inside a tile. Row by row across a whole face (the first version) was fine at 4096
     * (64-chunk rows, ~75 chunks/s) but at 16384 a row is 1024 chunks, so the half-generated
     * neighbours each chunk needs were long unloaded when the next row came round and got loaded
     * or made again: 8-17 chunks/s (Nov 27). Tiles keep the neighbours in memory.
     */
    public static long[] faceChunks(Atlas atlas) {
        int n = atlas.size() / 16;
        long[] out = new long[6 * n * n];
        int k = 0;
        for (Face f : Face.values()) {
            int cx0 = atlas.x0(f) >> 4, cz0 = atlas.z0(f) >> 4;
            for (int tz = 0; tz < n; tz += TILE) for (int tx = 0; tx < n; tx += TILE) {
                for (int dz = tz; dz < Math.min(n, tz + TILE); dz++) {
                    for (int dx = tx; dx < Math.min(n, tx + TILE); dx++) {
                        out[k++] = ChunkPos.asLong(atlas.toCanonicalChunkX(cx0 + dx), cz0 + dz);
                    }
                }
            }
        }
        return out;
    }

    /** Filler chunks generated around each face, out to this many chunks (covers render distance 12). */
    static final int MARGIN = 12;
    private static final java.util.Map<Integer, long[]> PREGEN = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * What pregeneration makes: every face chunk (faceChunks, same order, so saved progress keeps
     * its meaning), then the filler chunks within MARGIN chunks of each face.
     *
     * The filler next to a turned edge shows the land over the edge, so it is in view whenever a
     * player is near an edge, but it isn't a face chunk and wasn't pregenerated. Flying a low orbit
     * along an edge (Nov 28, 4096 world, ~50 m/s along x ~ 1700) then generated it live: 45-212 of
     * the 313 chunks in view not ready on the server for 30 s, the client showing 0-104 of 197.
     * Coming after the face chunks, a world already fully generated resumes at the margin.
     */
    public static long[] pregenChunks(Atlas atlas) {
        return PREGEN.computeIfAbsent(atlas.circumference(), c -> {
            long[] faces = faceChunks(atlas);
            it.unimi.dsi.fastutil.longs.LongOpenHashSet seen = new it.unimi.dsi.fastutil.longs.LongOpenHashSet(faces);
            it.unimi.dsi.fastutil.longs.LongArrayList out = new it.unimi.dsi.fastutil.longs.LongArrayList(faces);
            int n = atlas.size() / 16;
            for (Face f : Face.values()) {
                int cx0 = atlas.x0(f) >> 4, cz0 = atlas.z0(f) >> 4;
                for (int dz = -MARGIN; dz < n + MARGIN; dz++) for (int dx = -MARGIN; dx < n + MARGIN; dx++) {
                    if (dx >= 0 && dx < n && dz >= 0 && dz < n) continue;
                    long key = ChunkPos.asLong(atlas.toCanonicalChunkX(cx0 + dx), cz0 + dz);
                    if (seen.add(key)) out.add(key); // face chunks of the neighbours are already in
                }
            }
            SpaceMod.LOGGER.info("[pregen] circumference {}: {} face chunks + {} edge-margin chunks", c, faces.length, out.size() - faces.length);
            return out.toLongArray();
        });
    }

    public static String start(ServerLevel level, int parallel, Consumer<Component> report) {
        Planet planet = Planets.round(level.dimension());
        if (planet == null) return "This dimension isn't a round planet.";
        if (job != null) return "Already running: " + status();
        Atlas atlas = Atlas.of(planet.circumference());
        long[] chunks = pregenChunks(atlas);
        Progress p = Progress.get(level.getServer());
        String key = key(level, planet);
        int start = p.index(key);
        if (start >= chunks.length) {
            return String.format("%s is already fully generated (%d chunks). Use /spacemod pregen restart to go again.",
                    planet.name(), chunks.length);
        }
        p.setStoppedByHand(key, false);
        job = new Job(level, chunks, start, parallel, report, false);
        SpaceMod.LOGGER.info("[pregen] {}: {} chunks (faces and edge margins), starting at {} ({} at once)", key, chunks.length, start, parallel);
        return String.format("Generating %s: %d chunks (6 faces and their edge margins)%s, %d at a time. /spacemod pregen status, /spacemod pregen stop.",
                planet.name(), chunks.length, start > 0 ? String.format(", resuming at %d (%.0f%%)", start, 100.0 * start / chunks.length) : "", parallel);
    }

    public static String restart(ServerLevel level, int parallel, Consumer<Component> report) {
        Planet planet = Planets.round(level.dimension());
        if (planet == null) return "This dimension isn't a round planet.";
        if (job != null) return "Stop the running one first.";
        Progress.get(level.getServer()).set(key(level, planet), 0);
        return start(level, parallel, report);
    }

    public static String stop() {
        if (job == null) return "Nothing is being generated.";
        Planet sp = Planets.round(job.level.dimension());
        if (sp != null) Progress.get(job.level.getServer()).setStoppedByHand(jobKey(job), true);
        String s = finish(false);
        return "Stopped: " + s + " Run /spacemod pregen start to continue from here.";
    }

    public static String status() {
        if (job == null) return "Nothing is being generated.";
        Job j = job;
        int doneTotal = j.saveIndex();
        // over the last minute: the average since the start stayed low long after a slow first
        // minute (the globe survey runs then too), Nov 28
        double rate = j.recentRate();
        int left = j.chunks.length - doneTotal;
        return String.format("%d / %d chunks (%.1f%%), %.0f chunks/s (last minute), about %s left, %d in flight%s",
                doneTotal, j.chunks.length, 100.0 * doneTotal / j.chunks.length, rate,
                rate > 0 ? duration(left / rate) : "?", j.inFlight.size(),
                j.skipped > 0 ? ", " + j.skipped + " timed out" : "");
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        Job j = job;
        if (j == null) return;
        j.ticks++;
        var source = j.level.getChunkSource();
        // collect finished chunks (in order of starting; any order is fine)
        var it = j.inFlight.long2IntEntrySet().iterator();
        while (it.hasNext()) {
            var e = it.next();
            long c = e.getLongKey();
            int x = ChunkPos.getX(c), z = ChunkPos.getZ(c);
            boolean ready = source.getChunkNow(x, z) != null;
            boolean late = !ready && j.ticks - j.since.get(c) > TIMEOUT_TICKS;
            if (ready || late) {
                ChunkPos cp = new ChunkPos(c);
                source.removeRegionTicket(TICKET, cp, 0, cp);
                j.since.remove(c);
                it.remove();
                if (ready) {
                    j.done++;
                    // the world map from pregeneration (MapSurvey): this chunk's top colours
                    if (source.getChunkNow(x, z) instanceof net.minecraft.world.level.chunk.LevelChunk lc) MapSurvey.record(j.level, lc);
                }
                else {
                    j.skipped++;
                    SpaceMod.LOGGER.warn("[pregen] chunk {} {} not generated after {} s, skipped", x, z, TIMEOUT_TICKS / 20);
                }
            }
        }
        // start new ones
        // the ground ahead of fast craft goes first (AheadGen): no new ones meanwhile
        while (!AheadGen.busy() && j.inFlight.size() < j.parallel && j.next < j.chunks.length) {
            long c = j.chunks[j.next];
            ChunkPos cp = new ChunkPos(c);
            source.addRegionTicket(TICKET, cp, 0, cp);
            j.inFlight.put(c, j.next);
            j.since.put(c, j.ticks);
            j.next++;
        }
        if (j.ticks % 20 == 0) updateBar();
        if (j.ticks % 200 == 0) {
            Progress.get(j.level.getServer()).set(jobKey(j), j.saveIndex());
            String s = status();
            SpaceMod.LOGGER.info("[pregen] {}", s);
            if (j.ticks % 600 == 0) j.report.accept(Component.literal("[pregen] " + s));
        }
        if (j.inFlight.isEmpty() && j.next >= j.chunks.length) {
            String s = finish(true);
            j.report.accept(Component.literal("[pregen] Done: " + s));
            autoNext(j.level.getServer()); // the next planet, if any
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        if (job != null) finish(false);
    }

    /** Releases every ticket and saves progress. */
    private static String finish(boolean complete) {
        Job j = job;
        job = null;
        removeBar();
        var source = j.level.getChunkSource();
        int index = complete ? j.chunks.length : j.saveIndex();
        for (long c : j.inFlight.keySet()) {
            ChunkPos cp = new ChunkPos(c);
            source.removeRegionTicket(TICKET, cp, 0, cp);
        }
        Planet planet = Planets.round(j.level.dimension());
        if (planet != null) {
            Progress.get(j.level.getServer()).set(jobKey(j), index);
            // a full pregen recorded the map as it went: no map pass needed afterwards
            if (complete && !j.survey) Progress.get(j.level.getServer()).set(key(j.level, planet) + SURVEY, j.chunks.length);
        }
        double secs = (System.currentTimeMillis() - j.startedAt) / 1000.0;
        String s = String.format("%d / %d chunks (%.1f%%); this run generated or loaded %d in %s%s.",
                index, j.chunks.length, 100.0 * index / j.chunks.length, j.done, duration(secs),
                j.skipped > 0 ? ", " + j.skipped + " timed out and were skipped" : "");
        SpaceMod.LOGGER.info("[pregen] {} {}", complete ? "finished:" : "stopped:", s);
        return s;
    }

    private static final String SURVEY = "/survey";
    private static final int PARALLEL_SURVEY = 64;

    private static String jobKey(Job j) {
        Planet planet = Planets.round(j.level.dimension());
        return key(j.level, planet) + (j.survey ? SURVEY : "");
    }

    private static String key(ServerLevel level, Planet planet) {
        // "/tiles": progress is an index into faceChunks, whose order changed; a run saved in the old
        // order starts over (chunks already made only load, which is quick)
        return level.dimension().location() + "@" + planet.circumference() + "/tiles";
    }

    private static String duration(double secs) {
        if (secs < 90) return String.format("%.0f s", secs);
        if (secs < 5400) return String.format("%.0f min", secs / 60);
        return String.format("%.1f h", secs / 3600);
    }

    /** Saved progress per dimension and size: index of the first chunk not yet done. */
    public static final class Progress extends SavedData {
        static final String NAME = "spacemod_pregen";
        private final CompoundTag data = new CompoundTag();

        static Progress get(MinecraftServer server) {
            return server.overworld().getDataStorage().computeIfAbsent(
                    new SavedData.Factory<>(Progress::new, Progress::load, null), NAME);
        }

        static Progress load(CompoundTag tag, HolderLookup.Provider lookup) {
            Progress p = new Progress();
            p.data.merge(tag.getCompound("progress"));
            return p;
        }

        int index(String key) {
            return data.getInt(key);
        }

        void set(String key, int index) {
            data.putInt(key, index);
            setDirty();
        }

        boolean stoppedByHand(String key) {
            return data.getBoolean(key + "#stopped");
        }

        void setStoppedByHand(String key, boolean stopped) {
            data.putBoolean(key + "#stopped", stopped);
            setDirty();
        }

        @Override
        public CompoundTag save(CompoundTag tag, HolderLookup.Provider lookup) {
            tag.put("progress", data.copy());
            return tag;
        }
    }

    // ------------------------------------------------------------------ made already?

    private static String orderKey;
    private static it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap order;

    /**
     * Whether pregeneration has done this chunk (for AheadGen): its place in pregeneration's order
     * is before the saved progress (or the running job's). False for chunks not done yet; null for
     * chunks pregeneration doesn't cover (the unused land beside edges).
     */
    @Nullable
    public static Boolean done(ServerLevel level, long chunk) {
        Planet planet = Planets.round(level.dimension());
        if (planet == null) return null;
        String key = key(level, planet);
        if (!key.equals(orderKey)) {
            long[] all = pregenChunks(Atlas.of(planet.circumference()));
            order = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap(all.length);
            order.defaultReturnValue(-1);
            for (int i = 0; i < all.length; i++) order.putIfAbsent(all[i], i);
            orderKey = key;
        }
        int i = order.get(chunk);
        if (i < 0) return null;
        int progress = Progress.get(level.getServer()).index(key);
        Job j = job;
        if (j != null && j.level == level && !j.survey) progress = Math.max(progress, j.saveIndex());
        return i < progress;
    }

    @Nullable
    public static ServerLevel running() {
        return job == null ? null : job.level;
    }
}
