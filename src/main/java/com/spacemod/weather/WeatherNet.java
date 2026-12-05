package com.spacemod.weather;

import com.spacemod.SpaceMod;
import com.spacemod.planet.CubeGrid;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.io.ByteArrayOutputStream;
import java.util.function.Consumer;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * The weather sent to players on a planet after every step (and on joining): the whole grid,
 * quantised to 14 bytes a cell and deflated, plus the weather systems' centres. Per cell:
 * rain intensity, cloud, thunder (0..255 for 0..1), temperature and pressure anomaly (half-degree
 * and half-hPa steps around 0, +-64), humidity (1/8 g/kg), wind along the cell's two face axes
 * (signed, full scale = 3 x the steering speed), flags (sea; snow; fog kind in bits 2-3: 1
 * radiation, 2 advection, 3 frontal), dewpoint and surface temperature (half degrees, +-64), fog
 * (0..255 for 0..1), fog depth (blocks above the ground) and ground height above sea (blocks).
 */
public final class WeatherNet {
    private WeatherNet() {}

    public static final int BYTES_PER_CELL = 14;

    public record Snapshot(String dimension, int n, int circumference, double radius, double time, int stepTicks,
                           boolean frozen, double steering, float[] systems, byte[] data) implements CustomPacketPayload {
        public static final Type<Snapshot> TYPE = new Type<>(SpaceMod.id("weather"));
        public static final StreamCodec<FriendlyByteBuf, Snapshot> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeUtf(p.dimension);
                    buf.writeVarInt(p.n);
                    buf.writeVarInt(p.circumference);
                    buf.writeDouble(p.radius);
                    buf.writeDouble(p.time);
                    buf.writeVarInt(p.stepTicks);
                    buf.writeBoolean(p.frozen);
                    buf.writeDouble(p.steering);
                    buf.writeVarInt(p.systems.length);
                    for (float f : p.systems) buf.writeFloat(f);
                    buf.writeByteArray(p.data);
                },
                buf -> {
                    String d = buf.readUtf();
                    int n = buf.readVarInt(), c = buf.readVarInt();
                    double r = buf.readDouble(), t = buf.readDouble();
                    int st = buf.readVarInt();
                    boolean fr = buf.readBoolean();
                    double steer = buf.readDouble();
                    float[] sys = new float[buf.readVarInt()];
                    for (int i = 0; i < sys.length; i++) sys[i] = buf.readFloat();
                    return new Snapshot(d, n, c, r, t, st, fr, steer, sys, buf.readByteArray(4 << 20));
                });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Server to client, for /spacemod test weather multiplayer: "say what you are showing". */
    public record Probe(int token) implements CustomPacketPayload {
        public static final Type<Probe> TYPE = new Type<>(SpaceMod.id("weather_probe"));
        public static final StreamCodec<FriendlyByteBuf, Probe> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeVarInt(p.token), buf -> new Probe(buf.readVarInt()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * Client to server, the answer to a Probe: what this client shows at its player. localRain and
     * localThunder are its own weather from the snapshots; skyRain and skyThunder what the sky and
     * fog use (the camera's eased value); drawRain the strength rain is drawn with; column what
     * falls in the rain column at the player (NONE where no rain is drawn), biomeColumn what the
     * biome alone allows there (NONE in deserts and the like, where vanilla never draws rain).
     */
    public record Report(int token, String dimension, double snapTime, int received, float localRain, float localThunder,
                         float skyRain, float skyThunder, float drawRain, String column, String biomeColumn, int skyDarken) implements CustomPacketPayload {
        public static final Type<Report> TYPE = new Type<>(SpaceMod.id("weather_report"));
        public static final StreamCodec<FriendlyByteBuf, Report> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeVarInt(p.token); buf.writeUtf(p.dimension); buf.writeDouble(p.snapTime); buf.writeVarInt(p.received);
                    buf.writeFloat(p.localRain); buf.writeFloat(p.localThunder); buf.writeFloat(p.skyRain); buf.writeFloat(p.skyThunder);
                    buf.writeFloat(p.drawRain); buf.writeUtf(p.column); buf.writeUtf(p.biomeColumn); buf.writeVarInt(p.skyDarken);
                },
                buf -> new Report(buf.readVarInt(), buf.readUtf(), buf.readDouble(), buf.readVarInt(), buf.readFloat(), buf.readFloat(),
                        buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readUtf(), buf.readUtf(), buf.readVarInt()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * The weather chart (W3) sent after every step with the snapshot: an analysis of now (never a
     * forecast): the fronts (kind, cold side, strength, points), squall lines, tracked storms and
     * the cells of boundaries diagnosed where no designed front already is. See ChartMaker.
     */
    public record Chart(String dimension, ChartMaker.Data data) implements CustomPacketPayload {
        public static final Type<Chart> TYPE = new Type<>(SpaceMod.id("weather_chart"));
        public static final StreamCodec<FriendlyByteBuf, Chart> CODEC = StreamCodec.of(
                (buf, p) -> {
                    ChartMaker.Data d = p.data;
                    buf.writeUtf(p.dimension);
                    buf.writeDouble(d.time());
                    writeLines(buf, d.fronts(), d.squalls());
                    buf.writeVarInt(d.storms().size());
                    for (StormTracker.Storm s : d.storms()) {
                        buf.writeVarInt(s.id());
                        buf.writeFloat((float) s.x()); buf.writeFloat((float) s.y()); buf.writeFloat((float) s.z()); buf.writeFloat((float) s.radius());
                        buf.writeFloat(s.rain()); buf.writeFloat(s.thunder()); buf.writeBoolean(s.snow());
                        buf.writeFloat((float) s.vx()); buf.writeFloat((float) s.vy()); buf.writeFloat((float) s.vz());
                        buf.writeFloat((float) s.age()); buf.writeVarInt(s.cells());
                    }
                    buf.writeVarInt(d.diagCells().length);
                    for (int i = 0; i < d.diagCells().length; i++) { buf.writeVarInt(d.diagCells()[i]); buf.writeByte(d.diagKinds()[i]); }
                },
                buf -> {
                    String dim = buf.readUtf();
                    double time = buf.readDouble();
                    java.util.List<Fronts.Front> fronts = new java.util.ArrayList<>();
                    java.util.List<Fronts.Squall> squalls = new java.util.ArrayList<>();
                    readLines(buf, fronts, squalls);
                    java.util.List<StormTracker.Storm> storms = new java.util.ArrayList<>();
                    for (int i = buf.readVarInt(); i > 0; i--) {
                        storms.add(new StormTracker.Storm(buf.readVarInt(), buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat(),
                                buf.readFloat(), buf.readFloat(), buf.readBoolean(), buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readVarInt()));
                    }
                    int nd = buf.readVarInt();
                    int[] cells = new int[nd];
                    byte[] kinds = new byte[nd];
                    for (int i = 0; i < nd; i++) { cells[i] = buf.readVarInt(); kinds[i] = buf.readByte(); }
                    return new Chart(dim, new ChartMaker.Data(time, fronts, squalls, storms, cells, kinds));
                });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Fronts (id, kind, cold side, strength now, low, points) and squall lines (id, intensity, direction, points). */
    static void writeLines(FriendlyByteBuf buf, java.util.List<Fronts.Front> fronts, java.util.List<Fronts.Squall> squalls) {
        buf.writeVarInt(fronts.size());
        for (Fronts.Front f : fronts) {
            buf.writeVarInt(f.id); buf.writeByte(f.kind); buf.writeByte(f.coldSign >= 0 ? 1 : -1);
            buf.writeFloat((float) f.strength()); buf.writeVarInt(f.system);
            points(buf, f.pts);
        }
        buf.writeVarInt(squalls.size());
        for (Fronts.Squall q : squalls) {
            buf.writeVarInt(q.id); buf.writeFloat((float) q.intensity);
            buf.writeFloat((float) q.mx); buf.writeFloat((float) q.my); buf.writeFloat((float) q.mz);
            points(buf, q.pts);
        }
    }

    static void readLines(FriendlyByteBuf buf, java.util.List<Fronts.Front> fronts, java.util.List<Fronts.Squall> squalls) {
        for (int i = Math.min(1000, buf.readVarInt()); i > 0; i--) {
            Fronts.Front f = new Fronts.Front();
            f.id = buf.readVarInt(); f.kind = buf.readByte(); f.coldSign = buf.readByte();
            f.contrast = buf.readFloat(); f.system = buf.readVarInt();
            f.life = Double.MAX_VALUE; f.age = 1e9; // strength() of a received front: its contrast as sent
            f.pts = points(buf);
            fronts.add(f);
        }
        for (int i = Math.min(1000, buf.readVarInt()); i > 0; i--) {
            Fronts.Squall q = new Fronts.Squall();
            q.id = buf.readVarInt(); q.intensity = buf.readFloat();
            q.mx = buf.readFloat(); q.my = buf.readFloat(); q.mz = buf.readFloat();
            q.pts = points(buf);
            squalls.add(q);
        }
    }

    /**
     * A forecast (W4), sent to a player on request (the radar's forecast view asks while open): issued
     * at weather hour issueTime; per frame its lead and valid weather hours, the packed cell fields
     * (as in Snapshot), the highs and lows (x, y, z, hPa) and the fronts and squall lines then.
     * Forecasts, never observations.
     */
    public record ForecastFrame(double lead, double time, float[] systems, byte[] data, java.util.List<Fronts.Front> fronts, java.util.List<Fronts.Squall> squalls) {}

    public record Forecast(String dimension, int n, double steering, double issueTime, java.util.List<ForecastFrame> frames) implements CustomPacketPayload {
        public static final Type<Forecast> TYPE = new Type<>(SpaceMod.id("weather_forecast"));
        public static final StreamCodec<FriendlyByteBuf, Forecast> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeUtf(p.dimension); buf.writeVarInt(p.n); buf.writeDouble(p.steering); buf.writeDouble(p.issueTime);
                    buf.writeVarInt(p.frames.size());
                    for (ForecastFrame f : p.frames) {
                        buf.writeDouble(f.lead()); buf.writeDouble(f.time());
                        buf.writeVarInt(f.systems().length);
                        for (float v : f.systems()) buf.writeFloat(v);
                        buf.writeByteArray(f.data());
                        writeLines(buf, f.fronts(), f.squalls());
                    }
                },
                buf -> {
                    String d = buf.readUtf();
                    int n = buf.readVarInt();
                    double steer = buf.readDouble(), issue = buf.readDouble();
                    java.util.List<ForecastFrame> frames = new java.util.ArrayList<>();
                    for (int i = Math.min(64, buf.readVarInt()); i > 0; i--) {
                        double lead = buf.readDouble(), time = buf.readDouble();
                        float[] sys = new float[Math.min(4096, buf.readVarInt())];
                        for (int j = 0; j < sys.length; j++) sys[j] = buf.readFloat();
                        byte[] data = buf.readByteArray(4 << 20);
                        java.util.List<Fronts.Front> fr = new java.util.ArrayList<>();
                        java.util.List<Fronts.Squall> sq = new java.util.ArrayList<>();
                        readLines(buf, fr, sq);
                        frames.add(new ForecastFrame(lead, time, sys, data, fr, sq));
                    }
                    return new Forecast(d, n, steer, issue, frames);
                });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client to server: "send me the latest forecast if it is newer than the one issued at this weather hour" (-1: none yet). */
    public record ForecastRequest(double have) implements CustomPacketPayload {
        public static final Type<ForecastRequest> TYPE = new Type<>(SpaceMod.id("weather_forecast_request"));
        public static final StreamCodec<FriendlyByteBuf, ForecastRequest> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeDouble(p.have), buf -> new ForecastRequest(buf.readDouble()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Server to client, /spacemod test weather forecast: "say which forecast you hold, and your +1 h rain at this place". */
    public record ForecastProbe(int token, double x, double y, double z) implements CustomPacketPayload {
        public static final Type<ForecastProbe> TYPE = new Type<>(SpaceMod.id("weather_forecast_probe"));
        public static final StreamCodec<FriendlyByteBuf, ForecastProbe> CODEC = StreamCodec.of(
                (buf, p) -> { buf.writeVarInt(p.token); buf.writeDouble(p.x); buf.writeDouble(p.y); buf.writeDouble(p.z); },
                buf -> new ForecastProbe(buf.readVarInt(), buf.readDouble(), buf.readDouble(), buf.readDouble()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** The answer: the issue weather hour it holds (-1 none), its frame count, and its +1 h rain intensity and temperature at the probe's place. */
    public record ForecastReport(int token, double issueTime, int frames, float rain1, float temp1) implements CustomPacketPayload {
        public static final Type<ForecastReport> TYPE = new Type<>(SpaceMod.id("weather_forecast_report"));
        public static final StreamCodec<FriendlyByteBuf, ForecastReport> CODEC = StreamCodec.of(
                (buf, p) -> { buf.writeVarInt(p.token); buf.writeDouble(p.issueTime); buf.writeVarInt(p.frames); buf.writeFloat(p.rain1); buf.writeFloat(p.temp1); },
                buf -> new ForecastReport(buf.readVarInt(), buf.readDouble(), buf.readVarInt(), buf.readFloat(), buf.readFloat()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client to server: set a Weather Radar's warning (hazard ordinal, radius in blocks, lead time in weather hours). */
    public record WarningConfig(net.minecraft.core.BlockPos pos, int hazard, int radius, int lead) implements CustomPacketPayload {
        public static final Type<WarningConfig> TYPE = new Type<>(SpaceMod.id("weather_warning_config"));
        public static final StreamCodec<FriendlyByteBuf, WarningConfig> CODEC = StreamCodec.of(
                (buf, p) -> { buf.writeBlockPos(p.pos); buf.writeVarInt(p.hazard); buf.writeVarInt(p.radius); buf.writeVarInt(p.lead); },
                buf -> new WarningConfig(buf.readBlockPos(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** A player sets a radar's warning: only a radar they are near (also on a ship), with values from the offered steps. */
    static void configureWarning(net.minecraft.server.level.ServerPlayer p, WarningConfig c) {
        var level = p.level();
        if (!level.isLoaded(c.pos()) || !(level.getBlockEntity(c.pos()) instanceof com.spacemod.content.WeatherRadarBlockEntity be)) return;
        double[] xz = com.spacemod.content.WeatherRadarBlockEntity.worldXZ(level, c.pos());
        double dx = xz[0] - p.getX(), dz = xz[1] - p.getZ();
        if (dx * dx + dz * dz > 16 * 16) return;
        boolean radiusOk = false, leadOk = false;
        for (int v : Warnings.RADII) radiusOk |= v == c.radius();
        for (int v : Warnings.LEADS) leadOk |= v == c.lead();
        if (!radiusOk || !leadOk) return;
        be.configure(Warnings.Hazard.of(c.hazard()), c.radius(), c.lead());
    }

    public static Consumer<Forecast> clientForecast = f -> {};
    public static Consumer<ForecastProbe> clientForecastProber = p -> {};

    private static void points(FriendlyByteBuf buf, double[] pts) {
        buf.writeVarInt(pts.length);
        for (double v : pts) buf.writeFloat((float) v);
    }

    private static double[] points(FriendlyByteBuf buf) {
        double[] p = new double[Math.min(3000, buf.readVarInt())];
        for (int i = 0; i < p.length; i++) p[i] = buf.readFloat();
        return p;
    }

    /**
     * Server to client, for /spacemod test weather chart: "say what chart you hold, and your arrival
     * estimates at this place" (body-fixed unit vector: where the player stood when the test began).
     */
    public record ChartProbe(int token, double x, double y, double z) implements CustomPacketPayload {
        public static final Type<ChartProbe> TYPE = new Type<>(SpaceMod.id("weather_chart_probe"));
        public static final StreamCodec<FriendlyByteBuf, ChartProbe> CODEC = StreamCodec.of(
                (buf, p) -> { buf.writeVarInt(p.token); buf.writeDouble(p.x); buf.writeDouble(p.y); buf.writeDouble(p.z); },
                buf -> new ChartProbe(buf.readVarInt(), buf.readDouble(), buf.readDouble(), buf.readDouble()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * The answer: the chart's weather hour, its counts, and for each storm (ids) the arrival this
     * game estimates at the probe's place (weather hours; NaN = no predicted impact).
     */
    public record ChartReport(int token, double time, int fronts, int squalls, int storms, int diag, int[] ids, float[] arrivals) implements CustomPacketPayload {
        public static final Type<ChartReport> TYPE = new Type<>(SpaceMod.id("weather_chart_report"));
        public static final StreamCodec<FriendlyByteBuf, ChartReport> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeVarInt(p.token); buf.writeDouble(p.time);
                    buf.writeVarInt(p.fronts); buf.writeVarInt(p.squalls); buf.writeVarInt(p.storms); buf.writeVarInt(p.diag);
                    buf.writeVarInt(p.ids.length);
                    for (int i = 0; i < p.ids.length; i++) { buf.writeVarInt(p.ids[i]); buf.writeFloat(p.arrivals[i]); }
                },
                buf -> {
                    int token = buf.readVarInt();
                    double time = buf.readDouble();
                    int f = buf.readVarInt(), q = buf.readVarInt(), s = buf.readVarInt(), d = buf.readVarInt();
                    int n = Math.min(1000, buf.readVarInt());
                    int[] ids = new int[n];
                    float[] arr = new float[n];
                    for (int i = 0; i < n; i++) { ids[i] = buf.readVarInt(); arr[i] = buf.readFloat(); }
                    return new ChartReport(token, time, f, q, s, d, ids, arr);
                });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public static Consumer<Chart> clientChart = c -> {};
    public static Consumer<ChartProbe> clientChartProber = p -> {};

    public static Consumer<Probe> clientProber = p -> {};

    public static Consumer<Snapshot> clientReceiver = s -> {};

    public static void register(RegisterPayloadHandlersEvent event) {
        var r = event.registrar("7").optional();
        r.playToClient(Snapshot.TYPE, Snapshot.CODEC, (payload, context) -> context.enqueueWork(() -> clientReceiver.accept(payload)));
        r.playToClient(Probe.TYPE, Probe.CODEC, (payload, context) -> context.enqueueWork(() -> clientProber.accept(payload)));
        r.playToClient(Chart.TYPE, Chart.CODEC, (payload, context) -> context.enqueueWork(() -> clientChart.accept(payload)));
        r.playToClient(ChartProbe.TYPE, ChartProbe.CODEC, (payload, context) -> context.enqueueWork(() -> clientChartProber.accept(payload)));
        r.playToClient(Forecast.TYPE, Forecast.CODEC, (payload, context) -> context.enqueueWork(() -> clientForecast.accept(payload)));
        r.playToClient(ForecastProbe.TYPE, ForecastProbe.CODEC, (payload, context) -> context.enqueueWork(() -> clientForecastProber.accept(payload)));
        r.playToServer(WarningConfig.TYPE, WarningConfig.CODEC, (payload, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof net.minecraft.server.level.ServerPlayer sp) configureWarning(sp, payload);
        }));
        r.playToServer(ForecastRequest.TYPE, ForecastRequest.CODEC, (payload, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof net.minecraft.server.level.ServerPlayer sp) Weather.forecastRequested(sp, payload.have());
        }));
        r.playToServer(ForecastReport.TYPE, ForecastReport.CODEC, (payload, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof net.minecraft.server.level.ServerPlayer sp) ForecastTest.report(sp, payload);
        }));
        r.playToServer(ChartReport.TYPE, ChartReport.CODEC, (payload, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof net.minecraft.server.level.ServerPlayer sp) ChartTest.report(sp, payload);
        }));
        r.playToServer(Report.TYPE, Report.CODEC, (payload, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof net.minecraft.server.level.ServerPlayer sp) WeatherCommand.report(sp, payload);
        }));
    }

    // ------------------------------------------------------------------ encoding

    /**
     * Packs the cell fields, deflated. Thread-safe given its own state copy (runs in the background
     * after each step). Layout: one plane per field (all cells' rain, then all cells' cloud, ...),
     * each stored as differences from the previous cell, which deflates far better than
     * interleaving the fields cell by cell.
     */
    static byte[] pack(CubeGrid g, WeatherSim.State s, float[] cloud, WeatherSim.Statics st, double u, double fogThickness) {
        float[] sea = st.sea(), elev = st.elevation();
        int n = g.cells;
        double full = 3 * u;
        byte[] raw = new byte[n * BYTES_PER_CELL];
        for (int k = 0; k < n; k++) {
            raw[k] = u8(WeatherSim.intensity(s.precip[k]) * 255);
            raw[n + k] = u8(cloud[k] * 255);
            raw[2 * n + k] = u8(s.thunder[k] * 255);
            raw[3 * n + k] = u8((s.t[k] + 64) * 2);
            raw[4 * n + k] = u8((s.p[k] + 64) * 2);
            raw[5 * n + k] = u8(s.q[k] * 8);
            double a = (s.wx[k] * g.e1x[k] + s.wy[k] * g.e1y[k] + s.wz[k] * g.e1z[k]) / full;
            double b = (s.wx[k] * g.e2x[k] + s.wy[k] * g.e2y[k] + s.wz[k] * g.e2z[k]) / full;
            raw[6 * n + k] = (byte) Math.max(-127, Math.min(127, Math.round(a * 127)));
            raw[7 * n + k] = (byte) Math.max(-127, Math.min(127, Math.round(b * 127)));
            // fog: the thickest of the three kinds, its kind (1 radiation, 2 advection, 3 frontal) and depth
            float fr = s.fogR[k], fa = s.fogA[k], ff = s.fogF[k];
            float fog = Math.max(fr, Math.max(fa, ff));
            int kind = fog < 0.02f ? 0 : fr >= fog ? 1 : fa >= fog ? 2 : 3;
            raw[8 * n + k] = (byte) ((sea[k] > 0.5f ? 1 : 0) | (s.t[k] < 0.5f ? 2 : 0) | (kind << 2));
            raw[9 * n + k] = u8((WeatherSim.dewpoint(s.q[k]) + 64) * 2);
            raw[10 * n + k] = u8((s.ts[k] + 64) * 2);
            raw[11 * n + k] = u8(fog * 255);
            raw[12 * n + k] = u8(kind == 0 ? 0 : WeatherSim.fogDepth(kind - 1, fog, fogThickness));
            raw[13 * n + k] = u8(Math.max(0, elev[k]));
        }
        for (int f = 0; f < BYTES_PER_CELL; f++)
            for (int k = n - 1; k > 0; k--) raw[f * n + k] -= raw[f * n + k - 1];
        return deflate(raw);
    }

    /** Undoes {@link #pack}'s differences in place; afterwards field f of cell k is raw[f * cells + k]. */
    public static void undelta(byte[] raw, int cells) {
        for (int f = 0; f < BYTES_PER_CELL; f++)
            for (int k = 1; k < cells; k++) raw[f * cells + k] += raw[f * cells + k - 1];
    }

    /** The packet around already-packed fields (cheap: the systems list and flags). Server thread. */
    static Snapshot snapshot(Weather w, byte[] packed, double u) {
        WeatherSim.State s = w.state;
        float[] sys = new float[s.systems.size() * 4];
        for (int i = 0; i < s.systems.size(); i++) {
            WeatherSim.System3 x = s.systems.get(i);
            sys[i * 4] = (float) x.x; sys[i * 4 + 1] = (float) x.y; sys[i * 4 + 2] = (float) x.z;
            sys[i * 4 + 3] = (float) (x.amp * x.strength());
        }
        return new Snapshot(w.level.dimension().location().toString(), w.grid.n, w.planet.circumference(), w.planet.radius(), s.time,
                WeatherConfig.STEP_TICKS.get(), w.frozen, u, sys, packed);
    }

    private static byte u8(double v) {
        return (byte) Math.max(0, Math.min(255, Math.round(v)));
    }

    static byte[] deflate(byte[] raw) {
        Deflater d = new Deflater(Deflater.BEST_SPEED);
        d.setInput(raw);
        d.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length / 3);
        byte[] buf = new byte[16384];
        while (!d.finished()) out.write(buf, 0, d.deflate(buf));
        d.end();
        return out.toByteArray();
    }

    public static byte[] inflate(byte[] data, int size) throws DataFormatException {
        Inflater i = new Inflater();
        i.setInput(data);
        byte[] out = new byte[size];
        int got = 0;
        while (got < size && !i.finished()) got += i.inflate(out, got, size - got);
        i.end();
        return out;
    }
}
