package com.spacemod.space;

import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.orbit.SpaceBubble;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The space dimension's bubbles, saved with the world (data/spacemod_bubbles.dat of the space
 * dimension): each bubble's slot, anchor (canonical state at a time, with its reference body) and
 * members, plus every ship body's last canonical state (used to re-adopt a ship found without a
 * bubble, e.g. after the data file was lost).
 *
 * Ships themselves are saved by Sable at their Minecraft positions, the anchor here at the same
 * game time, so after a restart each ship's canonical state is anchor(t) + M(p - slot) exactly as
 * before. While a ship is unloaded it stays put in Minecraft and so coasts on its bubble's anchor
 * orbit, which is the right free-fall motion.
 */
public final class BubbleData extends SavedData {
    public static final String NAME = "spacemod_bubbles";

    public static final class Bubble {
        public final int id;
        public SpaceBubble frame;
        public final Set<UUID> ships = new HashSet<>();
        public final Set<UUID> entities = new HashSet<>();
        public long emptySince = -1;
        public long lastRecenter = -1000, recenterWindowStart, recenterPausedUntil;
        public int recentersInWindow;
        public boolean overCapacity;
        /**
         * The bubble's own clock (Nov 30, time warp): how many seconds it is ahead of the world. Its
         * anchor, and so every ship and player in it, lives at world time + clock. Saved.
         */
        public double clock;
        /** Time warp: how many bubble seconds pass per world second (1 = none), who asked, and where it stops (bubble time, NaN = no set end). Not saved. */
        public double warp = 1;
        public UUID warpBy;
        public double warpUntil = Double.NaN;
        public String warpGoal = "";

        Bubble(int id, SpaceBubble frame) { this.id = id; this.frame = frame; }

        /** This bubble's time at world time t. */
        public double time(double t) { return t + clock; }

        public boolean warping() { return warp > 1.0001; }
    }

    /** A ship body's last known canonical state and Minecraft position (p may be null in old saves). */
    public record ShipState(double t, D3 r, D3 v, String ref, int bubble, D3 p) {}

    public final Map<Integer, Bubble> bubbles = new LinkedHashMap<>();
    public final Map<UUID, ShipState> shipStates = new LinkedHashMap<>();
    /** Slots of removed bubbles: never reused, an unloaded ship may still sit there (Nov 27). */
    public final java.util.List<D3> retiredSlots = new java.util.ArrayList<>();
    private int nextId = 1;

    public static BubbleData get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(new SavedData.Factory<>(BubbleData::new, BubbleData::load, null), NAME);
    }

    public Bubble create(D3 slot, SolarSystem.State anchor) {
        Bubble b = new Bubble(nextId++, new SpaceBubble(slot, anchor));
        bubbles.put(b.id, b);
        setDirty();
        return b;
    }

    public void remove(int id) {
        Bubble b = bubbles.remove(id);
        if (b != null) { retiredSlots.add(b.frame.slot); setDirty(); }
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putInt("next", nextId);
        ListTag list = new ListTag();
        for (Bubble b : bubbles.values()) {
            CompoundTag t = new CompoundTag();
            t.putInt("id", b.id);
            putVec(t, "slot", b.frame.slot);
            putState(t, b.frame.anchor());
            if (b.clock != 0) t.putDouble("clock", b.clock);
            ListTag ships = new ListTag();
            for (UUID u : b.ships) { CompoundTag s = new CompoundTag(); s.putUUID("u", u); ships.add(s); }
            t.put("ships", ships);
            ListTag ents = new ListTag();
            for (UUID u : b.entities) { CompoundTag s = new CompoundTag(); s.putUUID("u", u); ents.add(s); }
            t.put("entities", ents);
            list.add(t);
        }
        tag.put("bubbles", list);
        ListTag states = new ListTag();
        for (Map.Entry<UUID, ShipState> e : shipStates.entrySet()) {
            CompoundTag t = new CompoundTag();
            t.putUUID("u", e.getKey());
            ShipState s = e.getValue();
            t.putDouble("t", s.t());
            putVec(t, "r", s.r());
            putVec(t, "v", s.v());
            t.putString("ref", s.ref());
            t.putInt("bubble", s.bubble());
            if (s.p() != null) putVec(t, "p", s.p());
            states.add(t);
        }
        tag.put("shipStates", states);
        ListTag retired = new ListTag();
        for (D3 r : retiredSlots) { CompoundTag t = new CompoundTag(); putVec(t, "s", r); retired.add(t); }
        tag.put("retired", retired);
        return tag;
    }

    public static BubbleData load(CompoundTag tag, HolderLookup.Provider registries) {
        BubbleData d = new BubbleData();
        d.nextId = Math.max(1, tag.getInt("next"));
        SolarSystem sys = Celestial.system();
        for (Tag x : tag.getList("bubbles", Tag.TAG_COMPOUND)) {
            CompoundTag t = (CompoundTag) x;
            SolarSystem.Body ref = sys.byName(t.getString("ref"));
            if (ref == null) ref = sys.overworld;
            SolarSystem.State anchor = new SolarSystem.State(t.getDouble("t"), getVec(t, "r"), getVec(t, "v"), ref);
            Bubble b = new Bubble(t.getInt("id"), new SpaceBubble(getVec(t, "slot"), anchor));
            b.clock = t.getDouble("clock");
            for (Tag s : t.getList("ships", Tag.TAG_COMPOUND)) b.ships.add(((CompoundTag) s).getUUID("u"));
            for (Tag s : t.getList("entities", Tag.TAG_COMPOUND)) b.entities.add(((CompoundTag) s).getUUID("u"));
            d.bubbles.put(b.id, b);
            d.nextId = Math.max(d.nextId, b.id + 1);
        }
        for (Tag x : tag.getList("shipStates", Tag.TAG_COMPOUND)) {
            CompoundTag t = (CompoundTag) x;
            d.shipStates.put(t.getUUID("u"), new ShipState(t.getDouble("t"), getVec(t, "r"), getVec(t, "v"), t.getString("ref"), t.getInt("bubble"),
                    t.contains("px") ? getVec(t, "p") : null));
        }
        for (Tag x : tag.getList("retired", Tag.TAG_COMPOUND)) d.retiredSlots.add(getVec((CompoundTag) x, "s"));
        com.spacemod.SpaceMod.LOGGER.info("[bubbles] loaded {} bubble(s), {} ship state(s)", d.bubbles.size(), d.shipStates.size());
        return d;
    }

    private static void putState(CompoundTag t, SolarSystem.State s) {
        t.putDouble("t", s.t());
        putVec(t, "r", s.r());
        putVec(t, "v", s.v());
        t.putString("ref", s.ref().name);
    }

    static void putVec(CompoundTag t, String k, D3 v) {
        t.putDouble(k + "x", v.x());
        t.putDouble(k + "y", v.y());
        t.putDouble(k + "z", v.z());
    }

    static D3 getVec(CompoundTag t, String k) {
        return new D3(t.getDouble(k + "x"), t.getDouble(k + "y"), t.getDouble(k + "z"));
    }
}
