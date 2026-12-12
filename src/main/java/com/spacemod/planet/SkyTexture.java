package com.spacemod.planet;

import com.spacemod.SpaceMod;
import com.spacemod.planet.CubeSphere.Face;
import com.spacemod.planet.CubeSphere.V3;
import io.netty.buffer.ByteBuf;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * A small picture of a whole planet for drawing it in another planet's sky (the Moon from the
 * Overworld, the Overworld from the Moon): a longitude/latitude map of its surface colours,
 * averaged from the pregen map survey (MapSurvey). Built on a background thread from the survey
 * files, cached until the survey changes, sent to clients that ask.
 *
 * Pixels with no survey data are sent as 0,0,0 (the client fills them with a plain colour);
 * real black is sent as 1,1,1.
 */
public final class SkyTexture {
    private SkyTexture() {}

    public static final int W = 1024, H = 512, BAND = 64; // 16 blocks a pixel on a 16384 Overworld; sent in bands of rows
    private static final long FRESH_MS = 2 * 60_000L;

    private record Built(long time, List<byte[]> bands) {}

    private static final Map<String, Built> CACHE = new HashMap<>();
    private static final Map<String, Set<UUID>> WAITING = new HashMap<>();

    // Server-thread only. A write during a build also invalidates the in-flight
    // result on the next refresh. Unchanged worlds never need a periodic rebuild.
    private static final Set<ResourceLocation> CHANGED = new HashSet<>();

    static void surveyChanged(ResourceLocation id) {
        CHANGED.add(id);
    }

    static void clear() {
        CACHE.clear();
        WAITING.clear();
        CHANGED.clear();
    }

    // ------------------------------------------------------------------ server

    private static void request(ServerPlayer player, ResourceLocation id) {
        MinecraftServer server = player.getServer();
        if (server == null) return;
        ResourceKey<Level> dim = ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, id);
        Planet planet = Planets.round(dim);
        if (planet == null) return;
        String key = id + "/" + planet.circumference();
        Built b = CACHE.get(key);
        if (b != null && (!CHANGED.contains(id) || System.currentTimeMillis() - b.time < FRESH_MS)) {
            send(player, id, b.bands);
            return;
        }
        Set<UUID> wait = WAITING.get(key);
        if (wait != null) {
            wait.add(player.getUUID());
            return;
        }
        wait = new HashSet<>();
        wait.add(player.getUUID());
        WAITING.put(key, wait);
        MapSurvey.flushAll(server);
        CHANGED.remove(id);
        Set<UUID> requesters = wait;
        int circumference = planet.circumference();
        Thread t = new Thread(() -> {
            List<byte[]> z;
            long t0 = System.nanoTime();
            try {
                byte[] raw = build(server, dim, circumference);
                z = new ArrayList<>();
                for (int y0 = 0; y0 < H; y0 += BAND) {
                    byte[] band = new byte[BAND * W * 3];
                    System.arraycopy(raw, y0 * W * 3, band, 0, band.length);
                    z.add(MapSurvey.deflate(band));
                }
            } catch (RuntimeException e) {
                SpaceMod.LOGGER.warn("[sky texture] {} failed: {}", id, e.toString());
                z = null;
            }
            List<byte[]> done = z;
            double ms = (System.nanoTime() - t0) / 1e6;
            server.execute(() -> {
                if (WAITING.get(key) != requesters) return; // world closed
                Set<UUID> who = WAITING.remove(key);
                if (done == null) {
                    CHANGED.add(id);
                    return;
                }
                CACHE.put(key, new Built(System.currentTimeMillis(), done));
                SpaceMod.LOGGER.info("[sky texture] built {} ({}x{}, {} bytes, {} ms)", id, W, H, done.stream().mapToInt(a -> a.length).sum(), Math.round(ms));
                for (UUID u : who) {
                    ServerPlayer p = server.getPlayerList().getPlayer(u);
                    if (p != null) send(p, id, done);
                }
            });
        }, "spacemod-sky-texture");
        t.setDaemon(true);
        t.start();
    }

    private static void send(ServerPlayer p, ResourceLocation id, List<byte[]> bands) {
        for (int i = 0; i < bands.size(); i++) PacketDistributor.sendToPlayer(p, new Data(id, W, H, i * BAND, BAND, bands.get(i)));
    }

    /** RGB bytes, W x H, row 0 = north pole; column 0 = longitude -180. */
    private static byte[] build(MinecraftServer server, ResourceKey<Level> dim, int circumference) {
        CubeSphere sphere = CubeSphere.of(circumference);
        // Pack the destination pixel and source offset into one primitive.
        // This avoids over two million temporary arrays per 1024 x 512 map.
        final int SUB = 2;
        Long2ObjectOpenHashMap<LongArrayList> byRegion = new Long2ObjectOpenHashMap<>();
        for (int py = 0; py < H; py++) {
            for (int px = 0; px < W; px++) {
                for (int sy = 0; sy < SUB; sy++) {
                    for (int sx = 0; sx < SUB; sx++) {
                        double lat = Math.PI / 2 - (py + (sy + 0.5) / SUB) / H * Math.PI;
                        double lon = -Math.PI + (px + (sx + 0.5) / SUB) / W * 2 * Math.PI;
                        double c = Math.cos(lat);
                        V3 p = new V3(c * Math.cos(lon), Math.sin(lat), c * Math.sin(lon));
                        Face f = sphere.faceOf(p);
                        int bx = (int) Math.floor(sphere.x(f, p)), bz = (int) Math.floor(sphere.z(f, p));
                        int rx = Math.floorDiv(bx, MapSurvey.REGION), rz = Math.floorDiv(bz, MapSurvey.REGION);
                        long k = ((long) rx << 32) ^ (rz & 0xFFFFFFFFL);
                        int offset = Math.floorMod(bz, MapSurvey.REGION) * MapSurvey.REGION + Math.floorMod(bx, MapSurvey.REGION);
                        byRegion.computeIfAbsent(k, q -> new LongArrayList()).add(((long) (py * W + px) << 32) | offset);
                    }
                }
            }
        }
        int[] sum = new int[W * H * 4]; // four samples, at most 1020 per channel
        for (var e : byRegion.long2ObjectEntrySet()) {
            long k = e.getLongKey();
            int rx = (int) (k >> 32), rz = (int) k;
            byte[] data = MapSurvey.readColours(MapSurvey.regionFile(server, dim, rx, rz));
            if (data == null) continue;
            LongArrayList samples = e.getValue();
            for (int i = 0; i < samples.size(); i++) {
                long sample = samples.getLong(i);
                int b = data[(int) sample] & 0xFF;
                if (b == 0) continue;
                MapColor mc = MapColor.byId(b >> 2);
                if (mc == MapColor.NONE) continue;
                int abgr = mc.calculateRGBColor(MapColor.Brightness.byId(b & 3));
                int o = (int) (sample >>> 32) * 4;
                sum[o]++;
                sum[o + 1] += abgr & 0xFF;
                sum[o + 2] += (abgr >> 8) & 0xFF;
                sum[o + 3] += (abgr >> 16) & 0xFF;
            }
        }
        byte[] out = new byte[W * H * 3];
        for (int i = 0; i < W * H; i++) {
            long n = sum[i * 4];
            if (n == 0) continue;
            for (int c = 0; c < 3; c++) out[i * 3 + c] = (byte) Math.max(1, sum[i * 4 + 1 + c] / n);
        }
        return out;
    }

    // ------------------------------------------------------------------ network

    public record Request(ResourceLocation dimension) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(SpaceMod.id("sky_texture_request"));
        public static final StreamCodec<ByteBuf, Request> CODEC = ResourceLocation.STREAM_CODEC.map(Request::new, Request::dimension);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /** One band of rows [y0, y0 + rows) of a W x H picture. */
    public record Data(ResourceLocation dimension, int width, int height, int y0, int rows, byte[] deflated) implements CustomPacketPayload {
        public static final Type<Data> TYPE = new Type<>(SpaceMod.id("sky_texture"));
        public static final StreamCodec<ByteBuf, Data> CODEC = StreamCodec.composite(
                ResourceLocation.STREAM_CODEC, Data::dimension, ByteBufCodecs.VAR_INT, Data::width,
                ByteBufCodecs.VAR_INT, Data::height, ByteBufCodecs.VAR_INT, Data::y0, ByteBufCodecs.VAR_INT, Data::rows,
                ByteBufCodecs.BYTE_ARRAY, Data::deflated, Data::new);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public static java.util.function.Consumer<Data> clientReceiver = d -> {};

    public static void register(RegisterPayloadHandlersEvent event) {
        var r = event.registrar("1").optional();
        r.playToServer(Request.TYPE, Request.CODEC, (p, ctx) -> {
            if (ctx.player() instanceof ServerPlayer sp) ctx.enqueueWork(() -> request(sp, p.dimension()));
        });
        r.playToClient(Data.TYPE, Data.CODEC, (p, ctx) -> ctx.enqueueWork(() -> clientReceiver.accept(p)));
    }
}
