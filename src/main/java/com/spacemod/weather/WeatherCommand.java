package com.spacemod.weather;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.spacemod.SpaceMod;
import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;
import com.spacemod.planet.LocalSun;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * /spacemod weather ...: the local weather, forcing it, freezing the simulation; and
 * /spacemod test weather (see test()).
 */
public final class WeatherCommand {
    private WeatherCommand() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        var kind = Commands.argument("kind", StringArgumentType.word())
                .suggests((c, b) -> { for (String s : KINDS) b.suggest(s); return b.buildFuture(); })
                .executes(c -> force(c, -1, -1))
                .then(Commands.argument("radius", DoubleArgumentType.doubleArg(8, 100000))
                        .executes(c -> force(c, DoubleArgumentType.getDouble(c, "radius"), -1))
                        .then(Commands.argument("minutes", DoubleArgumentType.doubleArg(0.1, 1440))
                                .executes(c -> force(c, DoubleArgumentType.getDouble(c, "radius"), DoubleArgumentType.getDouble(c, "minutes")))));
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("weather")
                        .executes(WeatherCommand::info)
                        .then(Commands.literal("here").requires(s -> s.hasPermission(2)).then(kind))
                        .then(Commands.literal("unforce").requires(s -> s.hasPermission(2)).executes(c -> control(c, "unforce", 0)))
                        .then(Commands.literal("freeze").requires(s -> s.hasPermission(2)).executes(c -> control(c, "freeze", 0)))
                        .then(Commands.literal("resume").requires(s -> s.hasPermission(2)).executes(c -> control(c, "resume", 0)))
                        .then(Commands.literal("step").requires(s -> s.hasPermission(2)).executes(c -> control(c, "step", 1))
                                .then(Commands.argument("steps", IntegerArgumentType.integer(1, 1000)).executes(c -> control(c, "step", IntegerArgumentType.getInteger(c, "steps")))))
                        .then(Commands.literal("reset").requires(s -> s.hasPermission(2)).executes(c -> control(c, "reset", 0))))
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("weather").executes(WeatherCommand::test)
                                .then(Commands.literal("multiplayer").executes(c -> multiplayer(c, false))
                                        .then(Commands.literal("teleport").executes(c -> multiplayer(c, true)))))));
    }

    /** Kinds of forced weather (fog = radiation fog). */
    static final String[] KINDS = {"rain", "storm", "snow", "clear", "fog", "fog_radiation", "fog_advection", "fog_frontal"};

    private static Weather here(CommandSourceStack src) {
        Weather w = Weather.raw(src.getLevel());
        if (w == null || w.state == null) {
            src.sendFailure(Component.literal(WeatherLocal.applies(src.getLevel()) ? "The weather isn't running yet (reading the terrain, a few seconds after loading)." : "No weather here (not a planet with air)."));
            return null;
        }
        return w;
    }

    private static int info(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        Weather w = here(src);
        if (w == null) return 0;
        Vec3 at = src.getPosition();
        WeatherLocal l = w.local(at.x, at.z);
        say(src, String.format("Weather here: %s, rain %.0f%%, cloud %.0f%%, thunder %.0f%%, %.1f C, pressure %+.1f hPa, wind %.1f m/s from %s",
                l.storm() ? "storm" : l.wet() ? (l.snow() ? "snowing" : "raining") : l.cloud() > 0.6 ? "overcast" : l.cloud() > 0.25 ? "cloudy" : "clear",
                l.rain() * 100, l.cloud() * 100, l.thunder() * 100, l.temperature(), l.pressure(), Math.hypot(l.windEast(), l.windNorth()), compass(l)));
        Surface sf = w.surface(at.x, at.z);
        say(src, String.format("  at ground level: air %.1f C, dewpoint %.1f C (spread %.1f), surface %.1f C; fog %s; estimated visibility %s",
                sf.airT(), sf.dewpoint(), sf.spread(), sf.surfaceT(),
                sf.fogKind() == 0 ? "none" : String.format("%.0f%% (%s, up to Y %.0f over cell ground Y %.0f)", sf.fog() * 100, sf.kindName(), sf.fogTopY(), sf.groundY()),
                sf.visibility() >= Surface.CLEAR ? "unlimited" : String.format("about %.0f blocks", sf.visibility())));
        say(src, String.format("  simulation: weather hour %.1f (day %.2f)%s, %d systems, %d forced, last step %.1f ms, snapshot %d bytes, grid %d x %d per face",
                w.state.time, w.state.time / 24, w.frozen ? ", FROZEN" : "", w.state.systems.size(), w.forced.size(), w.lastStepMs, w.lastPacketBytes, w.grid.n, w.grid.n));
        return 1;
    }

    private static String compass(WeatherLocal l) {
        double sp = Math.hypot(l.windEast(), l.windNorth());
        if (sp < 0.05) return "nowhere (calm)";
        double from = Math.toDegrees(Math.atan2(-l.windEast(), -l.windNorth())); // where it blows from
        if (from < 0) from += 360;
        String[] names = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        return names[(int) Math.round(from / 45) % 8];
    }

    private static int force(CommandContext<CommandSourceStack> c, double radius, double minutes) {
        CommandSourceStack src = c.getSource();
        Weather w = here(src);
        if (w == null) return 0;
        String kind = StringArgumentType.getString(c, "kind");
        if (!List.of(KINDS).contains(kind)) { src.sendFailure(Component.literal("Kind: " + String.join(", ", KINDS) + ".")); return 0; }
        if (radius <= 0) radius = WeatherConfig.FORCED_RADIUS.get();
        if (minutes <= 0) minutes = WeatherConfig.FORCED_MINUTES.get();
        Vec3 at = src.getPosition();
        int id = w.force(kind, at.x, at.z, radius, minutes);
        say(src, String.format("Forced %s around you (radius %.0f blocks, %.1f real minutes, #%d). It drifts with the wind; /spacemod weather unforce ends it.", kind, radius, minutes, id));
        return 1;
    }

    private static int control(CommandContext<CommandSourceStack> c, String what, int n) {
        CommandSourceStack src = c.getSource();
        Weather w = here(src);
        if (w == null) return 0;
        switch (what) {
            case "unforce" -> { w.unforce(); say(src, "Forced weather removed."); }
            case "freeze" -> { w.frozen = true; WeatherData.get(w.level).setDirty(); say(src, "Weather frozen (no steps until /spacemod weather resume; /spacemod weather step advances by hand)."); }
            case "resume" -> { w.frozen = false; WeatherData.get(w.level).setDirty(); say(src, "Weather running again."); }
            case "step" -> { w.manualSteps += n; say(src, n + " step(s) of " + String.format("%.2f", WeatherConfig.STEP_TICKS.get() / 1000.0) + " weather hours queued."); }
            case "reset" -> { w.reset(); say(src, "Weather started afresh."); }
        }
        return 1;
    }

    // ------------------------------------------------------------------ test

    private static final class Run {
        CommandSourceStack src;
        Weather w;
        ServerPlayer player, bot;
        int stormId, clearId, startSteps, ticks;
        // multiplayer: the other real player, probes sent at probeTick, answers by player
        boolean multi;
        ServerPlayer other;
        int token, probeTick = -1;
        double probeTime;
        final java.util.Map<java.util.UUID, WeatherNet.Report> reports = new java.util.HashMap<>();
        final List<String> problems = new ArrayList<>();
    }

    private static Run run;

    /**
     * /spacemod test weather:
     *  1. grid: true cell areas sum to the sphere; every side shared both ways; 24 corner cells;
     *     gradient of a linear field at face edges and corners; interpolation continuous across
     *     every edge and corner;
     *  2. transport alone (no evaporation, condensation or rain) for 12 weather hours with the
     *     real winds now: area-weighted humidity and cloud water must stay within 1e-6;
     *  3. persistence: whether the state loaded at start matched the checksum saved with it;
     *  4. two places at once: a simulated player a quarter of the planet away; a storm is forced
     *     over you and clear sky over it, and after the next step your place must have rain and
     *     thunder (local weather, isRainingAt in the open, sky darkening) and its place none.
     */
    private static double pathSlope(CubeGrid g, double[] f, V3 through) {
        V3 axis = through.cross(new V3(0.3, 0.9, 0.31)).normalize();
        double prev = Double.NaN, step = g.h / 50, worst = 0;
        for (int i = -150; i <= 150; i++) {
            double ang = i * step;
            V3 pt = through.scale(Math.cos(ang)).add(axis.cross(through).scale(Math.sin(ang)));
            double v = g.sample(f, pt);
            if (!Double.isNaN(prev)) worst = Math.max(worst, Math.abs(v - prev) / step);
            prev = v;
        }
        return worst;
    }

    private static int test(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        if (run != null) { src.sendFailure(Component.literal("A weather test is already running.")); return 0; }
        Weather w = here(src);
        if (w == null) return 0;
        Run r = new Run();
        r.src = src;
        r.w = w;
        r.player = p;
        CubeGrid g = w.grid;
        say(src, "Weather test:");
        // 1. grid
        double area = 0;
        for (double a : g.area) area += a;
        int badSides = 0;
        for (int k = 0; k < g.cells; k++) for (int s = 0; s < 4; s++) {
            int m = g.nb[k * 4 + s];
            boolean back = false;
            for (int t = 0; t < 4; t++) if (g.nb[m * 4 + t] == k) back = true;
            if (!back || m == k) badSides++;
        }
        int corner = 0;
        for (int k = 0; k < g.cells; k++) { int cnt = 0; for (int t = 0; t < 9; t++) if (g.near[k * 9 + t] >= 0) cnt++; if (cnt == 8) corner++; }
        double[] lin = new double[g.cells], gx = new double[g.cells], gy = new double[g.cells], gz = new double[g.cells];
        V3 av = new V3(0.7, -0.4, 0.55);
        for (int k = 0; k < g.cells; k++) lin[k] = av.dot(g.centre(k));
        g.gradient(lin, gx, gy, gz);
        double worstGrad = 0;
        for (int k = 0; k < g.cells; k++) {
            V3 ck = g.centre(k);
            V3 ex = av.add(ck.scale(-av.dot(ck)));
            worstGrad = Math.max(worstGrad, Math.hypot(Math.hypot(gx[k] - ex.x(), gy[k] - ex.y()), gz[k] - ex.z()) / av.length());
        }
        // slope of a sampled linear field along paths through every cube corner, against the same
        // paths through 64 ordinary points: a seam shows as corner slopes far above the ordinary
        // ones (a jump of 0.01 alone would read as ~10 here)
        double worstSlope = 0, baseSlope = 0;
        for (int sx = -1; sx <= 1; sx += 2) for (int sy = -1; sy <= 1; sy += 2) for (int sz = -1; sz <= 1; sz += 2)
            worstSlope = Math.max(worstSlope, pathSlope(g, lin, new V3(sx, sy, sz).normalize()));
        java.util.Random rnd = new java.util.Random(7);
        for (int i = 0; i < 64; i++)
            baseSlope = Math.max(baseSlope, pathSlope(g, lin, new V3(rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian()).normalize()));
        say(src, String.format("  grid: %d cells, areas sum to %.10f of the sphere, %d unmatched sides, %d cube-corner cells (24), gradient error %.3f, steepest interpolated slope through the corners %.2f vs %.2f through ordinary points (true %.2f)",
                g.cells, area / (4 * Math.PI), badSides, corner, worstGrad, worstSlope, baseSlope, av.length()));
        if (Math.abs(area / (4 * Math.PI) - 1) > 1e-9 || badSides > 0 || corner != 24 || worstGrad > 0.05
                || worstSlope > 1.25 * baseSlope || worstSlope > 2.5 * av.length())
            r.problems.add("grid geometry check failed (see the line above)");
        // 2. transport only
        WeatherSim.State copy = w.state.copy();
        copy.forced.clear();
        double q0 = total(g, copy.q), c0 = total(g, copy.c);
        long t0 = System.nanoTime();
        for (int i = 0; i < 120; i++) WeatherSim.step(g, w.statics, copy, w.sun(w.level.getGameTime()), 0.1, Weather.params(false));
        double ms = (System.nanoTime() - t0) / 1e6 / 120;
        double dq = total(g, copy.q) / q0 - 1, dc = c0 > 0 ? total(g, copy.c) / c0 - 1 : 0;
        say(src, String.format("  transport alone, 12 weather hours with today's winds: humidity %.1e, cloud water %.1e change (area-weighted); %.1f ms per transport step",
                dq, dc, ms));
        if (Math.abs(dq) > 1e-6 || Math.abs(dc) > 1e-6) r.problems.add(String.format("transport didn't conserve water (%.1e, %.1e)", dq, dc));
        // 3. persistence
        if (w.loadedMatched == null) say(src, "  persistence: nothing comparable was loaded at start (a new weather, or a save from before fog): run this again after a restart");
        else {
            say(src, String.format("  persistence: the state loaded at start %s the checksum saved with it (%016x)", w.loadedMatched ? "matched" : "did NOT match", w.loadedHash));
            if (!w.loadedMatched) r.problems.add("the loaded weather didn't match what was saved");
        }
        // 4. two places: a simulated player a quarter of the planet away
        V3 here = WeatherLocal.direction(w.planet, p.getX(), p.getZ());
        V3 axis = here.cross(Math.abs(here.y()) < 0.9 ? new V3(0, 1, 0) : new V3(1, 0, 0)).normalize();
        V3 far = here.scale(Math.cos(Math.PI / 2)).add(axis.cross(here).scale(Math.sin(Math.PI / 2))).normalize();
        int[] b = g.block(g.cellOf(far), w.planet.circumference());
        ServerLevel level = p.serverLevel();
        r.bot = com.spacemod.space.TestBots.spawn(level, "WeatherBot", new Vec3(b[0] + 0.5, 200, b[1] + 0.5), false);
        if (r.bot == null) { r.problems.add("couldn't make the simulated player"); return finish(r); }
        r.bot.setNoGravity(true);
        r.stormId = w.force("storm", p.getX(), p.getZ(), WeatherConfig.FORCED_RADIUS.get(), 2.0);
        r.clearId = w.force("clear", b[0] + 0.5, b[1] + 0.5, WeatherConfig.FORCED_RADIUS.get(), 2.0);
        r.startSteps = w.stepsDone;
        say(src, String.format("  forced a storm over you and clear sky over WeatherBot at %d %d (a quarter of the planet away); waiting for the next step...", b[0], b[1]));
        run = r;
        return 1;
    }

    /**
     * /spacemod test weather multiplayer [teleport]: you and another real player (e.g. Dev2) on the
     * same planet, far enough apart. A storm is forced over you and clear sky over them; after the
     * next step, and ~7 s for both games to blend it in, each game is asked what it shows at its
     * player: its own local weather, the sky's rain and thunder, the rain strength drawn and the rain
     * column there, and which weather hour it has. Yours must show the storm, theirs nothing, and
     * both must be on the server's step. "teleport" first moves the other player a quarter of the
     * planet away, onto the ground.
     */
    private static int multiplayer(CommandContext<CommandSourceStack> c, boolean teleport) {
        CommandSourceStack src = c.getSource();
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        if (run != null) { src.sendFailure(Component.literal("A weather test is already running.")); return 0; }
        Weather w = here(src);
        if (w == null) return 0;
        ServerLevel level = p.serverLevel();
        ServerPlayer o = null;
        for (ServerPlayer q : level.getServer().getPlayerList().getPlayers())
            if (q != p && !com.spacemod.space.TestBots.isBot(q)) { o = q; break; }
        if (o == null) { src.sendFailure(Component.literal("This needs a second real player (e.g. Dev2) on the server.")); return 0; }
        double radius = WeatherConfig.FORCED_RADIUS.get(), need = 2 * radius + 64;
        if (teleport) {
            V3 here = WeatherLocal.direction(w.planet, p.getX(), p.getZ());
            V3 axis = here.cross(Math.abs(here.y()) < 0.9 ? new V3(0, 1, 0) : new V3(1, 0, 0)).normalize();
            V3 far = axis.cross(here).normalize(); // a quarter of the planet away
            int[] b = w.grid.block(w.grid.cellOf(far), w.planet.circumference());
            level.getChunk(b[0] >> 4, b[1] >> 4); // generate and load it for the height
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING, b[0], b[1]) + 1;
            o.teleportTo(level, b[0] + 0.5, y, b[1] + 0.5, o.getYRot(), o.getXRot());
            say(src, String.format("Moved %s to %d %d %d (a quarter of the planet away).", o.getGameProfile().getName(), b[0], y, b[1]));
        }
        if (o.serverLevel() != level) { src.sendFailure(Component.literal(o.getGameProfile().getName() + " is in another dimension: come to this planet, or add \"teleport\".")); return 0; }
        V3 da = WeatherLocal.direction(w.planet, p.getX(), p.getZ()), db = WeatherLocal.direction(w.planet, o.getX(), o.getZ());
        double apart = Math.acos(Math.max(-1, Math.min(1, da.dot(db)))) * w.planet.radius();
        if (apart < need) {
            src.sendFailure(Component.literal(String.format("%s is %.0f blocks away; the test needs at least %.0f (twice the forced radius plus a margin). Move apart or add \"teleport\".",
                    o.getGameProfile().getName(), apart, need)));
            return 0;
        }
        Run r = new Run();
        r.src = src; r.w = w; r.player = p; r.other = o; r.multi = true;
        r.token = level.getRandom().nextInt(1 << 30);
        say(src, String.format("Weather multiplayer test: you and %s, %.0f blocks apart along the ground.", o.getGameProfile().getName(), apart));
        r.stormId = w.force("storm", p.getX(), p.getZ(), radius, 2.0);
        r.clearId = w.force("clear", o.getX(), o.getZ(), radius, 2.0);
        r.startSteps = w.stepsDone;
        say(src, "  forced a storm over you and clear sky over " + o.getGameProfile().getName() + "; waiting for the next step, then ~7 s for both games to blend it in...");
        run = r;
        return 1;
    }

    /** A game's answer to the multiplayer test's probe (server thread). */
    static void report(ServerPlayer from, WeatherNet.Report rep) {
        Run r = run;
        if (r == null || !r.multi || rep.token() != r.token) return;
        r.reports.put(from.getUUID(), rep);
    }

    private static void multiTick(Run r) {
        if (r.probeTick < 0) {
            if (r.w.stepsDone <= r.startSteps) {
                if (r.ticks > 400) { r.problems.add("no weather step came within 20 s (frozen? /spacemod weather resume)"); finish(r); }
                return;
            }
            r.probeTick = r.ticks + 140; // the games blend a new snapshot over one step (5 s) and ease the sky over ~1 s
            return;
        }
        if (r.ticks == r.probeTick) {
            r.probeTime = r.w.state.time;
            for (ServerPlayer q : List.of(r.player, r.other))
                net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(q, new WeatherNet.Probe(r.token));
            return;
        }
        if (r.ticks < r.probeTick) return;
        boolean all = r.reports.containsKey(r.player.getUUID()) && r.reports.containsKey(r.other.getUUID());
        if (!all && r.ticks < r.probeTick + 200) return;
        ServerLevel level = r.player.serverLevel();
        say(r.src, "  server, " + check(r, level, r.player.getX(), r.player.getZ(), "you", true));
        say(r.src, "  server, " + check(r, level, r.other.getX(), r.other.getZ(), r.other.getGameProfile().getName(), false));
        judge(r, r.player, "your game", true);
        judge(r, r.other, r.other.getGameProfile().getName() + "'s game", false);
        finish(r);
    }

    private static void judge(Run r, ServerPlayer who, String name, boolean stormy) {
        WeatherNet.Report g = r.reports.get(who.getUUID());
        if (g == null) { r.problems.add(name + " didn't answer within 10 s (not on this build of the mod?)"); return; }
        double step = WeatherConfig.STEP_TICKS.get() / 1000.0;
        say(r.src, String.format("  %s: own weather rain %.0f%%, thunder %.0f%%; sky rain %.0f%%, sky thunder %.0f%%; rain drawn at %.0f%%, rain column here: %s (the biome allows %s); sky darkening %d; weather hour %.1f (server %.1f), %d snapshots received",
                name, g.localRain() * 100, g.localThunder() * 100, g.skyRain() * 100, g.skyThunder() * 100, g.drawRain() * 100, g.column(), g.biomeColumn(),
                g.skyDarken(), g.snapTime(), r.probeTime, g.received()));
        if (!g.dimension().equals(r.w.level.dimension().location().toString())) { r.problems.add(name + " is showing another dimension (" + g.dimension() + ")"); return; }
        if (g.snapTime() < 0) { r.problems.add(name + " has no weather snapshot"); return; }
        if (Math.abs(g.snapTime() - r.probeTime) > step + 1e-6) r.problems.add(String.format("%s is on weather hour %.2f, the server on %.2f (out of step)", name, g.snapTime(), r.probeTime));
        if (stormy) {
            if (g.localRain() < 0.5 || g.localThunder() < 0.5) r.problems.add(name + ": its own weather has no storm under the forced storm");
            if (g.skyRain() < 0.5 || g.skyThunder() < 0.3) r.problems.add(name + ": the sky isn't stormy under the forced storm");
            if (g.drawRain() < 0.5) r.problems.add(name + ": rain isn't drawn under the forced storm");
            if ("NONE".equals(g.column()) && !"NONE".equals(g.biomeColumn())) r.problems.add(name + ": no rain column is drawn where the player stands");
            if ("NONE".equals(g.biomeColumn())) say(r.src, "    (" + name + " stands in a dry biome: vanilla draws no rain there either, so the column isn't checked; stand in another biome to check it)");
        } else {
            if (g.localRain() > 0.05 || g.localThunder() > 0.05) r.problems.add(name + ": its own weather has rain or thunder under forced clear sky");
            if (g.skyRain() > 0.05 || g.skyThunder() > 0.05) r.problems.add(name + ": the sky shows rain or thunder under forced clear sky");
            if (g.drawRain() > 0.05) r.problems.add(name + ": rain is drawn under forced clear sky");
            if (!"NONE".equals(g.column())) r.problems.add(name + ": a rain column (" + g.column() + ") is drawn under forced clear sky");
        }
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        Run r = run;
        if (r == null) return;
        r.ticks++;
        if (r.multi) { multiTick(r); return; }
        // a step applied after the forcing, and the bot's chunks loaded for the open-sky check
        if (r.w.stepsDone <= r.startSteps + 0 || r.ticks < 60) {
            if (r.ticks > 400) { r.problems.add("no weather step came within 20 s (frozen? /spacemod weather resume)"); finish(r); }
            return;
        }
        ServerLevel level = r.player.serverLevel();
        String a = check(r, level, r.player.getX(), r.player.getZ(), "you", true);
        String b = check(r, level, r.bot.getX(), r.bot.getZ(), "WeatherBot", false);
        say(r.src, "  " + a);
        say(r.src, "  " + b);
        finish(r);
    }

    private static String check(Run r, ServerLevel level, double x, double z, String who, boolean stormy) {
        WeatherLocal l = r.w.local(x, z);
        BlockPos open = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, BlockPos.containing(x, 0, z));
        boolean loaded = level.hasChunk(open.getX() >> 4, open.getZ() >> 4);
        boolean raining = loaded && level.isRainingAt(open);
        var biome = level.getBiome(open).value();
        boolean canRain = biome.getPrecipitationAt(open) == net.minecraft.world.level.biome.Biome.Precipitation.RAIN && !l.snow();
        int darken = LocalSun.skyDarken(level, x, z);
        String line = String.format("%s: rain %.0f%%, thunder %.0f%% (%s); isRainingAt in the open: %s%s; sky darkening %d",
                who, l.rain() * 100, l.thunder() * 100, l.storm() ? "storm" : l.wet() ? "rain" : "dry",
                !loaded ? "chunk not loaded" : raining, canRain ? "" : " (this biome or temperature gives snow or nothing here)", darken);
        if (stormy) {
            if (!l.wet() || !l.storm()) r.problems.add(who + ": no storm in the local weather under the forced storm");
            if (loaded && canRain && !raining) r.problems.add(who + ": isRainingAt says no rain in the open under the storm");
        } else {
            if (l.wet()) r.problems.add(who + ": it rains under forced clear sky");
            if (loaded && raining) r.problems.add(who + ": isRainingAt says rain under clear sky");
        }
        return line;
    }

    private static int finish(Run r) {
        run = null;
        r.w.forced.removeIf(f -> f.id == r.stormId || f.id == r.clearId);
        r.w.manualSteps = Math.max(r.w.manualSteps, 1);
        if (r.bot != null) com.spacemod.space.TestBots.remove(r.bot);
        String title = r.multi ? "Weather multiplayer test" : "Weather test";
        if (r.problems.isEmpty()) say(r.src, title + " PASSED.");
        else {
            say(r.src, title + ": " + r.problems.size() + " problem(s):");
            for (String s : r.problems) say(r.src, "  - " + s);
        }
        return r.problems.isEmpty() ? 1 : 0;
    }

    private static double total(CubeGrid g, float[] f) {
        double s = 0;
        for (int k = 0; k < g.cells; k++) s += f[k] * g.area[k];
        return s;
    }

    static void say(CommandSourceStack src, String s) {
        src.sendSystemMessage(Component.literal(s));
        SpaceMod.LOGGER.info("[weather] {}", s);
    }
}
