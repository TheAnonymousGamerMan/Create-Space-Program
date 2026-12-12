package com.spacemod.orbit;

import java.util.ArrayList;
import java.util.List;

/**
 * Where a coasting craft goes across spheres of influence (KSP-style patched conics), for the map.
 *
 * Starting from a state about the home body (its local inertial axes, as telemetry gives it), the
 * path is coasted with {@link SolarSystem#coast}, which switches reference body at each SOI
 * crossing. The result is a list of patches, one per reference body in turn. Each patch's points
 * are in the home body's local axes, relative to the home body, with the patch's own body held
 * where it is when the patch starts (KSP draws an encounter round the Moon "where the Moon will be"):
 *
 *     point = toLocal(r(t) - ref(t) + displayedOffset)
 *
 * At an encounter, add ref(t0) - previousRef(t0) to the previous displayed offset.
 * This keeps nested encounters attached even while the parent moves.
 * For the first patch that is simply the craft's position about home. The line is
 * continuous going into a patch about another body; coming back out of it there is a jump (the
 * other body has moved on meanwhile), as in KSP.
 *
 * A patch about a body above home (leaving the Moon for the Overworld) is drawn round that body
 * where it is now instead (ref(tNow) - home(tNow)): the map shows it there, and the orbit about
 * it is what matters (Nov 29: held where the Overworld would be 8 minutes later, seen from the
 * Moon, the orbit floated beside the Moon, far from the Overworld drawn on the map).
 */
public final class PatchedConics {
    private PatchedConics() {}

    public enum End { NONE, ENCOUNTER, ESCAPE, IMPACT }

    /**
     * One leg about one body. refAt: that body's centre for drawing (home local axes, relative to
     * home); pe / peAt / peTime: the lowest point of the leg above that body's surface (metres; its
     * position; the time, same clock as t), NaN / null if the leg never comes closer than where it
     * starts or ends. end: how the leg ends. homeThen: for a leg about a body above home (drawn
     * round that body where it is now), where home will be at the leg's start in that drawing (the
     * map shows a ghost of it there, so the jump from the leg before reads right); else null.
     */
    public record Patch(SolarSystem.Body ref, double t0, double t1, List<D3> points, D3 refAt,
                        double pe, D3 peAt, double peTime, End end, D3 homeThen) {}

    /** Samples per prediction (at most), and the longest step between them. */
    private static final int SAMPLES = 600;
    private static final double MAX_SAMPLE_STEP = 20.0, SOI_TOL = 0.02;
    private static final int GUARD = 20000;
    /**
     * After leaving for the Sun (or any body above home), how much more to draw: three quarters of
     * the orbit there, at most OUTER_MAX (Dec 10: it was 12 h, and a fixed 20 s step with a cap on
     * steps stopped it after about 13 h, so paths out to the giants, or Pluto -> Overworld's 105 h,
     * stopped half way across; was 25 min before Mars, Nov 30).
     */
    public static final double OUTER_MAX = 400 * 3600.0;

    /** Seconds to draw from x (just after leaving for a body above home) round that body. */
    static double outerSeconds(SolarSystem.State x) {
        Orbit o = Orbit.of(x.ref().mu, x.relR(), x.relV());
        return o.closed() ? Math.min(OUTER_MAX, Math.max(3600.0, 0.75 * o.period())) : OUTER_MAX;
    }

    /**
     * The next step (s), Dec 10: short near a sphere of influence the path could enter or leave
     * (never more than 0.4 of the time to reach its edge at the speed between them, so a grazing pass
     * isn't stepped over), a small turn of the path (5% of r / v) elsewhere, at most cap; at least
     * 0.5 s. Round the Sun far from any planet that is hours.
     */
    static double step(SolarSystem sys, SolarSystem.State s, double cap) {
        SolarSystem.Body ref = s.ref();
        D3 rel = s.relR(), vrel = s.relV();
        double r = rel.length(), v = Math.max(1e-3, vrel.length());
        double h = Math.min(cap, 0.05 * r / v);
        if (Double.isFinite(ref.soi)) h = Math.min(h, 0.4 * Math.max(0, ref.soi - r) / v + 0.5);
        for (SolarSystem.Body b : sys.bodies()) {
            if (b.parent != ref) continue;
            D3 d = s.r().sub(b.position(s.t()));
            double gap = d.length() - b.soi;
            double vb = Math.max(1e-3, s.v().sub(b.velocity(s.t())).length());
            h = Math.min(h, 0.4 * Math.max(0, gap) / vb + 0.5);
        }
        return Math.max(0.5, h);
    }

    /**
     * horizon: seconds to look ahead; maxPatches: stop after this many legs (3 = e.g. home, Moon,
     * home again).
     */
    public static List<Patch> predict(SolarSystem sys, SolarSystem.Body home, double t, D3 rLocal, D3 vLocal,
                                      double horizon, int maxPatches) {
        List<Patch> out = new ArrayList<>();
        SolarSystem.State s = SolarSystem.State.fromRelative(t, home, home.fromLocal(rLocal), home.fromLocal(vLocal));
        double dt = Math.max(0.5, Math.min(MAX_SAMPLE_STEP, horizon / SAMPLES)); // most between points about a planet
        double end = t + horizon;
        final double tNow = t;
        // once the path has gone up to a body above home (the Sun), later legs are drawn in that body's
        // frame as the map shows it now (Dec 10: the leg round Saturn after Jupiter -> Sun was held
        // relative to where Jupiter would be at the encounter, 10 h on, so it floated off the end of
        // the Sun leg by how far Jupiter moves in that time)
        SolarSystem.Body frame = null;
        Leg leg = new Leg(s, home, t, tNow, null, null);
        leg.add(s, home); // where it starts (a periapsis right here isn't one ahead)
        List<SolarSystem.State> sw = new ArrayList<>();
        int guard = 0;
        while (s.t() < end - 1e-9 && guard++ < GUARD) {
            sw.clear();
            // round the Sun, long steps where nothing is near (the line is smooth at 5% of r / v)
            double cap = s.ref().parent == null ? 4 * 3600.0 : dt;
            double h = Math.min(step(sys, s, cap), end - s.t());
            SolarSystem.State n = sys.coast(s, h, h, SOI_TOL, sw);
            for (SolarSystem.State x : sw) {
                leg.add(x, home);
                boolean outward = isAncestor(x.ref(), leg.ref);
                out.add(leg.finish(x.t(), outward ? End.ESCAPE : End.ENCOUNTER));
                if (out.size() >= maxPatches) return out;
                if (isAncestor(x.ref(), home) && (frame == null || isAncestor(x.ref(), frame))) frame = x.ref();
                leg = new Leg(x, home, x.t(), tNow, frame, leg);
                leg.add(x, home);
                if (isAncestor(x.ref(), home)) end = Math.max(end, x.t() + outerSeconds(x));
                else if (!outward) {
                    // into another body's sphere: once round it (or 12 h on the way through), not the
                    // whole long look-ahead round the Sun in small steps
                    Orbit oo = Orbit.of(x.ref().mu, x.relR(), x.relV());
                    end = Math.min(end, x.t() + (oo.closed() ? Math.min(43200.0, Math.max(600.0, oo.period())) : 43200.0));
                }
            }
            if (n.relR().length() < n.ref().radius) {
                leg.add(n, home);
                out.add(leg.finish(n.t(), End.IMPACT));
                return out;
            }
            leg.add(n, home);
            s = n;
        }
        out.add(leg.finish(s.t(), End.NONE));
        return out;
    }

    /** True if a is b's parent, grandparent... */
    private static boolean isAncestor(SolarSystem.Body a, SolarSystem.Body b) {
        for (SolarSystem.Body p = b.parent; p != null; p = p.parent) if (p == a) return true;
        return false;
    }

    private static final class Leg {
        final SolarSystem.Body ref;
        final double t0;
        final D3 offset; // displayed position of the reference body, canonical axes
        final D3 refAt, homeThen;
        final List<D3> points = new ArrayList<>();
        double low = Double.POSITIVE_INFINITY, lowTime;
        D3 lowAt;
        double first = Double.NaN, lastAlt = Double.NaN;

        Leg(SolarSystem.State s, SolarSystem.Body home, double t0, double tNow, SolarSystem.Body frame, Leg before) {
            this.ref = s.ref();
            this.t0 = t0;
            boolean above = isAncestor(ref, home);
            double held = above ? tNow : t0; // a body above home: where the map shows it now
            if (before != null && !isAncestor(ref, before.ref)) {
                // An encounter inherits the incoming leg's displayed centre.
                // In particular, Jupiter was already frozen on entry; do not
                // apply its orbital displacement again on entering Ganymede.
                this.offset = before.offset.add(ref.position(t0).sub(before.ref.position(t0)));
            } else if (!above && frame != null && ref != frame) {
                // after going up to frame: this body where it will be relative to frame, with frame where the map shows it now
                this.offset = ref.position(t0).sub(frame.position(t0)).add(frame.position(tNow)).sub(home.position(tNow));
            } else this.offset = ref.position(held).sub(home.position(held));
            this.refAt = home.toLocal(offset);
            // the ghost of home only on leaving home itself (Dec 10: after a flyby of Saturn the leg back
            // out round the Sun was given a "Jupiter when you leave" ghost too)
            this.homeThen = above && before != null && before.ref == home ? home.toLocal(home.position(t0).sub(ref.position(t0)).add(offset)) : null;
        }

        void add(SolarSystem.State s, SolarSystem.Body home) {
            D3 rel = s.r().sub(ref.position(s.t()));
            D3 p = home.toLocal(rel.add(offset));
            points.add(p);
            double alt = rel.length() - ref.radius;
            if (Double.isNaN(first)) first = alt;
            lastAlt = alt;
            if (alt < low) {
                low = alt;
                lowAt = p;
                lowTime = s.t();
            }
        }

        Patch finish(double t1, End end) {
            // a real periapsis lies inside the leg, not at either end of it
            boolean inside = low < first - 1e-6 && low < lastAlt - 1e-6;
            if (end == End.IMPACT) inside = false;
            return new Patch(ref, t0, t1, points, refAt, inside ? low : Double.NaN, inside ? lowAt : null,
                    inside ? lowTime : Double.NaN, end, homeThen);
        }
    }
}
