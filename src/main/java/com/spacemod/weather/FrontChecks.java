package com.spacemod.weather;

import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.DoubleFunction;

/**
 * The checks behind /spacemod test weather fronts that run on copies of the simulation (never the
 * live state or its random numbers), so they can run in the background:
 * <ol>
 * <li>each kind forced through a point (cold, warm, stationary) for 3 weather hours: the air-mass
 *     contrast across it, which way it moved, where its rain fell, and what the chart diagnosis
 *     calls it;</li>
 * <li>5 weather days run freely: lows don't all get the same fronts, fronts form and go,
 *     stationary fronts and squall lines appear; every squall line formed in unstable air ahead of
 *     a cold front;</li>
 * <li>squall-line conditions on their own: moist unstable air yes, dry or stable air no, weaker
 *     at night, over the sea and on weak fronts;</li>
 * <li>circulation round highs and lows by hemisphere (Coriolis);</li>
 * <li>a front laid across a cube edge and through a cube corner changes the fields as smoothly
 *     there as anywhere else.</li>
 * </ol>
 */
public final class FrontChecks {
    private FrontChecks() {}

    public static final class Report {
        public final List<String> lines = new ArrayList<>();
        public final List<String> problems = new ArrayList<>();
        void line(String s) { lines.add(s); }
    }

    /**
     * Runs everything. sunAt gives the Sun's body-fixed unit direction a number of weather hours
     * after the state's time; centre is where the forced fronts go (the player).
     */
    public static Report run(CubeGrid g, WeatherSim.Statics st, WeatherSim.State live, WeatherSim.Params prm, DoubleFunction<double[]> sunAt, V3 centre) {
        Report r = new Report();
        forced(g, st, live, prm, sunAt, centre, r);
        freeRun(g, st, live, prm, sunAt, r);
        squallRules(r);
        edges(g, prm, r);
        return r;
    }

    // ------------------------------------------------------------------ 1. forced fronts

    static void forced(CubeGrid g, WeatherSim.Statics st, WeatherSim.State live, WeatherSim.Params prm, DoubleFunction<double[]> sunAt, V3 centre, Report r) {
        double u = WeatherSim.steering(prm);
        double lat = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, centre.y()))));
        // fronts belong to the middle latitudes (the trades in the tropics and the polar cap would
        // carry them the wrong way): outside 25-60 deg, the same longitude at the nearest of those
        double use = Math.copySign(Math.max(25, Math.min(60, Math.abs(lat))), lat == 0 ? 1 : lat);
        if (use != lat) centre = atLatitude(centre, use);
        double[] coldSide = coldSides(use);
        r.line(use == lat ? String.format("  1. forced fronts through you (lat %.0f), 3 weather hours each, nothing else on the planet:", lat)
                : String.format("  1. forced fronts at your longitude, lat %.0f (you are at %.0f, outside the front belt 25-60), 3 weather hours each, nothing else on the planet:", use, lat));
        int n = g.cells;
        // the same 3 hours with no front: the planet's own temperature differences (land and sea,
        // day and night) are taken off, so what's measured is what the front did
        WeatherSim.State none = live.copy();
        none.systems.clear(); none.freeFronts.clear(); none.squalls.clear(); none.forced.clear();
        for (int i = 0; i < 30; i++) WeatherSim.step(g, st, none, sunAt.apply((i + 1) * 0.1), 0.1, prm);
        double[] tNone = toD(none.t);
        for (int kind = 0; kind < 3; kind++) {
            WeatherSim.State x = live.copy();
            x.systems.clear(); x.freeFronts.clear(); x.squalls.clear(); x.forced.clear();
            Fronts.Front f = Fronts.free(kind, centre, coldSide[kind], 0.5, 10, 48, 999_000 + kind, u);
            x.freeFronts.add(f);
            V3 startMid = f.point(f.count() / 2);
            float[] tPrev = null;
            for (int i = 0; i < 30; i++) {
                if (i == 20) tPrev = x.t.clone();
                WeatherSim.step(g, st, x, sunAt.apply((i + 1) * 0.1), 0.1, prm);
            }
            Fronts.Front now = x.freeFronts.isEmpty() ? f : x.freeFronts.get(0);
            V3 mid = now.point(now.count() / 2);
            // contrast: the cold and warm sides two widths out, along the inner points
            double[] tt = toD(x.t);
            double tc = 0, tw = 0, own = 0; int m = 0;
            for (int i = 1; i < now.count() - 1; i++) {
                V3 p = now.point(i);
                double[] d = Fronts.distance(now, p);
                V3 nn = new V3(d[2], d[3], d[4]);
                double a = 2 * Fronts.WIDTH;
                V3 pc = p.scale(Math.cos(a)).add(nn.scale(Math.sin(a))).normalize(), pw = p.scale(Math.cos(a)).add(nn.scale(-Math.sin(a))).normalize();
                double c = g.sample(tt, pc), w = g.sample(tt, pw);
                tc += c; tw += w;
                own += (w - g.sample(tNone, pw)) - (c - g.sample(tNone, pc));
                m++;
            }
            double contrast = own / m;
            // motion: where the starting middle now lies (+ = on the cold side: the front moved toward its warm side)
            double moved = Fronts.distance(now, startMid)[0] / Fronts.WIDTH;
            // rain: weighted mean signed distance (+ = cold side), within 4 widths, away from the ends
            double rs = 0, rw = 0;
            for (int k = 0; k < n; k++) {
                V3 p = new V3(g.cx[k], g.cy[k], g.cz[k]);
                if (p.dot(mid) < Math.cos(0.45)) continue;
                double[] dk = Fronts.distance(now, p);
                if (Math.abs(dk[0]) > 4 * Fronts.WIDTH || dk[1] < 0.15 || dk[1] > 0.85) continue;
                double rain = WeatherSim.intensity(x.precip[k]);
                rs += rain * dk[0] / Fronts.WIDTH; rw += rain;
            }
            double rainAt = rw > 0 ? rs / rw : Double.NaN;
            // the chart's diagnosis near the line
            FrontDiagnosis.Result dg = FrontDiagnosis.diagnose(g, x.t, tPrev, 1.0, x.p, u, 3);
            int[] cnt = new int[5];
            for (int k = 0; k < n; k++) {
                if (dg.kind()[k] == 0) continue;
                V3 p = new V3(g.cx[k], g.cy[k], g.cz[k]);
                if (p.dot(mid) < Math.cos(0.4)) continue;
                double[] dk = Fronts.distance(now, p);
                if (Math.abs(dk[0]) < 1.5 * g.h && dk[1] > 0.1 && dk[1] < 0.9) cnt[dg.kind()[k]]++;
            }
            int covered = 0, inner = now.count() - 2;
            for (int i = 1; i < now.count() - 1; i++) {
                V3 p = now.point(i);
                for (int k = 0; k < n; k++) if (dg.kind()[k] != 0 && g.cx[k] * p.x() + g.cy[k] * p.y() + g.cz[k] * p.z() > Math.cos(1.6 * g.h)) { covered++; break; }
            }
            int want = kind + 1, top = 1;
            for (int i = 2; i <= 4; i++) if (cnt[i] > cnt[top]) top = i;
            String name = Fronts.NAMES[kind];
            r.line(String.format("     %s: cold side %.1f C, warm side %.1f C (the front's own contrast %.1f); moved %+.1f widths (+ = toward its warm side); rain centred %s; chart: %s (cold %d, warm %d, stationary %d, occluded %d), boundary along %d/%d of it",
                    name, tc / m, tw / m, contrast, moved, Double.isNaN(rainAt) ? "nowhere (no rain)" : String.format("%+.2f widths (+ = cold side)", rainAt),
                    cnt[top] == 0 ? "nothing" : FrontDiagnosis.NAMES[top], cnt[1], cnt[2], cnt[3], cnt[4], covered, inner));
            if (contrast < (kind == Fronts.WARM ? 2.5 : 3)) r.problems.add(name + " front: too little air-mass contrast across it (" + String.format("%.1f", contrast) + " C)");
            if (kind == Fronts.COLD && moved < 0.5) r.problems.add("cold front didn't advance into the warm air");
            if (kind == Fronts.WARM && moved > -0.5) r.problems.add("warm front didn't advance into the cold air");
            if (kind == Fronts.STATIONARY && Math.abs(moved) > 1.5) r.problems.add("stationary front moved across itself (" + String.format("%+.1f", moved) + " widths)");
            if (kind == Fronts.COLD && (Double.isNaN(rainAt) || Math.abs(rainAt) > 1.0)) r.problems.add("cold front's rain isn't at the front");
            if (kind == Fronts.WARM && (Double.isNaN(rainAt) || rainAt < 0.3)) r.problems.add("warm front's rain isn't ahead of it, in the cold air");
            int seen = cnt[1] + cnt[2] + cnt[3] + cnt[4];
            if (seen == 0 || cnt[want] < 0.4 * seen) r.problems.add(name + " front: the chart diagnoses it mostly as " + (cnt[top] == 0 ? "nothing" : FrontDiagnosis.NAMES[top]));
            if (covered < inner * 0.7) r.problems.add(name + " front: the chart finds a boundary along only " + covered + "/" + inner + " of it");
        }
    }

    /** The point at a latitude (deg) on the same meridian as p. */
    public static V3 atLatitude(V3 p, double latDeg) {
        double lon = Math.atan2(p.z(), p.x()), la = Math.toRadians(latDeg);
        return new V3(Math.cos(la) * Math.cos(lon), Math.sin(la), Math.cos(la) * Math.sin(lon));
    }

    /**
     * Which way the cold side faces for a forced front at a latitude, by kind: cold fronts have the
     * cold air to the west (they move east), warm fronts to the east, stationary fronts poleward.
     */
    public static double[] coldSides(double latDeg) {
        return new double[]{270, 90, latDeg >= 0 ? 0 : 180};
    }

    // ------------------------------------------------------------------ 2. free run

    static void freeRun(CubeGrid g, WeatherSim.Statics st, WeatherSim.State live, WeatherSim.Params prm, DoubleFunction<double[]> sunAt, Report r) {
        double u = WeatherSim.steering(prm);
        WeatherSim.State x = live.copy();
        x.forced.clear();
        int n = g.cells;
        Map<Integer, String> fate = new HashMap<>();
        Map<Integer, Integer> lastFronts = new HashMap<>();
        Set<Integer> stationary = new HashSet<>(), squalls = new HashSet<>();
        for (Fronts.Front f : x.freeFronts) if (f.kind == Fronts.STATIONARY) stationary.add(-f.id); // already there: not counted as formed
        for (Fronts.Squall q : x.squalls) squalls.add(-q.id);
        int dissolved = 0, badSquall = 0, agree = 0, total = 0;
        int[][] conf = new int[4][5];
        float[] tPrev = null;
        List<String> squallNotes = new ArrayList<>();
        for (int i = 0; i < 1200; i++) {
            double hr = (i + 1) * 0.1;
            if (i % 120 == 109) tPrev = x.t.clone();
            Set<Integer> had = new HashSet<>();
            for (Fronts.Squall q : x.squalls) had.add(q.id);
            float[] tB = x.t, qB = x.q; // arrays are replaced or updated in place: copy what's needed
            tB = tB.clone(); qB = qB.clone();
            List<Fronts.Front> coldBefore = new ArrayList<>();
            for (Fronts.Front f : x.allFronts()) if (f.kind == Fronts.COLD) coldBefore.add(f);
            double[] sun = sunAt.apply(hr);
            WeatherSim.step(g, st, x, sun, 0.1, prm);
            for (WeatherSim.System3 s : x.systems) {
                if (s.amp >= 0) continue;
                String f = fate.getOrDefault(s.id, "");
                if ((s.fronts & 1) != 0 && !f.contains("C")) f += "C";
                if ((s.fronts & 2) != 0 && !f.contains("W")) f += "W";
                if (s.occlusion > 0.01 && !f.contains("O")) f += "O";
                fate.put(s.id, f);
                int was = lastFronts.getOrDefault(s.id, 0);
                if (was != 0 && s.fronts == 0) dissolved++;
                lastFronts.put(s.id, s.fronts);
            }
            for (Fronts.Front f : x.freeFronts) if (f.kind == Fronts.STATIONARY && !stationary.contains(-f.id)) stationary.add(f.id);
            for (Fronts.Squall q : x.squalls) {
                if (had.contains(q.id) || squalls.contains(-q.id) || squalls.contains(q.id)) continue;
                squalls.add(q.id);
                // formed this step: in unstable air ahead of a cold front?
                V3 p = new V3(q.pts[3 * (q.pts.length / 6)], q.pts[3 * (q.pts.length / 6) + 1], q.pts[3 * (q.pts.length / 6) + 2]);
                int k = g.cellOf(p);
                double cosZ = Math.max(0, g.cx[k] * sun[0] + g.cy[k] * sun[1] + g.cz[k] * sun[2]);
                double inst = Fronts.instability(tB[k], WeatherSim.dewpoint(qB[k]), cosZ, st.sea()[k] > 0.5);
                double bestAhead = Double.NaN;
                for (Fronts.Front f : coldBefore) {
                    double[] d = Fronts.distance(f, p);
                    if (d[0] < 0 && (Double.isNaN(bestAhead) || -d[0] < bestAhead)) bestAhead = -d[0];
                }
                boolean ahead = !Double.isNaN(bestAhead) && bestAhead < 4 * Fronts.WIDTH;
                squallNotes.add(String.format("instability %.2f, %s", inst, ahead ? String.format("%.1f widths ahead of a cold front", bestAhead / Fronts.WIDTH) : "NOT ahead of a cold front"));
                if (inst < 0.4 || !ahead) badSquall++;
            }
            if (i % 120 == 119 && tPrev != null) {
                FrontDiagnosis.Result dg = FrontDiagnosis.diagnose(g, x.t, tPrev, 1.0, x.p, u, 3);
                for (Fronts.Front f : x.allFronts()) {
                    if (f.strength() < 3) continue;
                    for (int j = 1; j < f.count() - 1; j++) {
                        V3 p = f.point(j);
                        int best = -1; double bd = -2;
                        for (int k = 0; k < n; k++) {
                            if (dg.kind()[k] == 0) continue;
                            double dd = g.cx[k] * p.x() + g.cy[k] * p.y() + g.cz[k] * p.z();
                            if (dd > bd) { bd = dd; best = k; }
                        }
                        int got = best >= 0 && bd > Math.cos(1.6 * g.h) ? dg.kind()[best] : 0;
                        conf[f.kind][got]++;
                        total++;
                        if (got == f.kind + 1) agree++;
                    }
                }
            }
        }
        Map<String, Integer> hist = new TreeMap<>();
        for (String v : fate.values()) hist.merge(v.isEmpty() ? "none" : v, 1, Integer::sum);
        int formedSt = 0; for (int id : stationary) if (id > 0) formedSt++;
        int formedSq = 0; for (int id : squalls) if (id > 0) formedSq++;
        r.line(String.format("  2. 5 weather days run freely (a copy): lows by the fronts they got (C cold, W warm, O occluded) %s; lows whose fronts dissipated before they filled %d; stationary fronts formed %d; squall lines formed %d",
                hist, dissolved, formedSt, formedSq));
        for (String s : squallNotes) r.line("       squall line formed: " + s);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            int sum = 0; for (int v : conf[i]) sum += v;
            if (sum == 0) continue;
            sb.append(String.format("%s%s %d%%", sb.length() > 0 ? ", " : "", Fronts.NAMES[i], Math.round(100.0 * conf[i][i + 1] / sum)));
        }
        r.line(String.format("     the chart's diagnosis agreed with the fronts every 12 h at %d/%d points (%.0f%%; by kind: %s)", agree, total, 100.0 * agree / Math.max(1, total), sb));
        int lows = fate.size();
        if (lows >= 3 && hist.size() < 2) r.problems.add("every low got the same fronts (" + hist.keySet() + ")");
        if (lows >= 3 && !hist.keySet().stream().anyMatch(k -> k.contains("C"))) r.problems.add("no low got any fronts in 5 days");
        if (badSquall > 0) r.problems.add(badSquall + " squall line(s) formed in stable air or away from a cold front");
        if (total >= 20 && agree < 0.35 * total) r.problems.add("the chart's diagnosis agreed with the fronts at only " + Math.round(100.0 * agree / total) + "% of points");
        coriolis(g, x, u, r);
    }

    /** 4. circulation round each system strong enough to show it. */
    static void coriolis(CubeGrid g, WeatherSim.State x, double u, Report r) {
        double[] wx = toD(x.wx), wy = toD(x.wy), wz = toD(x.wz);
        int right = 0, wrong = 0;
        StringBuilder sb = new StringBuilder();
        for (WeatherSim.System3 s : x.systems) {
            double lat = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, s.y))));
            if (s.strength() < 0.5 || Math.abs(lat) < 15) continue;
            V3 c = new V3(s.x, s.y, s.z).normalize();
            double circ = 0;
            for (int b = 0; b < 360; b += 30) {
                V3 p = Fronts.move(c, b, 0.6 * s.radius);
                double[] w = g.sampleVector(wx, wy, wz, p);
                V3 out = p.add(c.scale(-1));
                out = out.add(p.scale(-out.dot(p))).normalize();
                V3 tan = p.cross(out); // counter-clockwise seen from outside
                circ += w[0] * tan.x() + w[1] * tan.y() + w[2] * tan.z();
            }
            boolean ccw = circ > 0;
            boolean wantCcw = (s.amp < 0) == (lat > 0);
            if (ccw == wantCcw) right++; else wrong++;
            sb.append(String.format("%s%s %s lat %.0f %s", sb.length() > 0 ? "; " : "", s.amp < 0 ? "low" : "high", lat > 0 ? "N" : "S", Math.abs(lat), ccw ? "anticlockwise" : "clockwise"));
        }
        r.line(String.format("  3. circulation (lows anticlockwise in the north, clockwise in the south; highs the other way): %d right, %d wrong%s", right, wrong, sb.length() > 0 ? " (" + sb + ")" : ""));
        if (wrong > 0) r.problems.add(wrong + " high(s) or low(s) turning the wrong way for their hemisphere");
    }

    // ------------------------------------------------------------------ 3. squall-line rules

    static void squallRules(Report r) {
        double moist = Fronts.squallChance(Fronts.instability(28, 22, 0.8, false), 10);
        double dry = Fronts.squallChance(Fronts.instability(28, 6, 0.8, false), 10);
        double cool = Fronts.squallChance(Fronts.instability(14, 12, 0.8, false), 10);
        double night = Fronts.squallChance(Fronts.instability(28, 22, 0, false), 10);
        double sea = Fronts.squallChance(Fronts.instability(28, 22, 0.8, true), 10);
        double weak = Fronts.squallChance(Fronts.instability(28, 22, 0.8, false), 3);
        r.line(String.format("  4. squall lines per weather hour ahead of a strong cold front: warm moist afternoon %.2f; dry %.2f; cool and stable %.2f; at night %.2f; over the sea %.2f; on a weak front %.2f",
                moist, dry, cool, night, sea, weak));
        if (moist < 0.2) r.problems.add("squall lines too unlikely in warm moist unstable air");
        if (dry > 0 || cool > 0) r.problems.add("squall lines possible in dry or stable air");
        // every squall line goes: run one in steady air until it is removed (WeatherSim's rule)
        double[] airs = {1.0, 0.6, 0.3, 0.0};
        StringBuilder lives = new StringBuilder();
        for (double inst : airs) {
            Fronts.Squall q = new Fronts.Squall();
            q.pts = new double[]{1, 0, 0, 0.995, 0.0998, 0};
            q.mx = 0; q.my = 0; q.mz = 1; q.speed = 0.01; q.life = 8;
            double peak = 0, gone = -1;
            for (int i = 1; i <= 400; i++) {
                Fronts.advance(q, inst, 0.1);
                peak = Math.max(peak, q.intensity);
                if (q.age > 1 && q.intensity < 0.03) { gone = q.age; break; }
            }
            lives.append(String.format("%s instability %.1f: peak %.2f, gone after %s", lives.length() == 0 ? "" : ";", inst, peak, gone < 0 ? "NEVER" : String.format("%.1f h", gone)));
            if (gone < 0 || gone > q.life + 3) r.problems.add(String.format("a squall line (life 8 h) over air of instability %.1f lasted %s", inst, gone < 0 ? "40 h and more" : String.format("%.1f h", gone)));
            if (inst >= 0.6 && peak < 0.6) r.problems.add(String.format("a squall line in unstable air (%.1f) only reached %.2f", inst, peak));
        }
        r.line("     squall lines with a life of 8 h, in steady air of" + lives);
        if (night >= moist || sea >= moist || weak >= moist) r.problems.add("squall lines not less likely at night, over the sea or on weak fronts");
    }

    // ------------------------------------------------------------------ 5. cube edges

    static void edges(CubeGrid g, WeatherSim.Params prm, Report r) {
        double u = WeatherSim.steering(prm);
        V3[] at = {new V3(1, 0.3, 1).normalize(), new V3(1, 1, 1).normalize()};
        String[] name = {"across a cube edge", "through a cube corner"};
        StringBuilder sb = new StringBuilder();
        for (int j = 0; j < 2; j++) {
            for (int kind = 0; kind < 2; kind++) {
                Fronts.Front f = Fronts.free(kind, at[j], 300, 0.6, 10, 48, 1, u);
                Fronts.Effects e = new Fronts.Effects(g.cells);
                Fronts.addFront(g, f, e, u);
                double across = 0, within = 0;
                for (int k = 0; k < g.cells; k++) {
                    if (g.cx[k] * at[j].x() + g.cy[k] * at[j].y() + g.cz[k] * at[j].z() < Math.cos(0.35)) continue;
                    for (int s = 0; s < 4; s++) {
                        int m = g.nb[k * 4 + s];
                        double jump = Math.abs(e.dT[k] - e.dT[m]) + Math.abs(e.lift[k] - e.lift[m]) * 10;
                        if (g.face(k) != g.face(m)) across = Math.max(across, jump); else within = Math.max(within, jump);
                    }
                }
                double ratio = across / Math.max(1e-9, within);
                sb.append(String.format("%s%s %s %.2f", sb.length() > 0 ? "; " : "", Fronts.NAMES[kind], name[j], ratio));
                if (ratio > 1.6) r.problems.add(Fronts.NAMES[kind] + " front " + name[j] + ": the fields jump " + String.format("%.1f", ratio) + "x more between faces than within them");
            }
        }
        r.line("  5. continuity: biggest step between neighbouring cells across faces / within faces, near a front (1 = as smooth as anywhere): " + sb);
    }

    public static double[] toD(float[] a) {
        double[] d = new double[a.length];
        for (int i = 0; i < a.length; i++) d[i] = a[i];
        return d;
    }
}
