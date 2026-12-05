package com.spacemod.orbit;

/**
 * Two-body motion about a point mass with gravitational parameter mu (m^3/s^2), propagated with
 * universal variables (one formula for circles, ellipses, parabolas and hyperbolas). Exact apart
 * from floating-point error; no step size.
 */
public final class Kepler {
    private Kepler() {}

    /** A position and velocity (inertial, planet-centred; metres and m/s). */
    public record State(D3 r, D3 v) {}

    /** The state after dt seconds (dt may be negative). */
    public static State propagate(double mu, D3 r0, D3 v0, double dt) {
        if (dt == 0.0) return new State(r0, v0);
        double sqmu = Math.sqrt(mu);
        double r0m = r0.length();
        double rv = r0.dot(v0);
        double v2 = v0.lengthSq();
        double alpha = 2.0 / r0m - v2 / mu; // 1/a (negative for hyperbolas)

        // Solve F(chi) = 0, where F is the time equation. F'(chi) = r >= 0, so F only grows with chi
        // and a bracket [lo, hi] can always be found; Newton steps are kept inside it and replaced
        // by bisection when they leave it. Bare Newton ran away on nearly radial orbits (Nov 28: a
        // bubble anchor falling almost straight at the Overworld jumped to 3.4 Mm and its reference
        // body switched to the Sun; offline, 12% of such 10 s coasts went wrong, worst by 5e13 m).
        double s0 = Math.signum(dt);
        double lo = 0, hi = 0;
        double step0 = sqmu * Math.abs(dt) / r0m;
        double probe = Math.max(step0, 1e-9);
        for (int i = 0; i < 400; i++) {
            double fp = timeEq(s0 * probe, alpha, r0m, rv, sqmu, dt);
            if (s0 > 0 ? fp > 0 : fp < 0) break;
            if (s0 > 0) lo = probe; else hi = -probe;
            probe *= 2;
        }
        if (s0 > 0) hi = probe; else lo = -probe;
        double chi = Math.max(lo, Math.min(hi, s0 * step0));
        if (chi <= lo || chi >= hi) chi = 0.5 * (lo + hi);
        for (int i = 0; i < 200; i++) {
            double chi2 = chi * chi;
            double z = alpha * chi2;
            double c = stumpffC(z), s = stumpffS(z);
            double r = chi2 * c + rv / sqmu * chi * (1.0 - z * s) + r0m * (1.0 - z * c);
            double f = rv / sqmu * chi2 * c + (1.0 - alpha * r0m) * chi2 * chi * s + r0m * chi - sqmu * dt;
            if (f > 0) hi = chi; else lo = chi;
            double next = r > 0 ? chi - f / r : Double.NaN;
            if (!(next > lo && next < hi)) next = 0.5 * (lo + hi);
            double moved = Math.abs(next - chi);
            chi = next;
            if (moved < 1e-12 * Math.max(1.0, Math.abs(chi)) || hi - lo < 1e-14 * Math.max(1.0, Math.abs(chi))) break;
        }

        double c, s, z;
        double chi2 = chi * chi;
        z = alpha * chi2;
        c = stumpffC(z);
        s = stumpffS(z);
        double f = 1.0 - chi2 / r0m * c;
        double g = dt - chi2 * chi / sqmu * s;
        D3 r1 = r0.scale(f).add(v0.scale(g));
        double r1m = r1.length();
        double fdot = sqmu / (r1m * r0m) * (z * s - 1.0) * chi;
        double gdot = 1.0 - chi2 / r1m * c;
        D3 v1 = r0.scale(fdot).add(v0.scale(gdot));
        return new State(r1, v1);
    }

    /** The universal-variable time equation (zero at the right chi). */
    private static double timeEq(double chi, double alpha, double r0m, double rv, double sqmu, double dt) {
        double chi2 = chi * chi, z = alpha * chi2;
        return rv / sqmu * chi2 * stumpffC(z) + (1.0 - alpha * r0m) * chi2 * chi * stumpffS(z) + r0m * chi - sqmu * dt;
    }

    static double stumpffC(double z) {
        if (z > 1e-6) return (1.0 - Math.cos(Math.sqrt(z))) / z;
        if (z < -1e-6) return (Math.cosh(Math.sqrt(-z)) - 1.0) / -z;
        return 0.5 - z / 24.0 + z * z / 720.0;
    }

    static double stumpffS(double z) {
        if (z > 1e-6) {
            double sz = Math.sqrt(z);
            return (sz - Math.sin(sz)) / (sz * sz * sz);
        }
        if (z < -1e-6) {
            double sz = Math.sqrt(-z);
            return (Math.sinh(sz) - sz) / (sz * sz * sz);
        }
        return 1.0 / 6.0 - z / 120.0 + z * z / 5040.0;
    }

    /** Gravity-only acceleration at r. */
    public static D3 gravity(double mu, D3 r) {
        double rm = r.length();
        return r.scale(-mu / (rm * rm * rm));
    }
}
