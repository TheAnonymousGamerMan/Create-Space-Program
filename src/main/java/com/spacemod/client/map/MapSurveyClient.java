package com.spacemod.client.map;

import com.spacemod.SpaceMod;
import com.spacemod.planet.MapSurvey;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.neoforge.network.PacketDistributor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;

/**
 * Fills the world map from the server's pregeneration survey ({@link MapSurvey}): every 30 s it
 * asks which regions the server has surveyed (and how many chunks each), fetches the ones that grew
 * since last time, one at a time, and writes their colours into the map store only where this
 * player hasn't explored (explored blocks are newer and kept). What was taken from each region is
 * remembered in survey.txt beside the tiles.
 */
public final class MapSurveyClient {
    private MapSurveyClient() {}

    private static MapStore forStore;
    private static final Long2IntOpenHashMap seeded = new Long2IntOpenHashMap();
    private static final ArrayDeque<long[]> wanted = new ArrayDeque<>(); // {key, count}
    private static long askedAt, requestAt;
    private static boolean waiting;

    static {
        MapSurvey.clientSummary = MapSurveyClient::onSummary;
        MapSurvey.clientRegion = MapSurveyClient::onRegion;
    }

    /** Called every client tick while a map store is active. */
    static void tick(MapStore store, ClientLevel level) {
        long now = System.currentTimeMillis();
        if (store != forStore) {
            forStore = store;
            seeded.clear();
            wanted.clear();
            waiting = false;
            askedAt = 0;
            load(store.dir());
        }
        if (now - askedAt > 30_000 && wanted.isEmpty() && !waiting) {
            askedAt = now;
            PacketDistributor.sendToServer(new MapSurvey.SummaryRequest(level.dimension().location()));
        }
        if (!waiting && !wanted.isEmpty()) {
            long[] w = wanted.peekFirst();
            waiting = true;
            requestAt = now;
            PacketDistributor.sendToServer(new MapSurvey.RegionRequest(level.dimension().location(), (int) (w[0] >> 32), (int) w[0]));
        }
        if (waiting && now - requestAt > 20_000) waiting = false; // lost: ask again
    }

    private static void onSummary(MapSurvey.Summary s) {
        MapStore store = forStore;
        if (store == null || !sameDimension(s.dimension())) return;
        wanted.clear();
        for (int i = 0; i < s.keys().length; i++) {
            if (s.counts()[i] > seeded.getOrDefault(s.keys()[i], 0)) wanted.add(new long[]{s.keys()[i], s.counts()[i]});
        }
        if (!wanted.isEmpty()) SpaceMod.LOGGER.info("[map survey] {} of {} surveyed regions are new or grew: fetching", wanted.size(), s.keys().length);
    }

    private static void onRegion(MapSurvey.RegionData d) {
        waiting = false;
        MapStore store = forStore;
        if (store == null || !sameDimension(d.dimension())) return;
        long key = ((long) d.rx() << 32) ^ (d.rz() & 0xFFFFFFFFL);
        wanted.removeIf(w -> w[0] == key);
        if (d.deflated().length == 0) return;
        byte[] raw = new byte[MapSurvey.REGION * MapSurvey.REGION];
        try {
            MapSurvey.inflate(d.deflated(), raw);
        } catch (Exception e) {
            SpaceMod.LOGGER.warn("[map survey] region {} {}: {}", d.rx(), d.rz(), e.toString());
            return;
        }
        int x0 = d.rx() * MapSurvey.REGION, z0 = d.rz() * MapSurvey.REGION, filled = 0;
        boolean[] chunkTouched = new boolean[32 * 32];
        for (int lz = 0; lz < MapSurvey.REGION; lz++) {
            for (int lx = 0; lx < MapSurvey.REGION; lx++) {
                int b = raw[lz * MapSurvey.REGION + lx] & 0xFF;
                if (b == 0) continue;
                int x = x0 + lx, z = z0 + lz;
                if (store.colour(x, z) != 0) continue; // explored by the player: keep theirs
                MapColor c = MapColor.byId(b >> 2);
                if (c == MapColor.NONE) continue;
                store.put(x, z, c.calculateRGBColor(MapColor.Brightness.byId(b & 3)));
                chunkTouched[(lz >> 4) * 32 + (lx >> 4)] = true;
                filled++;
            }
        }
        for (int i = 0; i < chunkTouched.length; i++) {
            if (chunkTouched[i]) store.updateLevels(Math.floorDiv(x0, 16) + (i % 32), Math.floorDiv(z0, 16) + (i / 32));
        }
        seeded.put(key, d.count());
        save(store.dir());
        SpaceMod.LOGGER.info("[map survey] region {} {}: {} blocks filled from the server's survey", d.rx(), d.rz(), filled);
    }

    private static boolean sameDimension(net.minecraft.resources.ResourceLocation id) {
        var mc = net.minecraft.client.Minecraft.getInstance();
        return mc.level != null && mc.level.dimension().location().equals(id);
    }

    private static void load(Path dir) {
        Path f = dir.resolve("survey.txt");
        if (!Files.exists(f)) return;
        try {
            for (String line : Files.readAllLines(f)) {
                String[] p = line.trim().split(" ");
                if (p.length == 3) seeded.put(((long) Integer.parseInt(p[0]) << 32) ^ (Integer.parseInt(p[1]) & 0xFFFFFFFFL), Integer.parseInt(p[2]));
            }
        } catch (Exception e) {
            SpaceMod.LOGGER.warn("[map survey] could not read {}: {}", f, e.toString());
        }
    }

    private static void save(Path dir) {
        StringBuilder b = new StringBuilder();
        for (var e : seeded.long2IntEntrySet()) {
            b.append((int) (e.getLongKey() >> 32)).append(' ').append((int) e.getLongKey()).append(' ').append(e.getIntValue()).append('\n');
        }
        try {
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("survey.txt"), b.toString());
        } catch (Exception e) {
            SpaceMod.LOGGER.warn("[map survey] could not save survey.txt: {}", e.toString());
        }
    }
}
