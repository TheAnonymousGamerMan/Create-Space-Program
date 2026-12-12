package com.spacemod.weather;

import com.spacemod.SpaceMod;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.planet.Atmosphere;
import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The weather of one round planet with air, on the server (Nov 29).
 *
 * Threads: the simulation step (WeatherSim) runs on one background thread, on a copy of the
 * state with immutable inputs (the planet's fixed terrain statics, computed once, also in the
 * background from the world generator, and the Sun's direction computed on the server thread for
 * the step). At most one step is in flight per planet. Its result is applied on the server
 * thread at the next tick, and only if this planet's level is still the one loaded (an epoch
 * check: a result from an unloaded world is dropped). Everything gameplay reads (local weather,
 * forced weather, the network snapshot) changes only on the server thread.
 *
 * Forced weather lives on the server thread (the list here is the truth): each step gets a copy,
 * and the result's drifted positions and remaining hours are copied back by id; entries added
 * while the step ran are kept as they are.
 */
public final class Weather {
    private static final Map<ResourceKey<Level>, Weather> BY_DIM = new HashMap<>();
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "spacemod weather");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY + 1);
        return t;
    });
    private static long epochCounter;
    /** Forecasts run here, apart from the steps (so a forecast never holds a step up). */
    private static final ExecutorService FORECASTS = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "spacemod forecast");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    final ServerLevel level;
    final Planet planet;
    final CubeGrid grid;
    final long epoch;
    @Nullable WeatherSim.Statics statics;
    @Nullable Future<WeatherSim.Statics> staticsJob;
    @Nullable WeatherSim.State state;
    @Nullable Future<Done> job;

    /** A finished step: the new state, its cloud fraction and its packed snapshot fields, all made in the background. */
    record Done(WeatherSim.State state, float[] cloud, byte[] packed, double u, ChartMaker.Data chart) {}

    /** The weather chart (W3): made after each step in the background; its maker keeps the storm tracks and recent temperatures. */
    ChartMaker chartMaker = new ChartMaker();
    @Nullable ChartMaker.Data chart;

    /** Running pressurizers on this planet, by block (see Pressurizers): last report (game time) and what they ask for. */
    record PressurizerReport(Pressurizers.Source source, long seen) {}
    final java.util.Map<Long, PressurizerReport> pressurizers = new java.util.concurrent.ConcurrentHashMap<>();

    /** A running pressurizer says where it is (world x, z: on a ship, where the ship is now) and how fast it turns. Once a second. */
    public static void reportPressurizer(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos, int sign, double rpm, double x, double z) {
        Weather w = of(level);
        if (w == null) return;
        V3 d = WeatherLocal.direction(w.planet, x, z);
        w.pressurizers.put(pos.asLong(), new PressurizerReport(new Pressurizers.Source(pos.asLong(), d, sign, rpm), level.getGameTime()));
    }

    /** Brings the pressurizer systems in line with the pressurizers running now (server thread, before a step). */
    void applyPressurizers() {
        long now = level.getGameTime();
        pressurizers.values().removeIf(r -> now - r.seen() > 60);
        boolean any = !pressurizers.isEmpty();
        if (!any) {
            boolean anchored = false;
            for (WeatherSim.System3 x : state.systems) anchored |= x.anchor != 0;
            if (!anchored) return;
        }
        List<Pressurizers.Source> src = new ArrayList<>();
        for (PressurizerReport r : pressurizers.values()) src.add(r.source());
        double R = planet.radius();
        List<Pressurizers.Group> groups = Pressurizers.combine(src, WeatherConfig.PRESSURIZER_JOIN.get() / R, WeatherConfig.PRESSURIZER_CAP.get(),
                WeatherConfig.PRESSURIZER_LOW.get(), WeatherConfig.PRESSURIZER_HIGH.get());
        Pressurizers.apply(state, groups, 2 * WeatherConfig.PRESSURIZER_JOIN.get() / R, WeatherConfig.PRESSURIZER_RADIUS.get() / R);
    }

    /** The latest forecast (W4) and its packet; the one being made. */
    @Nullable volatile Forecaster.Forecast forecast;
    @Nullable WeatherNet.Forecast forecastPacket;
    @Nullable Future<Object[]> forecastJob;
    int forecastsMade;
    private double forecastSetupMs;

    /** The current state's packed snapshot fields (see WeatherNet.pack); null until packed. */
    @Nullable byte[] packed;
    double packedU;
    long jobStartNanos, jobGameTime;
    double lastStepMs, worstStepMs;
    int stepsDone;
    long lastStepTick = Long.MIN_VALUE;
    boolean frozen;
    int manualSteps;
    final List<WeatherSim.Forced> forced = new ArrayList<>();
    int nextForcedId = 1;
    /** Derived per cell after each step: cloud fraction. */
    float[] cloud;
    /** Network: bytes of the last snapshot, and when the last size line was logged. */
    int lastPacketBytes;
    long lastStatsLog;
    /** Persistence check: whether the state loaded at start matched the checksum saved with it (null: nothing loaded). */
    @Nullable Boolean loadedMatched;
    long loadedHash;

    private Weather(ServerLevel level, Planet planet, int n) {
        this.level = level;
        this.planet = planet;
        this.grid = CubeGrid.of(n);
        this.epoch = ++epochCounter;
    }

    /** The running weather of a level, or null (no weather here, or not ready). */
    @Nullable
    public static Weather of(Level level) {
        Weather w = BY_DIM.get(level.dimension());
        return w != null && w.level == level && w.state != null ? w : null;
    }

    /** As of(), also before the first state (commands, the test). */
    @Nullable
    static Weather raw(Level level) {
        Weather w = BY_DIM.get(level.dimension());
        return w != null && w.level == level ? w : null;
    }

    static boolean enabled() {
        try { return WeatherConfig.ENABLED.get(); } catch (IllegalStateException e) { return false; }
    }

    static WeatherSim.Params params(boolean sources) {
        return new WeatherSim.Params(WeatherConfig.CROSSING_DAYS.get(), WeatherConfig.ELEVATION_SCALE.get(),
                WeatherConfig.SYSTEMS_MIN.get(), WeatherConfig.SYSTEMS_MAX.get(), sources,
                WeatherConfig.FOG_FREQUENCY.get(), WeatherConfig.FOG_DENSITY.get(), WeatherConfig.FOG_THICKNESS.get());
    }

    // ------------------------------------------------------------------ tick

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (!enabled()) return;
        for (ServerLevel level : server.getAllLevels()) {
            Planet p = Planets.round(level.dimension());
            if (p == null || !Atmosphere.of(level.dimension()).any() || !Planets.hasWeather(level.dimension())) continue;
            Weather w = BY_DIM.get(level.dimension());
            int n = WeatherConfig.GRID.get();
            if (w == null || w.level != level || w.grid.n != n) {
                if (w != null) w.cancel();
                w = new Weather(level, p, n);
                BY_DIM.put(level.dimension(), w);
            }
            try {
                w.tick();
            } catch (RuntimeException e) {
                SpaceMod.LOGGER.error("[weather] tick failed for {}", level.dimension().location(), e);
            }
        }
    }

    private void tick() {
        long now = level.getGameTime();
        // 1. the planet's fixed inputs, once, in the background
        if (statics == null) {
            if (staticsJob == null) staticsJob = EXEC.submit(this::computeStatics);
            if (!staticsJob.isDone()) return;
            try {
                statics = staticsJob.get();
            } catch (Exception e) {
                SpaceMod.LOGGER.error("[weather] couldn't read the planet's terrain for its weather", e);
                staticsJob = null;
                return;
            }
        }
        // 2. the state: saved, or fresh
        if (state == null) {
            WeatherData data = WeatherData.get(level);
            WeatherSim.State loaded = data.take(grid);
            if (loaded != null) {
                state = loaded;
                loadedHash = data.savedHash;
                loadedMatched = data.olderFormat ? null : loaded.hash() == data.savedHash;
                frozen = data.frozen;
                forced.addAll(loaded.forced);
                for (WeatherSim.Forced f : forced) nextForcedId = Math.max(nextForcedId, f.id + 1);
                SpaceMod.LOGGER.info("[weather] {}: loaded at weather hour {} ({} systems, {} forced); checksum {} what was saved",
                        planet.name(), String.format("%.1f", state.time), state.systems.size(), forced.size(), loadedMatched == null ? "not comparable (an older save, before fog)" : loadedMatched ? "matches" : "DOES NOT match");
            } else {
                state = WeatherSim.initial(grid, statics, sun(now), params(true), level.getSeed() ^ 0x5EA7_4E12L);
                SpaceMod.LOGGER.info("[weather] {}: new weather, {} x {} cells per face", planet.name(), grid.n, grid.n);
            }
            data.attach(this);
            derive();
            lastStepTick = now;
            sync(recipients());
        }
        // 3. a finished step: applied here, on the server thread
        if (job != null && job.isDone()) {
            Done result = null;
            try {
                result = job.get();
            } catch (Exception e) {
                SpaceMod.LOGGER.warn("[weather] step failed: {}", e.toString());
            }
            job = null;
            if (result != null && BY_DIM.get(level.dimension()) == this && level.getServer().getLevel(level.dimension()) == level) apply(result);
        }
        // 4. forecasts: one every FORECAST_EVERY weather hours, on their own thread
        if (forecastJob != null && forecastJob.isDone()) {
            try {
                Object[] out = forecastJob.get();
                forecast = (Forecaster.Forecast) out[0];
                forecastPacket = (WeatherNet.Forecast) out[1];
                forecastsMade++;
                SpaceMod.LOGGER.info("[weather] {}: forecast issued for weather hour {} (+{} h), {} ms background simulation, {} ms server setup, {} bytes per request",
                        planet.name(), String.format("%.1f", forecast.issueTime()), ForecastChecks.leads(), String.format("%.0f", forecast.makeMs()), String.format("%.2f", forecastSetupMs), forecastBytes(forecastPacket));
            } catch (Exception e) {
                SpaceMod.LOGGER.warn("[weather] forecast failed: {}", e.toString());
            }
            forecastJob = null;
        }
        if (forecastJob == null && (forecast == null || state.time >= forecast.issueTime() + WeatherConfig.FORECAST_EVERY.get() - 1e-6)) startForecast(now);
        // 5. the next step
        boolean due = !frozen && now - lastStepTick >= WeatherConfig.STEP_TICKS.get();
        if (job == null && (due || manualSteps > 0)) start(now, manualSteps > 0 && frozen);
    }

    /** Starts a forecast from the current state (a copy; the live state and its random numbers are never touched). */
    void startForecast(long now) {
        long begin = System.nanoTime();
        WeatherSim.State from = state.copy();
        from.forced.clear();
        for (WeatherSim.Forced f : forced) from.forced.add(f.copy());
        WeatherSim.Statics st = statics;
        WeatherSim.Params prm = params(true);
        CubeGrid g = grid;
        int steps = (int) Math.round(Forecaster.LEADS[Forecaster.LEADS.length - 1] / 0.1);
        double[][] suns = new double[steps + 1][];
        for (int i = 0; i <= steps; i++) suns[i] = sun(now + i * 100L); // worked out here, on the server thread
        double u = WeatherSim.steering(prm), thick = prm.fogThickness();
        String dim = level.dimension().location().toString();
        forecastJob = FORECASTS.submit(() -> {
            Forecaster.Forecast f = Forecaster.make(g, st, from, prm, h -> suns[Math.max(0, Math.min(steps, (int) Math.round(h * 10)))]);
            List<WeatherNet.ForecastFrame> frames = new ArrayList<>();
            for (Forecaster.Frame fr : f.frames()) {
                WeatherSim.State fs = fr.state();
                byte[] pk = WeatherNet.pack(g, fs, cloudOf(g, fs), st, u, thick);
                float[] sys = new float[fs.systems.size() * 4];
                for (int i = 0; i < fs.systems.size(); i++) {
                    WeatherSim.System3 x = fs.systems.get(i);
                    sys[i * 4] = (float) x.x; sys[i * 4 + 1] = (float) x.y; sys[i * 4 + 2] = (float) x.z; sys[i * 4 + 3] = (float) (x.amp * x.strength());
                }
                ChartMaker.Data lines = ChartMaker.initial(fs);
                frames.add(new WeatherNet.ForecastFrame(fr.lead(), fr.time(), sys, pk, lines.fronts(), lines.squalls()));
            }
            return new Object[]{f, new WeatherNet.Forecast(dim, g.n, u, f.issueTime(), frames)};
        });
        forecastSetupMs = (System.nanoTime() - begin) / 1e6;
    }

    private static int forecastBytes(WeatherNet.Forecast p) {
        int b = 0;
        for (WeatherNet.ForecastFrame f : p.frames()) b += f.data().length + f.systems().length * 4;
        return b;
    }

    /** A radar's warning reading at a world position (W5; see Warnings): the live weather and the latest forecast. */
    public static Warnings.Reading warning(Weather w, Warnings.Hazard h, int radiusBlocks, int leadHours, double x, double z) {
        if (w.state == null) return new Warnings.Reading(0, "no weather here yet");
        V3 d = WeatherLocal.direction(w.planet, x, z);
        return Warnings.read(h, radiusBlocks, leadHours, w.grid, w.state, w.forecast, d, w.planet.radius());
    }

    /** A player's radar asks for the latest forecast: sent if it is newer than the one they have. */
    static void forecastRequested(ServerPlayer p, double have) {
        Weather w = of(p.level());
        if (w == null) return;
        WeatherNet.Forecast f = w.forecastPacket;
        if (f != null && f.issueTime() > have + 1e-6) PacketDistributor.sendToPlayer(p, f);
    }

    private WeatherSim.Statics computeStatics() {
        long t0 = System.nanoTime();
        var gen = level.getChunkSource().getGenerator();
        var rs = level.getChunkSource().randomState();
        int sea = gen.getSeaLevel();
        float[] elev = new float[grid.cells], seaMask = new float[grid.cells];
        for (int k = 0; k < grid.cells; k++) {
            int[] b = grid.block(k, planet.circumference());
            int h = gen.getBaseHeight(b[0], b[1], Heightmap.Types.OCEAN_FLOOR_WG, level, rs);
            elev[k] = h - sea;
            seaMask[k] = h < sea ? 1 : 0;
        }
        SpaceMod.LOGGER.info("[weather] {}: terrain under {} weather cells read in {} ms", planet.name(), grid.cells,
                Math.round((System.nanoTime() - t0) / 1e6));
        return new WeatherSim.Statics(elev, seaMask);
    }

    /** The Sun's body-fixed unit direction at a game time. */
    double[] sun(long gameTime) {
        D3 s = Celestial.sunBody(level.dimension(), Celestial.time(gameTime, 0));
        double l = Math.max(1e-12, s.length());
        return new double[]{s.x() / l, s.y() / l, s.z() / l};
    }

    private void start(long now, boolean manual) {
        double dt = manual ? WeatherConfig.STEP_TICKS.get() / 1000.0 : Math.min(0.5, (now - lastStepTick) / 1000.0); // weather hours
        if (manualSteps > 0) manualSteps--;
        lastStepTick = now;
        if (dt <= 0) return;
        applyPressurizers();
        WeatherSim.State in = state.copy();
        in.forced.clear();
        for (WeatherSim.Forced f : forced) in.forced.add(f.copy());
        WeatherSim.Statics st = statics;
        double[] sun = sun(now + (long) (dt * 1000));
        WeatherSim.Params prm = params(true);
        CubeGrid g = grid;
        jobStartNanos = System.nanoTime();
        jobGameTime = now;
        sentBelow = nextForcedId;
        double u = WeatherSim.steering(prm);
        ChartMaker cm = chartMaker;
        job = EXEC.submit(() -> {
            long c0 = System.nanoTime();
            WeatherSim.step(g, st, in, sun, dt, prm);
            float[] cl = cloudOf(g, in);
            byte[] pk = WeatherNet.pack(g, in, cl, st, u, prm.fogThickness());
            long c1 = System.nanoTime();
            ChartMaker.Data ch = cm.make(g, in, st, prm, sun[1], u);
            chartMs = (System.nanoTime() - c1) / 1e6;
            computeMs = (System.nanoTime() - c0) / 1e6;
            return new Done(in, cl, pk, u, ch);
        });
    }

    private void apply(Done done) {
        WeatherSim.State result = done.state();
        long a0 = System.nanoTime();
        lastStepMs = computeMs;
        worstStepMs = Math.max(worstStepMs, lastStepMs);
        double latency = (a0 - jobStartNanos) / 1e6;
        stepsDone++;
        // forced weather: drifted positions and hours back by id; ones added meanwhile stay; expired go
        Map<Integer, WeatherSim.Forced> moved = new HashMap<>();
        for (WeatherSim.Forced f : result.forced) moved.put(f.id, f);
        forced.removeIf(f -> f.id < sentBelow && !moved.containsKey(f.id));
        for (WeatherSim.Forced f : forced) {
            WeatherSim.Forced m = moved.get(f.id);
            if (m != null) { f.x = m.x; f.y = m.y; f.z = m.z; f.hoursLeft = m.hoursLeft; }
        }
        result.forced.clear();
        for (WeatherSim.Forced f : forced) result.forced.add(f.copy());
        for (var change : lateEdits) change.accept(result);
        lateEdits.clear();
        state = result;
        cloud = done.cloud();
        packed = done.packed();
        packedU = done.u();
        chart = done.chart();
        WeatherData.get(level).setDirty();
        sync(recipients());
        double applyMs = (System.nanoTime() - a0) / 1e6;
        worstApplyMs = Math.max(worstApplyMs, applyMs);
        long ms = System.currentTimeMillis();
        if (ms - lastStatsLog > 60_000) {
            lastStatsLog = ms;
            SpaceMod.LOGGER.info("[weather] {}: weather hour {}, step {} ms in the background (worst {} ms), applying on the server thread {} ms (worst {} ms) incl. sending to {} player(s), result ready after {} ms, {} systems, {} forced, snapshot {} bytes per player; chart: {} fronts, {} storms, {} diagnosed boundary cells, made in {} ms",
                    planet.name(), String.format("%.1f", state.time), String.format("%.1f", lastStepMs), String.format("%.1f", worstStepMs),
                    String.format("%.2f", applyMs), String.format("%.2f", worstApplyMs), level.players().size(), String.format("%.0f", latency),
                    state.systems.size(), forced.size(), lastPacketBytes,
                    chart == null ? 0 : chart.fronts().size(), chart == null ? 0 : chart.storms().size(), chart == null ? 0 : chart.diagCells().length, String.format("%.1f", chartMs));
            worstStepMs = 0;
            worstApplyMs = 0;
        }
    }

    private volatile double computeMs;
    volatile double chartMs;
    private double worstApplyMs;

    /** Forced entries with ids below this had been sent to the step that just finished. */
    private int sentBelow;

    /** Cloud fraction and packed snapshot for the current state, on the server thread (only at load and reset). */
    private void derive() {
        cloud = cloudOf(grid, state);
        packedU = WeatherSim.steering(params(true));
        packed = WeatherNet.pack(grid, state, cloud, statics, packedU, WeatherConfig.FOG_THICKNESS.get());
        chart = ChartMaker.initial(state);
    }

    static float[] cloudOf(CubeGrid g, WeatherSim.State s) {
        float[] c = s.c, q = s.q, t = s.t, out = new float[g.cells];
        for (int k = 0; k < g.cells; k++) {
            double rh = q[k] / WeatherSim.saturation(t[k]);
            out[k] = (float) Math.max(0, Math.min(1, c[k] / 1.0 + 1.5 * Math.max(0, rh - 0.8)));
        }
        return out;
    }

    void cancel() {
        if (job != null) job.cancel(false);
        if (staticsJob != null) staticsJob.cancel(false);
        job = null;
    }

    // ------------------------------------------------------------------ queries

    /** Ground-level weather (dewpoint, surface temperature, fog, estimated visibility) at a world position. */
    public Surface surface(double x, double z) {
        V3 d = WeatherLocal.direction(planet, x, z);
        WeatherSim.State s = state;
        float[] elev = statics.elevation();
        double thick = WeatherConfig.FOG_THICKNESS.get();
        return Surface.sample(grid, new Surface.Cells() {
            public double airT(int k) { return s.t[k]; }
            public double dewpoint(int k) { return WeatherSim.dewpoint(s.q[k]); }
            public double surfaceT(int k) { return s.ts[k]; }
            public double fog(int k) { return Math.max(s.fogR[k], Math.max(s.fogA[k], s.fogF[k])); }
            public int fogKind(int k) {
                double f = fog(k);
                return f < 0.02 ? 0 : s.fogR[k] >= f ? 1 : s.fogA[k] >= f ? 2 : 3;
            }
            public double fogDepth(int k) { int kind = fogKind(k); return kind == 0 ? 0 : WeatherSim.fogDepth(kind - 1, fog(k), thick); }
            public double ground(int k) { return Math.max(0, elev[k]); }
            public double rain(int k) { return WeatherSim.intensity(s.precip[k]); }
        }, level.getSeaLevel(), d);
    }

    public WeatherLocal local(double x, double z) {
        V3 d = WeatherLocal.direction(planet, x, z);
        return WeatherLocal.sample(grid, state.precip, cloud, state.thunder, state.t, state.p, state.wx, state.wy, state.wz, planet.radius(), d);
    }

    // ------------------------------------------------------------------ control (server thread)

    /** Forces weather around a point for a while; returns its id. */
    int force(String kind, double x, double z, double radiusBlocks, double realMinutes) {
        V3 d = WeatherLocal.direction(planet, x, z);
        // fog lives on the grid: smaller than about two cells across it would blur away to a trace
        if (kind.startsWith("fog")) radiusBlocks = Math.max(radiusBlocks, 1.1 * grid.h * planet.radius());
        WeatherSim.Forced f = new WeatherSim.Forced();
        f.id = nextForcedId++;
        f.kind = kind;
        f.x = d.x(); f.y = d.y(); f.z = d.z();
        f.radius = radiusBlocks / planet.radius();
        f.hoursLeft = realMinutes * 60.0 / 50.0; // 50 real seconds per weather hour
        forced.add(f);
        manualSteps = Math.max(manualSteps, 1); // shows up at the next step, now
        return f.id;
    }

    /**
     * Changes the simulation state (debug commands, tests: fronts, lows, squall lines). Applied
     * now, and again to the result of a step already running on a copy, so it isn't lost.
     */
    void edit(java.util.function.Consumer<WeatherSim.State> change) {
        if (state == null) return;
        change.accept(state);
        if (job != null) lateEdits.add(change);
        manualSteps = Math.max(manualSteps, 1);
        WeatherData.get(level).setDirty();
    }

    private final List<java.util.function.Consumer<WeatherSim.State>> lateEdits = new ArrayList<>();

    /** Forces weather centred on a direction (tests): radius in radians, hours in weather hours; returns its id. */
    int forceAt(String kind, V3 d, double radius, double hours) {
        WeatherSim.Forced f = new WeatherSim.Forced();
        f.id = nextForcedId++;
        f.kind = kind;
        f.x = d.x(); f.y = d.y(); f.z = d.z();
        f.radius = radius;
        f.hoursLeft = hours;
        forced.add(f);
        manualSteps = Math.max(manualSteps, 1);
        return f.id;
    }

    void unforce(int id) {
        forced.removeIf(f -> f.id == id);
        manualSteps = Math.max(manualSteps, 1);
    }

    void unforce() {
        forced.clear();
        manualSteps = Math.max(manualSteps, 1);
    }

    void reset() {
        cancel();
        lateEdits.clear();
        state = WeatherSim.initial(grid, statics, sun(level.getGameTime()), params(true), level.getRandom().nextLong());
        chartMaker = new ChartMaker();
        if (forecastJob != null) forecastJob.cancel(false);
        forecastJob = null;
        forecast = null;
        forecastPacket = null;
        forced.clear();
        derive();
        WeatherData.get(level).setDirty();
        sync(recipients());
    }

    // ------------------------------------------------------------------ network

    /** Players on this planet, and everyone in space (they see it from orbit: CloudShell). */
    List<ServerPlayer> recipients() {
        List<ServerPlayer> out = new ArrayList<>(level.players());
        var space = level.getServer().getLevel(com.spacemod.space.SpaceBubbles.SPACE);
        if (space != null) out.addAll(space.players());
        return out;
    }

        void sync(List<ServerPlayer> players) {
        if (state == null || players.isEmpty()) return;
        if (packed == null) derive();
        WeatherNet.Snapshot s = WeatherNet.snapshot(this, packed, packedU);
        lastPacketBytes = s.data().length;
        WeatherNet.Chart c = new WeatherNet.Chart(s.dimension(), chart != null ? chart : ChartMaker.initial(state));
        for (ServerPlayer p : players) {
            PacketDistributor.sendToPlayer(p, s);
            PacketDistributor.sendToPlayer(p, c);
        }
    }

    @SubscribeEvent
    public static void onJoin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer p) {
            Weather w = of(p.level());
            if (w != null) w.sync(List.of(p));
        }
    }

    @SubscribeEvent
    public static void onChangeDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer p) {
            Weather w = of(p.level());
            if (w != null) w.sync(List.of(p));
            if (p.level().dimension().equals(com.spacemod.space.SpaceBubbles.SPACE))
                for (Weather each : BY_DIM.values()) if (each.state != null) each.sync(List.of(p));
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        for (Weather w : BY_DIM.values()) w.cancel();
        BY_DIM.clear();
    }
}
