package com.spacemod.orbit;

/**
 * Maneuver math (pure Java): the orbit-relative directions and a planned burn ("maneuver node").
 *
 * Directions at a state (r, v) in the planet's inertial frame, as in KSP:
 *   prograde  = v / |v|                     retrograde  = -prograde
 *   normal    = (r x v) / |r x v|           antinormal  = -normal      (orbit's angular momentum)
 *   radial    = prograde x normal           radial-in   = -radial      (outwards, in the orbit plane)
 *
 * A node is a time and a delta-v in those three directions, taken at the node. The preview
 * treats the burn as instantaneous: the velocity changes by dv at the node time. A real burn
 * of finite length t_b (centred on the node) is spread over an arc of the orbit, so the result
 * differs; {@link #previewWarning} says when that is likely to matter.
 */
public final class Maneuver {
    private Maneuver() {}

    public record Frame(D3 prograde, D3 normal, D3 radial) {
        public D3 toInertial(double pro, double nrm, double rad) {
            return prograde.scale(pro).add(normal.scale(nrm)).add(radial.scale(rad));
        }
    }

    public static Frame frame(Kepler.State s) {
        D3 pro = s.v().normalize();
        D3 h = s.r().cross(s.v());
        D3 nrm = h.lengthSq() < 1e-18 ? perpendicular(pro) : h.normalize();
        D3 rad = pro.cross(nrm).normalize();
        return new Frame(pro, nrm, rad);
    }

    private static D3 perpendicular(D3 d) {
        D3 a = Math.abs(d.y()) < 0.9 ? new D3(0, 1, 0) : new D3(1, 0, 0);
        return d.cross(a).normalize();
    }

    /** State at the node (t_node seconds after state s, along the coasting orbit). */
    public static Kepler.State atNode(double mu, Kepler.State s, double dtToNode) {
        return Kepler.propagate(mu, s.r(), s.v(), Math.max(0.0, dtToNode));
    }

    /** The node's delta-v as an inertial vector, from components in the orbit frame at the node. */
    public static D3 dvInertial(Kepler.State atNode, double pro, double nrm, double rad) {
        return frame(atNode).toInertial(pro, nrm, rad);
    }

    /** Instantaneous burn: the state just after the node. */
    public static Kepler.State apply(Kepler.State atNode, D3 dv) {
        return new Kepler.State(atNode.r(), atNode.v().add(dv));
    }

    /** Seconds of full thrust for a delta-v at a given acceleration (constant mass: no fuel yet). */
    public static double burnTime(double dv, double accel) {
        return accel > 1e-9 ? dv / accel : Double.POSITIVE_INFINITY;
    }

    /** Inclination of an orbit to the equator (radians), 0 for equatorial prograde. */
    public static double inclination(Kepler.State s) {
        D3 h = s.r().cross(s.v());
        double l = h.length();
        // pole is +Y; prograde = turning the same way as the planet (D3.turnY), i.e. h along -Y
        return l < 1e-12 ? 0.0 : Math.acos(Math.max(-1, Math.min(1, -h.y() / l)));
    }

    /**
     * A warning for the instantaneous preview, or null when the burn is short enough. The burn
     * covers an arc of about 360 * t_b / period degrees. Measured against a simulated finite burn
     * held fixed along the node direction (tools/orbit-tests ManeuverTest): a 4 deg arc moved the
     * new apoapsis by under 0.1% of the change, 17 deg by about 1%, 84 deg by over 20%.
     */
    public static String previewWarning(double burnSeconds, double periodSeconds) {
        if (!Double.isFinite(burnSeconds)) return "No thrust: the burn can't be done.";
        if (!Double.isFinite(periodSeconds) || periodSeconds <= 0) {
            return burnSeconds > 10 ? String.format("Instant-burn preview; the real burn takes %.0f s.", burnSeconds) : null;
        }
        double arc = 360.0 * burnSeconds / periodSeconds;
        if (arc < 5.0) return null;
        if (arc < 20.0) return String.format("Instant-burn preview: burn spans %.0f deg of orbit, result approximate. Start at T-%.0f s.", arc, burnSeconds / 2);
        return String.format("Instant-burn preview is unreliable: burn spans %.0f deg of orbit. Split it into smaller burns.", arc);
    }
}
