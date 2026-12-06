package com.spacemod.orbit;

/**
 * The capture burn for a plan that goes on past its first stop (Dec 6: one plan from Mars to Io
 * goes to Jupiter, is caught there, then plans on to Io). The craft comes into the first stop's
 * sphere of influence on an open path; the planner only plans from a closed orbit, so a burn at
 * periapsis (straight against the motion) closes it, into an ellipse whose apoapsis is at the
 * radius asked for (the next target's orbit makes the next leg cheap), or a circle when that is
 * below the periapsis.
 */
public final class Onward {
    private Onward() {}

    /** A burn: seconds from now, and its prograde delta-v (negative: retrograde). */
    public record Burn(double dt, double pro, double rp, double ra) {}

    /**
     * The capture burn for a craft at r, v (about a body of GM mu), into an orbit with apoapsis
     * raWanted (kept inside maxRa, the sphere of influence with a margin). Null if the path is
     * already closed and inside maxRa, NaN dt if periapsis is already behind.
     */
    public static Burn capture(double mu, D3 r, D3 v, double raWanted, double maxRa) {
        Orbit o = Orbit.of(mu, r, v);
        if (o.closed() && o.ra <= maxRa) return null;
        double rp = o.rp;
        double ra = Math.max(rp, Math.min(raWanted, maxRa));
        double vp = Math.sqrt(Math.max(0, o.energy * 2 + 2 * mu / rp)); // vis-viva at periapsis
        double vWanted = Math.sqrt(2 * mu * ra / (rp * (rp + ra)));
        double dt = o.timeToPeriapsis();
        if (o.e < 1e-6) dt = 0; // circular already (but too wide): any time
        return new Burn(dt, vWanted - vp, rp, ra);
    }

    /** The capture chosen at the first stop, with the next leg as it would go from after it (or null). */
    public record Choice(Burn burn, boolean toNext, TransferPlanner.Plan preview) {}

    /**
     * The capture for going on to next (a moon of via): into an ellipse reaching next's orbit when the
     * next leg then plans well from it (cheap: about 12 m/s plus 1 against 38 plus 27 for a circle at
     * Jupiter), else a circle at periapsis (always plans, sooner). Null if the path is already closed.
     */
    public static Choice choose(SolarSystem sys, SolarSystem.Body via, SolarSystem.Body next, double t, D3 r, D3 v, double aimAlt) {
        double maxRa = 0.8 * via.soi;
        if (next.parent == via) {
            Burn far = capture(via.mu, r, v, next.orbit.a(), maxRa);
            if (far == null) return null;
            if (Double.isFinite(far.dt())) {
                Kepler.State pe = Maneuver.atNode(via.mu, new Kepler.State(r, v), far.dt());
                D3 v2 = pe.v().add(Maneuver.dvInertial(pe, far.pro(), 0, 0));
                double tc = t + far.dt();
                TransferPlanner.Plan q = TransferPlanner.plan(sys, via, next, tc, pe.r(), v2, aimAlt);
                if (q.ok() && q.nodeTime() > tc + 10) return new Choice(far, true, q);
            }
        }
        Burn circle = capture(via.mu, r, v, 0, maxRa);
        return circle == null ? null : new Choice(circle, false, null);
    }
}
