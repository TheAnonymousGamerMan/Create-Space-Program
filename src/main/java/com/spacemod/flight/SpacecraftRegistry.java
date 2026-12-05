package com.spacemod.flight;

import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.SavedData;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Every spacecraft the server knows, loaded or not, saved with the world
 * (data/spacemod_spacecraft.dat in the overworld): where it was last seen, where Sable is
 * holding it while unloaded, and its orbit if it was coasting. Lets players find and recover
 * an orbiting ship without visiting the chunk it unloaded in.
 */
public final class SpacecraftRegistry extends SavedData {
    public static final String NAME = "spacemod_spacecraft";

    public static final class Entry {
        public UUID id;
        public String name = "";
        public String dimension = "minecraft:overworld";
        /** "loaded" or "unloaded". */
        public String status = "loaded";
        public long lastSeen;
        public double x, y, z;
        /** Chunk Sable moved it to when it unloaded (or that it is saved under), if known. */
        @Nullable public ChunkPos holdingChunk;
        @Nullable public ChunkPos pointerChunk;
        public boolean rails;
        public double rx, ry, rz, vx, vy, vz, epoch;

        public Kepler.State orbit() {
            return new Kepler.State(new D3(rx, ry, rz), new D3(vx, vy, vz));
        }

        public String shortId() {
            return id.toString().substring(0, 8);
        }

        CompoundTag save() {
            CompoundTag t = new CompoundTag();
            t.putUUID("id", id);
            t.putString("name", name);
            t.putString("dimension", dimension);
            t.putString("status", status);
            t.putLong("lastSeen", lastSeen);
            t.putDouble("x", x);
            t.putDouble("y", y);
            t.putDouble("z", z);
            if (holdingChunk != null) t.putLong("holding", holdingChunk.toLong());
            if (pointerChunk != null) t.putLong("pointer", pointerChunk.toLong());
            t.putBoolean("rails", rails);
            if (rails) {
                t.putDouble("rx", rx);
                t.putDouble("ry", ry);
                t.putDouble("rz", rz);
                t.putDouble("vx", vx);
                t.putDouble("vy", vy);
                t.putDouble("vz", vz);
                t.putDouble("epoch", epoch);
            }
            return t;
        }

        static Entry load(CompoundTag t) {
            Entry e = new Entry();
            e.id = t.getUUID("id");
            e.name = t.getString("name");
            e.dimension = t.getString("dimension");
            e.status = t.getString("status");
            e.lastSeen = t.getLong("lastSeen");
            e.x = t.getDouble("x");
            e.y = t.getDouble("y");
            e.z = t.getDouble("z");
            if (t.contains("holding")) e.holdingChunk = new ChunkPos(t.getLong("holding"));
            if (t.contains("pointer")) e.pointerChunk = new ChunkPos(t.getLong("pointer"));
            e.rails = t.getBoolean("rails");
            if (e.rails) {
                e.rx = t.getDouble("rx");
                e.ry = t.getDouble("ry");
                e.rz = t.getDouble("rz");
                e.vx = t.getDouble("vx");
                e.vy = t.getDouble("vy");
                e.vz = t.getDouble("vz");
                e.epoch = t.getDouble("epoch");
            }
            return e;
        }
    }

    private final Map<UUID, Entry> entries = new LinkedHashMap<>();

    public static SpacecraftRegistry get(MinecraftServer server) {
        ServerLevel overworld = server.overworld();
        return overworld.getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(SpacecraftRegistry::new, SpacecraftRegistry::load, null), NAME);
    }

    public static SpacecraftRegistry load(CompoundTag tag, HolderLookup.Provider lookup) {
        SpacecraftRegistry r = new SpacecraftRegistry();
        ListTag list = tag.getList("ships", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            Entry e = Entry.load(list.getCompound(i));
            // After a restart nothing is loaded yet: a ship that was loaded when the server
            // stopped is now saved by Sable under its last position (or its storage pointer).
            if ("loaded".equals(e.status)) {
                e.status = "unloaded";
                if (e.holdingChunk == null) e.holdingChunk = new ChunkPos((int) Math.floor(e.x) >> 4, (int) Math.floor(e.z) >> 4);
            }
            r.entries.put(e.id, e);
        }
        return r;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider lookup) {
        ListTag list = new ListTag();
        for (Entry e : entries.values()) list.add(e.save());
        tag.put("ships", list);
        return tag;
    }

    public Entry getOrCreate(UUID id) {
        Entry e = entries.computeIfAbsent(id, k -> {
            Entry n = new Entry();
            n.id = k;
            return n;
        });
        setDirty();
        return e;
    }

    @Nullable
    public Entry get(UUID id) {
        return entries.get(id);
    }

    public void remove(UUID id) {
        if (entries.remove(id) != null) setDirty();
    }

    public List<Entry> all() {
        return new ArrayList<>(entries.values());
    }

    /** Entries whose id starts with the given text (or whose name equals it). */
    public List<Entry> find(String key) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries.values()) {
            if (e.id.toString().startsWith(key) || e.name.equalsIgnoreCase(key)) out.add(e);
        }
        return out;
    }
}
