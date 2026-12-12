package com.spacemod.client.map;

import com.spacemod.planet.Atlas;
import com.spacemod.planet.Chart;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.planet.RigidMap;
import com.spacemod.planet.TruePosition;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.level.storage.LevelResource;

import javax.annotation.Nullable;
import java.nio.file.Path;

/**
 * Records what the client has loaded into the {@link MapStore}, in real coordinates.
 *
 * Each loaded client chunk is mapped to its real chunk with the player's view as the server
 * last described it (TruePosition -> Chart). Chunks are skipped when that mapping could be
 * stale (description older than 2 s, the player far from where the server had them, e.g. just
 * after a teleport, or the description changed less than one update ago), and chunks behind a
 * corner (two edges away: a second view of land recorded where it really is). Each column is
 * shaded toward real north-of-the-face, so recorded tiles look the same whichever way the
 * player's view was turned.
 */
public final class MapRecorder {
    private MapRecorder() {}

    private static final int CHUNKS_PER_TICK = 12;
    private static final long RERECORD_MS = 20_000;

    private static MapStore store;
    private static String storeKey;
    private static final Long2LongOpenHashMap recordedAt = new Long2LongOpenHashMap(); // real chunk -> time
    private static TruePosition lastDescription;
    private static long describedSince;
    private static int ring;

    /** The store for the current world and planet (null off round planets). */
    @Nullable
    public static MapStore store() {
        return store;
    }

    public static void onClientTick() {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        Planet planet = level == null ? null : Planets.round(level.dimension());
        String key = planet == null ? null : worldName(mc) + "/" + level.dimension().location().toString().replace(':', '_');
        if (key == null || !key.equals(storeKey)) {
            close();
            if (key != null) {
                store = new MapStore(mc.gameDirectory.toPath().resolve("spacemod_maps").resolve(worldName(mc))
                        .resolve(level.dimension().location().toString().replace(':', '_')), planet.circumference());
                storeKey = key;
            }
        }
        if (store == null || player == null) return;
        MapSurveyClient.tick(store, level);
        store.save(false);
        if (player.tickCount % 40 == 0) store.upgradeOne(); // tiles saved before averaged levels existed

        TruePosition t = TruePosition.fresh();
        if (t == null) return;
        if (!t.equals(lastDescription)) {
            boolean sameView = lastDescription != null && lastDescription.home().equals(t.home())
                    && lastDescription.r() == t.r() && lastDescription.tx() == t.tx() && lastDescription.tz() == t.tz()
                    && lastDescription.cornerX() == t.cornerX() && lastDescription.cornerZ() == t.cornerZ()
                    && lastDescription.divider() == t.divider();
            if (!sameView) describedSince = System.currentTimeMillis();
            lastDescription = t;
        }
        if (System.currentTimeMillis() - describedSince < 300) return;            // view just changed
        if (Math.hypot(player.getX() - t.clientX(), player.getZ() - t.clientZ()) > 48) return; // stale (teleport)
        Atlas atlas = Atlas.of(planet.circumference());
        Chart chart = t.chart(atlas);
        if (chart == null) return;

        // scan loaded chunks around the player ring by ring, a few per tick
        int pcx = player.getBlockX() >> 4, pcz = player.getBlockZ() >> 4;
        int radius = mc.options.getEffectiveRenderDistance();
        long now = System.currentTimeMillis();
        int done = 0, tries = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        while (done < CHUNKS_PER_TICK && tries < 400) {
            tries++;
            ring = (ring + 1) % ringSize(radius);
            int[] d = ringOffset(ring);
            int ccx = pcx + d[0], ccz = pcz + d[1];
            if (!MapColours.loaded(level, ccx, ccz)) continue;
            Chart.Placement p = chart.placeChunk(ccx, ccz);
            if (p.crossings() >= 2) continue; // behind a corner: a second view
            RigidMap m = p.clientToHome();
            int hx = m.chunkX(ccx, ccz), hz = m.chunkZ(ccx, ccz);
            if (!atlas.contains(p.face(), hx * 16 + 8, hz * 16 + 8)) continue;
            long real = ChunkPos.asLong(atlas.toCanonicalChunkX(hx), hz);
            if (now - recordedAt.getOrDefault(real, 0L) < RERECORD_MS) continue;
            if (!record(level, pos, m, atlas, ccx, ccz)) { // looks empty: try again in 5 s
                recordedAt.put(real, now - RERECORD_MS + 5_000);
                continue;
            }
            store.updateLevels(ChunkPos.getX(real), ChunkPos.getZ(real));
            recordedAt.put(real, now);
            done++;
        }
    }

    /** Chunks not recorded because they looked empty (logged now and then). */
    private static int skippedEmpty;
    private static final it.unimi.dsi.fastutil.longs.LongOpenHashSet emptyChunks = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
    private static final List<String> emptyExamples = new ArrayList<>();
    private static long lastSkipLog;

    /**
     * Copies one client chunk into the store at its real place. Returns false (and records
     * nothing) if the chunk looks empty: a chunk with no ground at all is one whose data isn't
     * usable yet, never real land on a planet, and saving it would paint the map black.
     */
    private static boolean record(ClientLevel level, BlockPos.MutableBlockPos pos, RigidMap clientToHome, Atlas atlas, int ccx, int ccz) {
        // "north" of the real face (its -Z) as a client direction, for shading
        RigidMap toClient = clientToHome.inverse();
        int nx = (int) Math.round(toClient.dx(0, -1)), nz = (int) Math.round(toClient.dz(0, -1));
        int[] colours = new int[256];
        int solid = 0;
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int c = MapColours.column(level, pos, ccx * 16 + lx, ccz * 16 + lz, nx, nz);
                if (c == MapColours.UNLOADED) return false;
                colours[lz * 16 + lx] = c;
                if (c != MapColours.VOID) solid++;
            }
        }
        long now0 = System.currentTimeMillis();
        if (MapColours.missingHeights > 0 && now0 - lastSkipLog > 60_000 && com.spacemod.client.globe.GlobeConfig.DIAGNOSTIC_LOGS.get()) {
            com.spacemod.SpaceMod.LOGGER.info("[map] {} columns had no surface height and were scanned instead; {} empty-looking tries",
                    MapColours.missingHeights, skippedEmpty);
            lastSkipLog = now0;
        }
        if (solid == 0) {
            skippedEmpty++;
            long realChunk = ChunkPos.asLong(atlas.toCanonicalChunkX(clientToHome.chunkX(ccx, ccz)), clientToHome.chunkZ(ccx, ccz));
            if (emptyChunks.add(realChunk) && emptyExamples.size() < 4) {
                int bx = ccx * 16 + 8, bz = ccz * 16 + 8;
                var chunk = level.getChunk(ccx, ccz);
                int h = chunk.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, 8, 8);
                int sec = chunk.getHighestFilledSectionIndex();
                pos.set(bx, h, bz);
                emptyExamples.add("client chunk " + ccx + "," + ccz + " = real chunk " + ChunkPos.getX(realChunk) + "," + ChunkPos.getZ(realChunk)
                        + " (turns " + clientToHome.r + "; " + chunk.getClass().getSimpleName()
                        + ", surface height " + h + " in world " + level.getMinBuildHeight() + ".." + level.getMaxBuildHeight()
                        + ", highest section with blocks " + (sec < 0 ? "none" : String.valueOf(chunk.getSectionYFromSectionIndex(sec) * 16))
                        + ", block there via level " + level.getBlockState(pos) + " / via chunk " + chunk.getBlockState(pos) + ")");
            }
            long now = System.currentTimeMillis();
            if (now - lastSkipLog > 60_000 && com.spacemod.client.globe.GlobeConfig.DIAGNOSTIC_LOGS.get()) {
                com.spacemod.SpaceMod.LOGGER.info("[map] {} different chunks looked empty (not recorded, retried every 5 s), e.g. {}; {} columns had no surface height and {} a height above the world (both scanned instead)",
                        emptyChunks.size(), emptyExamples, MapColours.missingHeights, MapColours.badHeights);
                lastSkipLog = now;
            }
            return false;
        }
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int c = colours[lz * 16 + lx];
                if (c == MapColours.VOID) continue; // a hole in this column's data, not land
                int x = ccx * 16 + lx, z = ccz * 16 + lz;
                int rx = atlas.toCanonicalBlockX(clientToHome.blockX(x, z)), rz = clientToHome.blockZ(x, z);
                store.put(rx, rz, c);
            }
        }
        return true;
    }

    /** Number of chunk offsets with Chebyshev distance <= radius. */
    private static int ringSize(int radius) {
        return (2 * radius + 1) * (2 * radius + 1);
    }

    /** The i-th chunk offset in order of growing distance (0 = centre), square spiral. */
    private static int[] ringOffset(int i) {
        if (i == 0) return new int[]{0, 0};
        int k = (int) Math.ceil((Math.sqrt(i + 1) - 1) / 2); // ring number
        int start = (2 * k - 1) * (2 * k - 1);           // first index of ring k
        int j = i - start, side = 2 * k;
        if (j < side) return new int[]{k, -k + 1 + j};
        j -= side;
        if (j < side) return new int[]{k - 1 - j, k};
        j -= side;
        if (j < side) return new int[]{-k, k - 1 - j};
        j -= side;
        return new int[]{-k + 1 + j, -k};
    }

    private static String worldName(Minecraft mc) {
        if (mc.getSingleplayerServer() != null) {
            Path root = mc.getSingleplayerServer().getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
            return "local_" + clean(root.getFileName().toString());
        }
        var server = mc.getCurrentServer();
        return server != null ? "server_" + clean(server.ip) : "unknown";
    }

    private static String clean(String s) {
        return s.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /** Saves and forgets the current store (leaving a world or planet). */
    public static void close() {
        if (store != null) store.close();
        store = null;
        storeKey = null;
        recordedAt.clear();
        emptyChunks.clear();
        emptyExamples.clear();
        lastDescription = null;
    }
}
