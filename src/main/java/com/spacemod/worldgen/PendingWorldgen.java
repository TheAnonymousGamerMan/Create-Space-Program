package com.spacemod.worldgen;

import com.spacemod.SpaceMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.saveddata.SavedData;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Generated blocks and mobs waiting for their real chunk (see {@link EdgeDecoration}), saved with
 * the world so nothing is lost if the real chunk is generated or loaded in a later session.
 *
 * Thread-safe: world generation adds from worker threads, the main thread and generation drain.
 * Adding happens inside {@code compute} and draining removes the whole queue atomically, so an
 * item can never be added to a queue that has already been taken.
 */
public final class PendingWorldgen extends SavedData {
    private static final String NAME = "spacemod_pending_worldgen";
    private static final Map<ServerLevel, PendingWorldgen> LOADED = new ConcurrentHashMap<>();

    /** A block to place (state set) or a mob to add (entity set), in real coordinates. */
    public record Item(BlockPos pos, @Nullable BlockState state, @Nullable BlockState expected,
                       @Nullable CompoundTag blockEntity, @Nullable CompoundTag entity) {}

    private final ConcurrentHashMap<Long, ConcurrentLinkedQueue<Item>> byChunk = new ConcurrentHashMap<>();

    // ------------------------------------------------------------------ access

    /** Loads the store for a planet level. Call on the main thread (LevelEvent.Load). */
    public static void preload(ServerLevel level) {
        get(level);
    }

    public static void unload(ServerLevel level) {
        LOADED.remove(level);
    }

    /** The store for this level, loading it on first use. */
    public static PendingWorldgen get(ServerLevel level) {
        PendingWorldgen p = LOADED.get(level);
        if (p != null) return p;
        synchronized (LOADED) { // only reached off the main thread if preload was skipped
            return LOADED.computeIfAbsent(level, l -> l.getDataStorage().computeIfAbsent(
                    new SavedData.Factory<>(PendingWorldgen::new, PendingWorldgen::load), NAME));
        }
    }

    /** The store if it is loaded (never loads it). */
    @Nullable
    public static PendingWorldgen existing(ServerLevel level) {
        return LOADED.get(level);
    }

    // ------------------------------------------------------------------ queue

    public void add(Item item) {
        long chunk = ChunkPos.asLong(item.pos().getX() >> 4, item.pos().getZ() >> 4);
        byChunk.compute(chunk, (k, q) -> {
            if (q == null) q = new ConcurrentLinkedQueue<>();
            q.add(item);
            return q;
        });
        setDirty();
    }

    /** Takes everything waiting for this chunk (empty list if nothing). */
    public List<Item> drain(long chunk) {
        ConcurrentLinkedQueue<Item> q = byChunk.remove(chunk);
        if (q == null) return List.of();
        setDirty();
        return new ArrayList<>(q);
    }

    public boolean isEmpty() {
        return byChunk.isEmpty();
    }

    /** Chunks with something waiting (a snapshot). */
    public long[] chunks() {
        return byChunk.keySet().stream().mapToLong(Long::longValue).toArray();
    }

    public int size() {
        int n = 0;
        for (ConcurrentLinkedQueue<Item> q : byChunk.values()) n += q.size();
        return n;
    }

    // ------------------------------------------------------------------ saving

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag items = new ListTag();
        for (ConcurrentLinkedQueue<Item> q : byChunk.values()) {
            for (Item it : q) {
                CompoundTag t = new CompoundTag();
                t.putLong("pos", it.pos().asLong());
                if (it.state() != null) t.put("state", NbtUtils.writeBlockState(it.state()));
                if (it.expected() != null) t.put("expected", NbtUtils.writeBlockState(it.expected()));
                if (it.blockEntity() != null) t.put("block_entity", it.blockEntity());
                if (it.entity() != null) t.put("entity", it.entity());
                items.add(t);
            }
        }
        tag.put("items", items);
        return tag;
    }

    private static PendingWorldgen load(CompoundTag tag, HolderLookup.Provider registries) {
        PendingWorldgen p = new PendingWorldgen();
        var blocks = BuiltInRegistries.BLOCK.asLookup();
        ListTag items = tag.getList("items", Tag.TAG_COMPOUND);
        for (int i = 0; i < items.size(); i++) {
            CompoundTag t = items.getCompound(i);
            p.add(new Item(BlockPos.of(t.getLong("pos")),
                    t.contains("state") ? NbtUtils.readBlockState(blocks, t.getCompound("state")) : null,
                    t.contains("expected") ? NbtUtils.readBlockState(blocks, t.getCompound("expected")) : null,
                    t.contains("block_entity") ? t.getCompound("block_entity") : null,
                    t.contains("entity") ? t.getCompound("entity") : null));
        }
        if (!items.isEmpty()) SpaceMod.LOGGER.info("Loaded {} pending edge-decoration items", items.size());
        p.setDirty(false);
        return p;
    }
}
