package com.spacemod.weather;

import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;

import java.util.ArrayList;
import java.util.List;

/**
 * The made-up-weather checks behind /spacemod test weather warnings (no simulation):
 * <ol>
 * <li>each hazard from its own cell weather: a thunderstorm, heavy rain, light rain, snow, thick
 *     fog and clear air;</li>
 * <li>radius: a storm about 300 blocks away gives nothing with a radius a grid cell short of it and
 *     15 with one a cell past it, reporting its distance; with radius 0 only the radar's own cell
 *     counts;</li>
 * <li>forecast: dry now and a storm forecast 2.5 h ahead within the radius gives 12 with a 6-hour
 *     lead time, 0 with a 1-hour lead time and 0 with lead time 0 (observations only); a storm
 *     observed now gives 15 whatever the forecast;</li>
 * <li>no flicker: a raw value flickering every second stays up; it falls only after holding lower
 *     for the hold time, and steps down rather than jumping past a value still being seen.</li>
 * </ol>
 */
public final class WarningChecks {
    private WarningChecks() {}

    public static void run(CubeGrid g, double planetRadius, List<String> lines, List<String> problems) {
        int n = g.cells;
        // 1. hazards per cell
        WeatherSim.State s = new WeatherSim.State(n);
        java.util.Arrays.fill(s.t, 15);
        int[] k = {0, 1, 2, 3, 4, 5};
        String[] what = {"thunderstorm", "heavy rain", "light rain", "snow", "thick fog", "clear"};
        s.precip[0] = 1.2f; s.thunder[0] = 0.9f;
        s.precip[1] = 1.2f;
        s.precip[2] = 0.4f;
        s.precip[3] = 0.4f; s.t[3] = -3;
        s.fogR[4] = 0.9f;
        boolean[][] want = {
                // storm, heavy, any, snow, fog
                {true, true, true, false, false},
                {false, true, true, false, false},
                {false, false, true, false, false},
                {false, false, true, true, false},
                {false, false, false, false, true},
                {false, false, false, false, false}};
        StringBuilder sb = new StringBuilder();
        int wrong = 0;
        for (int i = 0; i < 6; i++) {
            StringBuilder got = new StringBuilder();
            for (int h = 1; h < Warnings.Hazard.values().length; h++) {
                boolean v = Warnings.in(Warnings.Hazard.of(h), s, k[i]);
                if (v) got.append(got.length() > 0 ? "+" : "").append(Warnings.Hazard.of(h).name().toLowerCase());
                if (v != want[i][h - 1]) wrong++;
            }
            sb.append(String.format("%s%s: %s", sb.length() > 0 ? "; " : "", what[i], got.length() == 0 ? "nothing" : got));
        }
        lines.add("  1. hazards from a cell's weather: " + sb);
        if (wrong > 0) problems.add(wrong + " hazard readings wrong on made-up cells");

        // 2. radius: a storm cell about 300 blocks from the radar
        WeatherSim.State dry = new WeatherSim.State(n);
        java.util.Arrays.fill(dry.t, 15);
        V3 at = new V3(g.cx[100], g.cy[100], g.cz[100]);
        int far = -1;
        double best = 1e9;
        for (int c = 0; c < n; c++) {
            double d = Math.acos(Math.max(-1, Math.min(1, g.cx[c] * at.x() + g.cy[c] * at.y() + g.cz[c] * at.z()))) * planetRadius;
            if (Math.abs(d - 300) < best && c != 100) { best = Math.abs(d - 300); far = c; }
        }
        double farBlocks = Math.acos(Math.max(-1, Math.min(1, g.cx[far] * at.x() + g.cy[far] * at.y() + g.cz[far] * at.z()))) * planetRadius;
        WeatherSim.State storm = new WeatherSim.State(n);
        java.util.Arrays.fill(storm.t, 15);
        storm.precip[far] = 1.3f; storm.thunder[far] = 0.9f;
        double cellBlocks = g.h * planetRadius;
        double small = Math.max(10, farBlocks - cellBlocks), large = farBlocks + cellBlocks;
        Warnings.Reading in250 = Warnings.read(Warnings.Hazard.STORM, small, 0, g, storm, null, at, planetRadius);
        Warnings.Reading in500 = Warnings.read(Warnings.Hazard.STORM, large, 0, g, storm, null, at, planetRadius);
        Warnings.Reading own = Warnings.read(Warnings.Hazard.STORM, 0, 0, g, storm, null, at, planetRadius);
        storm.precip[100] = 1.3f; storm.thunder[100] = 0.9f;
        Warnings.Reading over = Warnings.read(Warnings.Hazard.STORM, 0, 0, g, storm, null, at, planetRadius);
        storm.precip[100] = 0; storm.thunder[100] = 0;
        lines.add(String.format("  2. a storm %.0f blocks away: radius %.0f -> %d; radius %.0f -> %d (%s); radius 0 -> %d, and %d with the storm over the radar",
                farBlocks, small, in250.strength(), large, in500.strength(), in500.why(), own.strength(), over.strength()));
        if (in250.strength() != 0 || in500.strength() != 15 || own.strength() != 0 || over.strength() != 15) problems.add("the warning radius doesn't work");

        // 3. forecast
        WeatherSim.State now = new WeatherSim.State(n);
        java.util.Arrays.fill(now.t, 15);
        now.time = 100;
        List<Forecaster.Frame> frames = new ArrayList<>();
        for (double lead : Forecaster.LEADS) {
            WeatherSim.State f = new WeatherSim.State(n);
            java.util.Arrays.fill(f.t, 15);
            f.time = 99.5 + lead;
            if (lead >= 3) { f.precip[far] = 1.3f; f.thunder[far] = 0.9f; } // valid 2.5 h from now and later
            frames.add(new Forecaster.Frame(lead, 99.5 + lead, f));
        }
        Forecaster.Forecast fc = new Forecaster.Forecast(99.5, 1, frames, 0);
        Warnings.Reading l6 = Warnings.read(Warnings.Hazard.STORM, large, 6, g, now, fc, at, planetRadius);
        Warnings.Reading l1 = Warnings.read(Warnings.Hazard.STORM, large, 1, g, now, fc, at, planetRadius);
        Warnings.Reading l0 = Warnings.read(Warnings.Hazard.STORM, large, 0, g, now, fc, at, planetRadius);
        now.precip[far] = 1.3f; now.thunder[far] = 0.9f;
        Warnings.Reading obs = Warnings.read(Warnings.Hazard.STORM, large, 6, g, now, fc, at, planetRadius);
        lines.add(String.format("  3. dry now, a storm forecast 2.5 h ahead: lead 6 h -> %d (%s); lead 1 h -> %d; lead 0 -> %d; observed now -> %d",
                l6.strength(), l6.why(), l1.strength(), l0.strength(), obs.strength()));
        if (l6.strength() != 12 || l1.strength() != 0 || l0.strength() != 0 || obs.strength() != 15) problems.add("forecast warnings give the wrong strengths");

        // 4. no flicker
        Warnings.Hold hold = new Warnings.Hold();
        int changes = 0, last = 0;
        long t = 0;
        for (int i = 0; i < 30; i++, t += 20) { int o = hold.update(i % 2 == 0 ? 15 : 0, t); if (o != last) changes++; last = o; }
        int flickerOut = hold.out;
        long dropAt = -1;
        for (int i = 0; i < 30; i++, t += 20) { int o = hold.update(0, t); if (o != last) { changes++; if (dropAt < 0) dropAt = i * 20L; } last = o; }
        Warnings.Hold steps = new Warnings.Hold();
        steps.update(15, 0);
        int[] seq = {8, 0, 8, 0, 8, 0, 8, 0, 8, 0, 8, 0};
        long tt = 20;
        for (int v : seq) { steps.update(v, tt); tt += 20; }
        int afterSteps = steps.out;
        lines.add(String.format("  4. no flicker: flickering 15/0 every second for 30 s -> %d all along; then 0 for 30 s -> falls after %.1f s; output changes %d (expected 2); 15 then 8/0 alternating for 12 s -> %d (falls only to 8)",
                flickerOut, dropAt / 20.0, changes, afterSteps));
        if (flickerOut != 15 || changes != 2 || dropAt < Warnings.Hold.HOLD_TICKS - 20 || dropAt > Warnings.Hold.HOLD_TICKS + 20 || afterSteps != 8)
            problems.add("the warning output flickers or falls at the wrong time");
    }
}
