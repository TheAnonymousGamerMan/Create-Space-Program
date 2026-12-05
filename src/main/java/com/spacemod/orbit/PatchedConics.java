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
 *     point = toLocal(r(t) - ref(t) + ref(t0) - home(t0))
 *
 * For patches about home itself that is simply the craft's position about home. The line is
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
    private static final double MAX_SAMPLE_STEP = 20.0, SOI_STEP = 5.0, SOI_TOL = 0.02;
    /**
     * After leaving for the Sun (or any body above home), how much more to draw: long enough to
     * reach Mars (a transfer takes 2-5 h; was 25 min before Mars, Nov 30).
     */
    private static final double OUTER_SECONDS = 43200.0; // Dec 2: was 20,000 s, shorter than some planned trips

    /**
     * horizon: seconds to look ahead; maxPatches: stop after this many legs (3 = e.g. home, Moon,
     * home again).
     */
    public static List<Patch> predict(SolarSystem sys, SolarSystem.Body home, double t, D3 rLocal, D3 vLocal,
                                      double horizon, int maxPatches) {
        List<Patch> out = new ArrayList<>();
        SolarSystem.State s = SolarSystem.State.fromRelative(t, home, home.fromLocal(rLocal), home.fromLocal(vLocal));
        double dt = Math.max(0.5, Math.min(MAX_SAMPLE_STEP, horizon / SAMPLES));
        double end = t + horizon;
        final double tNow = t;
        Leg leg = new Leg(s, home, t, tNow);
        leg.add(s, home); // where it starts (a periapsis right here isn't one ahead)
        List<SolarSystem.State> sw = new ArrayList<>();
        int guard = 0;
        while (s.t() < end - 1e-9 && guard++ < SAMPLES * 4) {
            sw.clear();
            SolarSystem.State n = sys.coast(s, Math.min(dt, end - s.t()), Math.min(dt, SOI_STEP), SOI_TOL, sw);
            for (SolarSystem.State x : sw) {
                leg.add(x, home);
                boolean outward = isAncestor(x.ref(), leg.ref);
                out.add(leg.finish(x.t(), outward ? End.ESCAPE : End.ENCOUNTER));
                if (out.size() >= maxPatches) return out;
                leg = new Leg(x, home, x.t(), tNow);
                leg.add(x, home);
                if (isAncestor(x.ref(), home)) end = Math.min(end, x.t() + OUTER_SECONDS);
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
        final D3 offset; // ref(t0) - home(t0), canonical
        final D3 refAt, homeThen;
        final List<D3> points = new ArrayList<>();
        double low = Double.POSITIVE_INFINITY, lowTime;
        D3 lowAt;
        double first = Double.NaN, lastAlt = Double.NaN;

        Leg(SolarSystem.State s, SolarSystem.Body home, double t0, double tNow) {
            this.ref = s.ref();
            this.t0 = t0;
            boolean above = isAncestor(ref, home);
            double held = above ? tNow : t0; // a body above home: where the map shows it now
            this.offset = ref.position(held).sub(home.position(held));
            this.refAt = home.toLocal(offset);
            this.homeThen = above ? home.toLocal(home.position(t0).sub(ref.position(t0)).add(offset)) : null;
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
