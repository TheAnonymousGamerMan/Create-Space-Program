package com.spacemod.seam;

import io.netty.buffer.Unpooled;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds a chunk as seen turned by {@code q} quarter turns (east -> south), for a client chunk
 * that shows a real chunk through a 90/180/270 degree cube edge. Blocks, block states (stairs,
 * doors, rails...), biomes, heightmaps, block entities and light are all turned together, so
 * the client sees exactly the real chunk, just from the other side of the edge.
 */
public final class ChunkRotation {
    private ChunkRotation() {}

    public static Rotation rotation(int q) {
        return switch (((q % 4) + 4) % 4) {
            case 1 -> Rotation.CLOCKWISE_90;
            case 2 -> Rotation.CLOCKWISE_180;
            case 3 -> Rotation.COUNTERCLOCKWISE_90;
            default -> Rotation.NONE;
        };
    }

    public static Direction rotate(Direction d, int q) {
        return rotation(q).rotate(d);
    }

    /** Local X after turning a (max+1)-wide square by q quarter turns. */
    static int lx(int q, int x, int z, int max) {
        return switch (q) { case 1 -> max - z; case 2 -> max - x; case 3 -> z; default -> x; };
    }

    static int lz(int q, int x, int z, int max) {
        return switch (q) { case 1 -> x; case 2 -> max - z; case 3 -> max - x; default -> z; };
    }

    /** The real chunk {@code src} (already packed into {@code orig}) as client chunk (cx, cz), turned q times. */
    public static ClientboundLevelChunkWithLightPacket chunk(ClientboundLevelChunkWithLightPacket orig, LevelChunk src,
                                                            int q, int cx, int cz) {
        q = ((q % 4) + 4) % 4;
        if (q == 0) return PacketCopy.copyWith(orig, "x", cx, "z", cz);
        ClientboundLevelChunkPacketData data = chunkData(orig.getChunkData(), src, q);
        ClientboundLightUpdatePacketData light = light(orig.getLightData(), q);
        return PacketCopy.copyWith(orig, "x", cx, "z", cz, "chunkData", data, "lightData", light);
    }

    // The divider can revisit the same chunk several times per second. Cache only
    // packed section data, never lighting, block entities, heightmaps or coordinates.
    private record Key(long chunk, int turns) {}
    private record Packed(byte[] original, byte[] turned) {
        int weight() { return original.length + turned.length; }
    }
    private static final class RotationCache {
        final java.util.LinkedHashMap<Key, Packed> packets = new java.util.LinkedHashMap<>(256, .75f, true);
        java.lang.ref.WeakReference<net.minecraft.world.level.Level> level = new java.lang.ref.WeakReference<>(null);
        int bytes;
        long hits, misses;

        byte[] rotate(ClientboundLevelChunkPacketData packet, LevelChunk chunk, int turns) {
            if (level.get() != chunk.getLevel()) {
                packets.clear();
                bytes = 0;
                level = new java.lang.ref.WeakReference<>(chunk.getLevel());
            }
            var key = new Key(chunk.getPos().toLong(), turns);
            byte[] input = (byte[]) PacketCopy.get(packet, "buffer");
            Packed old = packets.get(key);
            // Compare the complete vanilla block and biome snapshot. An edit
            // invalidates the entry even if the chunk did not unload.
            if (old != null && java.util.Arrays.equals(input, old.original())) {
                hits++;
                return old.turned();
            }
            misses++;
            byte[] output = rotateSections(chunk, turns, input.length);
            Packed entry = new Packed(input.clone(), output);
            packets.put(key, entry);
            bytes += entry.weight() - (old == null ? 0 : old.weight());
            while (bytes > 32 * 1024 * 1024 || packets.size() > 1024)
                bytes -= packets.pollFirstEntry().getValue().weight();
            return output;
        }
    }

    private static final ThreadLocal<RotationCache> ROTATIONS = ThreadLocal.withInitial(RotationCache::new);
    public static long cacheHits() { return ROTATIONS.get().hits; }
    public static long cacheMisses() { return ROTATIONS.get().misses; }

    private static byte[] rotateSections(LevelChunk src, int q, int expectedSize) {
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer(expectedSize));
        try {
            writeSections(src, q, buf);
            byte[] bytes = new byte[buf.readableBytes()];
            buf.readBytes(bytes);
            return bytes;
        } finally {
            buf.release();
        }
    }

    private static void writeSections(LevelChunk src, int q, FriendlyByteBuf buf) {
        Rotation rot = rotation(q);
        Map<BlockState, BlockState> turned = new IdentityHashMap<>();
        for (LevelChunkSection s : src.getSections()) {
            // A one-state, one-biome section is invariant if its state has no
            // orientation. Keep the original palettes, counts and wire format.
            BlockState first = s.getBlockState(0, 0, 0);
            Holder<Biome> biome = s.getNoiseBiome(0, 0, 0);
            boolean sameStates = !s.maybeHas(state -> state != first) && first.rotate(rot) == first;
            boolean sameBiomes = !s.getBiomes().maybeHas(b -> b != biome);
            if (sameStates && sameBiomes) {
                s.write(buf);
            } else {
                // A biome boundary in an otherwise uniform section (often air)
                // only needs 64 biome samples, not 4096 block rotations.
                var states = sameStates ? s.getStates() : rotateStates(s, q, rot, turned);
                var biomes = sameBiomes ? s.getBiomes() : rotateBiomes(s, q);
                new LevelChunkSection(states, biomes).write(buf);
            }
        }
    }

    static ClientboundLevelChunkPacketData chunkData(ClientboundLevelChunkPacketData d, LevelChunk src, int q) {
        byte[] bytes = ROTATIONS.get().rotate(d, src, q);

        CompoundTag heightmaps = heightmaps((CompoundTag) PacketCopy.get(d, "heightmaps"), src.getHeight(), q);

        @SuppressWarnings("unchecked")
        List<Object> infos = (List<Object>) PacketCopy.get(d, "blockEntitiesData");
        List<Object> turnedInfos = new ArrayList<>(infos.size());
        for (Object info : infos) {
            int packed = (Integer) PacketCopy.get(info, "packedXZ");
            int x = (packed >> 4) & 15, z = packed & 15;
            turnedInfos.add(PacketCopy.copyWith(info, "packedXZ", lx(q, x, z, 15) << 4 | lz(q, x, z, 15)));
        }
        return PacketCopy.copyWith(d, "heightmaps", heightmaps, "buffer", bytes, "blockEntitiesData", turnedInfos);
    }

    private static PalettedContainer<BlockState> rotateStates(LevelChunkSection s, int q, Rotation rot, Map<BlockState, BlockState> cache) {
        PalettedContainer<BlockState> states = s.getStates().recreate();
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    BlockState st = s.getBlockState(x, y, z);
                    BlockState t = cache.get(st);
                    if (t == null) {
                        t = st.rotate(rot);
                        cache.put(st, t);
                    }
                    states.getAndSetUnchecked(lx(q, x, z, 15), y, lz(q, x, z, 15), t);
                }
            }
        }
        return states;
    }

    private static PalettedContainer<Holder<Biome>> rotateBiomes(LevelChunkSection s, int q) {
        PalettedContainer<Holder<Biome>> biomes = s.getBiomes().recreate();
        for (int y = 0; y < 4; y++) {
            for (int z = 0; z < 4; z++) {
                for (int x = 0; x < 4; x++) {
                    biomes.getAndSetUnchecked(lx(q, x, z, 3), y, lz(q, x, z, 3), s.getNoiseBiome(x, y, z));
                }
            }
        }
        return biomes;
    }

    static CompoundTag heightmaps(CompoundTag in, int height, int q) {
        int bits = Mth.ceillog2(height + 1);
        CompoundTag out = new CompoundTag();
        for (String key : in.getAllKeys()) {
            Tag t = in.get(key);
            if (!(t instanceof LongArrayTag arr)) {
                out.put(key, t.copy());
                continue;
            }
            SimpleBitStorage src = new SimpleBitStorage(bits, 256, arr.getAsLongArray());
            SimpleBitStorage dst = new SimpleBitStorage(bits, 256);
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    dst.set(lx(q, x, z, 15) + lz(q, x, z, 15) * 16, src.get(x + z * 16));
                }
            }
            out.put(key, new LongArrayTag(dst.getRaw()));
        }
        return out;
    }

    /** Light: every 16x16x16 nibble array turned the same way. */
    public static ClientboundLightUpdatePacketData light(ClientboundLightUpdatePacketData d, int q) {
        q = ((q % 4) + 4) % 4;
        if (q == 0) return d;
        return PacketCopy.copyWith(d,
                "skyUpdates", nibbles(lightList(d, "skyUpdates"), q),
                "blockUpdates", nibbles(lightList(d, "blockUpdates"), q));
    }

    @SuppressWarnings("unchecked")
    private static List<byte[]> lightList(ClientboundLightUpdatePacketData d, String field) {
        return (List<byte[]>) PacketCopy.get(d, field);
    }

    private static List<byte[]> nibbles(List<byte[]> in, int q) {
        List<byte[]> out = new ArrayList<>(in.size());
        for (byte[] a : in) {
            byte[] b = new byte[a.length];
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        int v = nibble(a, y << 8 | z << 4 | x);
                        setNibble(b, y << 8 | lz(q, x, z, 15) << 4 | lx(q, x, z, 15), v);
                    }
                }
            }
            out.add(b);
        }
        return out;
    }

    private static int nibble(byte[] a, int i) {
        return (a[i >> 1] >> ((i & 1) << 2)) & 15;
    }

    private static void setNibble(byte[] a, int i, int v) {
        int shift = (i & 1) << 2;
        a[i >> 1] = (byte) ((a[i >> 1] & ~(15 << shift)) | ((v & 15) << shift));
    }

    /** Section-update packet positions (packed x<<8 | z<<4 | y) turned q times. */
    public static short[] sectionPositions(short[] in, int q) {
        short[] out = new short[in.length];
        for (int i = 0; i < in.length; i++) {
            int p = in[i];
            int x = (p >> 8) & 15, z = (p >> 4) & 15, y = p & 15;
            out[i] = (short) (lx(q, x, z, 15) << 8 | lz(q, x, z, 15) << 4 | y);
        }
        return out;
    }

    public static BlockState[] states(BlockState[] in, int q) {
        Rotation rot = rotation(q);
        BlockState[] out = new BlockState[in.length];
        for (int i = 0; i < in.length; i++) out[i] = in[i].rotate(rot);
        return out;
    }
}
