package com.spacemod.orbit;

import java.util.ArrayList;
import java.util.List;

/**
 * Plans the burn that takes a craft from an orbit about one body to another body (Nov 30): a
 * maneuver node (time, prograde, normal, radial delta-v) found by search over patched-conic
 * coasts (SolarSystem.coast), aimed at a periapsis a chosen height above the target. Pure maths.
 *
 * Two cases:
 *  - the target goes round the same parent as home (Overworld -> Mars, both round the Sun; or in
 *    to the Nether, leaving against home's motion, Dec 5): the
 *    burn leaves home's sphere of influence on a hyperbola whose excess speed carries the craft
 *    into a Hohmann transfer, at the next transfer window (SolarSystem.nextHohmann). The node goes
 *    where the escape hyperbola points the right way, one escape time before the window;
 *  - the target goes round home (Overworld -> Moon, or Sun -> Mars from a low orbit round the Sun,
 *    Dec 5): a Hohmann-like burn up to the target's distance, timed so the target is there on
 *    arrival (scanned over the next parking orbits). Round the Sun on a path that already reaches
 *    the target's orbit, a small correction instead.
 *
 * Search: first a scan of node times along one parking orbit with the escape speed from
 * vis-viva, scored by the closest approach to the target's centre (cheap, the target's own
 * gravity ignored); then a refinement of all four numbers by a shrinking pattern search on the
 * full patched-conic coast, scored by how far the periapsis about the target is from the aim
 * (or, if the path misses its sphere of influence, how far from it the path passes).
 *
 * All states are canonical (SolarSystem); the craft's starting state is given about home in home's
 * local axes (as telemetry and Flight have it). Times are the craft's own clock.
 */
public final class TransferPlanner {
    private TransferPlanner() {}

    /**
     * The plan. ok: the coast enters the target's sphere of influence with a periapsis above its
     * surface. nodeTime and pro/nrm/rad as a maneuver node; arrive: time of entering the target's
     * sphere of influence; peAlt: periapsis above the target's surface on arrival (m); peTime;
     * missKm: closest approach to the target's centre if it misses (km); windowTime: the transfer
     * window used (siblings) or NaN; note: a sentence for the player.
     */
    public record Plan(boolean ok, double nodeTime, double pro, double nrm, double rad, double arrive, double peAlt,
                       double peTime, double missKm, double windowTime, int evaluations, String note) {
        public double dv() { return Math.sqrt(pro * pro + nrm * nrm + rad * rad); }
    }

    /** Result of coasting one candidate. */
    private record Shot(double cost, boolean entered, double arrive, double peAlt, double peTime, double miss) {}

    /**
     * home: the body the craft orbits now; target: where to go; t: now; rL, vL: the craft about home
     * (home's local axes); aimAlt: wanted periapsis above the target's surface (m).
     */
    public static Plan plan(SolarSystem sys, SolarSystem.Body home, SolarSystem.Body target, double t, D3 rL, D3 vL, double aimAlt) {
        if (target == home) return fail("You are already round " + home.name + ".");
        D3 r0 = home.fromLocal(rL), v0 = home.fromLocal(vL);
        Orbit o = Orbit.of(home.mu, r0, v0);
        // round the Sun an open path is fine for a course correction (Dec 10: on these small worlds
        // even the least escape from a planet leaves it faster than the Sun's escape speed there, so
        // every trip between planets is a hyperbola round the Sun, and re-planning on the way failed)
        boolean openRoundSun = !o.closed() && home.parent == null && o.rp <= target.orbit.a() + target.soi;
        if (!o.closed() && !openRoundSun) return fail("Plan from a closed orbit round " + home.name + " (you are escaping it already).");
        double P = o.closed() ? o.period() : target.orbit.period();
        boolean sibling = target.parent == home.parent && home.parent != null;
        boolean child = target.parent == home;
        boolean down = home.parent != null && target == home.parent; // from a moon to its planet (Dec 10)
        if (!sibling && !child && !down) return fail("Automatic plans go from a planet to its neighbour (Overworld -> Mars), to its moon, or from a moon to its planet.");
        Ctx x = new Ctx(sys, home, target, t, r0, v0, aimAlt);
        x.down = down;
        if (home.parent == null) {
            // round the Sun: already on a path that reaches the target's orbit -> a correction; from
            // any other orbit (a low one after the Sun's surface, Dec 5) a Hohmann-like transfer out
            // (or in) to its distance, timed so the target is there, as from a planet to its moon
            double a = target.orbit.a();
            if (o.ra >= a - target.soi && o.rp <= a + target.soi) return correction(x, P);
            x.fromParent = true;
        }

        List<double[]> ranges = new ArrayList<>(); // {from, to, window}
        List<double[]> spare = new ArrayList<>(); // more windows, tried only when all of ranges fail (Dec 8)
        if (down) {
            // From a moon down to its planet (Dec 10: Charon -> Pluto, Io -> Jupiter, Triton -> Neptune
            // were refused): leave the moon against its motion round the planet, so the path round
            // the planet is an ellipse from the moon's distance down to the aimed periapsis. The
            // speed kept at the edge of the moon's sphere of influence is the difference between the
            // moon's speed and that ellipse's speed at its far end; any time works (the planet is at
            // the centre), so one parking orbit is scanned for where to burn.
            double am = home.orbit.a(), rp = target.radius + aimAlt, mu = target.mu;
            double vh = Math.sqrt(mu / am) - Math.sqrt(mu * 2 * rp / (am * (am + rp)));
            double vEdge2 = 2 * home.mu / home.soi;
            x.vInf = Math.sqrt(Math.max(vh * vh - vEdge2, 0.05 * vEdge2));
            x.esc = escapeTime(home, r0.length(), x.vInf);
            double from = t + Math.min(60, 0.25 * P);
            ranges.add(new double[]{from, from + 1.3 * P, Double.NaN, 0});
        } else if (sibling) {
            // The speed the craft keeps when it leaves home's sphere of influence is what carries it to
            // the target: aim it at the Hohmann excess speed. On these small worlds home's gravity is
            // still strong at the edge of its sphere of influence (the Overworld's: 21 m/s escape
            // speed there against a 9 m/s Hohmann excess), so even the least escape leaves faster
            // than a Hohmann transfer needs, and the trip is quicker than Hohmann's.
            double vh = Math.abs(hohmannExcess(sys, home, target));
            double vEdge2 = 2 * home.mu / home.soi;
            x.vInf = Math.sqrt(Math.max(vh * vh - vEdge2, 0.05 * vEdge2));
            double vLeave = Math.sqrt(x.vInf * x.vInf + vEdge2);
            double rp = r0.length();
            double esc = escapeTime(home, rp, x.vInf);
            // 1a. when to leave home's sphere of influence: scan one synodic period with a stand-in
            // path (leaving home along its own motion at vLeave), scored by its closest approach
            double syn = sys.synodic(home, target);
            double first = t + 0.5 * P + esc;
            int nScan = 360;
            double[] d = new double[nScan + 1], dTilt = new double[nScan + 1], tiltAt = new double[nScan + 1];
            // a target whose orbit is tilted against home's (Pluto, 17 degrees, Dec 6): also try ways
            // out tipped above and below home's orbit plane, so the stand-in path can rise to it
            double tipped = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, home.orbit.pole().dot(target.orbit.pole())))));
            double[] tilts = tipped > 2 ? new double[]{0, -0.15, 0.15, -0.3, 0.3, -0.5, 0.5, -0.75, 0.75, -1.0, 1.0} : new double[]{0};
            double[][] dEach = new double[tilts.length][nScan + 1]; // every tilt's own closest approach (Dec 8)
            for (int i = 0; i <= nScan; i++) {
                double tl = first + syn * i / nScan;
                D3 vh0 = home.velocity(tl);
                dTilt[i] = Double.POSITIVE_INFINITY;
                for (double b : tilts) {
                    D3 way = tiltedWay(home, tl, b).scale(x.outward()); // inward (to the Nether, Dec 5): against home's motion
                    SolarSystem.State s0 = new SolarSystem.State(tl, home.position(tl).add(way.scale(home.soi)),
                            vh0.add(way.scale(vLeave)), home.parent);
                    double c = x.closest(s0, s0.t() + x.horizon());
                    for (int k = 0; k < tilts.length; k++) if (tilts[k] == b) dEach[k][i] = c;
                    if (b == 0) d[i] = c;
                    else if (c < dTilt[i]) { dTilt[i] = c; tiltAt[i] = b; }
                }
            }
            // the three best local minima (the earliest good one is usually the first window)
            List<Integer> minima = new ArrayList<>();
            for (int i = 0; i <= nScan; i++) {
                boolean min = (i == 0 || d[i] <= d[i - 1]) && (i == nScan || d[i] <= d[i + 1]);
                if (min) minima.add(i);
            }
            minima.sort((i, j) -> Double.compare(d[i], d[j]));
            for (int k = 0; k < Math.min(3, minima.size()); k++) {
                double leave = first + syn * minima.get(k) / nScan, burnAt = leave - esc;
                ranges.add(new double[]{burnAt - 0.6 * P, burnAt + 0.6 * P, leave, 0});
            }
            // then the tipped ways out (a tilted target only): tried after the flat ones, kept if
            // they are cheaper or the flat ones miss
            if (tilts.length > 1) {
                List<Integer> tm = new ArrayList<>();
                for (int i = 0; i <= nScan; i++) {
                    boolean min = (i == 0 || dTilt[i] <= dTilt[i - 1]) && (i == nScan || dTilt[i] <= dTilt[i + 1]);
                    if (min) tm.add(i);
                }
                tm.sort((i, j) -> Double.compare(dTilt[i], dTilt[j]));
                for (int k = 0; k < Math.min(3, tm.size()); k++) {
                    double leave = first + syn * tm.get(k) / nScan, burnAt = leave - esc;
                    ranges.add(new double[]{burnAt - 0.6 * P, burnAt + 0.6 * P, leave, tiltAt[tm.get(k)]});
                }
                // spare windows (Dec 8: from Pluto, inward plans to the Overworld or Mars sometimes
                // missed by 80-400 km): each tilt's own two best minima, nearest first
                List<double[]> cand = new ArrayList<>();
                for (int k = 0; k < tilts.length; k++) {
                    double[] dk = dEach[k];
                    List<Integer> mk = new ArrayList<>();
                    for (int i = 0; i <= nScan; i++) {
                        boolean min = (i == 0 || dk[i] <= dk[i - 1]) && (i == nScan || dk[i] <= dk[i + 1]);
                        if (min) mk.add(i);
                    }
                    mk.sort((i, j) -> Double.compare(dk[i], dk[j]));
                    for (int q = 0; q < Math.min(2, mk.size()); q++) cand.add(new double[]{dk[mk.get(q)], mk.get(q), tilts[k]});
                }
                cand.sort((u, w) -> Double.compare(u[0], w[0]));
                for (double[] cnd : cand) {
                    double leave = first + syn * cnd[1] / nScan, burnAt = leave - esc;
                    boolean dup = false;
                    for (double[] r : ranges) if (Math.abs(r[2] - leave) < 0.02 * syn && r[3] == cnd[2]) dup = true;
                    if (!dup) spare.add(new double[]{burnAt - 0.6 * P, burnAt + 0.6 * P, leave, cnd[2]});
                    if (spare.size() >= 8) break;
                }
            }
        } else {
            // a moon on an orbit tilted against the craft's (Dec 10: from Saturn the craft comes to
            // Uranus 132 degrees off Miranda's plane): Lambert seeds straight at the moon too
            D3 hc = r0.cross(v0), ht = target.orbit.position(t).cross(target.orbit.velocity(t));
            x.tiltedOrbit = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, hc.normalize().dot(ht.normalize()))))) > 10;
            double from = t + Math.min(60, 0.25 * P);
            ranges.add(new double[]{from, from + 1.3 * synodic(P, target.orbit.period()), Double.NaN, 0});
        }

        // Each phase's searches run side by side on their own copies (Dec 10: a plan from Pluto took
        // up to a minute); the results are then taken in the same order with the same stops as one
        // after another, so the plan chosen is the same.
        Plan best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        List<Plan> first = runAll(x, jobs(ranges, 96, null), P);
        for (int i = 0; i < first.size(); i++) {
            Plan q = first.get(i);
            // a good plan beats any failed one; among good ones the cheapest, then the earliest
            double score = score(q, t);
            if (score < bestScore) { bestScore = score; best = q; }
            if (q.ok() && ranges.size() > 1 && i == 0) {
                // the best stand-in window worked: still look at the others only if this one is costly
                if (q.dv() < 1.15 * Math.sqrt(Math.pow(x.vInf, 2) + 2 * home.mu / r0.length()) - Math.sqrt(home.mu / r0.length()) + 2) break;
            }
        }
        // nothing found, to a moon on an orbit tilted against the craft's: again with Lambert seeds
        // (only then, so plans that worked before stay as they were)
        if ((best == null || !best.ok()) && x.tiltedOrbit) {
            x.tiltedChild = true;
            for (Plan q : runAll(x, jobs(ranges, 96, null), P)) {
                double score = score(q, t);
                if (score < bestScore) { bestScore = score; best = q; }
            }
        }
        // nothing found: the spare windows (other tilts and minima; Dec 8, tilted targets only)
        if ((best == null || !best.ok()) && !spare.isEmpty()) {
            for (Plan q : runAll(x, jobs(spare, 96, null), P)) {
                if (best != null && best.ok()) break;
                double score = score(q, t);
                if (score < bestScore) { bestScore = score; best = q; }
            }
        }
        // nothing found, between planets: Lambert windows (Dec 10: Pluto -> Overworld on a 16384 world
        // failed half the time): the way out and speed straight from a scan of leave times and trip times
        if (sibling && (best == null || !best.ok())) {
            List<Job> lj = new ArrayList<>();
            for (double[] w : lambertWindows(x, P, 4))
                lj.add(new Job(w[0] - 0.6 * P, w[0] + 0.6 * P, w[1], 0, 96, w[2], new D3(w[3], w[4], w[5])));
            for (Plan q : runAll(x, lj, P)) {
                double score = score(q, t);
                if (score < bestScore) { bestScore = score; best = q; }
                if (q.ok()) break;
            }
        }
        // nothing found: try again, scanning on other grids (the search can settle in a poor corner;
        // Nov 30: from a polar orbit about a third of repeated plans missed)
        if (best == null || !best.ok()) {
            int[] grids = {151, 67, 233};
            List<Job> gj = new ArrayList<>();
            for (int steps : grids) gj.addAll(jobs(ranges, steps, null));
            List<Plan> gr = runAll(x, gj, P);
            int k = 0;
            outer:
            for (int g = 0; g < grids.length; g++) {
                if (best != null && best.ok()) break;
                for (int i = 0; i < ranges.size(); i++) {
                    Plan q = gr.get(k + i);
                    double score = score(q, t);
                    if (score < bestScore) { bestScore = score; best = q; }
                    if (q.ok()) continue outer;
                }
                k += ranges.size();
            }
        }
        // still nothing between planets round the Sun: a near miss that the automatic course
        // correction fixes is good enough (Dec 10, TimeWarp.Cruise sets it by itself once out)
        if (sibling && home.parent.parent == null && best != null && !best.ok() && Double.isFinite(best.nodeTime()))
            best = withCorrection(x, best);
        return best;
    }

    /** One search: a range of node times, the window and tilt, the scan grid; and, from a Lambert window, its own excess speed and way out. */
    private record Job(double from, double to, double window, double tilt, int steps, double vInf, D3 out) {}

    private static List<Job> jobs(List<double[]> ranges, int steps, D3 out) {
        List<Job> j = new ArrayList<>();
        for (double[] r : ranges) j.add(new Job(r[0], r[1], r[2], r[3], steps, Double.NaN, out));
        return j;
    }

    /** A good plan beats any failed one; among good ones the cheapest, then the earliest. */
    private static double score(Plan q, double t) {
        return (q.ok() ? 0 : 1e9 + q.missKm()) + q.dv() + 1e-4 * (q.nodeTime() - t);
    }

    /** The searches side by side, each on its own copy of the problem; results in the jobs' order. */
    private static List<Plan> runAll(Ctx x, List<Job> jobs, double P) {
        List<Ctx> cs = new ArrayList<>();
        for (Job j : jobs) {
            Ctx c = x.copy();
            if (Double.isFinite(j.vInf())) c.vInf = j.vInf();
            c.outOverride = j.out();
            cs.add(c);
        }
        List<Plan> out = java.util.stream.IntStream.range(0, jobs.size()).parallel()
                .mapToObj(i -> { Job j = jobs.get(i); return refine(cs.get(i), j.from(), j.to(), j.window(), j.tilt(), P, j.steps()); })
                .toList();
        for (Ctx c : cs) x.evaluations += c.evaluations;
        return out;
    }

    /**
     * The failed plan p, flown: out round the Sun, plan the correction there; if one is found within
     * the cruise's limit (max(5 m/s, half the burn)), p as a good plan that counts on it.
     */
    private static Plan withCorrection(Ctx x, Plan p) {
        SolarSystem.State s = x.afterNode(p.nodeTime(), p.pro(), p.nrm(), p.rad());
        double end = s.t() + 4 * x.home.orbit.period();
        SolarSystem.Body sun = x.home.parent;
        while (s.ref() != sun && s.t() < end && s.relR().length() > s.ref().radius) s = x.sys.coast(s, 20, 20, 0.05, null);
        if (s.ref() != sun) return p;
        Plan q = plan(x.sys, sun, x.target, s.t(), sun.toLocal(s.relR()), sun.toLocal(s.relV()), x.aimAlt);
        if (!q.ok() || q.dv() > Math.max(5, 0.5 * p.dv())) return p;
        String note = String.format("Burn %.1f m/s at the node, then a course correction of about %.1f m/s once out round the Sun (planned and set for you); reaches %s's sphere of influence in %s, periapsis %.0f m above its surface.",
                p.dv(), q.dv(), x.target.name, duration(q.arrive() - p.nodeTime()), q.peAlt());
        return new Plan(true, p.nodeTime(), p.pro(), p.nrm(), p.rad(), q.arrive(), q.peAlt(), q.peTime(), 0, p.windowTime(), x.evaluations + q.evaluations(), note);
    }

    /**
     * Home's direction of motion at t, tipped by b radians out of its orbit plane (towards its
     * orbit's north for b > 0): the way out for a target on a tilted orbit (Dec 6, Pluto).
     */
    static D3 tiltedWay(SolarSystem.Body home, double t, double b) {
        D3 v = home.velocity(t).normalize();
        if (b == 0) return v;
        D3 n = home.orbit.pole().negate(); // the orbit's north (pole() points along -Y of its plane)
        return v.scale(Math.cos(b)).add(n.scale(Math.sin(b))).normalize();
    }

    /**
     * The best n transfer windows between planets by Lambert's problem round the Sun: leave times over
     * one synodic period (from the edge of home's sphere of influence on the way out) and trip times
     * round the Hohmann one, both ways round; scored by the burn from the parking orbit. Each is
     * {burn time, leave time, vInf, way out x, y, z}, at least 2% of a synodic period apart.
     */
    static List<double[]> lambertWindows(Ctx x, double P, int n) {
        SolarSystem.Body home = x.home, target = x.target, sun = home.parent;
        double rp = x.r0.length(), vc = Math.sqrt(home.mu / rp), vEdge2 = 2 * home.mu / home.soi;
        double am = 0.5 * (home.orbit.a() + target.orbit.a());
        double th = Math.PI * Math.sqrt(am * am * am / sun.mu);
        double syn = x.sys.synodic(home, target), first = x.t + 0.5 * P;
        List<double[]> all = new ArrayList<>();
        int nl = 180;
        for (int i = 0; i <= nl; i++) {
            double tl = first + syn * i / nl;
            D3 rH = home.position(tl).sub(sun.position(tl)), vH = home.velocity(tl).sub(sun.velocity(tl));
            for (double k : new double[]{0.35, 0.45, 0.55, 0.65, 0.75, 0.85, 1.0, 1.15, 1.3}) {
                double tof = k * th;
                D3 r2 = target.position(tl + tof).sub(sun.position(tl + tof));
                for (boolean longWay : new boolean[]{false, true}) {
                    // twice: the second from the edge of home's sphere of influence on the way found
                    D3 out = null, dvL = null;
                    for (int it = 0; it < 2; it++) {
                        D3 r1 = out == null ? rH : rH.add(out.scale(home.soi));
                        D3[] v = Lambert.solve(sun.mu, r1, r2, tof, longWay);
                        if (v == null || !Double.isFinite(v[0].x())) { dvL = null; break; }
                        dvL = v[0].sub(vH);
                        out = dvL.normalize();
                    }
                    if (dvL == null) continue;
                    double edge = dvL.length();
                    double vInf = Math.sqrt(Math.max(edge * edge - vEdge2, 0.05 * vEdge2));
                    double burn = Math.sqrt(vInf * vInf + 2 * home.mu / rp) - vc;
                    double esc = escapeTime(home, rp, vInf);
                    all.add(new double[]{tl - esc, tl, vInf, out.x(), out.y(), out.z(), burn});
                }
            }
        }
        all.sort((u, w) -> Double.compare(u[6], w[6]));
        List<double[]> pick = new ArrayList<>();
        for (double[] w : all) {
            boolean near = false;
            for (double[] q : pick) if (Math.abs(q[1] - w[1]) < 0.02 * syn) near = true;
            if (!near) pick.add(w);
            if (pick.size() >= n) break;
        }
        return pick;
    }

    /**
     * Seeds that go straight at where the moon will be (Lambert, both ways round), for a few trip
     * times round the Hohmann one from the craft's distance at tb out to the moon's.
     */
    static void lambertSeeds(Ctx x, double tb, List<double[]> seeds) {
        Kepler.State at = Kepler.propagate(x.home.mu, x.r0, x.v0, Math.max(0, tb - x.t));
        double am = 0.5 * (at.r().length() + x.target.orbit.a());
        double th = Math.PI * Math.sqrt(am * am * am / x.home.mu);
        Maneuver.Frame fr = Maneuver.frame(at);
        for (double k : new double[]{0.6, 0.8, 1.0, 1.25, 1.6}) {
            double tof = k * th;
            D3 rt = x.target.orbit.position(Math.max(tb, x.t) + tof);
            for (boolean longWay : new boolean[]{false, true}) {
                D3[] v = Lambert.solve(x.home.mu, at.r(), rt, tof, longWay);
                if (v == null || !Double.isFinite(v[0].x())) continue;
                D3 dv = v[0].sub(at.v());
                if (dv.length() > 20 * x.dvRef + 50) continue; // absurd ones
                seeds.add(new double[]{tb, dv.dot(fr.prograde()), dv.dot(fr.normal()), dv.dot(fr.radial())});
            }
        }
    }

    private static Plan refine(Ctx x, double from, double to, double windowTime, double tilt, double P, int steps) {
        SolarSystem.Body target = x.target;

        // 1. scan node times; the target's gravity ignored. Siblings: at each time the burn that puts the
        // escape hyperbola's way out along home's motion at the planned excess speed (any plane, so
        // inclined parking orbits work too); a moon: a vis-viva prograde burn up to its distance
        double best = Double.POSITIVE_INFINITY;
        double[] p = {from, 0, 0, 0};
        D3 out = x.outOverride != null ? x.outOverride : Double.isFinite(windowTime) ? tiltedWay(x.home, windowTime, tilt).scale(x.outward()) : null;
        x.dvRef = Math.max(1, Math.abs(guessPrograde(x, from)));
        for (int i = 0; i <= steps; i++) {
            double tb = from + (to - from) * i / steps;
            List<double[]> seeds = new ArrayList<>();
            seeds.add(new double[]{tb, guessPrograde(x, tb), 0, 0});
            D3 outHere = x.down ? x.home.orbit.velocity(tb + x.esc).normalize().scale(-1) : out;
            if (outHere != null) {
                Kepler.State at = Kepler.propagate(x.home.mu, x.r0, x.v0, Math.max(0, tb - x.t));
                D3 vNew = ejection(x.home.mu, at.r(), outHere, x.vInf, at.v());
                if (vNew != null) {
                    Maneuver.Frame fr = Maneuver.frame(at);
                    D3 dv = vNew.sub(at.v());
                    seeds.add(new double[]{tb, dv.dot(fr.prograde()), dv.dot(fr.normal()), dv.dot(fr.radial())});
                }
            }
            if (x.tiltedChild) lambertSeeds(x, tb, seeds);
            for (double[] q : seeds) {
                double c = x.scoreMiss(q);
                if (c < best) { best = c; p = q; }
            }
        }
        // a finer look round the best scan point
        double dT = (to - from) / steps;
        double size = Math.max(0.5, 0.05 * Math.sqrt(p[1] * p[1] + p[2] * p[2] + p[3] * p[3]));
        double[] scale = {dT, size, size, size};
        p = search(x::scoreMiss, p, scale, 40, 1e-3);

        // 2. the full patched coast, aiming the periapsis: all four numbers
        double sc = Math.max(0.05, 0.01 * Math.abs(p[1]));
        double[] full = search(xs -> x.shoot(xs[0], xs[1], xs[2], xs[3]).cost + 0.01 * Math.sqrt(xs[1] * xs[1] + xs[2] * xs[2] + xs[3] * xs[3]) / x.dvRef, p,
                new double[]{Math.max(1, 0.01 * P), sc, sc, sc}, 160, 1e-4);
        Shot s = x.shoot(full[0], full[1], full[2], full[3]);
        // in, but the periapsis far from the aim: a last search on the periapsis alone, staying in
        if (s.entered && Math.abs(s.peAlt - x.aimAlt) > 0.25 * x.aimAlt + 50) {
            double sm = Math.max(0.02, 0.003 * Math.abs(full[1]));
            full = search(xs -> {
                Shot q = x.shoot(xs[0], xs[1], xs[2], xs[3]);
                return q.entered ? Math.abs(q.peAlt - x.aimAlt) : 1e12;
            }, full, new double[]{Math.max(0.5, 0.002 * P), sm, sm, sm}, 160, 1e-4);
            s = x.shoot(full[0], full[1], full[2], full[3]);
        }
        boolean ok = s.entered && s.peAlt > 0;
        String note;
        if (ok && x.down) {
            note = String.format("Burn %.1f m/s at the node; leaves %s in %s, periapsis %.0f m above %s.",
                    Math.sqrt(full[1] * full[1] + full[2] * full[2] + full[3] * full[3]), x.home.name, duration(s.arrive - full[0]), s.peAlt, target.name);
        } else if (ok) {
            note = String.format("Burn %.1f m/s at the node; reaches %s's sphere of influence in %s, periapsis %.0f m above its surface.",
                    Math.sqrt(full[1] * full[1] + full[2] * full[2] + full[3] * full[3]), target.name, duration(s.arrive - full[0]), s.peAlt)
                    + (s.peAlt > 3 * x.aimAlt + 200 ? " Plan again once on the way for a small correction to bring the periapsis down." : "");
        } else if (s.entered && x.down) {
            note = String.format("Leaves %s but the periapsis is %.0f m below %s's surface: adjust the node by hand.", x.home.name, -s.peAlt, target.name);
        } else if (x.down) {
            note = String.format("No way down found: the burn doesn't leave %s.", x.home.name);
        } else if (s.entered) {
            note = String.format("Reaches %s but the periapsis is %.0f m below its surface: adjust the node by hand.", target.name, -s.peAlt);
        } else {
            note = String.format("No encounter found: the best path passes %.1f km from %s.", s.miss / 1000, target.name);
        }
        return new Plan(ok, full[0], full[1], full[2], full[3], s.arrive, s.peAlt, s.peTime, s.miss / 1000, windowTime, x.evaluations, note);
    }

    /**
     * Already on the way (round the Sun): a small course correction soon, aimed at the periapsis on
     * this trip's encounter (not a later one), the cheapest found.
     */
    private static Plan correction(Ctx x, double P) {
        x.dvRef = 1.0;
        double[] best = null;
        double bestC = Double.POSITIVE_INFINITY;
        for (double lead : new double[]{60, 300, 900}) {
            double[] start = {x.t + lead, 0, 0, 0};
            double[] q = search(xs -> xs[0] < x.t + 30 ? 1e9 : corrCost(x, xs), start, new double[]{Math.min(600, lead), 1, 1, 1}, 200, 1e-4);
            double c = corrCost(x, q);
            if (c < bestC) { bestC = c; best = q; }
        }
        Shot s = x.shoot(best[0], best[1], best[2], best[3]);
        // in, but the periapsis far from the aim: a last search on the periapsis alone, staying in
        if (s.entered && Math.abs(s.peAlt - x.aimAlt) > 0.25 * x.aimAlt + 50) {
            best = search(xs -> {
                if (xs[0] < x.t + 30) return 1e12;
                Shot q = x.shoot(xs[0], xs[1], xs[2], xs[3]);
                return q.entered ? Math.abs(q.peAlt - x.aimAlt) + 10 * Math.sqrt(xs[1] * xs[1] + xs[2] * xs[2] + xs[3] * xs[3]) : 1e12;
            }, best, new double[]{60, 0.2, 0.2, 0.2}, 200, 1e-4);
            s = x.shoot(best[0], best[1], best[2], best[3]);
        }
        boolean ok = s.entered && s.peAlt > 0;
        double dv = Math.sqrt(best[1] * best[1] + best[2] * best[2] + best[3] * best[3]);
        String note = ok ? String.format("Correction %.2f m/s at the node; reaches %s's sphere of influence in %s, periapsis %.0f m above its surface.",
                dv, x.target.name, duration(s.arrive - best[0]), s.peAlt)
                : String.format("No correction found: the best path passes %.1f km from %s.", s.miss / 1000, x.target.name);
        return new Plan(ok, best[0], best[1], best[2], best[3], s.arrive, s.peAlt, s.peTime, s.miss / 1000, Double.NaN, x.evaluations, note);
    }

    /**
     * A correction's score: in, by how far the periapsis is from the aim on a log scale (Dec 10:
     * off/(1+off) is flat far from the aim, so a correction to Neptune left the periapsis 582 km out
     * and called it 0.00 m/s); a miss always worse; plus the delta-v.
     */
    private static double corrCost(Ctx x, double[] xs) {
        Shot q = x.shoot(xs[0], xs[1], xs[2], xs[3]);
        double c = q.entered ? Math.log1p(Math.abs(q.peAlt - x.aimAlt) / x.target.radius) : 20 + q.cost;
        return c + 0.02 * Math.sqrt(xs[1] * xs[1] + xs[2] * xs[2] + xs[3] * xs[3]);
    }

    private static Plan fail(String why) {
        return new Plan(false, Double.NaN, 0, 0, 0, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, 0, why);
    }

    /**
     * The velocity at r (about a body of parameter mu) on the hyperbola that leaves with excess speed
     * vInf along the unit direction out, in the plane of r and out, closest to vOld; null if none.
     * In that plane, with f the true anomaly at r and f_inf = acos(-1/e) the asymptote's: f = f_inf
     * - angle(r, out); r = p / (1 + e cos f), e^2 = 1 + p vInf^2 / mu; solved for p.
     */
    static D3 ejection(double mu, D3 r, D3 out, double vInf, D3 vOld) {
        double rm = r.length();
        D3 ur = r.scale(1 / rm);
        D3 side = out.sub(ur.scale(out.dot(ur)));
        if (side.length() < 1e-6) return null; // straight out along r
        D3 u2 = side.normalize();
        double theta = Math.atan2(out.dot(u2), out.dot(ur)); // (0, pi)
        java.util.function.DoubleUnaryOperator g = pp -> {
            double e = Math.sqrt(1 + pp * vInf * vInf / mu);
            double f = Math.acos(-1 / e) - theta;
            return pp / (1 + e * Math.cos(f)) - rm;
        };
        // roots on a log grid of p, each closed in by bisection; keep the one needing the least change
        D3 bestV = null;
        double bestDv = Double.POSITIVE_INFINITY;
        double lo = 1e-3 * rm, prev = g.applyAsDouble(lo);
        for (int i = 1; i <= 120; i++) {
            double hi = lo * Math.pow(1e7, 1.0 / 120), gh = g.applyAsDouble(hi);
            if (Double.isFinite(prev) && Double.isFinite(gh) && prev * gh <= 0) {
                double a = lo, b = hi, ga = prev;
                for (int k = 0; k < 60; k++) {
                    double m = 0.5 * (a + b), gm = g.applyAsDouble(m);
                    if (ga * gm <= 0) b = m; else { a = m; ga = gm; }
                }
                double pp = 0.5 * (a + b), e = Math.sqrt(1 + pp * vInf * vInf / mu);
                double f = Math.acos(-1 / e) - theta, h = Math.sqrt(mu * pp);
                D3 v = ur.scale(mu / h * e * Math.sin(f)).add(u2.scale(h / rm));
                double dv = v.sub(vOld).length();
                if (dv < bestDv) { bestDv = dv; bestV = v; }
            }
            lo = hi;
            prev = gh;
        }
        return bestV;
    }

    /** Hohmann excess speed leaving home's orbit for target's (both round the same parent; + outward). */
    public static double hohmannExcess(SolarSystem sys, SolarSystem.Body home, SolarSystem.Body target) {
        double mu = home.parent.mu, r1 = home.orbit.a(), r2 = target.orbit.a();
        double vT = Math.sqrt(mu * (2 / r1 - 2 / (r1 + r2)));
        return vT - Math.sqrt(mu / r1);
    }

    /** Time from a periapsis at rp to home's SOI on a hyperbola with excess speed vInf. */
    static double escapeTime(SolarSystem.Body home, double rp, double vInf) {
        double mu = home.mu;
        double v = Math.sqrt(vInf * vInf + 2 * mu / rp);
        Orbit h = Orbit.of(mu, new D3(rp, 0, 0), new D3(0, 0, v));
        // true anomaly at the SOI radius: r = p / (1 + e cos f)
        double c = (h.p / home.soi - 1) / h.e;
        if (c < -1 || c > 1) return 0;
        double f = Math.acos(c);
        double dt = h.timeToTrueAnomaly(f);
        return Double.isFinite(dt) ? dt : 0;
    }

    static double synodic(double p1, double p2) {
        return 1.0 / Math.abs(1.0 / p1 - 1.0 / p2);
    }

    /** Vis-viva prograde burn at tb: to the Hohmann escape speed (sibling) or up to the target's distance (child). */
    static double guessPrograde(Ctx x, double tb) {
        Kepler.State s = Kepler.propagate(x.home.mu, x.r0, x.v0, tb - x.t);
        double r = s.r().length(), v = s.v().length();
        double want;
        if (x.target.parent == x.home) {
            double ra = x.target.orbit.a();
            want = Math.sqrt(x.home.mu * (2 / r - 2 / (r + ra)));
        } else {
            want = Math.sqrt(x.vInf * x.vInf + 2 * x.home.mu / r);
        }
        return want - v;
    }

    /** A minimal pattern search: tries +-scale on each coordinate, halves the steps when nothing helps. */
    static double[] search(java.util.function.ToDoubleFunction<double[]> f, double[] start, double[] scale, int rounds, double minShare) {
        double[] p = start.clone(), s = scale.clone();
        double best = f.applyAsDouble(p);
        double[] s0 = scale.clone();
        for (int r = 0; r < rounds; r++) {
            boolean better = false;
            for (int i = 0; i < p.length; i++) {
                if (s[i] <= 0) continue;
                for (int sign = -1; sign <= 1; sign += 2) {
                    double[] q = p.clone();
                    q[i] += sign * s[i];
                    double c = f.applyAsDouble(q);
                    if (c < best) { best = c; p = q; better = true; break; }
                }
            }
            if (!better) {
                boolean any = false;
                for (int i = 0; i < s.length; i++) { s[i] *= 0.5; if (s[i] > s0[i] * minShare) any = true; }
                if (!any) break;
            }
        }
        return p;
    }

    public static String duration(double s) {
        if (!Double.isFinite(s)) return "?";
        long m = Math.round(s / 60);
        return m >= 60 ? String.format("%dh %02dm", m / 60, m % 60) : m + " min";
    }

    /** One planning problem. */
    static final class Ctx {
        final SolarSystem sys;
        final SolarSystem.Body home, target;
        final double t, aimAlt;
        final D3 r0, v0; // canonical, relative to home
        int evaluations;
        double vInf; // planned excess speed leaving home (siblings)
        double dvRef = 1; // the size of a plain burn there, to weigh delta-v against a miss
        boolean fromParent; // a transfer from an orbit round the Sun to a planet (not a correction)
        boolean down; // from a moon to its planet (Dec 10)
        boolean tiltedOrbit; // the craft's orbit is tilted over 10 degrees against the moon's (Dec 10)
        boolean tiltedChild; // use Lambert seeds (tilted, and the plain search failed; Dec 10)
        D3 outOverride; // the way out of home's sphere of influence from a Lambert window (Dec 10), or null
        double esc; // down: time from the burn to the edge of the moon's sphere of influence

        /** +1 to a sibling further out (leave along home's motion), -1 to one further in (Dec 5: the Nether). */
        double outward() {
            return target.orbit != null && home.orbit != null && target.parent == home.parent && target.orbit.a() < home.orbit.a() ? -1 : 1;
        }

        /** The stand-in score: a miss well inside the target's sphere of influence is as good as a hit; then the cheapest. */
        double scoreMiss(double[] q) {
            if (down) {
                // how far the periapsis round the planet is from the aim, in planet radii
                double off = downOff(q[0], q[1], q[2], q[3]);
                return off / target.radius + 0.5 * Math.sqrt(q[1] * q[1] + q[2] * q[2] + q[3] * q[3]) / dvRef;
            }
            double miss = missOnly(q[0], q[1], q[2], q[3]);
            double dv = Math.sqrt(q[1] * q[1] + q[2] * q[2] + q[3] * q[3]);
            return Math.max(0, miss - 0.5 * target.soi) / target.soi + 0.5 * dv / dvRef;
        }

        /** A copy for one search running beside others (the settings, not the count). */
        Ctx copy() {
            Ctx c = new Ctx(sys, home, target, t, r0, v0, aimAlt);
            c.vInf = vInf; c.dvRef = dvRef; c.fromParent = fromParent; c.down = down; c.tiltedOrbit = tiltedOrbit;
            c.tiltedChild = tiltedChild; c.outOverride = outOverride; c.esc = esc;
            return c;
        }

        Ctx(SolarSystem sys, SolarSystem.Body home, SolarSystem.Body target, double t, D3 r0, D3 v0, double aimAlt) {
            this.sys = sys; this.home = home; this.target = target; this.t = t; this.r0 = r0; this.v0 = v0; this.aimAlt = aimAlt;
        }

        /** Down: |periapsis round the planet - aim| (m) once out of the moon's SOI; large if it never leaves. */
        double downOff(double tb, double pro, double nrm, double rad) {
            evaluations++;
            SolarSystem.State s = afterNode(tb, pro, nrm, rad);
            Orbit o = Orbit.of(home.mu, s.relR(), s.relV());
            if (o.closed() && o.ra < home.soi) return 1e3 * target.radius * (1 + (home.soi - o.ra) / home.soi);
            double c = (o.p / home.soi - 1) / o.e;
            double f = Math.acos(Math.max(-1, Math.min(1, c)));
            double dt = o.timeToTrueAnomaly(f);
            if (!Double.isFinite(dt)) return 1e3 * target.radius;
            s = s.coast(dt).rebase(target);
            Orbit about = Orbit.of(target.mu, s.relR(), s.relV());
            return Math.abs(about.rp - target.radius - aimAlt);
        }

        /** The craft's canonical state just after the node. */
        SolarSystem.State afterNode(double tb, double pro, double nrm, double rad) {
            Kepler.State at = Kepler.propagate(home.mu, r0, v0, Math.max(0, tb - t));
            D3 dv = Maneuver.dvInertial(at, pro, nrm, rad);
            return SolarSystem.State.fromRelative(Math.max(tb, t), home, at.r(), at.v().add(dv));
        }

        /** How long to look after the node. */
        double horizon() {
            if (home.parent == null && !fromParent) {
                // a correction: this trip only; but at least a slow (Hohmann) trip from here in or out
                // to the target's distance (Dec 10: from Pluto in to the Overworld is ~100 h, while 0.6
                // of the Overworld's year is a few hours)
                double am = 0.5 * (r0.length() + target.orbit.a());
                return Math.max(0.6 * target.orbit.period(), 1.2 * Math.PI * Math.sqrt(am * am * am / home.mu));
            }
            if (down) return 2 * esc + 0.25 * home.orbit.period() + 600; // only the way out of the moon's SOI matters
            if (target.parent == home) return 3 * Math.PI * Math.sqrt(Math.pow(target.orbit.a(), 3) / home.mu) + 600;
            double a = 0.5 * (home.orbit.a() + target.orbit.a());
            return 1.6 * Math.PI * Math.sqrt(a * a * a / home.parent.mu) + 4 * 3600;
        }

        /**
         * Closest approach to the target's centre (m), ignoring the target's gravity: coast about home
         * until its SOI is left (siblings), then plain Kepler about the parent; sampled, then refined.
         */
        double missOnly(double tb, double pro, double nrm, double rad) {
            evaluations++;
            SolarSystem.State s = afterNode(tb, pro, nrm, rad);
            SolarSystem.Body centre = target.parent; // the body both paths are about for the miss
            double end = s.t() + horizon();
            if (target.parent != home) {
                // leave home's sphere of influence first (two-body about home)
                Orbit o = Orbit.of(home.mu, s.relR(), s.relV());
                if (o.closed() && o.ra < home.soi) return 1e12 + (home.soi - o.ra); // never leaves
                double c = (o.p / home.soi - 1) / o.e;
                double f = Math.acos(Math.max(-1, Math.min(1, c)));
                double dt = o.timeToTrueAnomaly(f);
                if (!Double.isFinite(dt)) return 1e12;
                s = s.coast(dt).rebase(home.parent);
            } else {
                Orbit o = Orbit.of(home.mu, s.relR(), s.relV());
                double ra = o.closed() ? o.ra : Double.POSITIVE_INFINITY;
                double need = target.orbit.a() - target.soi;
                if (ra < need) return 1e11 + (need - ra);
            }
            return closest(s, end);
        }

        /** Closest approach (m) to the target's centre of a coast about the target's parent from s until end. */
        double closest(SolarSystem.State s, double end) {
            SolarSystem.Body centre = target.parent;
            // sample the distance to the target, then refine round the best sample
            int n = 240;
            double h = (end - s.t()) / n, bestD = Double.POSITIVE_INFINITY, bestT = s.t();
            for (int i = 0; i <= n; i++) {
                double tt = s.t() + i * h;
                double d = dist(s, centre, tt);
                if (d < bestD) { bestD = d; bestT = tt; }
            }
            double lo = Math.max(s.t(), bestT - h), hi = Math.min(end, bestT + h);
            for (int k = 0; k < 40; k++) {
                double m1 = lo + (hi - lo) / 3, m2 = hi - (hi - lo) / 3;
                if (dist(s, centre, m1) < dist(s, centre, m2)) hi = m2; else lo = m1;
            }
            return dist(s, centre, 0.5 * (lo + hi));
        }

        private double dist(SolarSystem.State s, SolarSystem.Body centre, double tt) {
            Kepler.State k = Kepler.propagate(centre.mu, s.r().sub(centre.position(s.t())), s.v().sub(centre.velocity(s.t())), tt - s.t());
            D3 craft = k.r().add(centre.position(tt));
            return craft.sub(target.position(tt)).length();
        }

        /** The full patched-conic coast after the node: does it enter the target's SOI, and where is the periapsis. */
        Shot shoot(double tb, double pro, double nrm, double rad) {
            evaluations++;
            SolarSystem.State s = afterNode(tb, pro, nrm, rad);
            double end = s.t() + horizon();
            double miss = Double.POSITIVE_INFINITY;
            List<SolarSystem.State> sw = new ArrayList<>();
            int guard = 0;
            while (s.t() < end && guard++ < 4000) {
                // small steps near bodies, bigger ones about the Sun
                double step = s.ref().parent == null ? 120 : 20;
                if (target.parent == s.ref()) {
                    // near the target's sphere of influence, steps short enough not to jump a grazing
                    // pass through its edge (Nov 30: plans settled 15.5 km out, exactly on Mars's edge,
                    // the crossing hidden inside a 120 s step)
                    double gap = s.r().sub(target.position(s.t())).length() - target.soi;
                    double rel = Math.max(0.5, s.v().sub(target.velocity(s.t())).length());
                    step = Math.max(2, Math.min(step, 0.5 * Math.max(0, gap) / rel));
                }
                sw.clear();
                SolarSystem.State n = sys.coast(s, Math.min(step, end - s.t()), step, 0.05, sw);
                for (SolarSystem.State w : sw) {
                    if (w.ref() == target) {
                        Orbit o = Orbit.of(target.mu, w.relR(), w.relV());
                        double peAlt = o.rp - target.radius;
                        double tp = o.timeToPeriapsis();
                        // moving away already (periapsis passed): the entry point is the closest
                        if (!Double.isFinite(tp)) { peAlt = w.relR().length() - target.radius; tp = 0; }
                        // any entry scores below any miss (under 1): a grazing entry with a far periapsis
                        // must still beat passing just outside (Nov 30: that cost more, so plans
                        // settled exactly on the edge of Mars's sphere of influence and never got in)
                        double off = Math.abs(peAlt - aimAlt) / target.radius;
                        double cost = off / (1 + off);
                        return new Shot(cost, true, w.t(), peAlt, w.t() + tp, w.relR().length());
                    }
                }
                if (n.relR().length() < n.ref().radius) {
                    if (n.ref() == target) return new Shot(0.99, true, n.t(), -1, n.t(), 0);
                    return new Shot(1e6, false, Double.NaN, Double.NaN, Double.NaN, miss); // crashed into something else
                }
                miss = Math.min(miss, n.r().sub(target.position(n.t())).length());
                s = n;
            }
            // missed: how far outside the target's SOI it passed, in target radii, plus a constant so any hit is better
            return new Shot(1 + Math.max(0, miss - target.soi) / target.soi, false, Double.NaN, Double.NaN, Double.NaN, miss);
        }
    }
}
