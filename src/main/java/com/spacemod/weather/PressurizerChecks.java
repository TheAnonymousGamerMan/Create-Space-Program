package com.spacemod.weather;

import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleFunction;

/**
 * The checks behind /spacemod test weather pressurizers that run on copies (never the live weather):
 * <ol>
 * <li>how deep one pressurizer asks for at 16, 64 and 256 RPM;</li>
 * <li>grouping: two lows close together make one deeper system, a low and a high together weaken
 *     each other, far apart they stay apart, and many together stop at the cap;</li>
 * <li>a pressurizer low run in the simulation: it stays where it is, deepens toward its target over
 *     about a weather hour, lowers the pressure there against the same hours without it, follows its
 *     pressurizers when they move (a ship), and fills and goes once they stop;</li>
 * <li>a pressurizer high: less rain and cloud under it than without it.</li>
 * </ol>
 */
public final class PressurizerChecks {
    private PressurizerChecks() {}

    public static void run(CubeGrid g, WeatherSim.Statics st, WeatherSim.State live, WeatherSim.Params prm, DoubleFunction<double[]> sunAt,
                           double planetRadius, double maxLow, double maxHigh, double cap, double joinBlocks, double radiusRad,
                           List<String> lines, List<String> problems) {
        // 1.
        double h16 = Pressurizers.hpa(-1, 16, maxLow, maxHigh), h64 = Pressurizers.hpa(-1, 64, maxLow, maxHigh), h256 = Pressurizers.hpa(-1, 256, maxLow, maxHigh);
        double hi256 = Pressurizers.hpa(1, 256, maxLow, maxHigh), h0 = Pressurizers.hpa(-1, 0, maxLow, maxHigh);
        lines.add(String.format("  1. one low pressurizer asks for %.1f hPa at 16 RPM, %.1f at 64, %.1f at 256 (a high: %+.1f at 256); still: %.1f",
                h16, h64, h256, hi256, h0));
        if (!(h16 < 0 && h64 < h16 && h256 < h64 && hi256 > 0 && h0 == 0)) problems.add("pressurizer strength doesn't grow with speed");
        // 2.
        double join = joinBlocks / planetRadius;
        V3 p = Fronts.move(new V3(Math.cos(Math.toRadians(40)), Math.sin(Math.toRadians(40)), 0), 90, 0);
        V3 near = Fronts.move(p, 90, 0.3 * join), far = Fronts.move(p, 90, 3 * join);
        var twoLows = Pressurizers.combine(List.of(new Pressurizers.Source(1, p, -1, 64), new Pressurizers.Source(2, near, -1, 64)), join, cap, maxLow, maxHigh);
        var lowHigh = Pressurizers.combine(List.of(new Pressurizers.Source(1, p, -1, 64), new Pressurizers.Source(2, near, 1, 64)), join, cap, maxLow, maxHigh);
        var apart = Pressurizers.combine(List.of(new Pressurizers.Source(1, p, -1, 64), new Pressurizers.Source(2, far, -1, 64)), join, cap, maxLow, maxHigh);
        List<Pressurizers.Source> many = new ArrayList<>();
        for (int i = 0; i < 6; i++) many.add(new Pressurizers.Source(i, Fronts.move(p, i * 60, 0.2 * join), -1, 256));
        var capped = Pressurizers.combine(many, join, cap, maxLow, maxHigh);
        lines.add(String.format("  2. two lows %.0f blocks apart: %d system at %.1f hPa; a low and a high together: %.1f hPa; two lows %.0f blocks apart: %d systems; six at 256 RPM: %.1f hPa (cap %.0f)",
                0.3 * joinBlocks, twoLows.size(), twoLows.get(0).target(), lowHigh.get(0).target(), 3 * joinBlocks, apart.size(), capped.get(0).target(), cap));
        if (twoLows.size() != 1 || Math.abs(twoLows.get(0).target() - 2 * Pressurizers.hpa(-1, 64, maxLow, maxHigh)) > 1e-6) problems.add("two lows close together didn't add up into one system");
        if (lowHigh.size() != 1 || Math.abs(lowHigh.get(0).target()) >= Math.abs(Pressurizers.hpa(-1, 64, maxLow, maxHigh)) * 0.5) problems.add("a low and a high together didn't weaken each other");
        if (apart.size() != 2) problems.add("lows far apart were joined");
        if (Math.abs(capped.get(0).target() + cap) > 1e-6) problems.add("many pressurizers together went past the cap");
        // 3. a low in the simulation, against the same hours without it
        WeatherSim.State with = live.copy(), without = live.copy();
        with.forced.clear(); without.forced.clear();
        double target = Math.max(-cap, 2 * Pressurizers.hpa(-1, 256, maxLow, maxHigh) * 0.4);
        List<Pressurizers.Group> grp = List.of(new Pressurizers.Group(p, target, 1));
        Pressurizers.apply(with, grp, 2 * join, radiusRad);
        WeatherSim.System3 sys = null;
        for (WeatherSim.System3 x : with.systems) if (x.anchor != 0) sys = x;
        int steps = 0;
        double[] pw = StormTracker.toD(with.p), po;
        for (int i = 1; i <= 10; i++) { step(g, st, with, prm, sunAt, i); step(g, st, without, prm, sunAt, i); steps++; }
        double amp1 = sys == null ? 0 : sys.amp;
        double moved = sys == null ? 1 : Math.acos(Math.min(1, new V3(sys.x, sys.y, sys.z).dot(p)));
        for (int i = 11; i <= 20; i++) { step(g, st, with, prm, sunAt, i); step(g, st, without, prm, sunAt, i); }
        pw = StormTracker.toD(with.p); po = StormTracker.toD(without.p);
        double dp = g.sample(pw, p) - g.sample(po, p);
        // a ship: the pressurizers move
        V3 shipTo = Fronts.move(p, 45, 0.04);
        Pressurizers.apply(with, List.of(new Pressurizers.Group(shipTo, target, 1)), 2 * join, radiusRad);
        int id = sys == null ? -1 : sys.id;
        boolean followed = false;
        for (WeatherSim.System3 x : with.systems) if (x.id == id && new V3(x.x, x.y, x.z).dot(shipTo) > Math.cos(1e-6)) followed = true;
        // they stop
        Pressurizers.apply(with, List.of(), 2 * join, radiusRad);
        double ampStop = sys == null ? 0 : sys.amp;
        for (int i = 21; i <= 60; i++) step(g, st, with, prm, sunAt, i);
        double amp4 = sys == null ? 0 : sys.amp;
        boolean gone = true;
        for (int i = 61; i <= 160 && gone; i++) step(g, st, with, prm, sunAt, i);
        for (WeatherSim.System3 x : with.systems) if (x.id == id) gone = false;
        lines.add(String.format("  3. a pressurizer low (target %.1f hPa): after 1 h %.1f hPa (%.0f%% of the way), moved %.4f rad; after 2 h the pressure there is %+.1f hPa against no pressurizer; follows its pressurizers on a ship: %s; stopped at %.1f hPa: %.1f after 4 h, %s after 14 h",
                target, amp1, 100 * amp1 / target, moved, dp, followed ? "yes" : "NO", ampStop, amp4, gone ? "gone" : "STILL THERE"));
        if (sys == null || amp1 > 0.4 * target || amp1 < 0.85 * target) problems.add("the pressurizer low didn't deepen over about an hour");
        if (moved > 1e-6) problems.add("the pressurizer low drifted away from its pressurizers");
        if (dp > -0.3 * Math.abs(target)) problems.add(String.format("the pressurizer low barely lowered the pressure (%+.1f hPa)", dp));
        if (!followed) problems.add("the pressurizer system didn't follow its moving pressurizers");
        if (Math.abs(amp4) > 0.4 * Math.abs(ampStop) || !gone) problems.add("the pressurizer low didn't fill and go once stopped");
        // 4. a high
        WeatherSim.State hi = live.copy(), base = live.copy();
        hi.forced.clear(); base.forced.clear();
        V3 q = Fronts.move(p, 180, 0.3);
        Pressurizers.apply(hi, List.of(new Pressurizers.Group(q, Math.min(cap, Pressurizers.hpa(1, 256, maxLow, maxHigh)), 1)), 2 * join, radiusRad);
        for (int i = 1; i <= 40; i++) { step(g, st, hi, prm, sunAt, i); step(g, st, base, prm, sunAt, i); }
        double[] rc = under(g, hi, q, radiusRad * 0.6), rb = under(g, base, q, radiusRad * 0.6);
        lines.add(String.format("  4. a pressurizer high: after 4 h under it rain %.2f, cloud %.2f, humidity %.1f g/kg; the same hours without it: rain %.2f, cloud %.2f, humidity %.1f",
                rc[0], rc[1], rc[2], rb[0], rb[1], rb[2]));
        if (rc[0] > rb[0] + 1e-3 || rc[2] > rb[2] + 1e-3) problems.add("the pressurizer high didn't dry the air under it");
    }

    private static void step(CubeGrid g, WeatherSim.Statics st, WeatherSim.State s, WeatherSim.Params prm, DoubleFunction<double[]> sunAt, int i) {
        WeatherSim.step(g, st, s, sunAt.apply(i * 0.1), 0.1, prm);
    }

    /** Mean rain intensity, cloud and humidity within radius of c. */
    private static double[] under(CubeGrid g, WeatherSim.State s, V3 c, double radius) {
        double r = 0, cl = 0, q = 0, w = 0;
        for (int k = 0; k < g.cells; k++) {
            if (g.cx[k] * c.x() + g.cy[k] * c.y() + g.cz[k] * c.z() < Math.cos(radius)) continue;
            r += WeatherSim.intensity(s.precip[k]); cl += s.c[k]; q += s.q[k]; w++;
        }
        return new double[]{r / w, cl / w, q / w};
    }
}
