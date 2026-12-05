package com.spacemod.weather;

import com.spacemod.planet.CubeGrid;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;

/**
 * The weather saved with the world, per planet dimension (data/spacemod_weather.dat): the grid
 * size, the simulation clock and random seed, temperature, humidity, cloud water, pressure, wind,
 * rain and thunder per cell, the weather systems with their fronts, free fronts and squall lines, forced weather, whether it is frozen, and a
 * checksum of the state as saved (compared on loading: the persistence check).
 */
public final class WeatherData extends SavedData {
    static final String NAME = "spacemod_weather";

    @Nullable private CompoundTag pending;
    @Nullable private Weather weather;
    long savedHash;
    /** The save predates the surface/fog fields (its checksum covers fewer fields, so it can't be compared). */
    boolean olderFormat;
    boolean frozen;

    static WeatherData get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(new SavedData.Factory<>(WeatherData::new, WeatherData::load, null), NAME);
    }

    static WeatherData load(CompoundTag tag, HolderLookup.Provider lookup) {
        WeatherData d = new WeatherData();
        d.pending = tag.copy();
        d.savedHash = tag.getLong("hash");
        d.frozen = tag.getBoolean("frozen");
        return d;
    }

    void attach(Weather w) {
        weather = w;
    }

    /** The saved state if it fits this grid (else null: starts afresh). Read once. */
    @Nullable
    WeatherSim.State take(CubeGrid g) {
        CompoundTag t = pending;
        pending = null;
        if (t == null || t.getInt("n") != g.n) return null;
        WeatherSim.State s = new WeatherSim.State(g.cells);
        s.time = t.getDouble("time");
        s.seed = t.getLong("seed");
        s.t = floats(t, "t", g.cells); s.q = floats(t, "q", g.cells); s.c = floats(t, "c", g.cells); s.p = floats(t, "p", g.cells);
        s.wx = floats(t, "wx", g.cells); s.wy = floats(t, "wy", g.cells); s.wz = floats(t, "wz", g.cells);
        s.precip = floats(t, "precip", g.cells); s.thunder = floats(t, "thunder", g.cells);
        if (s.t == null || s.q == null || s.c == null || s.p == null) return null;
        if (s.wx == null) { s.wx = new float[g.cells]; s.wy = new float[g.cells]; s.wz = new float[g.cells]; }
        if (s.precip == null) s.precip = new float[g.cells];
        if (s.thunder == null) s.thunder = new float[g.cells];
        // surface temperature and fog (added with W1): older saves start with the surface at the air's temperature and no fog
        float[] ts = floats(t, "ts", g.cells);
        olderFormat = ts == null;
        s.ts = ts != null ? ts : s.t.clone();
        float[] fr = floats(t, "fogR", g.cells), fa = floats(t, "fogA", g.cells), ff = floats(t, "fogF", g.cells);
        if (fr != null) s.fogR = fr;
        if (fa != null) s.fogA = fa;
        if (ff != null) s.fogF = ff;
        for (Tag e : t.getList("systems", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) e;
            WeatherSim.System3 x = new WeatherSim.System3();
            x.x = c.getDouble("x"); x.y = c.getDouble("y"); x.z = c.getDouble("z");
            x.amp = c.getDouble("amp"); x.radius = c.getDouble("r"); x.age = c.getDouble("age"); x.life = c.getDouble("life");
            // fronts of a low (added with W2; older saves: the low decides afresh)
            x.id = c.getInt("id"); x.fronts = c.getInt("fronts"); x.frontsDone = c.getBoolean("frontsDone");
            x.frontContrast = c.getDouble("fc"); x.coldBearing = c.getDouble("cb"); x.warmBearing = c.getDouble("wb");
            x.frontLength = c.getDouble("fl"); x.occlusion = c.getDouble("occ");
            x.anchor = c.getInt("anchor"); x.target = c.getDouble("target"); // pressurizer systems
            s.systems.add(x);
        }
        for (Tag e : t.getList("fronts", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) e;
            Fronts.Front f = new Fronts.Front();
            f.id = c.getInt("id"); f.kind = c.getInt("kind"); f.system = c.getInt("system");
            f.pts = doubles(c, "pts"); f.coldSign = c.getDouble("coldSign");
            f.contrast = c.getDouble("contrast"); f.age = c.getDouble("age"); f.life = c.getDouble("life"); f.speed = c.getDouble("speed");
            if (f.pts.length >= 6 && f.pts.length % 3 == 0) s.freeFronts.add(f);
        }
        for (Tag e : t.getList("squalls", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) e;
            Fronts.Squall q = new Fronts.Squall();
            q.id = c.getInt("id"); q.pts = doubles(c, "pts");
            q.mx = c.getDouble("mx"); q.my = c.getDouble("my"); q.mz = c.getDouble("mz");
            q.speed = c.getDouble("speed"); q.intensity = c.getDouble("intensity"); q.age = c.getDouble("age"); q.life = c.getDouble("life");
            if (q.pts.length >= 6 && q.pts.length % 3 == 0) s.squalls.add(q);
        }
        s.nextId = Math.max(1, t.getInt("nextId"));
        for (Tag e : t.getList("forced", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) e;
            WeatherSim.Forced f = new WeatherSim.Forced();
            f.id = c.getInt("id"); f.kind = c.getString("kind");
            f.x = c.getDouble("x"); f.y = c.getDouble("y"); f.z = c.getDouble("z");
            f.radius = c.getDouble("r"); f.hoursLeft = c.getDouble("left");
            s.forced.add(f);
        }
        return s;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider lookup) {
        Weather w = weather;
        if (w == null || w.state == null) {
            if (pending != null) return pending.copy(); // not running yet: keep what was there
            return tag;
        }
        WeatherSim.State s = w.state;
        tag.putInt("n", w.grid.n);
        tag.putDouble("time", s.time);
        tag.putLong("seed", s.seed);
        put(tag, "t", s.t); put(tag, "q", s.q); put(tag, "c", s.c); put(tag, "p", s.p);
        put(tag, "wx", s.wx); put(tag, "wy", s.wy); put(tag, "wz", s.wz);
        put(tag, "precip", s.precip); put(tag, "thunder", s.thunder);
        put(tag, "ts", s.ts); put(tag, "fogR", s.fogR); put(tag, "fogA", s.fogA); put(tag, "fogF", s.fogF);
        ListTag sys = new ListTag();
        for (WeatherSim.System3 x : s.systems) {
            CompoundTag c = new CompoundTag();
            c.putDouble("x", x.x); c.putDouble("y", x.y); c.putDouble("z", x.z);
            c.putDouble("amp", x.amp); c.putDouble("r", x.radius); c.putDouble("age", x.age); c.putDouble("life", x.life);
            c.putInt("id", x.id); c.putInt("fronts", x.fronts); c.putBoolean("frontsDone", x.frontsDone);
            c.putDouble("fc", x.frontContrast); c.putDouble("cb", x.coldBearing); c.putDouble("wb", x.warmBearing);
            c.putDouble("fl", x.frontLength); c.putDouble("occ", x.occlusion);
            c.putInt("anchor", x.anchor); c.putDouble("target", x.target);
            sys.add(c);
        }
        tag.put("systems", sys);
        ListTag fr = new ListTag();
        for (Fronts.Front f : s.freeFronts) {
            CompoundTag c = new CompoundTag();
            c.putInt("id", f.id); c.putInt("kind", f.kind); c.putInt("system", f.system);
            putDoubles(c, "pts", f.pts); c.putDouble("coldSign", f.coldSign);
            c.putDouble("contrast", f.contrast); c.putDouble("age", f.age); c.putDouble("life", f.life); c.putDouble("speed", f.speed);
            fr.add(c);
        }
        tag.put("fronts", fr);
        ListTag sq = new ListTag();
        for (Fronts.Squall q : s.squalls) {
            CompoundTag c = new CompoundTag();
            c.putInt("id", q.id); putDoubles(c, "pts", q.pts);
            c.putDouble("mx", q.mx); c.putDouble("my", q.my); c.putDouble("mz", q.mz);
            c.putDouble("speed", q.speed); c.putDouble("intensity", q.intensity); c.putDouble("age", q.age); c.putDouble("life", q.life);
            sq.add(c);
        }
        tag.put("squalls", sq);
        tag.putInt("nextId", s.nextId);
        ListTag fl = new ListTag();
        for (WeatherSim.Forced f : w.forced) {
            CompoundTag c = new CompoundTag();
            c.putInt("id", f.id); c.putString("kind", f.kind);
            c.putDouble("x", f.x); c.putDouble("y", f.y); c.putDouble("z", f.z);
            c.putDouble("r", f.radius); c.putDouble("left", f.hoursLeft);
            fl.add(c);
        }
        tag.put("forced", fl);
        tag.putBoolean("frozen", w.frozen);
        // checksum of exactly what was written (the systems count is part of it)
        WeatherSim.State check = s.copy();
        savedHash = check.hash();
        tag.putLong("hash", savedHash);
        return tag;
    }

    private static void put(CompoundTag tag, String key, float[] a) {
        ByteBuffer b = ByteBuffer.allocate(a.length * 4);
        for (float v : a) b.putFloat(v);
        tag.putByteArray(key, b.array());
    }

    private static void putDoubles(CompoundTag tag, String key, double[] a) {
        ByteBuffer b = ByteBuffer.allocate(a.length * 8);
        for (double v : a) b.putDouble(v);
        tag.putByteArray(key, b.array());
    }

    private static double[] doubles(CompoundTag tag, String key) {
        byte[] raw = tag.getByteArray(key);
        ByteBuffer b = ByteBuffer.wrap(raw);
        double[] a = new double[raw.length / 8];
        for (int i = 0; i < a.length; i++) a[i] = b.getDouble();
        return a;
    }

    @Nullable
    private static float[] floats(CompoundTag tag, String key, int n) {
        byte[] raw = tag.getByteArray(key);
        if (raw.length != n * 4) return null;
        ByteBuffer b = ByteBuffer.wrap(raw);
        float[] a = new float[n];
        for (int i = 0; i < n; i++) a[i] = b.getFloat();
        return a;
    }
}
