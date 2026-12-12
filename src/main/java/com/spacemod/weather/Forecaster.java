package com.spacemod.weather;

import com.spacemod.planet.CubeGrid;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleFunction;

/**
 * Forecasts (W4): the weather run ahead on a separate copy of the simulation, never the live state
 * or its random numbers. The copy gets its own random stream (from the live seed and the issue
 * time), so what the simulation can't know in advance (new lows, fronts forming, squall lines)
 * comes out differently from what will really happen, and forecasts lose skill with lead time the
 * way real ones do. Everything is labelled in weather hours: issued at a weather hour, frames at
 * lead times after it (1 weather hour = 50 real seconds).
 */
public final class Forecaster {
    private Forecaster() {}

    /** Lead times of the frames kept (weather hours after issue). */
    public static final double[] LEADS = {1, 2, 3, 6, 9, 12, 18, 24};
    static final double DT = 0.1;

    /** One forecast frame: lead time, valid weather hour, and the forecast state then. */
    public record Frame(double lead, double time, WeatherSim.State state) {}

    /** A forecast: issued at weather hour issueTime, its frames in lead order, and how long it took to make (ms). */
    public record Forecast(double issueTime, long seed, List<Frame> frames, double makeMs) {
        public Frame at(double lead) {
            for (Frame f : frames) if (Math.abs(f.lead() - lead) < 1e-6) return f;
            return null;
        }
    }

    /** The random stream of a forecast issued from a state: different from the live one, the same for the same state and issue. */
    public static long seed(WeatherSim.State live) {
        long h = live.seed * 0x9E3779B97F4A7C15L + Double.doubleToLongBits(live.time) * 0xBF58476D1CE4E5B9L + 0x5F0EC4L;
        h ^= h >>> 31;
        return h == live.seed ? h + 1 : h;
    }

    /**
     * Runs a copy of the state (not changed) ahead to the last lead time. sunAt gives the Sun's
     * body-fixed unit direction a number of weather hours after the state's time.
     */
    public static Forecast make(CubeGrid g, WeatherSim.Statics st, WeatherSim.State live, WeatherSim.Params prm, DoubleFunction<double[]> sunAt) {
        long t0 = System.nanoTime();
        WeatherSim.State f = live.copy();
        f.seed = seed(live);
        long seed = f.seed;
        perturb(g, f, new java.util.SplittableRandom(seed ^ 0x0B5E77EDL));
        List<Frame> frames = new ArrayList<>();
        WeatherSim.Terrain terrain = WeatherSim.terrain(g, st);
        int li = 0;
        int steps = (int) Math.round(LEADS[LEADS.length - 1] / DT);
        for (int i = 1; i <= steps; i++) {
            WeatherSim.step(g, st, f, sunAt.apply(i * DT), DT, prm, terrain);
            double lead = i * DT;
            if (li < LEADS.length && Math.abs(lead - LEADS[li]) < DT / 2) {
                frames.add(new Frame(LEADS[li], live.time + LEADS[li], f.copy()));
                li++;
            }
        }
        return new Forecast(live.time, seed, frames, (System.nanoTime() - t0) / 1e6);
    }

    /**
     * What the forecast can't know exactly about now, like real observations: each high and low a
     * little off in place (up to 0.03 rad) and depth (up to 15%), the fronts' angles a few degrees off,
     * and broad patches of slightly warmer or cooler, moister or drier air.
     */
    static void perturb(CubeGrid g, WeatherSim.State f, java.util.SplittableRandom r) {
        for (WeatherSim.System3 x : f.systems) {
            var c = Fronts.move(new com.spacemod.planet.CubeSphere.V3(x.x, x.y, x.z).normalize(), r.nextDouble() * 360, 0.03 * r.nextDouble());
            x.x = c.x(); x.y = c.y(); x.z = c.z();
            x.amp *= 1 + 0.15 * (2 * r.nextDouble() - 1);
            x.coldBearing += 5 * (2 * r.nextDouble() - 1);
            x.warmBearing += 5 * (2 * r.nextDouble() - 1);
        }
        int n = g.cells;
        for (int b = 0; b < 24; b++) {
            double z = 2 * r.nextDouble() - 1, lon = 2 * Math.PI * r.nextDouble(), rr = Math.sqrt(1 - z * z);
            double cx = rr * Math.cos(lon), cy = z, cz = rr * Math.sin(lon);
            double dt = 0.8 * (2 * r.nextDouble() - 1), dq = 0.08 * (2 * r.nextDouble() - 1);
            for (int k = 0; k < n; k++) {
                double d = g.cx[k] * cx + g.cy[k] * cy + g.cz[k] * cz;
                if (d < Math.cos(0.45)) continue;
                double w = Math.exp(-(1 - d) / (1 - Math.cos(0.25)));
                f.t[k] += (float) (dt * w);
                f.q[k] *= (float) (1 + dq * w);
            }
        }
    }

    // ------------------------------------------------------------------ comparing with what happened

    /** How a forecast field compares with the truth: rain correlation (area-weighted), temperature and pressure mean absolute errors, rain hit rate. */
    public record Score(double rainCorr, double tempErr, double presErr, double rainHits) {}

    public static Score score(CubeGrid g, WeatherSim.State fc, WeatherSim.State truth) {
        int n = g.cells;
        double sw = 0, sf = 0, st = 0;
        for (int k = 0; k < n; k++) { double w = g.area[k]; sw += w; sf += w * WeatherSim.intensity(fc.precip[k]); st += w * WeatherSim.intensity(truth.precip[k]); }
        double mf = sf / sw, mt = st / sw, cov = 0, vf = 0, vt = 0, te = 0, pe = 0;
        int wet = 0, hit = 0;
        for (int k = 0; k < n; k++) {
            double w = g.area[k];
            double a = WeatherSim.intensity(fc.precip[k]) - mf, b = WeatherSim.intensity(truth.precip[k]) - mt;
            cov += w * a * b; vf += w * a * a; vt += w * b * b;
            te += w * Math.abs(fc.t[k] - truth.t[k]);
            pe += w * Math.abs(fc.p[k] - truth.p[k]);
            if (WeatherSim.intensity(truth.precip[k]) > 0.2) { wet++; if (WeatherSim.intensity(fc.precip[k]) > 0.1) hit++; }
        }
        double corr = vf > 0 && vt > 0 ? cov / Math.sqrt(vf * vt) : 0;
        return new Score(corr, te / sw, pe / sw, wet == 0 ? 1 : hit / (double) wet);
    }
}
