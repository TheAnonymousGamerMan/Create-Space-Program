package com.spacemod.orbit;

import java.util.ArrayList;
import java.util.List;

/**
 * The conic a position and velocity are on (two-body, planet-centred, inertial), with what the
 * flight displays need: apsides, the times to reach them, and where the path meets the ground.
 */
public final class Orbit {
    public final double mu;
    public final D3 r, v;
    /** Specific orbital energy (J/kg): negative = bound. */
    public final double energy;
    /** Semi-major axis (m); infinite for a parabola, negative for a hyperbola. */
    public final double a;
    public final double e;
    /** Semi-latus rectum (m). */
    public final double p;
    /** Periapsis and apoapsis radius (m); apoapsis is infinite for open orbits. */
    public final double rp, ra;
    /** Orbital plane: P towards periapsis (or the current position when circular), Q 90 degrees ahead. */
    public final D3 pHat, qHat, hHat;
    /** True anomaly now (radians, from periapsis, in (-pi, pi]). */
    public final double nu;

    private Orbit(double mu, D3 r, D3 v) {
        this.mu = mu;
        this.r = r;
        this.v = v;
        double rm = r.length();
        D3 h = r.cross(v);
        double hm = h.length();
        this.energy = v.lengthSq() / 2.0 - mu / rm;
        D3 eVec = v.cross(h).scale(1.0 / mu).sub(r.scale(1.0 / rm));
        double ecc = eVec.length();
        this.e = ecc;
        this.p = hm * hm / mu;
        this.a = Math.abs(energy) < 1e-12 ? Double.POSITIVE_INFINITY : -mu / (2.0 * energy);
        this.rp = p / (1.0 + ecc);
        this.ra = ecc < 1.0 ? p / (1.0 - ecc) : Double.POSITIVE_INFINITY;
        if (hm < 1e-9) {
            // radial (straight up/down) motion: a degenerate conic; use the position direction
            this.hHat = perpendicular(r.normalize());
        } else {
            this.hHat = h.scale(1.0 / hm);
        }
        this.pHat = ecc > 1e-9 ? eVec.scale(1.0 / ecc) : r.normalize();
        this.qHat = hHat.cross(pHat);
        this.nu = Math.atan2(r.dot(qHat), r.dot(pHat));
    }

    public static Orbit of(double mu, D3 r, D3 v) {
        return new Orbit(mu, r, v);
    }

    public static Orbit of(double mu, Kepler.State s) {
        return new Orbit(mu, s.r(), s.v());
    }

    private static D3 perpendicular(D3 u) {
        D3 t = Math.abs(u.y()) < 0.9 ? new D3(0, 1, 0) : new D3(1, 0, 0);
        return u.cross(t).normalize();
    }

    public boolean closed() {
        return e < 1.0;
    }

    /** Orbital period (s), or NaN for open orbits. */
    public double period() {
        return closed() ? 2.0 * Math.PI * Math.sqrt(a * a * a / mu) : Double.NaN;
    }

    /** Radius at true anomaly f. */
    public double radiusAt(double f) {
        return p / (1.0 + e * Math.cos(f));
    }

    /** Position (inertial) at true anomaly f. */
    public D3 positionAt(double f) {
        double rr = radiusAt(f);
        return pHat.scale(rr * Math.cos(f)).add(qHat.scale(rr * Math.sin(f)));
    }

    /** Mean anomaly for a true anomaly (elliptic or hyperbolic). */
    private double meanAnomaly(double f) {
        if (e < 1.0) {
            double ea = 2.0 * Math.atan(Math.sqrt((1.0 - e) / (1.0 + e)) * Math.tan(f / 2.0));
            return ea - e * Math.sin(ea);
        }
        double x = Math.sqrt((e - 1.0) / (e + 1.0)) * Math.tan(f / 2.0);
        x = Math.max(-1.0 + 1e-15, Math.min(1.0 - 1e-15, x));
        double fh = 2.0 * atanh(x);
        return e * Math.sinh(fh) - fh;
    }

    private static double atanh(double x) {
        return 0.5 * Math.log((1.0 + x) / (1.0 - x));
    }

    private double meanMotion() {
        double aa = Math.abs(a);
        return Math.sqrt(mu / (aa * aa * aa));
    }

    /**
     * Seconds until the body reaches true anomaly f (going forward), or NaN if it never will
     * (an open orbit already past it, or f beyond a hyperbola's asymptote).
     */
    public double timeToTrueAnomaly(double f) {
        if (Math.abs(e - 1.0) < 1e-9 || !Double.isFinite(a)) return parabolicTime(f);
        if (e < 1.0) {
            double m0 = meanAnomaly(nu), m1 = meanAnomaly(f);
            double dm = m1 - m0;
            dm -= 2.0 * Math.PI * Math.floor(dm / (2.0 * Math.PI));
            return dm / meanMotion();
        }
        double limit = Math.acos(-1.0 / e);
        if (Math.abs(f) >= limit) return Double.NaN;
        double dt = (meanAnomaly(f) - meanAnomaly(nu)) / meanMotion();
        return dt >= 0 ? dt : Double.NaN;
    }

    /** Barker's equation for (near-)parabolic orbits. */
    private double parabolicTime(double f) {
        if (Math.abs(f) >= Math.PI) return Double.NaN;
        double k = Math.sqrt(p * p * p / mu) / 2.0;
        double d0 = Math.tan(nu / 2.0), d1 = Math.tan(f / 2.0);
        double dt = k * ((d1 + d1 * d1 * d1 / 3.0) - (d0 + d0 * d0 * d0 / 3.0));
        return dt >= 0 ? dt : Double.NaN;
    }

    public double timeToPeriapsis() {
        if (e < 1e-6) return Double.NaN; // circular: no periapsis to speak of
        return timeToTrueAnomaly(0.0);
    }

    public double timeToApoapsis() {
        if (!closed() || e < 1e-6) return Double.NaN;
        return timeToTrueAnomaly(Math.PI);
    }

    /** Where and when the path first comes down to radius rSurface. */
    public record Impact(double time, D3 position, double trueAnomaly) {}

    /** The first time (>= 0) the path reaches rSurface going down, or null if it never does. */
    public Impact impact(double rSurface) {
        double rNow = r.length();
        if (rNow <= rSurface) return new Impact(0.0, r, nu);
        if (rp >= rSurface) return null;
        if (e < 1e-12) return null;
        boolean radial = r.cross(v).length() < 1e-7 * rNow * Math.max(v.length(), 1e-9);
        if (radial || Math.abs(e - 1.0) < 1e-6) return numericImpact(rSurface);
        double c = (p / rSurface - 1.0) / e;
        if (c > 1.0) return null;
        double fs = Math.acos(Math.max(-1.0, c));
        double fIn = -fs; // inbound crossing (radius decreasing)
        double dt = timeToTrueAnomaly(fIn);
        if (!Double.isFinite(dt)) return null;
        return new Impact(dt, positionAt(fIn), fIn);
    }

    /** Degenerate (straight up/down, or parabolic) paths: step along and bisect. */
    private Impact numericImpact(double rSurface) {
        double step = Math.max(0.05, 0.02 * r.length() / Math.max(v.length(), Math.sqrt(mu / r.length())));
        double t0 = 0, t1 = step;
        for (int i = 0; i < 200000; i++) {
            Kepler.State s1 = Kepler.propagate(mu, r, v, t1);
            if (s1.r().length() <= rSurface) {
                for (int k = 0; k < 60; k++) {
                    double tm = (t0 + t1) / 2;
                    if (Kepler.propagate(mu, r, v, tm).r().length() <= rSurface) t1 = tm; else t0 = tm;
                }
                Kepler.State hit = Kepler.propagate(mu, r, v, t1);
                return new Impact(t1, hit.r(), Math.atan2(hit.r().dot(qHat), hit.r().dot(pHat)));
            }
            if (s1.r().length() > 1e3 * rSurface) return null; // gone
            t0 = t1;
            t1 += step;
        }
        return null;
    }

    /**
     * Points along the path from now (inertial), for drawing: a full closed orbit, or up to the
     * impact, or until the radius exceeds maxRadius for open (or very wide) paths.
     */
    public List<D3> sample(int n, double rSurface, double maxRadius) {
        List<D3> out = new ArrayList<>(n + 1);
        Impact hit = impact(rSurface);
        double f0 = nu, f1;
        if (hit != null) {
            f1 = hit.trueAnomaly();
            if (closed()) {
                while (f1 < f0) f1 += 2.0 * Math.PI;
            } else if (f1 < f0) {
                return out;
            }
        } else if (closed() && ra <= maxRadius) {
            f1 = f0 + 2.0 * Math.PI;
        } else {
            // until leaving maxRadius
            double c = (p / maxRadius - 1.0) / Math.max(e, 1e-12);
            double fMax = c <= -1.0 ? Math.PI : c >= 1.0 ? 0.0 : Math.acos(c);
            if (closed()) {
                // a closed orbit poking out of the window: draw up to where it leaves
                f1 = fMax;
                while (f1 < f0) f1 += 2.0 * Math.PI;
            } else {
                f1 = Math.min(fMax, Math.acos(-1.0 / e) - 1e-6);
                if (f1 < f0) return out;
            }
        }
        for (int i = 0; i <= n; i++) {
            double f = f0 + (f1 - f0) * i / n;
            out.add(positionAt(f));
        }
        return out;
    }
}
