package com.spacemod.planet;

import com.spacemod.SpaceMod;
import io.netty.buffer.ByteBuf;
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
 * The pregen map survey (MapSurvey) of any planet, served to clients in levels of detail, for
 * the world map focused on another planet (drawn like the home planet's map, from real map
 * colours): an overview of every region at 16 blocks a pixel (sent all at once), and single
 * regions at 4 or 1 block a pixel when zoomed in. Colours are RGB bytes averaged from the
 * packed map colours; 0,0,0 = no data (real black is sent as 1,1,1).
 */
public final class MapTiles {
    private MapTiles() {}

    public static final int OVERVIEW_LEVEL = 16, OVERVIEW_N = MapSurvey.REGION / OVERVIEW_LEVEL; // 32 x 32 per region
    private static final int BATCH = 64; // regions per overview packet
    private static final long FRESH_MS = 60_000L;

    private record Built(long time, List<OverviewData> packets) {}

    private static final Map<String, Built> OVERVIEWS = new HashMap<>();
    private static final Map<String, Set<UUID>> WAITING = new HashMap<>();

    /** Packed map colours -> RGB, averaged over level x level blocks. */
    static byte[] downsample(byte[] packed, int level) {
        int n = MapSurvey.REGION / level;
        byte[] out = new byte[n * n * 3];
        int[] lut = new int[256];
        for (int b = 0; b < 256; b++) {
            MapColor mc = MapColor.byId(b >> 2);
            lut[b] = b == 0 || mc == MapColor.NONE ? 0 : mc.calculateRGBColor(MapColor.Brightness.byId(b & 3)) | 0xFF000000;
        }
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                long r = 0, g = 0, bl = 0;
                int cnt = 0;
                for (int dz = 0; dz < level; dz++) {
                    int row = (j * level + dz) * MapSurvey.REGION + i * level;
                    for (int dx = 0; dx < level; dx++) {
                        int abgr = lut[packed[row + dx] & 0xFF];
                        if (abgr == 0) continue;
                        r += abgr & 0xFF;
                        g += (abgr >> 8) & 0xFF;
                        bl += (abgr >> 16) & 0xFF;
                        cnt++;
                    }
                }
                if (cnt == 0) continue;
                int o = (j * n + i) * 3;
                out[o] = (byte) Math.max(1, r / cnt);
                out[o + 1] = (byte) Math.max(1, g / cnt);
                out[o + 2] = (byte) Math.max(1, bl / cnt);
            }
        }
        return out;
    }

    private static ResourceKey<Level> dim(ResourceLocation id) {
        return ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, id);
    }

    private static void overview(ServerPlayer player, ResourceLocation id) {
        MinecraftServer server = player.getServer();
        if (server == null || Planets.round(dim(id)) == null) return;
        String key = id.toString();
        Built b = OVERVIEWS.get(key);
        if (b != null && System.currentTimeMillis() - b.time < FRESH_MS) {
            for (OverviewData d : b.packets) PacketDistributor.sendToPlayer(player, d);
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
        long[] keys = MapSurvey.regionKeys(server, dim(id));
        Thread t = new Thread(() -> {
            long t0 = System.nanoTime();
            List<OverviewData> packets = new ArrayList<>();
            try {
                List<Long> batchKeys = new ArrayList<>();
                List<byte[]> batchData = new ArrayList<>();
                for (long k : keys) {
                    byte[] packed = MapSurvey.readColours(MapSurvey.regionFile(server, dim(id), (int) (k >> 32), (int) k));
                    if (packed == null) continue;
                    batchKeys.add(k);
                    batchData.add(downsample(packed, OVERVIEW_LEVEL));
                    if (batchKeys.size() == BATCH) {
                        packets.add(pack(id, batchKeys, batchData));
                        batchKeys.clear();
                        batchData.clear();
                    }
                }
                if (!batchKeys.isEmpty()) packets.add(pack(id, batchKeys, batchData));
            } catch (RuntimeException e) {
                SpaceMod.LOGGER.warn("[map tiles] overview of {} failed: {}", id, e.toString());
            }
            double ms = (System.nanoTime() - t0) / 1e6;
            server.execute(() -> {
                Set<UUID> who = WAITING.remove(key);
                OVERVIEWS.put(key, new Built(System.currentTimeMillis(), packets));
                SpaceMod.LOGGER.info("[map tiles] overview of {}: {} regions in {} packets, {} ms", id, keys.length, packets.size(), Math.round(ms));
                if (who == null) return;
                for (UUID u : who) {
                    ServerPlayer p = server.getPlayerList().getPlayer(u);
                    if (p != null) for (OverviewData d : packets) PacketDistributor.sendToPlayer(p, d);
                }
            });
        }, "spacemod-map-overview");
        t.setDaemon(true);
        t.start();
    }

    private static OverviewData pack(ResourceLocation id, List<Long> keys, List<byte[]> data) {
        int each = OVERVIEW_N * OVERVIEW_N * 3;
        byte[] all = new byte[keys.size() * each];
        long[] k = new long[keys.size()];
        for (int i = 0; i < keys.size(); i++) {
            k[i] = keys.get(i);
            System.arraycopy(data.get(i), 0, all, i * each, each);
        }
        return new OverviewData(id, k, MapSurvey.deflate(all));
    }

    private static void tile(ServerPlayer player, TileRequest r) {
        MinecraftServer server = player.getServer();
        if (server == null || Planets.round(dim(r.dimension())) == null) return;
        int level = r.level() <= 1 ? 1 : 4;
        byte[] packed = MapSurvey.colours(server, dim(r.dimension()), r.rx(), r.rz());
        byte[] z = packed == null ? new byte[0] : MapSurvey.deflate(downsample(packed, level));
        PacketDistributor.sendToPlayer(player, new TileData(r.dimension(), level, r.rx(), r.rz(), z));
    }

    // ------------------------------------------------------------------ network

    public record OverviewRequest(ResourceLocation dimension) implements CustomPacketPayload {
        public static final Type<OverviewRequest> TYPE = new Type<>(SpaceMod.id("map_overview_request"));
        public static final StreamCodec<ByteBuf, OverviewRequest> CODEC = ResourceLocation.STREAM_CODEC.map(OverviewRequest::new, OverviewRequest::dimension);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /** Overview pixels (OVERVIEW_N x OVERVIEW_N RGB) of a batch of regions, deflated together. */
    public record OverviewData(ResourceLocation dimension, long[] keys, byte[] deflated) implements CustomPacketPayload {
        public static final Type<OverviewData> TYPE = new Type<>(SpaceMod.id("map_overview"));
        public static final StreamCodec<ByteBuf, OverviewData> CODEC = new StreamCodec<>() {
            @Override
            public OverviewData decode(ByteBuf b) {
                ResourceLocation id = ResourceLocation.STREAM_CODEC.decode(b);
                int n = b.readInt();
                long[] k = new long[n];
                for (int i = 0; i < n; i++) k[i] = b.readLong();
                return new OverviewData(id, k, ByteBufCodecs.BYTE_ARRAY.decode(b));
            }

            @Override
            public void encode(ByteBuf b, OverviewData d) {
                ResourceLocation.STREAM_CODEC.encode(b, d.dimension);
                b.writeInt(d.keys.length);
                for (long k : d.keys) b.writeLong(k);
                ByteBufCodecs.BYTE_ARRAY.encode(b, d.deflated);
            }
        };
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record TileRequest(ResourceLocation dimension, int level, int rx, int rz) implements CustomPacketPayload {
        public static final Type<TileRequest> TYPE = new Type<>(SpaceMod.id("map_tile_request"));
        public static final StreamCodec<ByteBuf, TileRequest> CODEC = StreamCodec.composite(
                ResourceLocation.STREAM_CODEC, TileRequest::dimension, ByteBufCodecs.VAR_INT, TileRequest::level,
                ByteBufCodecs.INT, TileRequest::rx, ByteBufCodecs.INT, TileRequest::rz, TileRequest::new);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /** One region at 4 or 1 block a pixel (RGB, deflated; empty = nothing surveyed there). */
    public record TileData(ResourceLocation dimension, int level, int rx, int rz, byte[] deflated) implements CustomPacketPayload {
        public static final Type<TileData> TYPE = new Type<>(SpaceMod.id("map_tile"));
        public static final StreamCodec<ByteBuf, TileData> CODEC = StreamCodec.composite(
                ResourceLocation.STREAM_CODEC, TileData::dimension, ByteBufCodecs.VAR_INT, TileData::level,
                ByteBufCodecs.INT, TileData::rx, ByteBufCodecs.INT, TileData::rz, ByteBufCodecs.BYTE_ARRAY, TileData::deflated, TileData::new);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public static java.util.function.Consumer<OverviewData> clientOverview = d -> {};
    public static java.util.function.Consumer<TileData> clientTile = d -> {};

    public static void register(RegisterPayloadHandlersEvent event) {
        var r = event.registrar("1").optional();
        r.playToServer(OverviewRequest.TYPE, OverviewRequest.CODEC, (p, ctx) -> {
            if (ctx.player() instanceof ServerPlayer sp) ctx.enqueueWork(() -> overview(sp, p.dimension()));
        });
        r.playToServer(TileRequest.TYPE, TileRequest.CODEC, (p, ctx) -> {
            if (ctx.player() instanceof ServerPlayer sp) ctx.enqueueWork(() -> tile(sp, p));
        });
        r.playToClient(OverviewData.TYPE, OverviewData.CODEC, (p, ctx) -> ctx.enqueueWork(() -> clientOverview.accept(p)));
        r.playToClient(TileData.TYPE, TileData.CODEC, (p, ctx) -> ctx.enqueueWork(() -> clientTile.accept(p)));
    }
}
