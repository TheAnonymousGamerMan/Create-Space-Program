package com.spacemod.weather;

import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * The weather chart behind the radar's chart and storm views (W3), made after each step on the
 * weather's background thread: the designed fronts and squall lines as they are now, the storms
 * being tracked (StormTracker), and boundaries the chart's diagnosis finds in the temperature
 * field (FrontDiagnosis, against the temperatures about an hour before) where no designed front
 * already is, so nothing is drawn twice. It is an analysis of the present (observed), never a
 * forecast. One maker per running weather; steps call it one after another.
 */
public final class ChartMaker {
    /** Diagnosed boundaries closer than this to a designed front or squall line are left out (rad). */
    public static final double NO_DUPLICATE = 2 * Fronts.WIDTH;
    /** Minimum contrast (deg C across two front widths) for a diagnosed boundary. */
    public static final double MIN_CONTRAST = 6;
    /** A diagnosed boundary must be at least this many joined cells long. */
    public static final int MIN_CELLS = 3;

    /** One chart: weather hour, fronts (lines), squall lines, storms, and the diagnosed boundary cells with their kinds. */
    public record Data(double time, List<Fronts.Front> fronts, List<Fronts.Squall> squalls, List<StormTracker.Storm> storms,
                       int[] diagCells, byte[] diagKinds) {
        public static Data empty(double time) {
            return new Data(time, List.of(), List.of(), List.of(), new int[0], new byte[0]);
        }
    }

    private final StormTracker tracker = new StormTracker();
    private final ArrayDeque<double[]> times = new ArrayDeque<>();
    private final ArrayDeque<float[]> temps = new ArrayDeque<>();

    /** The chart for a state just stepped. */
    public Data make(CubeGrid g, WeatherSim.State s, WeatherSim.Statics st, WeatherSim.Params prm, double sinDec, double u) {
        float[] sea = st.sea();
        int n = g.cells;
        List<Fronts.Front> fronts = new ArrayList<>();
        for (Fronts.Front f : s.allFronts()) if (f.strength() > 0.05) fronts.add(f.copy());
        List<Fronts.Squall> squalls = new ArrayList<>();
        for (Fronts.Squall q : s.squalls) if (q.intensity > 0.02) squalls.add(q.copy());
        // storms
        float[] rain = new float[n];
        for (int k = 0; k < n; k++) rain[k] = (float) WeatherSim.intensity(s.precip[k]);
        List<StormTracker.Storm> storms = tracker.update(g, rain, s.thunder, s.t, s.wx, s.wy, s.wz, s.time);
        // temperatures about an hour back, for the boundaries' motion
        // temperatures as departures from the place's usual (latitude, season, height): air masses, not climate
        float[] anom = new float[n];
        for (int k = 0; k < n; k++) anom[k] = (float) (s.t[k] - WeatherSim.climate(g, st, prm, k, sinDec));
        times.addLast(new double[]{s.time});
        temps.addLast(anom);
        while (!times.isEmpty() && times.peekFirst()[0] < s.time - 1.3) { times.removeFirst(); temps.removeFirst(); }
        float[] prev = null;
        double prevTime = 0;
        var ti = times.iterator();
        var te = temps.iterator();
        while (ti.hasNext()) {
            double t0 = ti.next()[0];
            float[] tt = te.next();
            if (s.time - t0 >= 0.5 && (prev == null || Math.abs(s.time - t0 - 1) < Math.abs(s.time - prevTime - 1))) { prev = tt; prevTime = t0; }
        }
        int[] cells = new int[0];
        byte[] kinds = new byte[0];
        if (prev != null) {
            FrontDiagnosis.Result d = FrontDiagnosis.diagnose(g, anom, prev, s.time - prevTime, s.p, u, MIN_CONTRAST);
            int[] c = new int[n];
            byte[] kk = new byte[n];
            int cnt = 0;
            boolean[] keep = new boolean[n];
            for (int k = 0; k < n; k++) {
                if (d.kind()[k] == FrontDiagnosis.NONE) continue;
                // coasts: land and sea warm and cool differently every day; that contrast isn't a front
                boolean coast = false;
                for (int j = 0; j < 9 && !coast; j++) { int m = g.near[k * 9 + j]; coast = m >= 0 && (sea[m] > 0.5) != (sea[k] > 0.5); }
                if (coast) continue;
                if (nearAny(fronts, squalls, new V3(g.cx[k], g.cy[k], g.cz[k]))) continue;
                keep[k] = true;
            }
            // only boundaries at least MIN_CELLS long (joined cells, across cube edges too)
            int[] group = new int[n];
            java.util.Arrays.fill(group, -1);
            int[] stack = new int[n], members = new int[n];
            for (int k = 0; k < n; k++) {
                if (!keep[k] || group[k] >= 0) continue;
                int top = 0, size = 0;
                stack[top++] = k; group[k] = k;
                while (top > 0) {
                    int a = stack[--top];
                    members[size++] = a;
                    for (int j = 1; j < 9; j++) { int m = g.near[a * 9 + j]; if (m >= 0 && keep[m] && group[m] < 0) { group[m] = k; stack[top++] = m; } }
                }
                if (size < MIN_CELLS) continue;
                for (int i = 0; i < size; i++) { c[cnt] = members[i]; kk[cnt] = d.kind()[members[i]]; cnt++; }
            }
            cells = java.util.Arrays.copyOf(c, cnt);
            kinds = java.util.Arrays.copyOf(kk, cnt);
        }
        return new Data(s.time, fronts, squalls, storms, cells, kinds);
    }

    /** The chart at load or reset, before any step: the fronts only. */
    public static Data initial(WeatherSim.State s) {
        List<Fronts.Front> fronts = new ArrayList<>();
        for (Fronts.Front f : s.allFronts()) if (f.strength() > 0.05) fronts.add(f.copy());
        List<Fronts.Squall> squalls = new ArrayList<>();
        for (Fronts.Squall q : s.squalls) if (q.intensity > 0.02) squalls.add(q.copy());
        return new Data(s.time, fronts, squalls, List.of(), new int[0], new byte[0]);
    }

    /** Whether a point is within NO_DUPLICATE of a front or squall line on the chart. */
    public static boolean nearAny(List<Fronts.Front> fronts, List<Fronts.Squall> squalls, V3 x) {
        for (Fronts.Front f : fronts) {
            boolean close = false;
            for (int i = 0; i < f.count() && !close; i++) close = f.point(i).dot(x) > Math.cos(0.6);
            if (close && Math.abs(Fronts.distance(f, x)[0]) < NO_DUPLICATE) return true;
        }
        for (Fronts.Squall q : squalls) {
            Fronts.Front line = new Fronts.Front();
            line.pts = q.pts;
            if (Math.abs(Fronts.distance(line, x)[0]) < NO_DUPLICATE) return true;
        }
        return false;
    }
}
