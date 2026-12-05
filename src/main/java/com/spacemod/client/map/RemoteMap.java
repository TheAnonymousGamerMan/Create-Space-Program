package com.spacemod.client.map;

import com.spacemod.planet.MapSurvey;
import com.spacemod.planet.MapTiles;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Another planet's map, fetched from the server's pregen survey (MapTiles) in levels of detail:
 * the whole planet at 16 blocks a pixel up front, single regions at 4 and 1 block a pixel as the
 * view asks for them. Read by the map's drawing threads (colour), filled on the main thread
 * (packets), requests sent from the main thread (pump).
 */
public final class RemoteMap {
    private static final int REGION = MapSurvey.REGION;
    private static final int MAX_IN_FLIGHT = 8, CAP4 = 400, CAP1 = 40;
    private static final Map<String, RemoteMap> BY_DIM = new HashMap<>();
    private static Object connection;

    static {
        MapTiles.clientOverview = RemoteMap::onOverview;
        MapTiles.clientTile = RemoteMap::onTile;
    }

    public static RemoteMap of(ResourceKey<Level> dim) {
        Object conn = Minecraft.getInstance().getConnection();
        if (conn != connection) {
            connection = conn;
            BY_DIM.clear();
        }
        return BY_DIM.computeIfAbsent(dim.location().toString(), k -> new RemoteMap(dim));
    }

    final ResourceKey<Level> dim;
    private final Map<Long, int[]> l16 = new HashMap<>(), l4 = new HashMap<>(), l1 = new HashMap<>();
    private final ArrayDeque<Long> order4 = new ArrayDeque<>(), order1 = new ArrayDeque<>();
    private final Set<Long> none4 = new java.util.HashSet<>(), none1 = new java.util.HashSet<>();
    private final Set<Long> want4 = ConcurrentHashMap.newKeySet(), want1 = ConcurrentHashMap.newKeySet();
    private final Map<Long, Long> inFlight = new HashMap<>(); // level-tagged key -> sent at
    private long overviewAsked;
    /** Bumps whenever data arrives (the picture should be redrawn). */
    public int version;

    private RemoteMap(ResourceKey<Level> dim) {
        this.dim = dim;
    }

    private static long key(int rx, int rz) {
        return ((long) rx << 32) ^ (rz & 0xFFFFFFFFL);
    }

    /**
     * Colour (0xRRGGBB, 0 = nothing known) at a canonical block, at the wanted detail (1, 4 or 16
     * blocks a pixel) or the best coarser one there is; missing detail is noted for pump().
     * Called from drawing threads while the main thread waits for them.
     */
    public int colour(int bx, int bz, int level) {
        int rx = Math.floorDiv(bx, REGION), rz = Math.floorDiv(bz, REGION);
        int lx = bx - rx * REGION, lz = bz - rz * REGION;
        long k = key(rx, rz);
        int[] a16 = l16.get(k);
        if (a16 == null) return 0; // nothing surveyed there (or the overview isn't in yet)
        if (level <= 1) {
            int[] a = l1.get(k);
            if (a != null) return a[lz * REGION + lx];
            if (!none1.contains(k)) want1.add(k);
        }
        if (level <= 4) {
            int[] a = l4.get(k);
            if (a != null) return a[(lz >> 2) * (REGION / 4) + (lx >> 2)];
            if (!none4.contains(k)) want4.add(k);
        }
        return a16[(lz >> 4) * MapTiles.OVERVIEW_N + (lx >> 4)];
    }

    /** Main thread, once a frame while shown: ask for the overview and the detail last wanted. */
    public void pump() {
        long now = System.currentTimeMillis();
        // again every 2 minutes: the map may still be filling in (pregen, or the map pass)
        if ((l16.isEmpty() && now - overviewAsked > 30_000) || now - overviewAsked > 120_000) {
            overviewAsked = now;
            PacketDistributor.sendToServer(new MapTiles.OverviewRequest(dim.location()));
        }
        inFlight.values().removeIf(t -> now - t > 10_000);
        send(want1, 1, now);
        send(want4, 4, now);
    }

    /** A new picture is being drawn: what it lacks replaces what the last one lacked. */
    public void beginFill() {
        want1.clear();
        want4.clear();
    }

    private void send(Set<Long> want, int level, long now) {
        Iterator<Long> it = want.iterator();
        while (inFlight.size() < MAX_IN_FLIGHT && it.hasNext()) {
            long k = it.next();
            if (level == 1 ? (l1.containsKey(k) || none1.contains(k)) : (l4.containsKey(k) || none4.contains(k))) {
                it.remove();
                continue;
            }
            long tag = k * 2 + (level == 1 ? 1 : 0);
            if (inFlight.containsKey(tag)) continue;
            inFlight.put(tag, now);
            PacketDistributor.sendToServer(new MapTiles.TileRequest(dim.location(), level, (int) (k >> 32), (int) k));
        }
    }

    private static int[] toInts(byte[] raw, int n) {
        int[] out = new int[n];
        for (int i = 0; i < n; i++) out[i] = (raw[i * 3] & 0xFF) << 16 | (raw[i * 3 + 1] & 0xFF) << 8 | (raw[i * 3 + 2] & 0xFF);
        return out;
    }

    private static void onOverview(MapTiles.OverviewData d) {
        RemoteMap m = BY_DIM.get(d.dimension().toString());
        if (m == null) return;
        int each = MapTiles.OVERVIEW_N * MapTiles.OVERVIEW_N;
        byte[] raw = new byte[d.keys().length * each * 3];
        try {
            MapSurvey.inflate(d.deflated(), raw);
        } catch (Exception e) {
            return;
        }
        for (int i = 0; i < d.keys().length; i++) {
            byte[] one = new byte[each * 3];
            System.arraycopy(raw, i * each * 3, one, 0, one.length);
            m.l16.put(d.keys()[i], toInts(one, each));
        }
        m.version++;
    }

    private static void onTile(MapTiles.TileData d) {
        RemoteMap m = BY_DIM.get(d.dimension().toString());
        if (m == null) return;
        long k = key(d.rx(), d.rz());
        boolean one = d.level() <= 1;
        m.inFlight.remove(k * 2 + (one ? 1 : 0));
        if (d.deflated().length == 0) {
            (one ? m.none1 : m.none4).add(k);
            return;
        }
        int n = REGION / (one ? 1 : 4);
        byte[] raw = new byte[n * n * 3];
        try {
            MapSurvey.inflate(d.deflated(), raw);
        } catch (Exception e) {
            return;
        }
        Map<Long, int[]> store = one ? m.l1 : m.l4;
        ArrayDeque<Long> order = one ? m.order1 : m.order4;
        if (store.put(k, toInts(raw, n * n)) == null) order.addLast(k);
        while (order.size() > (one ? CAP1 : CAP4)) store.remove(order.pollFirst()); // oldest first
        m.version++;
    }
}
