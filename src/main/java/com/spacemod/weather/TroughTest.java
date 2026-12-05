package com.spacemod.weather;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * /spacemod test weather troughs (Nov 30): the pressure troughs drawn on the radar's chart as
 * yellow dashes (Troughs). On made-up pressure fields, both exact and in the 0.5 hPa steps the
 * radar receives: a round low has no trough; a low with a trough running east has exactly one,
 * heading east, long enough, all of it below normal + 2 hPa; a front across that trough cuts it
 * (no trough point within a front's width). Then the live weather where you stand: how many troughs,
 * how long finding them takes, and that none runs over a front or through high pressure.
 * PASSED or the problems.
 */
public final class TroughTest {
    private TroughTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("weather").then(Commands.literal("troughs").executes(TroughTest::run)))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            made(lines, problems);
            live(src, lines, problems);
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            com.spacemod.SpaceMod.LOGGER.error("[troughs] test crashed", e);
        }
        for (String l : lines) src.sendSuccess(() -> Component.literal(l), false);
        String end = problems.isEmpty() ? "Trough test PASSED" : "Trough test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        com.spacemod.SpaceMod.LOGGER.info("[troughs] {}", end);
        for (String l : lines) com.spacemod.SpaceMod.LOGGER.info("[troughs] {}", l);
        return problems.isEmpty() ? 1 : 0;
    }

    /** The made-up fields: a low on the equator, with or without a trough running east (only on its side of the sphere). */
    private static void made(List<String> lines, List<String> problems) {
        CubeGrid g = CubeGrid.of(32);
        V3 c = new V3(Math.cos(0.7), Math.sin(0.7), 0).normalize();
        V3 east = new V3(0, 0, 1);
        V3 n = c.cross(east).normalize();
        // a front across the trough 0.4 rad east of the low
        Fronts.Front across = new Fronts.Front();
        V3 mid = c.scale(Math.cos(0.4)).add(east.scale(Math.sin(0.4))).normalize();
        int np = 13;
        across.pts = new double[3 * np];
        for (int i = 0; i < np; i++) {
            double s = -0.3 + 0.6 * i / (np - 1);
            V3 p = mid.scale(Math.cos(s)).add(n.scale(Math.sin(s))).normalize();
            across.pts[3 * i] = p.x(); across.pts[3 * i + 1] = p.y(); across.pts[3 * i + 2] = p.z();
        }
        for (int quant = 0; quant < 2; quant++) {
            String q = quant == 0 ? "exact" : "0.5 hPa steps";
            for (int mode = 0; mode < 2; mode++) {
                float[] p = new float[g.cells];
                for (int k = 0; k < g.cells; k++) {
                    V3 x = new V3(g.cx[k], g.cy[k], g.cz[k]);
                    double d = Math.acos(Math.max(-1, Math.min(1, x.dot(c))));
                    double v = -14 * Math.exp(-d * d / (0.18 * 0.18));
                    if (mode == 1) {
                        double along = Math.asin(Math.max(-1, Math.min(1, x.dot(east))));
                        double cross = Math.asin(Math.max(-1, Math.min(1, x.dot(n))));
                        if (along > 0 && x.dot(c) > 0) v += -7 * Math.exp(-cross * cross / (0.06 * 0.06)) * Math.exp(-along / 0.6);
                    }
                    p[k] = quant == 0 ? (float) v : Math.round(v * 2) / 2f;
                }
                List<List<V3>> t = Troughs.find(g, p, List.of(), List.of());
                if (mode == 0) {
                    lines.add(String.format("  round low (%s): %d troughs", q, t.size()));
                    if (!t.isEmpty()) problems.add("a round low (" + q + ") got " + t.size() + " trough(s)");
                    continue;
                }
                double len = t.isEmpty() ? 0 : Troughs.length(t.get(0));
                double endEast = t.isEmpty() ? 0 : Math.asin(t.get(0).get(t.get(0).size() - 1).dot(east));
                lines.add(String.format("  low with a trough east (%s): %d trough(s), length %.2f rad, ends %.2f rad east", q, t.size(), len, endEast));
                if (t.size() != 1) problems.add("the trough field (" + q + ") gave " + t.size() + " troughs, not 1");
                else {
                    if (len < 0.5) problems.add(String.format("the trough (%s) is only %.2f rad long", q, len));
                    if (endEast < 0.4) problems.add(String.format("the trough (%s) doesn't head east (ends %.2f rad east)", q, endEast));
                    if (Math.abs(t.get(0).get(t.get(0).size() - 1).dot(n)) > 0.1) problems.add("the trough (" + q + ") wanders off the valley");
                }
                // with the front across it
                List<List<V3>> cut = Troughs.find(g, p, List.of(across), List.of());
                int near = 0;
                for (List<V3> l : cut) for (V3 x : l) if (ChartMaker.nearAny(List.of(across), List.of(), x)) near++;
                lines.add(String.format("  ... with a front across it: %d piece(s), %d point(s) on the front", cut.size(), near));
                if (near > 0) problems.add("a trough (" + q + ") runs over a front");
                if (cut.isEmpty()) problems.add("the front removed the whole trough (" + q + "), not just where it crosses");
            }
        }
    }

    /** The live weather of the planet you're on. */
    private static void live(CommandSourceStack src, List<String> lines, List<String> problems) {
        Weather w = Weather.of(src.getLevel());
        if (w == null || w.state == null || w.state.p == null) {
            lines.add("  live: no running weather here, skipped");
            return;
        }
        List<Fronts.Front> fronts = w.chart != null ? w.chart.fronts() : List.of();
        List<Fronts.Squall> squalls = w.chart != null ? w.chart.squalls() : List.of();
        long t0 = System.nanoTime();
        List<List<V3>> t = Troughs.find(w.grid, w.state.p, fronts, squalls);
        double ms = (System.nanoTime() - t0) / 1e6;
        // as the radar gets it: 0.5 hPa steps
        float[] pq = new float[w.state.p.length];
        for (int k = 0; k < pq.length; k++) pq[k] = Math.round(w.state.p[k] * 2) / 2f;
        List<List<V3>> tq = Troughs.find(w.grid, pq, fronts, squalls);
        int near = 0, high = 0;
        double total = 0;
        int[] cc = new int[9];
        double[] ww = new double[9];
        for (List<V3> l : t) {
            total += Troughs.length(l);
            for (V3 x : l) {
                if (ChartMaker.nearAny(fronts, squalls, x)) near++;
                int m = w.grid.weights(x, cc, ww);
                double pv = 0;
                for (int i = 0; i < m; i++) pv += ww[i] * w.state.p[cc[i]];
                if (pv > 2.5) high++;
            }
        }
        lines.add(String.format("  live: %d troughs (%.1f rad in all; %d as the radar sees it), found in %.1f ms; %d fronts, %d squall lines on the chart",
                t.size(), total, tq.size(), ms, fronts.size(), squalls.size()));
        if (near > 0) problems.add(near + " live trough point(s) on a front");
        if (high > 0) problems.add(high + " live trough point(s) above normal + 2.5 hPa");
        if (ms > 200) problems.add(String.format("finding troughs took %.0f ms (the radar does it on each new snapshot)", ms));
        if (Math.abs(t.size() - tq.size()) > Math.max(2, t.size() / 2))
            problems.add("the radar's 0.5 hPa pressure gives very different troughs (" + tq.size() + " vs " + t.size() + ")");
    }
}
