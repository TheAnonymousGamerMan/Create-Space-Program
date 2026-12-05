package com.spacemod.worldgen;

import com.spacemod.SpaceMod;
import com.spacemod.planet.Atlas;
import com.spacemod.planet.CubeSphere;
import com.spacemod.seam.Alias;
import com.spacemod.seam.ChunkRotation;
import com.spacemod.worldgen.PendingWorldgen.Item;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Decoration (trees, boulders, structures, their mobs) that crosses a turned edge.
 *
 * The unused areas next to each face hold filler chunks whose terrain is an exact preview of the
 * land over the edge (see {@link CubeSphere#point}). A tree growing near a turned edge spills into
 * that filler, which nobody ever sees, while the real land over the edge never gets it. So:
 *
 *  1. Record. While a chunk decorates, every block written into a filler chunk is remembered
 *     (with the block that was there before), and so is every mob added there.
 *  2. Translate. When the chunk's decoration finishes, each changed filler block is mapped to the
 *     real block it previews (same rule as the terrain), turned the right way, and queued for
 *     that real chunk ({@link PendingWorldgen}, saved with the world).
 *  3. Apply. The real chunk takes its queue at the end of its own decoration if it hasn't
 *     decorated yet (worker thread, like any neighbouring tree in vanilla), or on the main
 *     thread as soon as it is a loaded, finished chunk.
 *
 * A queued block is placed only where the real chunk still has what the feature saw (or air), so
 * it never overwrites the real chunk's own trees or anything a player built.
 *
 * Filler chunks themselves grow no trees and start no structures (they would leak fragments onto
 * real faces); they still place the pieces of structures that started on a real face, so those
 * pieces get recorded and carried over the edge too.
 *
 * No chunk-generation scheduling is changed, so this can't stall or deadlock world generation.
 */
public final class EdgeDecoration {
    private EdgeDecoration() {}

    private static final int APPLY_PER_TICK = 32; // chunks per tick on the main thread

    // counters for the log summary
    private static final java.util.concurrent.atomic.AtomicLong QUEUED = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong NO_PLACE = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong PLACED_IN_GENERATION = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong PLACED_LIVE = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong OCCUPIED = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong MOBS = new java.util.concurrent.atomic.AtomicLong();
    private static long lastLogged = -1;

    /** What one chunk's decoration wrote into filler chunks. */
    private static final class Recording {
        final WorldGenRegion region;
        final Atlas atlas;
        final boolean filler; // decorating a filler chunk
        final Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        final List<CompoundTag> entities = new ArrayList<>();

        Recording(WorldGenRegion region, Atlas atlas) {
            this.region = region;
            this.atlas = atlas;
            this.filler = Alias.unusedChunk(atlas, region.getCenter().x, region.getCenter().z);
        }
    }

    private static final ThreadLocal<Recording> CURRENT = new ThreadLocal<>();

    @Nullable
    private static Atlas atlas(WorldGenLevel level) {
        return level instanceof WorldGenRegion r ? Alias.atlas(r.getLevel()) : null;
    }

    /** True while decorating a filler chunk: it grows no features of its own. */
    public static boolean isFillerDecoration(WorldGenLevel level) {
        Recording rec = CURRENT.get();
        if (rec != null && rec.region == level) return rec.filler;
        if (!(level instanceof WorldGenRegion r)) return false;
        Atlas a = Alias.atlas(r.getLevel());
        return a != null && Alias.unusedChunk(a, r.getCenter().x, r.getCenter().z);
    }

    // ------------------------------------------------------------------ 1. record

    /** Start of ChunkGenerator.applyBiomeDecoration. */
    public static void begin(WorldGenLevel level) {
        Atlas a = atlas(level);
        CURRENT.set(a == null ? null : new Recording((WorldGenRegion) level, a));
    }

    /** Start of WorldGenRegion.setBlock. */
    public static void onSetBlock(WorldGenRegion region, BlockPos pos) {
        Recording rec = CURRENT.get();
        if (rec == null || rec.region != region) return;
        if (!Alias.unused(rec.atlas, pos.getX(), pos.getZ())) return;
        if (!region.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) return; // vanilla refuses it anyway
        BlockPos p = pos.immutable();
        if (!rec.before.containsKey(p)) rec.before.put(p, region.getBlockState(p));
    }

    /** Start of WorldGenRegion.addFreshEntity. */
    public static void onAddEntity(WorldGenRegion region, Entity entity) {
        Recording rec = CURRENT.get();
        if (rec == null || rec.region != region || entity.getVehicle() != null) return; // riders travel with their mount
        if (entity instanceof net.minecraft.world.entity.Mob mob && mob.isSpawnCancelled()) return; // vanilla drops these
        if (!Alias.unused(rec.atlas, entity.getBlockX(), entity.getBlockZ())) return;
        CompoundTag tag = new CompoundTag();
        if (entity.save(tag)) rec.entities.add(tag);
    }

    // ------------------------------------------------------------------ 2. translate

    /** End of ChunkGenerator.applyBiomeDecoration. */
    public static void finish(WorldGenLevel level) {
        Recording rec = CURRENT.get();
        CURRENT.remove();
        if (rec == null) return;
        WorldGenRegion region = rec.region;
        ServerLevel server = region.getLevel();
        CubeSphere sphere = rec.atlas.sphere();
        PendingWorldgen store = PendingWorldgen.get(server);
        int queued = 0, lost = 0;
        for (Map.Entry<BlockPos, BlockState> e : rec.before.entrySet()) {
            BlockPos pos = e.getKey();
            BlockState before = e.getValue();
            BlockState now = region.getBlockState(pos);
            if (now == before) continue;
            int[] r = sphere.realBlock(pos.getX(), pos.getZ());
            if (r == null) {
                lost++;
                continue;
            }
            Rotation turn = ChunkRotation.rotation(r[2]);
            CompoundTag be = null;
            if (now.hasBlockEntity()) {
                BlockEntity b = region.getBlockEntity(pos);
                if (b != null) be = b.saveWithoutMetadata(server.registryAccess());
            }
            store.add(new Item(new BlockPos(r[0], pos.getY(), r[1]), now.rotate(turn), before.rotate(turn), be, null));
            queued++;
        }
        for (CompoundTag tag : rec.entities) {
            BlockPos real = moveEntityTag(tag, sphere);
            if (real == null) {
                lost++;
                continue;
            }
            store.add(new Item(real, null, null, null, tag));
            queued++;
        }
        QUEUED.addAndGet(queued);
        NO_PLACE.addAndGet(lost);

        // 3a. the chunk that just decorated takes what is waiting for it
        ChunkPos c = region.getCenter();
        if (!rec.filler) {
            for (Item it : store.drain(c.toLong())) applyInRegion(region, server, it);
        }
    }

    /**
     * Moves a saved mob (and its riders) to where its filler position really is: position, motion,
     * facing, hanging-block position. Returns its real block position, or null if it has none.
     */
    @Nullable
    static BlockPos moveEntityTag(CompoundTag tag, CubeSphere sphere) {
        ListTag pos = tag.getList("Pos", Tag.TAG_DOUBLE);
        if (pos.size() != 3) return null;
        double x = pos.getDouble(0), z = pos.getDouble(2);
        CubeSphere.Crossing c = sphere.realPosition(x, z);
        if (c == null) return null;
        int q = (int) Math.round(c.rotationDegrees() / 90.0) & 3;
        transform(tag, x, z, c.x(), c.z(), q);
        return BlockPos.containing(c.x(), pos.getDouble(1), c.z());
    }

    /** Rigid move: (ox, oz) goes to (nx, nz) and everything turns q quarter turns. */
    private static void transform(CompoundTag tag, double ox, double oz, double nx, double nz, int q) {
        tag.remove("UUID"); // a fresh identity; the filler copy is discarded
        ListTag pos = tag.getList("Pos", Tag.TAG_DOUBLE);
        if (pos.size() == 3) {
            double[] d = turn(pos.getDouble(0) - ox, pos.getDouble(2) - oz, q);
            tag.put("Pos", doubles(nx + d[0], pos.getDouble(1), nz + d[1]));
        }
        ListTag motion = tag.getList("Motion", Tag.TAG_DOUBLE);
        if (motion.size() == 3) {
            double[] d = turn(motion.getDouble(0), motion.getDouble(2), q);
            tag.put("Motion", doubles(d[0], motion.getDouble(1), d[1]));
        }
        ListTag rot = tag.getList("Rotation", Tag.TAG_FLOAT);
        if (rot.size() == 2) {
            ListTag r = new ListTag();
            r.add(FloatTag.valueOf(rot.getFloat(0) + 90.0F * q));
            r.add(FloatTag.valueOf(rot.getFloat(1)));
            tag.put("Rotation", r);
        }
        if (tag.contains("TileX") && tag.contains("TileZ")) { // paintings, item frames, leash knots
            double[] d = turn(tag.getInt("TileX") + 0.5 - ox, tag.getInt("TileZ") + 0.5 - oz, q);
            tag.putInt("TileX", (int) Math.floor(nx + d[0]));
            tag.putInt("TileZ", (int) Math.floor(nz + d[1]));
        }
        if (tag.contains("Facing", Tag.TAG_BYTE)) { // item frame: 3D value
            Direction f = Direction.from3DDataValue(tag.getByte("Facing"));
            if (f.getAxis().isHorizontal()) tag.putByte("Facing", (byte) ChunkRotation.rotate(f, q).get3DDataValue());
        }
        if (tag.contains("facing", Tag.TAG_BYTE)) { // painting: 2D value
            Direction f = Direction.from2DDataValue(tag.getByte("facing"));
            tag.putByte("facing", (byte) ChunkRotation.rotate(f, q).get2DDataValue());
        }
        ListTag riders = tag.getList("Passengers", Tag.TAG_COMPOUND);
        for (int i = 0; i < riders.size(); i++) transform(riders.getCompound(i), ox, oz, nx, nz, q);
    }

    /** Same turn as RigidMap / Crossing.rotate: one quarter turn takes (x, z) to (-z, x). */
    private static double[] turn(double x, double z, int q) {
        return switch (q & 3) {
            case 1 -> new double[]{-z, x};
            case 2 -> new double[]{-x, -z};
            case 3 -> new double[]{z, -x};
            default -> new double[]{x, z};
        };
    }

    private static ListTag doubles(double... v) {
        ListTag l = new ListTag();
        for (double d : v) l.add(DoubleTag.valueOf(d));
        return l;
    }

    // ------------------------------------------------------------------ 3. apply

    /**
     * True if the real block still has what the feature saw, or air, or a plant/snow layer that
     * vanilla decoration replaces anyway (grass, ferns, snow...; not water), so placing can't
     * destroy anything that matters.
     */
    private static boolean free(BlockState current, Item it) {
        return current == it.expected() || current.isAir()
                || (current.canBeReplaced() && current.getFluidState().isEmpty());
    }

    private static void applyInRegion(WorldGenRegion region, ServerLevel server, Item it) {
        if (it.entity() != null) {
            Entity e = EntityType.loadEntityRecursive(it.entity(), server, x -> x);
            if (e != null) {
                region.addFreshEntityWithPassengers(e);
                MOBS.incrementAndGet();
            }
            return;
        }
        BlockState current = region.getBlockState(it.pos());
        if (current == it.state()) return;
        if (!free(current, it)) {
            OCCUPIED.incrementAndGet();
            return;
        }
        region.setBlock(it.pos(), it.state(), Block.UPDATE_CLIENTS);
        PLACED_IN_GENERATION.incrementAndGet();
        if (it.blockEntity() != null) {
            BlockEntity b = region.getBlockEntity(it.pos());
            if (b != null) b.loadWithComponents(it.blockEntity(), server.registryAccess());
        }
    }

    private static void applyLive(ServerLevel level, Item it) {
        if (it.entity() != null) {
            Entity e = EntityType.loadEntityRecursive(it.entity(), level, x -> x);
            if (e != null) {
                level.addFreshEntityWithPassengers(e);
                MOBS.incrementAndGet();
            }
            return;
        }
        BlockState current = level.getBlockState(it.pos());
        if (current == it.state()) return;
        if (!free(current, it)) {
            OCCUPIED.incrementAndGet();
            return;
        }
        level.setBlock(it.pos(), it.state(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        PLACED_LIVE.incrementAndGet();
        if (it.blockEntity() != null) {
            BlockEntity b = level.getBlockEntity(it.pos());
            if (b != null) {
                b.loadWithComponents(it.blockEntity(), level.registryAccess());
                b.setChanged();
                level.sendBlockUpdated(it.pos(), it.state(), it.state(), Block.UPDATE_CLIENTS);
            }
        }
    }

    /** True if a structure must not start in this chunk: filler chunks start none. */
    public static boolean isFillerChunk(net.minecraft.world.level.LevelAccessor level, ChunkPos pos) {
        ServerLevel server = level instanceof ServerLevel s ? s : level instanceof WorldGenRegion r ? r.getLevel() : null;
        if (server == null) return false;
        Atlas a = Alias.atlas(server);
        return a != null && Alias.unusedChunk(a, pos.x, pos.z);
    }

    // ------------------------------------------------------------------ events

    @SubscribeEvent
    public static void onLevelLoad(LevelEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel level && Alias.atlas(level) != null) PendingWorldgen.preload(level);
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) PendingWorldgen.unload(level);
    }

    /** 3b. Finished, loaded chunks take what is waiting for them (main thread). */
    @SubscribeEvent
    public static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level) || level.getGameTime() % 10 != 0) return;
        PendingWorldgen store = PendingWorldgen.existing(level);
        if (store == null) return;
        if (level.getGameTime() % 1200 == 0 && QUEUED.get() != lastLogged) { // once a minute, if anything happened
            lastLogged = QUEUED.get();
            SpaceMod.LOGGER.info("[edge decoration] queued {}, placed {} during generation + {} live, {} skipped (real block occupied), "
                            + "{} mobs moved, {} with no real place, {} still waiting",
                    QUEUED.get(), PLACED_IN_GENERATION.get(), PLACED_LIVE.get(), OCCUPIED.get(), MOBS.get(), NO_PLACE.get(), store.size());
        }
        if (store.isEmpty()) return;
        int budget = APPLY_PER_TICK;
        for (long chunk : store.chunks()) {
            if (level.getChunkSource().getChunkNow(ChunkPos.getX(chunk), ChunkPos.getZ(chunk)) == null) continue;
            for (Item it : store.drain(chunk)) applyLive(level, it);
            if (--budget == 0) break;
        }
    }
}
