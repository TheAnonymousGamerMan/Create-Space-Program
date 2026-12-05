package com.spacemod.client.weather;

import com.spacemod.SpaceMod;
import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.weather.WeatherLocal;
import com.spacemod.weather.WeatherNet;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.common.NeoForge;

import javax.annotation.Nullable;

/**
 * The weather on the client (Nov 29): the latest two snapshots from the server (WeatherNet), blended
 * over the step time so changes are gradual, sampled where things are drawn:
 * <ul>
 * <li>at the camera (smoothed over about a second and gone above the cloud layer), for vanilla's
 *     world-wide rain and thunder level, which drives the sky, fog, lightmap and rain sound;</li>
 * <li>per rain column, for which columns get rain or snow drawn (LevelRendererWeatherMixin);</li>
 * <li>anywhere, for isRainingAt on the client and the debug map.</li>
 * </ul>
 */
public final class WeatherClient {
    private WeatherClient() {}

    /** One decoded snapshot. Rain is kept as a rate (intensity x 1.5) like the server's precipitation. */
    static final class Snap {
        String dim;
        int n, circumference, stepTicks;
        double radius, time, steer;
        boolean frozen;
        CubeGrid g;
        float[] rain, cloud, thunder, temp, pres, q, wx, wy, wz, sea, snow, systems;
        /** dewpoint, surface temperature, fog (0..1), fog depth (blocks), ground height above sea (blocks); fog kind (0 none, 1 radiation, 2 advection, 3 frontal) */
        float[] dew, surface, fog, fogDepth, ground;
        byte[] fogKind;
        long recvNanos;
    }

    static Snap prev, cur;
    /** The latest snapshot of each planet (also of the planet below while in space). */
    private static final java.util.Map<String, Snap> LATEST = new java.util.concurrent.ConcurrentHashMap<>();

    @Nullable
    static Snap latest(String dim) {
        return LATEST.get(dim);
    }
    static int received;
    /** The latest weather chart of each planet (W3; ChartMaker), and how many have come. */
    private static final java.util.Map<String, com.spacemod.weather.ChartMaker.Data> CHARTS = new java.util.concurrent.ConcurrentHashMap<>();
    static int chartsReceived;

    @Nullable
    static com.spacemod.weather.ChartMaker.Data chart(Level level) {
        return CHARTS.get(level.dimension().location().toString());
    }

    /** Answers the chart test with the chart this game holds and its own arrival estimates at its player. */
    private static void chartProbe(WeatherNet.ChartProbe p) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        var c = chart(mc.level);
        Planet planet = Planets.round(mc.level.dimension());
        if (c == null || planet == null) {
            net.neoforged.neoforge.network.PacketDistributor.sendToServer(new WeatherNet.ChartReport(p.token(), -1, 0, 0, 0, 0, new int[0], new float[0]));
            return;
        }
        V3 at = new V3(p.x(), p.y(), p.z()); // the place the server asks about (where the player stood when the test began)
        int[] ids = new int[c.storms().size()];
        float[] arr = new float[ids.length];
        for (int i = 0; i < ids.length; i++) {
            var st = c.storms().get(i);
            ids[i] = st.id();
            arr[i] = (float) com.spacemod.weather.StormTracker.arrival(st, at, 12)[0];
        }
        net.neoforged.neoforge.network.PacketDistributor.sendToServer(new WeatherNet.ChartReport(p.token(), c.time(), c.fronts().size(), c.squalls().size(),
                c.storms().size(), c.diagCells().length, ids, arr));
    }
    private static long cameraAt;
    private static float camRain, camThunder, nearby;
    private static long nearbyAt;
    private static final it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap COLUMNS = new it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap();
    private static int columnsTick;

    public static void init() {
        WeatherNet.clientReceiver = WeatherClient::accept;
        WeatherNet.clientProber = WeatherClient::probe;
        WeatherNet.clientChart = c -> { CHARTS.put(c.dimension(), c.data()); chartsReceived++; };
        WeatherNet.clientChartProber = WeatherClient::chartProbe;
        WeatherNet.clientForecast = WeatherClient::acceptForecast;
        WeatherNet.clientForecastProber = WeatherClient::forecastProbe;
        com.spacemod.content.WeatherRadarBlock.openScreen = WeatherRadarScreen::open;
        CloudRenderer.init();
        WeatherLocal.client = WeatherClient::local;
        WeatherLocal.camera = WeatherClient::camera;
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, e -> tick());
        NeoForge.EVENT_BUS.addListener(RegisterClientCommandsEvent.class, WeatherClient::commands);
    }

    private static void commands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("weather").then(Commands.literal("map").executes(c -> {
            Minecraft mc = Minecraft.getInstance();
            mc.tell(() -> mc.setScreen(new WeatherMapScreen()));
            return 1;
        }))));
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("test").then(Commands.literal("metar")
                .executes(c -> metarTest(m -> c.getSource().sendSystemMessage(net.minecraft.network.chat.Component.literal(m)))))));
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("test").then(Commands.literal("clouds")
                .executes(c -> CloudRenderer.test(m -> c.getSource().sendSystemMessage(m))))));
    }

    private static void accept(WeatherNet.Snapshot s) {
        Snap n = decode(s.dimension(), s.n(), s.circumference(), s.radius(), s.time(), s.stepTicks(), s.frozen(), s.steering(), s.systems(), s.data());
        if (n == null) return;
        n.recvNanos = System.nanoTime();
        prev = cur != null && cur.dim.equals(n.dim) && cur.n == n.n ? cur : null;
        cur = n;
        LATEST.put(n.dim, n);
        HISTORY.addLast(n);
        while (HISTORY.size() > 16 || (!HISTORY.isEmpty() && !HISTORY.peekFirst().dim.equals(n.dim))) HISTORY.removeFirst();
        received++;
        COLUMNS.clear();
        WeatherMapScreen.dirty = true;
    }

    /** Unpacks the cell fields of a snapshot or forecast frame; null if they don't unpack. */
    @Nullable
    static Snap decode(String dim, int gridN, int circumference, double radius, double time, int stepTicks, boolean frozen, double steering, float[] systems, byte[] data) {
        byte[] raw;
        int cells = 6 * gridN * gridN;
        try {
            raw = WeatherNet.inflate(data, cells * WeatherNet.BYTES_PER_CELL);
            WeatherNet.undelta(raw, cells);
        } catch (Exception e) {
            SpaceMod.LOGGER.warn("[weather] bad snapshot: {}", e.toString());
            return null;
        }
        Snap n = new Snap();
        n.dim = dim; n.n = gridN; n.circumference = circumference; n.radius = radius; n.time = time;
        n.stepTicks = stepTicks; n.frozen = frozen; n.steer = steering; n.systems = systems;
        n.g = CubeGrid.of(gridN);
        n.rain = new float[cells]; n.cloud = new float[cells]; n.thunder = new float[cells]; n.temp = new float[cells];
        n.pres = new float[cells]; n.q = new float[cells]; n.wx = new float[cells]; n.wy = new float[cells]; n.wz = new float[cells];
        n.sea = new float[cells]; n.snow = new float[cells];
        n.dew = new float[cells]; n.surface = new float[cells]; n.fog = new float[cells]; n.fogDepth = new float[cells]; n.ground = new float[cells];
        n.fogKind = new byte[cells];
        double full = 3 * steering;
        CubeGrid g = n.g;
        for (int k = 0; k < cells; k++) {
            n.rain[k] = (raw[k] & 0xFF) / 255f * 1.5f;
            n.cloud[k] = (raw[cells + k] & 0xFF) / 255f;
            n.thunder[k] = (raw[2 * cells + k] & 0xFF) / 255f;
            n.temp[k] = (raw[3 * cells + k] & 0xFF) / 2f - 64;
            n.pres[k] = (raw[4 * cells + k] & 0xFF) / 2f - 64;
            n.q[k] = (raw[5 * cells + k] & 0xFF) / 8f;
            double a = raw[6 * cells + k] / 127.0 * full, b = raw[7 * cells + k] / 127.0 * full;
            n.wx[k] = (float) (a * g.e1x[k] + b * g.e2x[k]);
            n.wy[k] = (float) (a * g.e1y[k] + b * g.e2y[k]);
            n.wz[k] = (float) (a * g.e1z[k] + b * g.e2z[k]);
            n.sea[k] = (raw[8 * cells + k] & 1) != 0 ? 1 : 0;
            n.snow[k] = (raw[8 * cells + k] & 2) != 0 ? 1 : 0;
            n.fogKind[k] = (byte) ((raw[8 * cells + k] >> 2) & 3);
            n.dew[k] = (raw[9 * cells + k] & 0xFF) / 2f - 64;
            n.surface[k] = (raw[10 * cells + k] & 0xFF) / 2f - 64;
            n.fog[k] = (raw[11 * cells + k] & 0xFF) / 255f;
            n.fogDepth[k] = raw[12 * cells + k] & 0xFF;
            n.ground[k] = raw[13 * cells + k] & 0xFF;
        }
        return n;
    }

    // ------------------------------------------------------------------ observations (METAR, Nov 30)

    /** The last snapshots received (about the last weather hour and a half), for pressure tendency. */
    private static final java.util.ArrayDeque<Snap> HISTORY = new java.util.ArrayDeque<>();

    /** A station name for a place: SM and two letters from its latitude and longitude bands. */
    static String station(V3 d) {
        double lat = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, d.y())))), lon = Math.toDegrees(Math.atan2(d.z(), d.x()));
        char a = (char) ('A' + Math.max(0, Math.min(23, (int) Math.floor((lat + 90) / 7.5))));
        char b = (char) ('A' + Math.max(0, Math.min(23, (int) Math.floor((lon + 180) / 15))));
        return "SM" + a + b;
    }

    /** What a weather station at a world position observes now (see Metar), or null with no weather here. */
    @Nullable
    static com.spacemod.weather.Metar.Obs observe(Level level, double x, double z) {
        Snap s = forLevel(level);
        Planet planet = Planets.round(level.dimension());
        WeatherLocal l = local(level, x, z);
        com.spacemod.weather.Surface sf = surface(level, x, z);
        if (s == null || planet == null || l == null || sf == null) return null;
        V3 d = ClientPlanet.direction(planet, x, z);
        double speed = Math.hypot(l.windEast(), l.windNorth());
        double from = (Math.toDegrees(Math.atan2(-l.windEast(), -l.windNorth())) + 360) % 360;
        double gust = com.spacemod.weather.SurfaceWind.gust(speed, l.thunder());
        double cover = 0, base = 0, top = 0, ground = sf.groundY();
        com.spacemod.weather.CloudField.Fields f = CloudRenderer.fieldsNow(level, true);
        if (f != null) {
            com.spacemod.weather.CloudField.Column c = new com.spacemod.weather.CloudField.Column();
            com.spacemod.weather.CloudField.column(f, d, CloudRenderer.layer(), c);
            if (c.any) { cover = c.cover; ground = c.ground; base = Math.max(0, c.base - c.ground); top = Math.max(base, c.top - c.ground); }
        }
        // pressure an hour ago (the oldest snapshot within the last weather hour and a bit)
        double tendency = Double.NaN;
        for (Snap old : HISTORY) {
            if (old.dim.equals(s.dim) && s.time - old.time >= 0.95 && s.time - old.time <= 1.6) {
                tendency = l.pressure() - sample(old, d).pressure();
                break;
            }
        }
        return new com.spacemod.weather.Metar.Obs(station(d), s.time, from, speed, gust, sf.visibility(), l.rain(), l.thunder(), l.snow(),
                sf.fog(), sf.fogKind(), cover, base, top, ground, sf.airT(), sf.dewpoint(), 1013 + l.pressure(), tendency, sf.surfaceT(), sf.fogTopY());
    }

    /** /spacemod test metar: made-up METAR lines read back (MetarChecks), and the observation where you stand checked against the weather there. */
    private static int metarTest(java.util.function.Consumer<String> say) {
        java.util.List<String> lines = new java.util.ArrayList<>(), problems = new java.util.ArrayList<>();
        com.spacemod.weather.MetarChecks.run(lines, problems);
        say.accept("METAR test: made-up observations written and read back:");
        lines.forEach(say);
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return 0;
        double x = mc.player.getX(), z = mc.player.getZ();
        com.spacemod.weather.Metar.Obs o = observe(mc.level, x, z);
        if (o == null) {
            say.accept("  where you stand: no weather here");
        } else {
            String line = com.spacemod.weather.Metar.encode(o);
            say.accept("  where you stand: " + line);
            for (String w : com.spacemod.weather.Metar.decoded(o, "you")) say.accept("     " + w);
            WeatherLocal l = local(mc.level, x, z);
            com.spacemod.weather.Surface sf = surface(mc.level, x, z);
            double[] r = com.spacemod.weather.Metar.read(line);
            java.util.List<String> bad = new java.util.ArrayList<>();
            if (Math.abs(o.spread() - sf.spread()) > 1e-6) bad.add("spread");
            if (Math.abs(o.visibility() - sf.visibility()) > 1e-6) bad.add("visibility");
            if (l.storm() != line.contains("TS")) bad.add("thunderstorm");
            if (l.wet() != (line.contains("RA") || line.contains("SN"))) bad.add("rain");
            if (Math.abs(r[5] - o.temp()) > 0.5 || Math.abs(r[6] - o.dewpoint()) > 0.5) bad.add("temperatures");
            if (Math.abs(r[7] - o.qnh()) > 0.5) bad.add("pressure");
            say.accept("  the observation agrees with the weather where you stand: " + (bad.isEmpty() ? "yes" : "NO (" + String.join(", ", bad) + ")")
                    + (Double.isNaN(o.tendency()) ? " (pressure tendency after a weather hour of snapshots)" : ""));
            if (!bad.isEmpty()) problems.add("the observation where you stand disagrees on " + String.join(", ", bad));
        }
        say.accept(problems.isEmpty() ? "METAR test PASSED" : "METAR test found problems: " + String.join("; ", problems));
        return 1;
    }

    // ------------------------------------------------------------------ forecasts (W4)

    /** A received forecast: issue weather hour and its frames, each unpacked like a snapshot with its fronts. */
    record ForecastFrame(double lead, double time, Snap snap, java.util.List<com.spacemod.weather.Fronts.Front> fronts, java.util.List<com.spacemod.weather.Fronts.Squall> squalls) {}

    record Forecast(String dim, double issueTime, java.util.List<ForecastFrame> frames) {
        @Nullable
        ForecastFrame at(double lead) {
            for (ForecastFrame f : frames) if (Math.abs(f.lead() - lead) < 1e-6) return f;
            return null;
        }
    }

    private static final java.util.Map<String, Forecast> FORECASTS = new java.util.concurrent.ConcurrentHashMap<>();
    static int forecastsReceived;
    private static long lastForecastRequest;

    @Nullable
    static Forecast forecast(Level level) {
        return FORECASTS.get(level.dimension().location().toString());
    }

    private static void acceptForecast(WeatherNet.Forecast f) {
        Snap now = LATEST.get(f.dimension());
        java.util.List<ForecastFrame> frames = new java.util.ArrayList<>();
        for (WeatherNet.ForecastFrame fr : f.frames()) {
            Snap s = decode(f.dimension(), f.n(), now == null ? 0 : now.circumference, now == null ? 0 : now.radius, fr.time(), now == null ? 100 : now.stepTicks, false, f.steering(), fr.systems(), fr.data());
            if (s == null) return;
            frames.add(new ForecastFrame(fr.lead(), fr.time(), s, fr.fronts(), fr.squalls()));
        }
        FORECASTS.put(f.dimension(), new Forecast(f.dimension(), f.issueTime(), frames));
        forecastsReceived++;
    }

    /** Asks the server for a newer forecast (the radar's forecast view, at most every 2 s while open). */
    static void requestForecast(Level level) {
        long now = System.currentTimeMillis();
        if (now - lastForecastRequest < 2000) return;
        lastForecastRequest = now;
        Forecast f = forecast(level);
        net.neoforged.neoforge.network.PacketDistributor.sendToServer(new WeatherNet.ForecastRequest(f == null ? -1 : f.issueTime()));
    }

    /** Answers the forecast test: the forecast held, and its +1 h rain and temperature at the place asked about. */
    private static void forecastProbe(WeatherNet.ForecastProbe p) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        Forecast f = forecast(mc.level);
        ForecastFrame one = f == null ? null : f.at(1);
        float rain = -1, temp = -99;
        if (one != null) {
            V3 at = new V3(p.x(), p.y(), p.z());
            double[] r = new double[one.snap().rain.length], t = new double[r.length];
            for (int k = 0; k < r.length; k++) { r[k] = one.snap().rain[k] / 1.5; t[k] = one.snap().temp[k]; }
            rain = (float) one.snap().g.sample(r, at);
            temp = (float) one.snap().g.sample(t, at);
        }
        net.neoforged.neoforge.network.PacketDistributor.sendToServer(new WeatherNet.ForecastReport(p.token(), f == null ? -1 : f.issueTime(),
                f == null ? 0 : f.frames().size(), rain, temp));
    }

    /** Answers the multiplayer weather test with what this game shows at its player. */
    private static void probe(WeatherNet.Probe p) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        var level = mc.level;
        double x = mc.player.getX(), z = mc.player.getZ();
        WeatherLocal l = local(level, x, z);
        Snap s = forLevel(level);
        BlockPos at = mc.player.blockPosition();
        Biome biome = level.getBiome(at).value();
        String col = column(biome, at).name(), own = biome.getPrecipitationAt(at).name();
        net.neoforged.neoforge.network.PacketDistributor.sendToServer(new WeatherNet.Report(p.token(), level.dimension().location().toString(),
                s == null ? -1 : s.time, received, l == null ? -1 : (float) l.rain(), l == null ? -1 : (float) l.thunder(),
                level.getRainLevel(1f), level.getThunderLevel(1f), nearbyRain(level, 1f, -1f), col, own,
                com.spacemod.planet.LocalSun.skyDarken(level, x, z)));
    }

    private static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) { prev = cur = null; return; }
        if (++columnsTick % 10 == 0) COLUMNS.clear();
    }

    /** How far the blend from the previous snapshot to the latest has got (0..1). */
    static double blend() {
        if (prev == null || cur == null) return 1;
        double secs = (System.nanoTime() - cur.recvNanos) / 1e9, step = Math.max(0.05, cur.stepTicks / 20.0);
        return Math.max(0, Math.min(1, secs / step));
    }

    @Nullable
    static Snap forLevel(Level level) {
        Snap s = cur;
        if (s == null || !s.dim.equals(level.dimension().location().toString())) return null;
        return s;
    }

    /** The weather at a world position (blended between the last two snapshots). */
    @Nullable
    public static WeatherLocal local(Level level, double x, double z) {
        Snap s = forLevel(level);
        Planet planet = Planets.round(level.dimension());
        if (s == null || planet == null) return null;
        V3 d = ClientPlanet.direction(planet, x, z); // client x/z are the player's chart, not canonical
        WeatherLocal now = sample(s, d);
        Snap p = prev;
        double a = blend();
        if (p == null || a >= 1) return now;
        WeatherLocal was = sample(p, d);
        return new WeatherLocal(lerp(was.rain(), now.rain(), a), lerp(was.cloud(), now.cloud(), a), lerp(was.thunder(), now.thunder(), a),
                a < 0.5 ? was.snow() : now.snow(), lerp(was.temperature(), now.temperature(), a), lerp(was.pressure(), now.pressure(), a),
                lerp(was.windEast(), now.windEast(), a), lerp(was.windNorth(), now.windNorth(), a));
    }

    /** Ground-level weather (dewpoint, fog, visibility) at a client position, from the latest snapshot. */
    @Nullable
    public static com.spacemod.weather.Surface surface(Level level, double x, double z) {
        Snap s = forLevel(level);
        Planet planet = Planets.round(level.dimension());
        if (s == null || planet == null) return null;
        return surface(s, ClientPlanet.direction(planet, x, z), level.getSeaLevel());
    }

    static com.spacemod.weather.Surface surface(Snap s, V3 d, double seaLevel) {
        return com.spacemod.weather.Surface.sample(s.g, new com.spacemod.weather.Surface.Cells() {
            public double airT(int k) { return s.temp[k]; }
            public double dewpoint(int k) { return s.dew[k]; }
            public double surfaceT(int k) { return s.surface[k]; }
            public double fog(int k) { return s.fog[k]; }
            public int fogKind(int k) { return s.fogKind[k]; }
            public double fogDepth(int k) { return s.fogDepth[k]; }
            public double ground(int k) { return s.ground[k]; }
            public double rain(int k) { return s.rain[k] / 1.5; }
        }, seaLevel, d);
    }

    static WeatherLocal sample(Snap s, V3 d) {
        return WeatherLocal.sample(s.g, s.rain, s.cloud, s.thunder, s.temp, s.pres, s.wx, s.wy, s.wz, s.radius, d);
    }

    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }

    /** Rain and thunder at the camera, eased (time constant about a second), none above the cloud layer. */
    @Nullable
    private static float[] camera(Level level, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        if (forLevel(level) == null) return null;
        long now = System.nanoTime();
        if (now - cameraAt > 20_000_000L) { // at most 50 times a second
            double dt = cameraAt == 0 ? 1 : Math.min(1, (now - cameraAt) / 1e9);
            cameraAt = now;
            var cam = mc.gameRenderer.getMainCamera().getPosition();
            WeatherLocal l = local(level, cam.x, cam.z);
            double fade = Math.max(0, Math.min(1, (300 - cam.y) / 40.0)); // above the clouds: no rain
            double rain = l == null ? 0 : l.rain() * fade, thunder = l == null ? 0 : l.thunder() * fade;
            double k = 1 - Math.exp(-dt / 1.0);
            camRain += (float) ((rain - camRain) * k);
            camThunder += (float) ((thunder - camThunder) * k);
        }
        return new float[]{camRain, camThunder * camRain};
    }

    /** Strength for drawing rain: the heaviest local rain within about 24 blocks of the camera. */
    public static float nearbyRain(Level level, float partialTick, float vanilla) {
        if (forLevel(level) == null) return vanilla;
        long now = System.nanoTime();
        if (now - nearbyAt > 250_000_000L) {
            nearbyAt = now;
            var cam = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
            double best = 0;
            for (int i = 0; i < 9; i++) {
                double ang = i * Math.PI / 4, r = i == 8 ? 0 : 24;
                WeatherLocal l = local(level, cam.x + Math.cos(ang) * r, cam.z + Math.sin(ang) * r);
                if (l != null) best = Math.max(best, l.rain());
            }
            double fade = Math.max(0, Math.min(1, (300 - cam.y) / 40.0));
            nearby = (float) (best * fade);
        }
        return nearby;
    }

    /** What falls in a rain column: none where it is dry, snow where it is freezing (or the biome snows), else the biome's own. */
    public static Biome.Precipitation column(Biome biome, BlockPos pos) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || forLevel(mc.level) == null) return biome.getPrecipitationAt(pos);
        long key = BlockPos.asLong(pos.getX(), 0, pos.getZ());
        byte cached = COLUMNS.getOrDefault(key, (byte) -1);
        Biome.Precipitation out;
        if (cached >= 0) out = Biome.Precipitation.values()[cached];
        else {
            WeatherLocal l = local(mc.level, pos.getX() + 0.5, pos.getZ() + 0.5);
            Biome.Precipitation b = biome.getPrecipitationAt(pos);
            out = l == null || l.rain() < 0.05 || b == Biome.Precipitation.NONE ? Biome.Precipitation.NONE
                    : l.snow() ? Biome.Precipitation.SNOW : b;
            COLUMNS.put(key, (byte) out.ordinal());
        }
        return out;
    }
}
