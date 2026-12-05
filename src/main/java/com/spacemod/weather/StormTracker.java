package com.spacemod.weather;

import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;

import java.util.ArrayList;
import java.util.List;

/**
 * Storm tracking for the radar (W3): finds the heavy-rain and thunder areas in each step's
 * weather, keeps each one's identity from step to step, and estimates its motion from its track
 * (blended with the wind where the track is short). Arrival at a place is an extrapolation of that
 * motion, an estimate and not a forecast: {@link #arrival}.
 *
 * <p>A cell counts when its rain intensity is at least {@link #RAIN} or its thunder at least
 * {@link #THUNDER}; joined cells (across cube edges too) make one area, kept if its peak rain
 * reaches {@link #PEAK_RAIN} or its peak thunder {@link #PEAK_THUNDER}. Runs on the weather's
 * background thread, one step after another (not thread-safe).
 */
public final class StormTracker {
    public static final double RAIN = 0.4, THUNDER = 0.3, PEAK_RAIN = 0.6, PEAK_THUNDER = 0.4;
    /** Track history kept (weather hours), and how long a track must be to be trusted fully. */
    static final double HISTORY = 1.0, TRUST = 1.0;

    /** One storm as sent to players: centre (unit), radius (rad), peaks, snow, motion (rad/h, tangent), age (h). */
    public record Storm(int id, double x, double y, double z, double radius, float rain, float thunder, boolean snow,
                        double vx, double vy, double vz, double age, int cells) {
        public V3 centre() { return new V3(x, y, z); }
        public double speed() { return Math.sqrt(vx * vx + vy * vy + vz * vz); }
        /** "thunderstorm", "heavy snow" or "heavy rain". */
        public String kind() { return thunder >= PEAK_THUNDER ? "thunderstorm" : snow ? "heavy snow" : "heavy rain"; }
    }

    private static final class Track {
        int id;
        double born;
        final List<double[]> hist = new ArrayList<>(); // {time, x, y, z}
        Storm last;
        boolean seen;
    }

    private final List<Track> tracks = new ArrayList<>();
    private int nextId = 1;

    /**
     * One step: the fields after it (rain intensity 0..1, thunder 0..1, air temperature for snow,
     * wind in rad/h), at weather hour time. Returns the storms now.
     */
    public List<Storm> update(CubeGrid g, float[] rain, float[] thunder, float[] temp, float[] wx, float[] wy, float[] wz, double time) {
        int n = g.cells;
        int[] comp = new int[n];
        java.util.Arrays.fill(comp, -1);
        List<int[]> areas = new ArrayList<>();
        int[] stack = new int[n];
        for (int k = 0; k < n; k++) {
            if (comp[k] >= 0 || !counts(rain[k], thunder[k])) continue;
            int top = 0, size = 0;
            int[] members = new int[16];
            stack[top++] = k;
            comp[k] = areas.size();
            while (top > 0) {
                int c = stack[--top];
                if (size == members.length) members = java.util.Arrays.copyOf(members, size * 2);
                members[size++] = c;
                for (int s = 0; s < 4; s++) {
                    int m = g.nb[c * 4 + s];
                    if (m >= 0 && comp[m] < 0 && counts(rain[m], thunder[m])) { comp[m] = areas.size(); stack[top++] = m; }
                }
            }
            areas.add(java.util.Arrays.copyOf(members, size));
        }
        // each area: weighted centre, extent, peaks
        List<Area> found = new ArrayList<>();
        for (int[] a : areas) {
            double sx = 0, sy = 0, sz = 0, sw = 0, area = 0, snowW = 0;
            float pr = 0, pt = 0;
            for (int k : a) {
                double w = rain[k] + thunder[k] + 0.05;
                sx += g.cx[k] * w; sy += g.cy[k] * w; sz += g.cz[k] * w; sw += w;
                area += g.area[k];
                if (temp[k] < 0.5) snowW += w;
                pr = Math.max(pr, rain[k]); pt = Math.max(pt, thunder[k]);
            }
            if (pr < PEAK_RAIN && pt < PEAK_THUNDER) continue;
            V3 c = new V3(sx, sy, sz).normalize();
            // extent: the farthest member cell's centre, plus half a cell; at least the equal-area radius
            double far = 0;
            for (int k : a) far = Math.max(far, Math.acos(Math.max(-1, Math.min(1, g.cx[k] * c.x() + g.cy[k] * c.y() + g.cz[k] * c.z()))));
            double radius = Math.max(Math.sqrt(area / Math.PI), far + 0.5 * g.h);
            found.add(new Area(c, radius, pr, pt, snowW > 0.5 * sw, a.length));
        }
        double[][] wind = {toD(wx), toD(wy), toD(wz)};
        // match to the tracks: nearest first, each track once
        for (Track t : tracks) t.seen = false;
        List<Storm> out = new ArrayList<>();
        boolean[] used = new boolean[found.size()];
        record Pair(int area, Track track, double d) {}
        List<Pair> pairs = new ArrayList<>();
        for (int i = 0; i < found.size(); i++) {
            Area a = found.get(i);
            for (Track t : tracks) {
                Storm l = t.last;
                // where the track would be now, then how far the area is from that
                double dtH = Math.max(0, time - t.hist.get(t.hist.size() - 1)[0]);
                V3 expect = ahead(l.centre(), new V3(l.vx, l.vy, l.vz), dtH);
                double d = Math.acos(Math.max(-1, Math.min(1, expect.dot(a.c))));
                if (d < Math.max(l.radius, a.radius) * 0.8 + 1.5 * g.h) pairs.add(new Pair(i, t, d));
            }
        }
        pairs.sort((p, q) -> Double.compare(p.d, q.d));
        for (Pair p : pairs) {
            if (used[p.area] || p.track.seen) continue;
            used[p.area] = true;
            p.track.seen = true;
            p.track.hist.add(new double[]{time, found.get(p.area).c.x(), found.get(p.area).c.y(), found.get(p.area).c.z()});
            p.track.last = finish(g, p.track, found.get(p.area), wind, time);
        }
        tracks.removeIf(t -> !t.seen);
        for (int i = 0; i < found.size(); i++) {
            if (used[i]) continue;
            Track t = new Track();
            t.id = nextId++;
            t.born = time;
            t.seen = true;
            Area a = found.get(i);
            t.hist.add(new double[]{time, a.c.x(), a.c.y(), a.c.z()});
            t.last = finish(g, t, a, wind, time);
            tracks.add(t);
        }
        for (Track t : tracks) out.add(t.last);
        out.sort((a, b) -> Integer.compare(a.id(), b.id()));
        return out;
    }

    private static boolean counts(float rain, float thunder) {
        return rain >= RAIN || thunder >= THUNDER;
    }

    private record Area(V3 c, double radius, float rain, float thunder, boolean snow, int cells) {}

    /** The storm for a track's newest area: motion from the track (over up to an hour), blended with the wind over the area while the track is short. */
    private static Storm finish(CubeGrid g, Track t, Area a, double[][] wind, double time) {
        t.hist.removeIf(h -> h[0] < time - HISTORY - 1e-9);
        double[] w = g.sampleVector(wind[0], wind[1], wind[2], a.c);
        double[] first = t.hist.get(0);
        double span = time - first[0];
        double vx = w[0], vy = w[1], vz = w[2];
        if (span > 0.25) {
            V3 from = new V3(first[1], first[2], first[3]);
            double ang = Math.acos(Math.max(-1, Math.min(1, from.dot(a.c))));
            V3 dir = a.c.add(from.scale(-1));
            double[] tan = CubeGrid.project(dir.x(), dir.y(), dir.z(), a.c.x(), a.c.y(), a.c.z());
            double tl = Math.sqrt(tan[0] * tan[0] + tan[1] * tan[1] + tan[2] * tan[2]);
            if (tl > 1e-12) {
                double sp = ang / span;
                double trust = 0.9 * Math.min(1, span / TRUST);
                vx = trust * tan[0] / tl * sp + (1 - trust) * w[0];
                vy = trust * tan[1] / tl * sp + (1 - trust) * w[1];
                vz = trust * tan[2] / tl * sp + (1 - trust) * w[2];
            }
        }
        return new Storm(t.id, a.c.x(), a.c.y(), a.c.z(), a.radius, a.rain, a.thunder, a.snow, vx, vy, vz, time - t.born, a.cells);
    }

    /** Where a point moving at tangent velocity v (rad/h) along a great circle is after h hours. */
    public static V3 ahead(V3 c, V3 v, double h) {
        double sp = v.length();
        if (sp < 1e-12 || h <= 0) return c;
        V3 dir = v.scale(1 / sp);
        double a = sp * h;
        return c.scale(Math.cos(a)).add(dir.scale(Math.sin(a))).normalize();
    }

    /**
     * When a storm moving as it is now would reach a place (the place inside its extent), in
     * weather hours: 0 if it is over the place now, NaN if it wouldn't within maxHours (no
     * predicted impact). Second value: how close (rad) its centre would come, and when.
     */
    public static double[] arrival(Storm s, V3 at, double maxHours) {
        V3 c = s.centre(), v = new V3(s.vx(), s.vy(), s.vz());
        double best = Double.MAX_VALUE, bestT = 0;
        for (double h = 0; h <= maxHours + 1e-9; h += 0.05) {
            V3 p = ahead(c, v, h);
            double d = Math.acos(Math.max(-1, Math.min(1, p.dot(at))));
            if (d < best) { best = d; bestT = h; }
            if (d <= s.radius()) return new double[]{h, best, bestT};
        }
        return new double[]{Double.NaN, best, bestT};
    }

    static double[] toD(float[] a) {
        double[] d = new double[a.length];
        for (int i = 0; i < a.length; i++) d[i] = a[i];
        return d;
    }
}
