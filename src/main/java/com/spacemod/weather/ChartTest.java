package com.spacemod.weather;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.SpaceMod;
import com.spacemod.planet.CubeSphere.V3;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;

/**
 * /spacemod test weather chart (W3):
 * <ol>
 * <li>storm tracking on made-up storms (StormChecks): one identity per storm across a cube edge,
 *     motion, arrival estimates, no predicted impact off its path or for a storm standing still;</li>
 * <li>the chart against the weather: every front and squall line on it; no diagnosed boundary
 *     within two front widths of a designed one (nothing drawn twice);</li>
 * <li>live: a storm forced upwind of you and one downwind; after 6 steps the chart must track
 *     both, the upwind one moving toward you with an arrival estimate, the downwind one with no
 *     predicted impact (skipped, and said so, where the wind is too light);</li>
 * <li>your game: the chart it holds must be the server's (same weather hour and counts) and its
 *     own arrival estimates (at where you stood when the test began) must match the server's.</li>
 * </ol>
 */
public final class ChartTest {
    private ChartTest() {}

    private static final double DIST = 0.22, RADIUS = 0.05;

    private static final class Run {
        CommandSourceStack src;
        Weather w;
        ServerPlayer player;
        V3 at;
        int upId = -1, downId = -1, startSteps, ticks, token, probeTick = -1;
        boolean calm;
        ChartMaker.Data probed;
        WeatherNet.ChartReport answer;
        final List<String> problems = new ArrayList<>();
    }

    private static Run run;

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("weather").then(Commands.literal("chart").executes(ChartTest::start)))));
    }

    private static int start(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        if (run != null) { src.sendFailure(Component.literal("A chart test is already running.")); return 0; }
        Weather w = Weather.of(p.level());
        if (w == null || w.chart == null) { src.sendFailure(Component.literal("No running weather here (not a planet with air, or still starting).")); return 0; }
        Run r = new Run();
        r.src = src; r.w = w; r.player = p;
        r.at = WeatherLocal.direction(w.planet, p.getX(), p.getZ());
        say(src, "Weather chart test:");
        // 1. made-up storms
        List<String> lines = new ArrayList<>();
        StormChecks.run(w.grid, lines, r.problems);
        say(src, "  1. storm tracking on made-up storms:");
        for (String l : lines) say(src, "  " + l);
        // 2. the chart against the weather
        ChartMaker.Data ch = w.chart;
        int fronts = 0;
        for (Fronts.Front f : w.state.allFronts()) if (f.strength() > 0.05) fronts++;
        int squalls = 0;
        for (Fronts.Squall q : w.state.squalls) if (q.intensity > 0.02) squalls++;
        int dup = 0;
        int[] kinds = new int[5];
        for (int i = 0; i < ch.diagCells().length; i++) {
            int k = ch.diagCells()[i];
            kinds[ch.diagKinds()[i]]++;
            V3 x = new V3(w.grid.cx[k], w.grid.cy[k], w.grid.cz[k]);
            for (Fronts.Front f : ch.fronts()) if (Math.abs(Fronts.distance(f, x)[0]) < ChartMaker.NO_DUPLICATE * 0.999) { dup++; break; }
        }
        say(src, String.format("  2. the chart (weather hour %.1f): %d fronts (the weather has %d), %d squall lines (%d), %d storms tracked, %d diagnosed boundary cells away from them (cold %d, warm %d, stationary %d, occluded %d); within two front widths of a designed front: %d",
                ch.time(), ch.fronts().size(), fronts, ch.squalls().size(), squalls, ch.storms().size(), ch.diagCells().length, kinds[1], kinds[2], kinds[3], kinds[4], dup));
        if (ch.fronts().size() != fronts || ch.squalls().size() != squalls) r.problems.add("the chart's fronts or squall lines don't match the weather's");
        if (dup > 0) r.problems.add(dup + " diagnosed boundary cells drawn on top of designed fronts");
        // 3. live storms upwind and downwind
        double u = WeatherSim.steering(Weather.params(true));
        double[] wind = w.grid.sampleVector(StormTracker.toD(w.state.wx), StormTracker.toD(w.state.wy), StormTracker.toD(w.state.wz), r.at);
        V3 wv = new V3(wind[0], wind[1], wind[2]);
        double sp = wv.length();
        if (sp < 0.25 * u) {
            r.calm = true;
            say(src, String.format("  3. live: the wind here is too light (%.0f%% of the usual steering speed) to test arrival times; skipped. Try elsewhere or later.", 100 * sp / u));
        } else {
            V3 up = StormTracker.ahead(r.at, wv.scale(-1), DIST / sp), down = StormTracker.ahead(r.at, wv, DIST / sp);
            r.upId = w.forceAt("storm", up, RADIUS, 3);
            r.downId = w.forceAt("storm", down, RADIUS, 3);
            say(src, String.format("  3. live: storms forced %.0f blocks upwind and downwind of you (wind %.0f blocks per weather hour); waiting 6 steps for their tracks...",
                    DIST * w.planet.radius(), sp * w.planet.radius()));
        }
        r.startSteps = w.stepsDone;
        if (w.frozen) w.manualSteps += 7;
        run = r;
        return 1;
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        Run r = run;
        if (r == null) return;
        r.ticks++;
        Weather w = r.w;
        if (r.probeTick < 0) {
            boolean ready = r.calm ? w.stepsDone - r.startSteps >= 1 : w.stepsDone - r.startSteps >= 6;
            if (!ready && r.ticks < 1800) return;
            if (!r.calm) live(r);
            // 4. ask the player's game what chart it holds
            r.token = (int) (Math.random() * 1e9);
            r.probed = w.chart;
            r.probeTick = r.ticks;
            PacketDistributor.sendToPlayer(r.player, new WeatherNet.ChartProbe(r.token, r.at.x(), r.at.y(), r.at.z()));
            return;
        }
        if (r.answer == null && r.ticks - r.probeTick < 200) return;
        if (r.upId >= 0) w.unforce(r.upId);
        if (r.downId >= 0) w.unforce(r.downId);
        run = null;
        if (r.answer == null) {
            say(r.src, "  4. your game: no answer within 10 s");
            r.problems.add("your game didn't answer with its chart");
        } else {
            WeatherNet.ChartReport a = r.answer;
            ChartMaker.Data d = r.probed;
            int agree = 0, total = 0;
            StringBuilder diff = new StringBuilder();
            for (int i = 0; i < a.ids().length; i++) {
                for (StormTracker.Storm s : d.storms()) {
                    if (s.id() != a.ids()[i]) continue;
                    total++;
                    double mine = StormTracker.arrival(s, r.at, 12)[0], theirs = a.arrivals()[i];
                    boolean same = Double.isNaN(mine) ? Float.isNaN(a.arrivals()[i]) : !Double.isNaN(theirs) && Math.abs(mine - theirs) <= 0.1;
                    if (same) agree++;
                    else if (diff.length() < 200) diff.append(String.format(" #%d server %s / game %s;", s.id(), fmt(mine), fmt(theirs)));
                }
            }
            say(r.src, String.format("  4. your game holds the chart of weather hour %.1f (server %.1f): %d fronts, %d squall lines, %d storms, %d diagnosed cells; its arrival estimates at you agree with the server's for %d/%d storms%s",
                    a.time(), d.time(), a.fronts(), a.squalls(), a.storms(), a.diag(), agree, total, diff));
            if (Math.abs(a.time() - d.time()) > 1e-6 || a.fronts() != d.fronts().size() || a.squalls() != d.squalls().size() || a.storms() != d.storms().size() || a.diag() != d.diagCells().length)
                r.problems.add("your game's chart isn't the server's");
            if (agree != total || total != d.storms().size()) r.problems.add("your game's arrival estimates differ from the server's");
        }
        String verdict = r.problems.isEmpty() ? "Weather chart test PASSED" : "Weather chart test found problems: " + String.join("; ", r.problems);
        say(r.src, verdict);
    }

    /** 3: the forced storms on the chart after 6 steps. */
    private static void live(Run r) {
        Weather w = r.w;
        ChartMaker.Data ch = w.chart;
        double R = w.planet.radius();
        StormTracker.Storm upS = nearest(w, ch, r.upId), downS = nearest(w, ch, r.downId);
        if (upS == null || downS == null) {
            say(r.src, "     the chart doesn't track " + (upS == null ? "the upwind storm" : "the downwind storm"));
            r.problems.add("a forced storm isn't tracked on the chart");
            return;
        }
        double[] ua = StormTracker.arrival(upS, r.at, 12), da = StormTracker.arrival(downS, r.at, 12);
        // the upwind storm should be heading for you
        V3 toYou = r.at.add(upS.centre().scale(-r.at.dot(upS.centre()))).normalize();
        V3 v = new V3(upS.vx(), upS.vy(), upS.vz());
        double heading = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, v.dot(toYou) / Math.max(1e-12, v.length())))));
        double dist = Math.acos(Math.max(-1, Math.min(1, upS.centre().dot(r.at))));
        double expect = Math.max(0, (dist - upS.radius()) / Math.max(1e-9, v.length()));
        say(r.src, String.format("     upwind: storm #%d (%s), %.0f blocks away, %.0f blocks across, tracked %.1f h, heading %.0f deg off straight at you; arrival estimate %s (straight-line at its speed: %.1f h); downwind: storm #%d, %s",
                upS.id(), upS.kind(), dist * R, 2 * upS.radius() * R, upS.age(), heading, fmt(ua[0]), expect, downS.id(), Double.isNaN(da[0]) ? "no predicted impact" : "arrival " + fmt(da[0])));
        if (Double.isNaN(ua[0])) r.problems.add("no arrival estimate for the storm coming toward you");
        if (heading > 50) r.problems.add("the upwind storm's tracked motion doesn't point toward you");
        if (!Double.isNaN(da[0]) && da[0] > 0) r.problems.add("the storm moving away from you was predicted to arrive");
    }

    /** The tracked storm nearest a forced storm's centre now (within its radius plus a cell or two). */
    private static StormTracker.Storm nearest(Weather w, ChartMaker.Data ch, int forcedId) {
        WeatherSim.Forced f = null;
        for (WeatherSim.Forced x : w.forced) if (x.id == forcedId) f = x;
        if (f == null) return null;
        V3 c = new V3(f.x, f.y, f.z);
        StormTracker.Storm best = null;
        double bd = RADIUS + 3 * w.grid.h;
        for (StormTracker.Storm s : ch.storms()) {
            double d = Math.acos(Math.max(-1, Math.min(1, s.centre().dot(c))));
            if (d < bd) { bd = d; best = s; }
        }
        return best;
    }

    private static String fmt(double h) {
        return Double.isNaN(h) ? "no predicted impact" : h == 0 ? "over you now" : String.format("%.1f weather h (%.1f real min)", h, h * 50 / 60);
    }

    /** The player's game answering ChartProbe. */
    static void report(ServerPlayer sp, WeatherNet.ChartReport a) {
        Run r = run;
        if (r != null && r.player == sp && a.token() == r.token) r.answer = a;
    }

    private static void say(CommandSourceStack src, String s) {
        src.sendSystemMessage(Component.literal(s));
        SpaceMod.LOGGER.info("[weather test chart] {}", s);
    }
}
