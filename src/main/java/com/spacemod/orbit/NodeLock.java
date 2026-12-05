package com.spacemod.orbit;

/**
 * Keeps a maneuver node far ahead at the same place on the orbit (Dec 5). A node is a time; a
 * plan's node can be hours and hundreds of orbits away (a Mars window), and the craft's orbit is
 * worked out again every tick from its real motion, so a period off by a hundredth of a percent
 * slid the node a good part of an orbit round from where it was planned ("the maneuver node
 * itself likes to move"), and the burn, its inertial delta-v fixed, would then have been made at
 * the wrong place. So while the node is well ahead its time is moved to when the craft next
 * passes the planned direction from the body's centre, on the orbit the craft has now, the pass
 * nearest the old time. Close to the node (within a quarter orbit, or 30 s) it is left alone.
 * Pure maths.
 */
public final class NodeLock {
    private NodeLock() {}

    /** Left alone within this many seconds of the node, or a quarter of an orbit if longer. */
    public static final double NEAR_SECONDS = 30.0;

    /**
     * The node's time moved to the pass of {@code dir} (a unit vector from the body's centre, in the
     * same frame as the state) nearest {@code nodeTime}, on the orbit through {@code s} at time
     * {@code t}; or {@code nodeTime} unchanged when the node is near, the orbit is open, or the pass
     * would be more than half an orbit away (something other than drift changed the orbit).
     */
    public static double relock(double mu, Kepler.State s, double t, double nodeTime, D3 dir) {
        if (dir == null || s == null || !(mu > 0)) return nodeTime;
        Orbit o = Orbit.of(mu, s.r(), s.v());
        if (!o.closed()) return nodeTime;
        double P = o.period(), ahead = nodeTime - t;
        if (!(P > 0) || !(ahead > Math.max(NEAR_SECONDS, 0.25 * P))) return nodeTime;
        double f = Math.atan2(dir.dot(o.qHat), dir.dot(o.pHat));
        double dt = o.timeToTrueAnomaly(f);
        if (!Double.isFinite(dt)) return nodeTime;
        double k = Math.rint((ahead - dt) / P);
        double nt = t + dt + k * P;
        if (Math.abs(nt - nodeTime) > 0.5 * P) return nodeTime;
        return nt;
    }
}
