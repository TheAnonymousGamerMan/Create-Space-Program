package com.spacemod.weather;

import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;

import java.util.ArrayList;
import java.util.List;

/**
 * Pressure troughs for the chart (Nov 30): the yellow dashed lines of a weather map, along the
 * valleys of low pressure that run out from a low (where isobars bend most sharply round it). Pure
 * (no Minecraft): works on any pressure field on the weather grid, the observed one or a forecast's.
 *
 * Found by walking the valley: from each low (a cell below its 8 neighbours, at least 2 hPa under
 * normal), the directions round it where the pressure dips (a ring LOOK out, local minima at least
 * DIP below the ring's average) start a walk; each step goes STEP further in the direction (within
 * TURN of the last) where the pressure is lowest, as long as the point still lies in a valley (at
 * least VALLEY lower than the points WIDE to either side) and pressure keeps below normal + 2 hPa.
 * Parts within two front widths of a front or squall line are left out: a front already marks that
 * trough. Lines shorter than MIN_LEN are dropped.
 */
public final class Troughs {
    private Troughs() {}

    public static final double LOOK = 0.10, STEP = 0.035, WIDE = 0.07, TURN = Math.toRadians(35), MAX_LEN = 0.9, MIN_LEN = 0.18;
    public static final double DIP = 0.15, VALLEY = 0.25;
    /** How far below everything LOOK away a low must be (hPa). */
    public static final double LOW_DEPTH = 0.5;
    private static final ThreadLocal<List<List<V3>>> ALL = ThreadLocal.withInitial(ArrayList::new);

    /** Trough lines (points on the unit sphere), at most 3 per low. */
    public static List<List<V3>> find(CubeGrid g, float[] pres, List<Fronts.Front> fronts, List<Fronts.Squall> squalls) {
        List<List<V3>> out = new ArrayList<>();
        ALL.set(new ArrayList<>());
        int[] c = new int[9];
        double[] w = new double[9];
        for (int k = 0; k < g.cells; k++) {
            if (pres[k] > -2) continue;
            boolean low = true;
            for (int j = 1; j < 9 && low; j++) { int m = g.near[k * 9 + j]; if (m >= 0 && pres[m] < pres[k]) low = false; }
            if (!low) continue;
            V3 centre = new V3(g.cx[k], g.cy[k], g.cz[k]);
            V3[] e = tangents(centre);
            // the ring round the low: where it dips
            int nr = 48;
            double[] ring = new double[nr];
            double avg = 0;
            for (int i = 0; i < nr; i++) {
                double a = 2 * Math.PI * i / nr;
                ring[i] = at(g, pres, offset(centre, e, a, LOOK), c, w);
                avg += ring[i] / nr;
            }
            // a real low sits below its whole ring (flat steps along a trough, as in the radar's
            // 0.5 hPa pressure, otherwise pass the neighbour test)
            double ringMin = Double.MAX_VALUE;
            for (double r : ring) ringMin = Math.min(ringMin, r);
            if (ringMin - pres[k] < LOW_DEPTH) continue;
            List<Double> starts = new ArrayList<>();
            for (int i = 0; i < nr; i++) {
                double p = ring[i], l = ring[(i + nr - 1) % nr], r = ring[(i + 1) % nr];
                if (p <= l && p <= r && avg - p >= DIP) starts.add(2 * Math.PI * i / nr);
            }
            starts.sort((a, b) -> Double.compare(ringAt(ring, a), ringAt(ring, b)));
            int made = 0;
            List<List<V3>> mine = ALL.get(); // every line so far (two neighbouring low cells share their troughs)
            for (double a0 : starts) {
                if (made >= 3) break;
                List<V3> line = walk(g, pres, centre, e, a0, c, w);
                // two starts that walk into the same valley: keep the first
                if (overlaps(line, mine)) continue;
                mine.add(line);
                for (List<V3> part : split(line, fronts, squalls)) {
                    if (length(part) >= MIN_LEN) { out.add(part); made++; }
                }
            }
        }
        return out;
    }

    /** Whether most of a line runs within WIDE of a line already made. */
    private static boolean overlaps(List<V3> line, List<List<V3>> made) {
        if (line.isEmpty()) return true;
        double cw = Math.cos(WIDE);
        for (List<V3> m : made) {
            int close = 0;
            for (V3 p : line) {
                for (V3 q : m) if (p.dot(q) > cw) { close++; break; }
            }
            if (close * 2 > line.size()) return true;
        }
        return false;
    }

    private static double ringAt(double[] ring, double a) {
        int i = (int) Math.round(a / (2 * Math.PI) * ring.length) % ring.length;
        return ring[i];
    }

    /** Walks the valley from the ring point in direction a0 round the low. */
    private static List<V3> walk(CubeGrid g, float[] pres, V3 centre, V3[] e, double a0, int[] c, double[] w) {
        List<V3> line = new ArrayList<>();
        V3 x = offset(centre, e, a0, LOOK);
        V3 dir = tangent(x, x.add(centre.scale(-1))); // away from the low
        double run = 0;
        line.add(x);
        while (run < MAX_LEN) {
            V3[] ex = tangents(x);
            double best = Double.POSITIVE_INFINITY;
            V3 bestP = null, bestD = null;
            for (int s = -3; s <= 3; s++) {
                double turn = TURN * s / 3;
                V3 d = rotate(x, dir, turn);
                V3 p = step(x, d, STEP);
                double v = at(g, pres, p, c, w);
                if (v < best) { best = v; bestP = p; bestD = d; }
            }
            if (bestP == null || best > 2) break;
            // still a valley: lower than either side by VALLEY
            V3 side = bestP.cross(tangent(bestP, bestD)).normalize();
            double left = at(g, pres, step(bestP, side, WIDE), c, w), right = at(g, pres, step(bestP, side.scale(-1), WIDE), c, w);
            if (Math.min(left, right) - best < VALLEY) break;
            // moving back towards the low means the valley has turned round: stop
            if (bestP.dot(centre) > x.dot(centre) + 1e-6) break;
            dir = tangent(bestP, bestD);
            x = bestP;
            line.add(x);
            run += STEP;
        }
        return line;
    }

    /** Splits a line where it comes within two front widths of a front or squall line. */
    private static List<List<V3>> split(List<V3> line, List<Fronts.Front> fronts, List<Fronts.Squall> squalls) {
        List<List<V3>> parts = new ArrayList<>();
        List<V3> cur = new ArrayList<>();
        for (V3 p : line) {
            if (ChartMaker.nearAny(fronts, squalls, p)) {
                if (cur.size() > 1) parts.add(cur);
                cur = new ArrayList<>();
            } else cur.add(p);
        }
        if (cur.size() > 1) parts.add(cur);
        return parts;
    }

    public static double length(List<V3> line) {
        double s = 0;
        for (int i = 1; i < line.size(); i++) s += Math.acos(Math.max(-1, Math.min(1, line.get(i - 1).dot(line.get(i)))));
        return s;
    }

    /** Pressure at a point, interpolated from the grid. */
    public static double at(CubeGrid g, float[] pres, V3 p, int[] c, double[] w) {
        int n = g.weights(p, c, w);
        double v = 0;
        for (int i = 0; i < n; i++) v += w[i] * pres[c[i]];
        return v;
    }

    private static V3[] tangents(V3 x) {
        V3 a = Math.abs(x.y()) > 0.9 ? new V3(1, 0, 0) : new V3(0, 1, 0);
        V3 e1 = a.cross(x).normalize(), e2 = x.cross(e1).normalize();
        return new V3[]{e1, e2};
    }

    private static V3 offset(V3 c, V3[] e, double a, double r) {
        V3 d = e[0].scale(Math.cos(a)).add(e[1].scale(Math.sin(a)));
        return c.scale(Math.cos(r)).add(d.scale(Math.sin(r))).normalize();
    }

    /** The part of v along the sphere's surface at x, unit length. */
    private static V3 tangent(V3 x, V3 v) {
        return v.add(x.scale(-v.dot(x))).normalize();
    }

    private static V3 step(V3 x, V3 d, double r) {
        V3 t = tangent(x, d);
        return x.scale(Math.cos(r)).add(t.scale(Math.sin(r))).normalize();
    }

    /** d turned by angle about x (in the tangent plane). */
    private static V3 rotate(V3 x, V3 d, double angle) {
        V3 t = tangent(x, d), o = x.cross(t);
        return t.scale(Math.cos(angle)).add(o.scale(Math.sin(angle)));
    }
}
