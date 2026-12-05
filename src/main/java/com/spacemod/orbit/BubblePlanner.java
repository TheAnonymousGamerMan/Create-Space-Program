package com.spacemod.orbit;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Decides which units (ship groups, loose players and entities) share a physics bubble, when a
 * bubble re-centres, and what a move does to Minecraft coordinates. Pure maths, no Minecraft; the
 * runtime (space/SpaceBubbles) feeds it units each tick and applies the result.
 *
 * Units are judged by their whole bounds (ship geometry, passengers included), never by centre
 * distance alone, and by where they will be: a fast approach links two units well before they
 * can touch.
 *
 *  - MUST:  touching soon (gap < D_CONTACT now, or predicted within H_MUST). Never cut.
 *  - MERGE: close (gap <= D_MERGE) or predicted to come within D_CONTACT within H_MERGE.
 *           Units in different bubbles join on this.
 *  - KEEP:  gap <= D_SPLIT or predicted to come within D_MERGE within H_SPLIT.
 *           Units already together stay together on this (hysteresis: merge 300 m, split 800 m).
 *
 * Capacity. A bubble's Minecraft frame never rotates, so its vertical room is fixed:
 * |y| <= CAP_Y around the anchor. The space dimension is 1,024 tall (y -512..511): at the
 * maximum 4,064 the client froze ~8 s on every arrival building 254-section chunks (Nov 27). A cluster whose bounds
 * don't fit is cut at its weakest non-MUST links (largest gap first) until every part fits; a
 * cut between two parts is stable because rejoining needs a MERGE link, which is stricter than
 * the KEEP link they had. Links between units already within D_CONTACT are never cut; a
 * predicted contact between units that don't fit together yet waits until they do, which always
 * happens before they touch (at a closing speed v, (2 CAP_Y - sizes) / v seconds ahead). Only a
 * stack of units each within D_CONTACT of the next and taller than the room is "over capacity"
 * (reported, kept together; see the design doc).
 */
public final class BubblePlanner {
    private BubblePlanner() {}

    // horizontal room shrunk with the slot grid (SpaceBubbles.REGION 1,000 m, float precision)
    public static final double CAP_Y = 400, CAP_XZ = 900;
    /** Re-centre when bounds pass these (relative to the anchor) or the bounds centre drifts. */
    public static final double RECENTER_Y = 300, RECENTER_XZ = 600, RECENTER_DRIFT = 250;
    public static final double D_CONTACT = 64, D_MERGE = 300, D_SPLIT = 800;
    public static final double H_MUST = 10, H_MERGE = 30, H_SPLIT = 60;

    public enum Link { NONE, KEEP, MERGE, MUST }

    /**
     * A unit: id, current bubble (-1 = none yet), canonical bounds (axis-aligned box in canonical
     * axes; heliocentric or relative to any common origin) and canonical velocity.
     */
    public record Unit(String id, int bubble, D3 lo, D3 hi, D3 v, boolean ship) {
        public D3 centre() { return lo.add(hi).scale(0.5); }
        public double radius() { return hi.sub(lo).length() / 2; }
    }

    /** A planned cluster: its units and the bubble it should live in (-1 = a new bubble). */
    public record Cluster(List<String> units, int bubble, boolean overCapacity, D3 lo, D3 hi) {}

    public record Plan(List<Cluster> clusters) {
        public Cluster clusterOf(String id) {
            for (Cluster c : clusters) if (c.units.contains(id)) return c;
            return null;
        }
    }

    // ------------------------------------------------------------------ pair tests

    /** Gap between two boxes now (0 when they overlap). */
    public static double gap(Unit a, Unit b) {
        double dx = Math.max(0, Math.max(a.lo.x() - b.hi.x(), b.lo.x() - a.hi.x()));
        double dy = Math.max(0, Math.max(a.lo.y() - b.hi.y(), b.lo.y() - a.hi.y()));
        double dz = Math.max(0, Math.max(a.lo.z() - b.hi.z(), b.lo.z() - a.hi.z()));
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /**
     * Smallest gap over the next {@code horizon} seconds, with straight-line relative motion and
     * each box replaced by its bounding sphere (conservative: never later than the real boxes).
     */
    public static double minGapAhead(Unit a, Unit b, double horizon) {
        D3 d = b.centre().sub(a.centre()), w = b.v.sub(a.v);
        double ww = w.lengthSq();
        double t = ww < 1e-12 ? 0 : Math.max(0, Math.min(horizon, -d.dot(w) / ww));
        double dist = d.fma(t, w).length() - a.radius() - b.radius();
        return Math.max(0, Math.min(dist, gap(a, b)));
    }

    public static Link link(Unit a, Unit b) {
        double g = gap(a, b);
        if (g < D_CONTACT || minGapAhead(a, b, H_MUST) < D_CONTACT) return Link.MUST;
        if (g <= D_MERGE || minGapAhead(a, b, H_MERGE) < D_CONTACT) return Link.MERGE;
        if (g <= D_SPLIT || minGapAhead(a, b, H_SPLIT) < D_MERGE) return Link.KEEP;
        return Link.NONE;
    }

    // ------------------------------------------------------------------ planning

    private record Edge(int a, int b, Link link, double gap) {}

    public static boolean fits(D3 lo, D3 hi) {
        D3 e = hi.sub(lo);
        return e.y() <= 2 * CAP_Y && e.x() <= 2 * CAP_XZ && e.z() <= 2 * CAP_XZ;
    }

    public static Plan plan(List<Unit> units) {
        int n = units.size();
        List<Edge> edges = new ArrayList<>();
        for (int i = 0; i < n; i++) for (int j = i + 1; j < n; j++) {
            Unit a = units.get(i), b = units.get(j);
            Link l = link(a, b);
            boolean same = a.bubble >= 0 && a.bubble == b.bubble;
            if (l == Link.MUST || l == Link.MERGE || (same && l == Link.KEEP)) edges.add(new Edge(i, j, l, gap(a, b)));
        }
        // components; cut weakest non-MUST edges inside any component that doesn't fit
        List<Edge> live = new ArrayList<>(edges);
        boolean[] over = new boolean[n];
        while (true) {
            int[] comp = components(n, live);
            int bad = -1;
            for (int c = 0; c < n && bad < 0; c++) {
                D3[] box = bounds(units, comp, c);
                if (box != null && !fits(box[0], box[1]) && !over[firstOf(comp, c)]) bad = c;
            }
            if (bad < 0) break;
            Edge cut = null;
            // only links between units already within D_CONTACT are never cut; a predicted contact
            // waits until the pair fits (it always does before touching)
            for (Edge e : live) {
                if (comp[e.a] != bad || e.gap < D_CONTACT) continue;
                if (cut == null || e.gap > cut.gap) cut = e;
            }
            if (cut == null) { // only MUST links hold it together: over capacity, kept whole
                for (int i = 0; i < n; i++) if (comp[i] == bad) over[i] = true;
                continue;
            }
            live.remove(cut);
        }
        int[] comp = components(n, live);

        // assign bubbles: each existing bubble goes to the cluster holding most of its units
        Map<Integer, List<Integer>> byComp = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) byComp.computeIfAbsent(comp[i], k -> new ArrayList<>()).add(i);
        Map<Integer, Integer> bestCount = new HashMap<>();
        Map<Integer, Integer> bestComp = new HashMap<>();
        for (Map.Entry<Integer, List<Integer>> e : byComp.entrySet()) {
            Map<Integer, Integer> counts = new HashMap<>();
            for (int i : e.getValue()) if (units.get(i).bubble >= 0) counts.merge(units.get(i).bubble, units.get(i).ship ? 1000 : 1, Integer::sum);
            for (Map.Entry<Integer, Integer> c : counts.entrySet()) {
                if (c.getValue() > bestCount.getOrDefault(c.getKey(), -1)) { bestCount.put(c.getKey(), c.getValue()); bestComp.put(c.getKey(), e.getKey()); }
            }
        }
        List<Cluster> out = new ArrayList<>();
        for (Map.Entry<Integer, List<Integer>> e : byComp.entrySet()) {
            int chosen = -1, chosenCount = -1;
            for (Map.Entry<Integer, Integer> b : bestComp.entrySet()) {
                if (b.getValue().equals(e.getKey()) && bestCount.get(b.getKey()) > chosenCount) { chosen = b.getKey(); chosenCount = bestCount.get(b.getKey()); }
            }
            List<String> ids = new ArrayList<>();
            boolean ov = false;
            for (int i : e.getValue()) { ids.add(units.get(i).id); ov |= over[i]; }
            D3[] box = bounds(units, comp, e.getKey());
            out.add(new Cluster(ids, chosen, ov, box[0], box[1]));
        }
        return new Plan(out);
    }

    private static int firstOf(int[] comp, int c) {
        for (int i = 0; i < comp.length; i++) if (comp[i] == c) return i;
        return 0;
    }

    private static int[] components(int n, List<Edge> edges) {
        int[] p = new int[n];
        for (int i = 0; i < n; i++) p[i] = i;
        for (Edge e : edges) p[find(p, e.a)] = find(p, e.b);
        int[] c = new int[n];
        for (int i = 0; i < n; i++) c[i] = find(p, i);
        return c;
    }

    private static int find(int[] p, int i) {
        while (p[i] != i) { p[i] = p[p[i]]; i = p[i]; }
        return i;
    }

    private static D3[] bounds(List<Unit> units, int[] comp, int c) {
        D3 lo = null, hi = null;
        for (int i = 0; i < units.size(); i++) {
            if (comp[i] != c) continue;
            Unit u = units.get(i);
            lo = lo == null ? u.lo : new D3(Math.min(lo.x(), u.lo.x()), Math.min(lo.y(), u.lo.y()), Math.min(lo.z(), u.lo.z()));
            hi = hi == null ? u.hi : new D3(Math.max(hi.x(), u.hi.x()), Math.max(hi.y(), u.hi.y()), Math.max(hi.z(), u.hi.z()));
        }
        return lo == null ? null : new D3[]{lo, hi};
    }

    // ------------------------------------------------------------------ re-centring

    /**
     * Offset (canonical, relative to the anchor) to move a bubble's anchor by, or null if it can
     * stay. lo/hi are the bubble's bounds relative to its anchor (canonical axes).
     */
    public static D3 recenter(D3 lo, D3 hi) {
        D3 c = lo.add(hi).scale(0.5);
        boolean outY = hi.y() > RECENTER_Y || lo.y() < -RECENTER_Y;
        boolean outXZ = Math.max(Math.abs(lo.x()), Math.abs(hi.x())) > RECENTER_XZ || Math.max(Math.abs(lo.z()), Math.abs(hi.z())) > RECENTER_XZ;
        if (outY || outXZ || c.length() > RECENTER_DRIFT) return c;
        return null;
    }

    /**
     * Minecraft offset {dp, dv} for a unit moving from bubble {@code from} to bubble {@code to} at
     * time t (merging or splitting): p' = p + dp, v' = v + dv keeps its canonical state exactly.
     */
    public static D3[] moveOffset(SpaceBubble from, SpaceBubble to, double t) {
        SolarSystem.State a = from.anchorAt(t), b = to.anchorAt(t);
        return new D3[]{to.slot.sub(from.slot).add(SpaceBubble.mirror(a.r().sub(b.r()))), SpaceBubble.mirror(a.v().sub(b.v()))};
    }
}
