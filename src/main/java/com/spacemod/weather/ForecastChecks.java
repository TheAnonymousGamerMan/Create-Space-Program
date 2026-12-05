package com.spacemod.weather;

import com.spacemod.planet.CubeGrid;

import java.util.List;
import java.util.function.DoubleFunction;

/**
 * The checks behind /spacemod test weather forecast that run on copies (in the background):
 * <ol>
 * <li>making a forecast leaves the live state and its random numbers exactly as they were, uses
 *     a different random stream, and is repeatable (the same state and issue give the same
 *     forecast);</li>
 * <li>labels: the frames are at the lead times, valid at issue time plus lead;</li>
 * <li>skill against what really happens (the live run continued on another copy with the live
 *     random numbers): at +1 h rain correlates at least 0.7 and temperatures are within 1.5 C on
 *     average; up to +6 h the forecast beats persistence (assuming nothing changes) for rain;
 *     skill falls off with lead time rather than staying perfect.</li>
 * </ol>
 */
public final class ForecastChecks {
    private ForecastChecks() {}

    public static void run(CubeGrid g, WeatherSim.Statics st, WeatherSim.State live, WeatherSim.Params prm, DoubleFunction<double[]> sunAt,
                           List<String> lines, List<String> problems) {
        // 1. the live state untouched, a different stream, repeatable
        long hash0 = live.hash(), seed0 = live.seed;
        double time0 = live.time;
        int sys0 = live.systems.size();
        Forecaster.Forecast a = Forecaster.make(g, st, live, prm, sunAt);
        boolean untouched = live.hash() == hash0 && live.seed == seed0 && live.time == time0 && live.systems.size() == sys0;
        Forecaster.Forecast b = Forecaster.make(g, st, live, prm, sunAt);
        boolean same = a.frames().size() == b.frames().size();
        for (int i = 0; same && i < a.frames().size(); i++) same = a.frames().get(i).state().hash() == b.frames().get(i).state().hash();
        lines.add(String.format("  1. a forecast made in %.0f ms (%d frames to +%.0f h): live state and random numbers untouched: %s; its own random stream: %s; the same forecast again: %s",
                a.makeMs(), a.frames().size(), Forecaster.LEADS[Forecaster.LEADS.length - 1], untouched ? "yes" : "NO", a.seed() != seed0 ? "yes" : "NO", same ? "yes" : "NO"));
        if (!untouched) problems.add("making a forecast changed the live weather or its random numbers");
        if (a.seed() == seed0) problems.add("the forecast uses the live random numbers");
        if (!same) problems.add("the same forecast came out differently twice");
        // 2. labels
        boolean labels = a.frames().size() == Forecaster.LEADS.length;
        for (int i = 0; labels && i < a.frames().size(); i++) {
            Forecaster.Frame f = a.frames().get(i);
            labels = Math.abs(f.lead() - Forecaster.LEADS[i]) < 1e-9 && Math.abs(f.time() - (a.issueTime() + f.lead())) < 1e-9
                    && Math.abs(f.state().time - f.time()) < 0.051;
        }
        lines.add(String.format("  2. issued at weather hour %.1f; frames at +%s h, each valid at issue + lead (state clock agrees): %s",
                a.issueTime(), leads(), labels ? "yes" : "NO"));
        if (!labels) problems.add("forecast frames aren't at their lead times");
        // 3. skill: the truth is the live run continued with its own random numbers
        WeatherSim.State truth = live.copy();
        int li = 0;
        StringBuilder sb = new StringBuilder();
        double r1 = 0, t1 = 0, prevCorr = 2;
        boolean beats = true, falls = false;
        for (int i = 1; i <= 240 && li < Forecaster.LEADS.length; i++) {
            WeatherSim.step(g, st, truth, sunAt.apply(i * 0.1), 0.1, prm);
            if (Math.abs(i * 0.1 - Forecaster.LEADS[li]) > 0.05) continue;
            Forecaster.Score fs = Forecaster.score(g, a.frames().get(li).state(), truth);
            Forecaster.Score ps = Forecaster.score(g, live, truth);
            double lead = Forecaster.LEADS[li];
            sb.append(String.format("%s+%.0fh rain %.2f (persistence %.2f), temp %.1f C, pressure %.1f hPa", sb.length() > 0 ? "; " : "", lead, fs.rainCorr(), ps.rainCorr(), fs.tempErr(), fs.presErr()));
            if (lead == 1) { r1 = fs.rainCorr(); t1 = fs.tempErr(); }
            if (lead <= 6 && fs.rainCorr() <= ps.rainCorr()) beats = false;
            if (fs.rainCorr() < prevCorr - 0.02 || fs.rainCorr() < 0.98) falls = true;
            prevCorr = Math.min(prevCorr, fs.rainCorr());
            li++;
        }
        lines.add("  3. against what really happens (rain: correlation; temp and pressure: mean error): " + sb);
        if (r1 < 0.7) problems.add(String.format("the +1 h rain forecast correlates only %.2f", r1));
        if (t1 > 1.5) problems.add(String.format("the +1 h temperatures are off by %.1f C on average", t1));
        if (!beats) problems.add("up to +6 h the rain forecast doesn't beat assuming nothing changes");
        if (!falls) problems.add("the forecast is perfect at every lead (it knows the future's random numbers)");
    }

    static String leads() {
        StringBuilder sb = new StringBuilder();
        for (double l : Forecaster.LEADS) sb.append(sb.length() > 0 ? ", +" : "").append(String.format("%.0f", l));
        return sb.toString();
    }
}
