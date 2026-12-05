package com.spacemod.planet.globe;

import com.spacemod.SpaceMod;
import com.spacemod.planet.Atlas;
import com.spacemod.planet.CubeSphere.Face;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.stream.IntStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The planet survey behind the distant-planet view: land height and biome on six face grids,
 * read straight from the world generator (the same density functions and biome source that build
 * the terrain, so it is the real world's continents and oceans), without generating or loading
 * any chunk.
 *
 * Levels 16, 32, 64, ... texels per face side are computed in that order on background threads
 * (worldgen sampling is thread-safe: vanilla's own worker threads do it all the time; nothing here
 * touches the level's chunks or entities). Each finished level is saved under the world's
 * data/spacemod_globe/ (per dimension, size and resolution) and sent to the players who asked,
 * face by face. After a restart the saved levels are read back instead of being sampled again.
 *
 * What a sample is: getBaseHeight with OCEAN_FLOOR_WG (top of the ground, water ignored) and the
 * noise biome at that height (or at sea level under water). It does not include surface rules,
 * trees or structures, so it is approximate; the client prefers its real explored map where it
 * has one.
 */
public final class GlobeSurvey {
    private GlobeSurvey() {}

    public static final int FIRST_RES = 16;
    public static final int MAX_RES = 256;
    private static final int MAGIC = 0x53474C42, VERSION = 1;

    private static final ForkJoinPool POOL = new ForkJoinPool(
            Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 3)),
            pool -> {
                ForkJoinWorkerThread t = ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(pool);
                t.setName("spacemod globe survey " + t.getPoolIndex());
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY);
                return t;
            }, null, false);
    private static final ExecutorService COORD = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "spacemod globe survey");
        t.setDaemon(true);
        return t;
    });

    /** One face grid level, all six faces. */
    record Grid(int res, int seaLevel, List<List<String>> palettes, short[][] heights, short[][] biomes) {}

    private static final Map<String, Grid> DONE = new ConcurrentHashMap<>();
    private static final Map<String, Job> JOBS = new ConcurrentHashMap<>();

    private static final class Job {
        final ServerLevel level;
        final Planet planet;
        final Map<UUID, Integer> players = new ConcurrentHashMap<>();
        boolean running;

        Job(ServerLevel level, Planet planet) {
            this.level = level;
            this.planet = planet;
        }

        int maxRes() {
            int m = FIRST_RES;
            for (int r : players.values()) m = Math.max(m, r);
            return m;
        }
    }

    private static String key(ServerLevel level, Planet planet) {
        return level.dimension().location() + "@" + planet.circumference();
    }

    public static void request(ServerPlayer player, GlobeNet.Request r) {
        // any round planet, not only the one the player is in: the space dimension draws the planet
        // its bubble orbits with the same globe (seamless hand-offs, Nov 28)
        net.minecraft.resources.ResourceLocation id = net.minecraft.resources.ResourceLocation.tryParse(r.dimension());
        ServerLevel level = id == null ? null : player.getServer().getLevel(
                net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, id));
        if (level == null) return;
        Planet planet = Planets.round(level.dimension());
        if (planet == null) return;
        int max = FIRST_RES;
        while (max * 2 <= Math.min(MAX_RES, r.maxRes())) max *= 2;
        String key = key(level, planet);
        // what is ready goes out now
        for (int res = FIRST_RES; res <= max; res *= 2) {
            Grid g = DONE.get(key + "@" + res);
            if (g != null) send(player, level, planet, g);
        }
        Job job = JOBS.computeIfAbsent(key, k -> new Job(level, planet));
        job.players.put(player.getUUID(), max);
        synchronized (job) {
            if (job.running) return;
            job.running = true;
        }
        COORD.execute(() -> run(key, job));
    }

    private static void run(String key, Job job) {
        try {
            for (int res = FIRST_RES; res <= job.maxRes(); res *= 2) {
                String k = key + "@" + res;
                if (DONE.containsKey(k)) continue;
                long t0 = System.nanoTime();
                Grid g = load(job.level, job.planet, res);
                boolean fromDisk = g != null;
                if (g == null) {
                    g = sample(job.level, job.planet, res);
                    save(job.level, job.planet, g);
                }
                DONE.put(k, g);
                double secs = (System.nanoTime() - t0) / 1e9;
                SpaceMod.LOGGER.info("[globe survey] {} {} x {} per face: {} in {} s{}", key, res, res,
                        fromDisk ? "read from the world's cache" : "sampled from the world generator",
                        String.format("%.2f", secs),
                        fromDisk ? "" : String.format(" (%.0f samples/s on %d threads)", 6.0 * res * res / secs, POOL.getParallelism()));
                final Grid done = g;
                final int resDone = res;
                MinecraftServer server = job.level.getServer();
                server.execute(() -> {
                    for (var e : job.players.entrySet()) {
                        if (e.getValue() < resDone) continue;
                        ServerPlayer p = server.getPlayerList().getPlayer(e.getKey());
                        // to whoever asked, wherever they are (a player in space asks for the planet below)
                        if (p != null) send(p, job.level, job.planet, done);
                    }
                });
            }
        } catch (Exception e) {
            SpaceMod.LOGGER.error("[globe survey] {} failed", key, e);
        } finally {
            synchronized (job) {
                job.running = false;
            }
        }
    }

    private static void send(ServerPlayer p, ServerLevel level, Planet planet, Grid g) {
        String dim = level.dimension().location().toString();
        for (int f = 0; f < 6; f++) {
            PacketDistributor.sendToPlayer(p, new GlobeNet.FaceData(dim, planet.circumference(), g.res(), f, g.seaLevel(),
                    g.palettes().get(f), g.heights()[f], g.biomes()[f]));
        }
    }

    // ------------------------------------------------------------------ sampling

    static Grid sample(ServerLevel level, Planet planet, int res) throws Exception {
        ChunkGenerator gen = level.getChunkSource().getGenerator();
        RandomState rs = level.getChunkSource().randomState();
        BiomeSource src = gen.getBiomeSource();
        Climate.Sampler sampler = rs.sampler();
        Atlas atlas = Atlas.of(planet.circumference());
        int size = atlas.size();
        int sea = gen.getSeaLevel();
        short[][] heights = new short[6][res * res];
        String[][] names = new String[6][res * res];
        POOL.submit(() -> IntStream.range(0, 6 * res).parallel().forEach(row -> {
            int f = row / res, j = row % res;
            Face face = Face.values()[f];
            for (int i = 0; i < res; i++) {
                int[] b = texelBlock(atlas, face, res, i, j);
                int h = gen.getBaseHeight(b[0], b[1], Heightmap.Types.OCEAN_FLOOR_WG, level, rs);
                int y = Math.max(h, sea);
                Holder<Biome> biome = src.getNoiseBiome(QuartPos.fromBlock(b[0]), QuartPos.fromBlock(y), QuartPos.fromBlock(b[1]), sampler);
                heights[f][j * res + i] = (short) h;
                names[f][j * res + i] = biome.unwrapKey().map(k -> k.location().toString()).orElse("minecraft:plains");
            }
        })).get();
        List<List<String>> palettes = new ArrayList<>(6);
        short[][] biomes = new short[6][res * res];
        for (int f = 0; f < 6; f++) {
            Map<String, Integer> idx = new LinkedHashMap<>();
            for (int t = 0; t < res * res; t++) biomes[f][t] = (short) (int) idx.computeIfAbsent(names[f][t], n -> idx.size());
            palettes.add(new ArrayList<>(idx.keySet()));
        }
        return new Grid(res, sea, palettes, heights, biomes);
    }

    /** Canonical block of texel (i, j) of a face grid (same rule on the client). */
    public static int[] texelBlock(Atlas atlas, Face face, int res, int i, int j) {
        double s = atlas.size();
        double hx = atlas.x0(face) + (i + 0.5) * s / res, hz = atlas.z0(face) + (j + 0.5) * s / res;
        return new int[]{atlas.toCanonicalBlockX((int) Math.floor(hx)), (int) Math.floor(hz)};
    }

    // ------------------------------------------------------------------ world cache

    private static Path file(ServerLevel level, Planet planet, int res) {
        String dim = level.dimension().location().toString().replace(':', '_').replace('/', '_');
        return level.getServer().getWorldPath(LevelResource.ROOT).resolve("data").resolve("spacemod_globe")
                .resolve(dim + "_c" + planet.circumference() + "_r" + res + ".bin.gz");
    }

    private static Grid load(ServerLevel level, Planet planet, int res) {
        Path p = file(level, planet, res);
        if (!Files.isRegularFile(p)) return null;
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(Files.newInputStream(p)))) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION || in.readInt() != planet.circumference() || in.readInt() != res) return null;
            int sea = in.readInt();
            List<List<String>> pals = new ArrayList<>(6);
            short[][] h = new short[6][res * res], b = new short[6][res * res];
            for (int f = 0; f < 6; f++) {
                int n = in.readInt();
                List<String> pal = new ArrayList<>(n);
                for (int i = 0; i < n; i++) pal.add(in.readUTF());
                pals.add(pal);
                for (int t = 0; t < res * res; t++) h[f][t] = in.readShort();
                for (int t = 0; t < res * res; t++) b[f][t] = in.readShort();
            }
            return new Grid(res, sea, pals, h, b);
        } catch (IOException e) {
            SpaceMod.LOGGER.warn("[globe survey] couldn't read {}: {}", p, e.toString());
            return null;
        }
    }

    private static void save(ServerLevel level, Planet planet, Grid g) {
        Path p = file(level, planet, g.res());
        try {
            Files.createDirectories(p.getParent());
            Path tmp = p.resolveSibling(p.getFileName() + ".tmp");
            try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(tmp)))) {
                out.writeInt(MAGIC);
                out.writeInt(VERSION);
                out.writeInt(planet.circumference());
                out.writeInt(g.res());
                out.writeInt(g.seaLevel());
                for (int f = 0; f < 6; f++) {
                    List<String> pal = g.palettes().get(f);
                    out.writeInt(pal.size());
                    for (String s : pal) out.writeUTF(s);
                    for (short v : g.heights()[f]) out.writeShort(v);
                    for (short v : g.biomes()[f]) out.writeShort(v);
                }
            }
            Files.move(tmp, p, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            SpaceMod.LOGGER.warn("[globe survey] couldn't save {}: {}", p, e.toString());
        }
    }

    /** A new world may be opened in the same game: forget everything from this one. */
    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        DONE.clear();
        JOBS.clear();
    }
}
