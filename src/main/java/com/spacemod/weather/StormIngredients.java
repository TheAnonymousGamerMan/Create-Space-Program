package com.spacemod.weather;

import com.spacemod.planet.CubeGrid;

import java.util.List;
import java.util.function.DoubleFunction;

/**
 * The checks behind /spacemod test weather thunderstorms: a thunderstorm needs lift, an unstable
 * column and moisture, all three ({@link WeatherSim#convection}).
 * <ol>
 * <li>made-up air: all three give a strong chance; take away any one (no lift, a stable column, dry
 *     air, cold air) and there is none;</li>
 * <li>a day of the planet's weather on a copy: how much of it storms, by day and by night, over
 *     land and sea, and that no storm stands in dry air (dewpoint under 10 C).</li>
 * </ol>
 */
public final class StormIngredients {
    private StormIngredients() {}

    public static void run(CubeGrid g, WeatherSim.Statics st, WeatherSim.State live, WeatherSim.Params prm, DoubleFunction<double[]> sunAt,
                           List<String> lines, List<String> problems) {
        double all = WeatherSim.convection(0.8, 30, 22, 21, 0.65, -5, 0, 0.9, false);
        double noLift = WeatherSim.convection(0, 30, 22, 21, 0.65, -5, 0, 0.9, false);
        double stable = WeatherSim.convection(0.8, 22, 22, 18, 0.75, 0, 0, 0.9, false);
        double dry = WeatherSim.convection(0.8, 30, 22, 4, 0.2, -5, 0, 0.9, false);
        double cold = WeatherSim.convection(0.8, 4, -6, 2, 0.9, -15, 0, 0.9, false);
        double sea = WeatherSim.convection(0.8, 30, 22, 21, 0.65, -5, 0, 0.9, true);
        lines.add(String.format("  1. lift + unstable + moist: %.2f; no lift: %.2f; stable column: %.2f; dry air: %.2f; cold air: %.2f; all three over the sea: %.2f",
                all, noLift, stable, dry, cold, sea));
        if (all < 0.5) problems.add("lift, instability and moisture together don't make storms likely");
        if (noLift > 0.01 || stable > 0.05 || dry > 0.01 || cold > 0.05) problems.add("storms possible with an ingredient missing");
        // 2. a day on a copy
        WeatherSim.State s = live.copy();
        s.forced.clear();
        double w = 0, storm = 0, dayW = 0, nightW = 0, day = 0, night = 0, landW = 0, land = 0, seaW = 0, seaS = 0, dryStorms = 0;
        for (int i = 1; i <= 240; i++) {
            double[] sun = sunAt.apply(i * 0.1);
            WeatherSim.step(g, st, s, sun, 0.1, prm);
            if (i % 5 != 0) continue;
            for (int k = 0; k < g.cells; k++) {
                double a = g.area[k];
                double cz = g.cx[k] * sun[0] + g.cy[k] * sun[1] + g.cz[k] * sun[2];
                boolean st0 = s.thunder[k] >= 0.5 && WeatherSim.intensity(s.precip[k]) >= 0.15;
                w += a;
                boolean isSea = st.sea()[k] > 0.5;
                if (isSea) seaW += a; else landW += a;
                if (cz > 0.2) dayW += a; else if (cz < 0) nightW += a;
                if (!st0) continue;
                storm += a;
                if (isSea) seaS += a; else land += a;
                if (cz > 0.2) day += a; else if (cz < 0) night += a;
                if (WeatherSim.dewpoint(s.q[k]) < 10) dryStorms++;
            }
        }
        lines.add(String.format("  2. a day on a copy: storms over %.2f%% of the planet (%.2f%% of land, %.2f%% of sea; %.2f%% of the day side, %.2f%% of the night side); storms in dry air (dewpoint under 10 C): %.0f",
                100 * storm / w, 100 * land / landW, 100 * seaS / Math.max(1e-9, seaW), 100 * day / Math.max(1e-9, dayW), 100 * night / Math.max(1e-9, nightW), dryStorms));
        if (dryStorms > 0) problems.add("storms in dry air");
        if (storm > 0 && day / Math.max(1e-9, dayW) < night / Math.max(1e-9, nightW)) problems.add("more storms at night than by day");
    }
}
