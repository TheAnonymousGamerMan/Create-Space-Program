package com.spacemod.worldgen;

import com.spacemod.mixin.NoiseBasedChunkGeneratorAccessor;
import com.spacemod.planet.Atlas;
import com.spacemod.planet.Atlas.Side;
import com.spacemod.planet.CubeSphere.Face;
import com.spacemod.planet.RigidMap;
import com.spacemod.seam.Alias;
import com.spacemod.seam.ChunkRotation;
import it.unimi.dsi.fastutil.objects.ObjectLists;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.RandomSupport;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.carver.CarvingContext;
import net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver;

/**
 * Old-style caves and ravines (carvers) that continue across the cube sphere's edges.
 *
 * Vanilla carves a chunk with the tunnels that start in any chunk within 8 chunks of it, picking
 * starts by a random seed taken from each start chunk's position. On the planet:
 *  1. Filler chunks start nothing (they would cut tunnels that don't exist on the other side).
 *  2. Past the east-west seam the land is only shifted, so a start there is seeded from its real
 *     (wrapped) chunk: the very same tunnel, shifted, so the seam carries tunnels for free.
 *  3. Across a turned edge the other face's frame is turned, so the same seed would aim the tunnel
 *     differently. Instead, after vanilla has carved a chunk near a turned edge, the chunk is copied
 *     (turned) into the other face's frame, vanilla's own carvers run there for the tunnels that start
 *     on that face, and whatever they carved is copied back (turned back). Tunnels are cut exactly as
 *     they are on their own side.
 */
public final class EdgeCarving {
    private EdgeCarving() {}

    private static final int RANGE = 8; // vanilla carver reach, in chunks

    /** Set while vanilla's start loop is looking at a filler chunk (no tunnel may start there). */
    private static final ThreadLocal<boolean[]> FILLER_START = ThreadLocal.withInitial(() -> new boolean[1]);

    // ------------------------------------------------------------------ 1 + 2: vanilla's own loop

    /** Replaces random.setLargeFeatureSeed(seed, x, z) for a potential start chunk (x, z). */
    public static void seed(WorldgenRandom random, long seed, int chunkX, int chunkZ, WorldGenRegion level) {
        Atlas a = Alias.atlas(level.getLevel());
        boolean filler = false;
        if (a != null) {
            filler = Alias.unusedChunk(a, chunkX, chunkZ);
            chunkX = a.toCanonicalChunkX(chunkX); // past the seam: the real chunk's seed (same tunnel, shifted)
        }
        FILLER_START.get()[0] = filler;
        random.setLargeFeatureSeed(seed, chunkX, chunkZ);
    }

    /** Replaces carver.isStartChunk(random): never in a filler chunk. */
    public static boolean isStart(ConfiguredWorldCarver<?> carver, WorldgenRandom random) {
        return !FILLER_START.get()[0] && carver.isStartChunk(random);
    }

    // ------------------------------------------------------------------ 3: across turned edges

    /** After vanilla carved {@code chunk}: add the tunnels that reach it across turned edges. */
    public static void carveAcrossEdges(NoiseBasedChunkGenerator gen, WorldGenRegion level, long seed, RandomState random,
                                        BiomeManager biomeManager, ChunkAccess chunk, GenerationStep.Carving step) {
        Atlas a = Alias.atlas(level.getLevel());
        if (a == null || !(chunk instanceof ProtoChunk proto)) return;
        ChunkPos cp = chunk.getPos();
        if (Alias.unusedChunk(a, cp.x, cp.z)) return;
        Face face = a.sphere().faceAt(cp.getMinBlockX() + 8.5, cp.getMinBlockZ() + 8.5);
        if (face == null) return;
        int hx0 = (int) Math.round(a.toHomeX(face, cp.getMinBlockX() + 8) - 8); // chunk's min corner, home coordinates
        int hz0 = cp.getMinBlockZ();
        int reach = RANGE * 16 + 16;
        for (Side side : Side.values()) {
            Atlas.Edge edge = a.edge(face, side);
            if (edge.map().r == 0) continue; // straight edges: vanilla + seeding already carve across
            double dist = switch (side) {
                case EAST -> a.x0(face) + a.size() - (hx0 + 16);
                case WEST -> hx0 - a.x0(face);
                case NORTH -> hz0 - a.z0(face);
                case SOUTH -> a.z0(face) + a.size() - (hz0 + 16);
            };
            if (dist > reach) continue;
            carveFrom(gen, level, seed, random, biomeManager, proto, step, a, edge, hx0, hz0);
        }
    }

    /** Carves into {@code chunk} the tunnels starting on the face across {@code edge}. */
    private static void carveFrom(NoiseBasedChunkGenerator gen, WorldGenRegion level, long seed, RandomState random,
                                  BiomeManager biomeManager, ProtoChunk chunk, GenerationStep.Carving step,
                                  Atlas a, Atlas.Edge edge, int hx0, int hz0) {
        RigidMap m = edge.map();               // this face's home coordinates -> the other face's
        RigidMap back = m.inverse();
        Face other = edge.to();
        Rotation turn = ChunkRotation.rotation(m.r), turnBack = ChunkRotation.rotation(-m.r);
        int px = Math.floorDiv(m.blockX(hx0 + 8, hz0 + 8), 16), pz = Math.floorDiv(m.blockZ(hx0 + 8, hz0 + 8), 16);
        ChunkPos where = new ChunkPos(px, pz);  // this chunk, seen in the other face's frame

        // does any start chunk on the other face lie within reach?
        boolean any = false;
        for (int sx = px - RANGE; sx <= px + RANGE && !any; sx++)
            for (int sz = pz - RANGE; sz <= pz + RANGE && !any; sz++)
                any = a.contains(other, sx * 16 + 8, sz * 16 + 8);
        if (!any) return;

        // 1. a copy of this chunk, turned into the other face's frame
        var biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        ProtoChunk scratch = new ProtoChunk(where, UpgradeData.EMPTY, chunk.getHeightAccessorForGeneration(), biomes, null);
        LevelChunkSection[] from = chunk.getSections(), to = scratch.getSections();
        int[] tx = new int[256], tz = new int[256]; // local column map
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                tx[lz * 16 + lx] = Math.floorMod(m.blockX(hx0 + lx, hz0 + lz), 16);
                tz[lz * 16 + lx] = Math.floorMod(m.blockZ(hx0 + lx, hz0 + lz), 16);
            }
        }
        for (int i = 0; i < from.length && i < to.length; i++) {
            if (from[i].hasOnlyAir()) continue;
            for (int y = 0; y < 16; y++)
                for (int c = 0; c < 256; c++)
                    to[i].setBlockState(tx[c], y, tz[c], from[i].getBlockState(c & 15, y, c >> 4).rotate(turn), false);
        }

        // 2. vanilla's carvers for the starts on the other face, in its frame
        NoiseChunk noise = NoiseChunk.forChunk(scratch, random,
                noBeardifier(),
                gen.generatorSettings().value(), ((NoiseBasedChunkGeneratorAccessor) gen).spacemod$fluidPicker().get(),
                Blender.empty());
        var aquifer = noise.aquifer();
        CarvingContext context = new CarvingContext(gen, level.registryAccess(), scratch.getHeightAccessorForGeneration(),
                noise, random, gen.generatorSettings().value().surfaceRule());
        BiomeManager biomeAt = biomeManager.withDifferentSource((x, y, z) -> gen.getBiomeSource().getNoiseBiome(x, y, z, random.sampler()));
        CarvingMask mask = scratch.getOrCreateCarvingMask(step);
        WorldgenRandom rnd = new WorldgenRandom(new LegacyRandomSource(RandomSupport.generateUniqueSeed()));
        for (int sx = px - RANGE; sx <= px + RANGE; sx++) {
            for (int sz = pz - RANGE; sz <= pz + RANGE; sz++) {
                if (!a.contains(other, sx * 16 + 8, sz * 16 + 8)) continue; // only real starts on that face
                Holder<net.minecraft.world.level.biome.Biome> biome = gen.getBiomeSource().getNoiseBiome(
                        QuartPos.fromBlock(sx * 16), 0, QuartPos.fromBlock(sz * 16), random.sampler());
                BiomeGenerationSettings settings = gen.getBiomeGenerationSettings(biome);
                int l = 0;
                for (Holder<ConfiguredWorldCarver<?>> holder : settings.getCarvers(step)) {
                    ConfiguredWorldCarver<?> carver = holder.value();
                    rnd.setLargeFeatureSeed(seed + l, a.toCanonicalChunkX(sx), sz); // the start chunk's own seed
                    if (carver.isStartChunk(rnd)) carver.carve(context, scratch, biomeAt::getBiome, rnd, aquifer, new ChunkPos(sx, sz), mask);
                    l++;
                }
            }
        }

        // 3. what they carved, turned back into this chunk
        CarvingMask own = chunk.getOrCreateCarvingMask(step);
        int cx0 = chunk.getPos().getMinBlockX(), cz0 = chunk.getPos().getMinBlockZ();
        BlockPos.MutableBlockPos target = new BlockPos.MutableBlockPos();
        mask.stream(where).forEach(p -> {
            int lx = Math.floorMod(back.blockX(p.getX(), p.getZ()) - hx0, 16);
            int lz = Math.floorMod(back.blockZ(p.getX(), p.getZ()) - hz0, 16);
            copyBack(scratch, chunk, p, target.set(cx0 + lx, p.getY(), cz0 + lz), turnBack);
            own.set(lx, p.getY(), lz);
            // a cave opening at the surface re-tops the block below it (grass etc.): copy that too
            BlockPos below = p.below();
            if (!mask.get(below.getX(), below.getY(), below.getZ()) && below.getY() >= chunk.getMinBuildHeight()) {
                copyBack(scratch, chunk, below, target.set(cx0 + lx, below.getY(), cz0 + lz), turnBack);
            }
        });
    }

    /** A beardifier with no structures (the copy has none to blend terrain around). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Beardifier noBeardifier() {
        it.unimi.dsi.fastutil.objects.ObjectListIterator none = ObjectLists.emptyList().listIterator();
        it.unimi.dsi.fastutil.objects.ObjectListIterator none2 = ObjectLists.emptyList().listIterator();
        return new Beardifier(none, none2);
    }

    private static void copyBack(ProtoChunk scratch, ProtoChunk chunk, BlockPos from, BlockPos to, Rotation turnBack) {
        BlockState s = scratch.getBlockState(from).rotate(turnBack);
        if (chunk.getBlockState(to) == s) return;
        chunk.setBlockState(to, s, false);
        if (!s.getFluidState().isEmpty()) chunk.markPosForPostprocessing(to);
    }
}
