package com.spacemod.orbit;

/**
 * Lambert's problem (Dec 10): the path about a body of parameter mu from r1 to r2 taking tof
 * seconds, single revolution, by universal variables with bisection on psi (Vallado's method).
 * longWay: the transfer angle is over 180 degrees (the other way round). Returns {v1, v2}, or
 * null if there is no solution (r1 and r2 exactly opposite or the same, or no convergence).
 * Used to seed plans to a moon from an orbit tilted against the moon's (Saturn -> Miranda arrives
 * at Uranus 132 degrees off Miranda's plane), where a plain prograde burn never meets it.
 */
public final class Lambert {
    private Lambert() {}

    public static D3[] solve(double mu, D3 r1, D3 r2, double tof, boolean longWay) {
        double r1n = r1.length(), r2n = r2.length();
        double cosNu = r1.dot(r2) / (r1n * r2n);
        double A = (longWay ? -1 : 1) * Math.sqrt(r1n * r2n * (1 + cosNu));
        if (Math.abs(A) < 1e-9 * (r1n + r2n) || !(tof > 0)) return null;
        double psi = 0, lo = -4 * Math.PI * Math.PI, hi = 4 * Math.PI * Math.PI;
        double y = 0;
        for (int i = 0; i < 300; i++) {
            double c2 = c2(psi), c3 = c3(psi);
            y = r1n + r2n + A * (psi * c3 - 1) / Math.sqrt(c2);
            if (y < 0) { lo = psi; psi = 0.5 * (lo + hi); continue; } // too low: y must be positive
            double chi = Math.sqrt(y / c2);
            double t = (chi * chi * chi * c3 + A * Math.sqrt(y)) / Math.sqrt(mu);
            if (Math.abs(t - tof) < 1e-7 * tof) break;
            if (t <= tof) lo = psi; else hi = psi;
            psi = 0.5 * (lo + hi);
            if (i == 299) return null;
        }
        double f = 1 - y / r1n, g = A * Math.sqrt(y / mu), gdot = 1 - y / r2n;
        if (Math.abs(g) < 1e-12) return null;
        D3 v1 = r2.sub(r1.scale(f)).scale(1 / g);
        D3 v2 = r2.scale(gdot).sub(r1).scale(1 / g);
        return new D3[]{v1, v2};
    }

    private static double c2(double psi) {
        if (psi > 1e-6) return (1 - Math.cos(Math.sqrt(psi))) / psi;
        if (psi < -1e-6) return (1 - Math.cosh(Math.sqrt(-psi))) / psi;
        return 0.5;
    }

    private static double c3(double psi) {
        if (psi > 1e-6) { double s = Math.sqrt(psi); return (s - Math.sin(s)) / (s * s * s); }
        if (psi < -1e-6) { double s = Math.sqrt(-psi); return (Math.sinh(s) - s) / (s * s * s); }
        return 1.0 / 6;
    }
}
