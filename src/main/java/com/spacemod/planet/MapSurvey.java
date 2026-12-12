package com.spacemod.planet;

import com.spacemod.SpaceMod;
import io.netty.buffer.ByteBuf;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * The world map from pregeneration: as {@link Pregen} finishes each chunk, its top block colours
 * (vanilla map colours, one byte per block: colour id * 4 + brightness, 0 = unknown) are kept in
 * 512 x 512 regions under the world folder (spacemod_map/<dimension>/r.<rx>.<rz>.bin). Clients
 * ask which regions exist (with a count of surveyed chunks each) and fetch the ones that grew;
 * the client map fills only the blocks it has not explored itself (see client MapSurveyClient).
 * Coordinates are real canonical ones, the same as the client's MapStore.
 *
 * Shading is toward -Z of the canonical layout (the client shades toward its view's north), so
 * slopes can look lit from a different side than explored land on some faces.
 */
public final class MapSurvey {
    private MapSurvey() {}

    public static final int REGION = 512;
    private static final int MAGIC = 0x534D4D31; // "SMM1"

    private static final class Region {
        final byte[] data = new byte[REGION * REGION];
        int count;
        boolean dirty;
    }

    /** dimension -> region key -> region (a small LRU of loaded regions per server). */
    private static final Map<String, Region> LOADED = new LinkedHashMap<>(64, 0.75f, true);
    /** dimension -> (region key -> surveyed chunk count), built from the files on first use. */
    private static final Map<String, Long2IntOpenHashMap> INDEX = new java.util.HashMap<>();

    private static long key(int rx, int rz) {
        return ((long) rx << 32) ^ (rz & 0xFFFFFFFFL);
    }

    private static Path dir(MinecraftServer server, ResourceKey<Level> dim) {
        return server.getWorldPath(LevelResource.ROOT).resolve("spacemod_map").resolve(dim.location().toString().replace(':', '_'));
    }

    // ------------------------------------------------------------------ recording (server thread)

    /** Called by Pregen for each finished chunk. */
    public static void record(ServerLevel level, LevelChunk chunk) {
        if (Planets.round(level.dimension()) == null) return;
        int x0 = chunk.getPos().getMinBlockX(), z0 = chunk.getPos().getMinBlockZ();
        int rx = Math.floorDiv(x0, REGION), rz = Math.floorDiv(z0, REGION);
        Region r = region(level.getServer(), level.dimension(), rx, rz, true);
        if (r == null) return;
        int lx0 = Math.floorMod(x0, REGION), lz0 = Math.floorMod(z0, REGION);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int[] tops = new int[16 * 16];
        for (int dz = 0; dz < 16; dz++) for (int dx = 0; dx < 16; dx++) tops[dz * 16 + dx] = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, dx, dz);
        LevelChunk northChunk = level.getChunkSource().getChunkNow(chunk.getPos().x, chunk.getPos().z - 1);
        boolean any = false;
        for (int dz = 0; dz < 16; dz++) {
            for (int dx = 0; dx < 16; dx++) {
                int top = tops[dz * 16 + dx];
                int north = dz > 0 ? tops[(dz - 1) * 16 + dx]
                        : northChunk != null ? northChunk.getHeight(Heightmap.Types.WORLD_SURFACE, dx, 15) : top;
                byte b = colour(level, chunk, pos, x0 + dx, z0 + dz, top, north);
                if (b != 0) any = true;
                r.data[(lz0 + dz) * REGION + lx0 + dx] = b;
            }
        }
        if (!any) return;
        r.count++;
        r.dirty = true;
        INDEX.computeIfAbsent(level.dimension().location().toString(), k -> index(level.getServer(), level.dimension()))
                .put(key(rx, rz), r.count);
    }

    /** Packed map colour of one column (0 if nothing to show). */
    private static byte colour(ServerLevel level, LevelChunk chunk, BlockPos.MutableBlockPos pos, int x, int z, int top, int north) {
        int min = level.getMinBuildHeight();
        if (top < min) return 0;
        pos.set(x, top, z);
        var state = chunk.getBlockState(pos);
        MapColor c = state.getMapColor(level, pos);
        for (int i = 0; c == MapColor.NONE && i < 64 && top > min; i++) {
            pos.set(x, --top, z);
            state = chunk.getBlockState(pos);
            c = state.getMapColor(level, pos);
        }
        if (c == MapColor.NONE) return 0;
        MapColor.Brightness br;
        if (state.getFluidState().is(FluidTags.WATER)) {
            int depth = 0;
            while (depth < 12 && chunk.getBlockState(pos.set(x, top - depth - 1, z)).getFluidState().is(FluidTags.WATER)) depth++;
            br = depth < 3 ? MapColor.Brightness.HIGH : depth < 7 ? MapColor.Brightness.NORMAL : MapColor.Brightness.LOW;
        } else {
            br = top > north ? MapColor.Brightness.HIGH : top < north ? MapColor.Brightness.LOW : MapColor.Brightness.NORMAL;
        }
        return (byte) (c.id * 4 + br.id);
    }

    // ------------------------------------------------------------------ storage

    private static Region region(MinecraftServer server, ResourceKey<Level> dim, int rx, int rz, boolean create) {
        String k = dim.location() + "/" + rx + "/" + rz;
        Region r = LOADED.get(k);
        if (r != null) return r;
        Path f = dir(server, dim).resolve("r." + rx + "." + rz + ".bin");
        r = read(f);
        if (r == null) {
            if (!create) return null;
            r = new Region();
        }
        LOADED.put(k, r);
        while (LOADED.size() > 48) {
            var eldest = LOADED.entrySet().iterator().next();
            String[] p = eldest.getKey().split("/");
            write(server, ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, ResourceLocation.parse(p[0])),
                    Integer.parseInt(p[1]), Integer.parseInt(p[2]), eldest.getValue());
            LOADED.remove(eldest.getKey());
        }
        return r;
    }

    private static Region read(Path f) {
        if (!Files.exists(f)) return null;
        try {
            ByteBuffer in = ByteBuffer.wrap(Files.readAllBytes(f));
            if (in.getInt() != MAGIC) return null;
            Region r = new Region();
            r.count = in.getInt();
            byte[] z = new byte[in.remaining()];
            in.get(z);
            inflate(z, r.data);
            return r;
        } catch (IOException | DataFormatException | RuntimeException e) {
            SpaceMod.LOGGER.warn("[map survey] could not read {}: {}", f, e.toString());
            return null;
        }
    }

    private static void write(MinecraftServer server, ResourceKey<Level> dim, int rx, int rz, Region r) {
        if (!r.dirty) return;
        try {
            Path d = dir(server, dim);
            Files.createDirectories(d);
            byte[] z = deflate(r.data);
            ByteBuffer out = ByteBuffer.allocate(8 + z.length);
            out.putInt(MAGIC).putInt(r.count).put(z);
            Path tmp = d.resolve("r." + rx + "." + rz + ".bin.tmp");
            Files.write(tmp, out.array());
            Files.move(tmp, d.resolve("r." + rx + "." + rz + ".bin"), StandardCopyOption.REPLACE_EXISTING);
            r.dirty = false;
            SkyTexture.surveyChanged(dim.location());
        } catch (IOException e) {
            SpaceMod.LOGGER.warn("[map survey] could not save region {} {} of {}: {}", rx, rz, dim.location(), e.toString());
        }
    }

    /** Server thread: writes unsaved regions so readers of the files (SkyTexture) see them. */
    static void flushAll(MinecraftServer server) {
        flush(server);
    }

    static Path regionFile(MinecraftServer server, ResourceKey<Level> dim, int rx, int rz) {
        return dir(server, dim).resolve("r." + rx + "." + rz + ".bin");
    }

    /** Server thread: every surveyed region of a dimension (region keys, rx << 32 ^ rz). */
    static long[] regionKeys(MinecraftServer server, ResourceKey<Level> dim) {
        return INDEX.computeIfAbsent(dim.location().toString(), k -> index(server, dim)).keySet().toLongArray();
    }

    /** Server thread: one region's packed map colours (memory or disk), or null. */
    @javax.annotation.Nullable
    static byte[] colours(MinecraftServer server, ResourceKey<Level> dim, int rx, int rz) {
        Region r = region(server, dim, rx, rz, false);
        return r == null ? null : r.data;
    }

    /** Any thread: one region's packed map colours from disk, or null. */
    @javax.annotation.Nullable
    static byte[] readColours(Path f) {
        Region r = read(f);
        return r == null ? null : r.data;
    }

    private static void flush(MinecraftServer server) {
        for (var e : LOADED.entrySet()) {
            if (!e.getValue().dirty) continue;
            String[] p = e.getKey().split("/");
            write(server, ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, ResourceLocation.parse(p[0])),
                    Integer.parseInt(p[1]), Integer.parseInt(p[2]), e.getValue());
        }
    }

    /** Counts of every region on disk (and in memory) for a dimension. */
    private static Long2IntOpenHashMap index(MinecraftServer server, ResourceKey<Level> dim) {
        Long2IntOpenHashMap out = new Long2IntOpenHashMap();
        Path d = dir(server, dim);
        if (Files.isDirectory(d)) {
            try (var files = Files.list(d)) {
                for (Path f : (Iterable<Path>) files::iterator) {
                    String n = f.getFileName().toString();
                    if (!n.startsWith("r.") || !n.endsWith(".bin")) continue;
                    String[] p = n.substring(2, n.length() - 4).split("\\.");
                    try (var in = new java.io.DataInputStream(Files.newInputStream(f))) {
                        if (in.readInt() != MAGIC) continue;
                        out.put(key(Integer.parseInt(p[0]), Integer.parseInt(p[1])), in.readInt());
                    } catch (IOException | RuntimeException ignored) {
                    }
                }
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    static byte[] deflate(byte[] raw) {
        Deflater d = new Deflater(6);
        d.setInput(raw);
        d.finish();
        ByteArrayOutputStream bos = new ByteArrayOutputStream(raw.length / 4);
        byte[] buf = new byte[65536];
        while (!d.finished()) bos.write(buf, 0, d.deflate(buf));
        d.end();
        return bos.toByteArray();
    }

    public static void inflate(byte[] z, byte[] out) throws DataFormatException {
        Inflater i = new Inflater();
        i.setInput(z);
        int n = 0;
        while (n < out.length && !i.finished()) {
            int k = i.inflate(out, n, out.length - n);
            if (k == 0 && (i.needsInput() || i.needsDictionary())) break;
            n += k;
        }
        i.end();
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (event.getServer().getTickCount() % 600 == 300) flush(event.getServer());
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        flush(event.getServer());
        LOADED.clear();
        INDEX.clear();
        SkyTexture.clear();
    }

    // ------------------------------------------------------------------ network

    /** Client -> server: which regions are there? */
    public record SummaryRequest(ResourceLocation dimension) implements CustomPacketPayload {
        public static final Type<SummaryRequest> TYPE = new Type<>(SpaceMod.id("map_summary_request"));
        public static final StreamCodec<ByteBuf, SummaryRequest> CODEC = ResourceLocation.STREAM_CODEC.map(SummaryRequest::new, SummaryRequest::dimension);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /** Server -> client: region keys and their surveyed chunk counts. */
    public record Summary(ResourceLocation dimension, long[] keys, int[] counts) implements CustomPacketPayload {
        public static final Type<Summary> TYPE = new Type<>(SpaceMod.id("map_summary"));
        public static final StreamCodec<ByteBuf, Summary> CODEC = new StreamCodec<>() {
            @Override
            public Summary decode(ByteBuf b) {
                ResourceLocation d = ResourceLocation.STREAM_CODEC.decode(b);
                int n = b.readInt();
                long[] k = new long[n];
                int[] c = new int[n];
                for (int i = 0; i < n; i++) { k[i] = b.readLong(); c[i] = b.readInt(); }
                return new Summary(d, k, c);
            }

            @Override
            public void encode(ByteBuf b, Summary s) {
                ResourceLocation.STREAM_CODEC.encode(b, s.dimension);
                b.writeInt(s.keys.length);
                for (int i = 0; i < s.keys.length; i++) { b.writeLong(s.keys[i]); b.writeInt(s.counts[i]); }
            }
        };
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /** Client -> server: send me this region. */
    public record RegionRequest(ResourceLocation dimension, int rx, int rz) implements CustomPacketPayload {
        public static final Type<RegionRequest> TYPE = new Type<>(SpaceMod.id("map_region_request"));
        public static final StreamCodec<ByteBuf, RegionRequest> CODEC = StreamCodec.composite(
                ResourceLocation.STREAM_CODEC, RegionRequest::dimension, ByteBufCodecs.VAR_INT, RegionRequest::rx,
                ByteBufCodecs.VAR_INT, RegionRequest::rz, RegionRequest::new);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /** Server -> client: one region (deflated packed colours; empty if none). */
    public record RegionData(ResourceLocation dimension, int rx, int rz, int count, byte[] deflated) implements CustomPacketPayload {
        public static final Type<RegionData> TYPE = new Type<>(SpaceMod.id("map_region"));
        public static final StreamCodec<ByteBuf, RegionData> CODEC = StreamCodec.composite(
                ResourceLocation.STREAM_CODEC, RegionData::dimension, ByteBufCodecs.VAR_INT, RegionData::rx,
                ByteBufCodecs.VAR_INT, RegionData::rz, ByteBufCodecs.VAR_INT, RegionData::count,
                ByteBufCodecs.byteArray(1 << 20), RegionData::deflated, RegionData::new);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public static java.util.function.Consumer<Summary> clientSummary = s -> {};
    public static java.util.function.Consumer<RegionData> clientRegion = s -> {};

    public static void register(RegisterPayloadHandlersEvent event) {
        var r = event.registrar("1").optional();
        r.playToServer(SummaryRequest.TYPE, SummaryRequest.CODEC, (p, ctx) -> {
            if (ctx.player() instanceof ServerPlayer sp) ctx.enqueueWork(() -> summary(sp, p.dimension()));
        });
        r.playToServer(RegionRequest.TYPE, RegionRequest.CODEC, (p, ctx) -> {
            if (ctx.player() instanceof ServerPlayer sp) ctx.enqueueWork(() -> regionData(sp, p));
        });
        r.playToClient(Summary.TYPE, Summary.CODEC, (p, ctx) -> ctx.enqueueWork(() -> clientSummary.accept(p)));
        r.playToClient(RegionData.TYPE, RegionData.CODEC, (p, ctx) -> ctx.enqueueWork(() -> clientRegion.accept(p)));
    }

    private static ResourceKey<Level> dim(ResourceLocation id) {
        return ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, id);
    }

    private static void summary(ServerPlayer player, ResourceLocation id) {
        Long2IntOpenHashMap idx = INDEX.computeIfAbsent(id.toString(), k -> index(player.getServer(), dim(id)));
        long[] keys = idx.keySet().toLongArray();
        int[] counts = new int[keys.length];
        for (int i = 0; i < keys.length; i++) counts[i] = idx.get(keys[i]);
        PacketDistributor.sendToPlayer(player, new Summary(id, keys, counts));
    }

    private static void regionData(ServerPlayer player, RegionRequest req) {
        Region r = region(player.getServer(), dim(req.dimension()), req.rx(), req.rz(), false);
        byte[] z = r == null ? new byte[0] : deflate(r.data);
        PacketDistributor.sendToPlayer(player, new RegionData(req.dimension(), req.rx(), req.rz(), r == null ? 0 : r.count, z));
    }
}
