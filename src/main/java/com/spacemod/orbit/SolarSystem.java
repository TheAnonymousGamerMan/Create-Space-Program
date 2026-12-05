package com.spacemod.orbit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The solar system: bodies on rails (patched conics), with their orbits, spins and spheres of
 * influence. Pure maths, no Minecraft.
 *
 * Canonical frame. Heliocentric, inertial, double precision. Its axes are the Overworld's
 * inertial axes (PlanetFrame, pole +Y, no axial tilt yet), so the ecliptic is the XZ plane.
 * Prograde motion carries +X towards +Z ({@link D3#turnY}); its angular momentum points along -Y
 * (the same convention as {@link Maneuver#inclination}). Time t = game ticks / 20 everywhere.
 *
 * Local frames. Each body's planet dimension uses its own local inertial frame (pole +Y, spinning
 * prograde about it). {@link Body#q} takes local axes to canonical axes: identity for the
 * Overworld; for the Moon it takes local +Y to its orbit pole, so its equator is its orbital plane
 * and the tidal lock stays exact.
 *
 * Scaling. GM = g R^2 per body (g = Sable's gravity in its dimension); Moon and Mars R = R_e / 2,
 * a_moon = 13.5 R_e; GM_sun = 8 GM_e (its surface gravity twice the Overworld's, the same in space
 * and on its surface, Dec 5); the Overworld's orbital period is the year (24,000 s, 20
 * solar days of 1,200 s). The Sun does not move (patched conics; its mass dominates).
 */
public final class SolarSystem {
    public static final double OVERWORLD_GRAVITY = 11.0; // Sable's default dimension gravity
    public static final double MOON_GRAVITY = 1.8;       // data/spacemod/dimension_physics/moon.json
    public static final double MOON_RADIUS_RATIO = 0.5;
    public static final double MOON_DISTANCE_RADII = 13.5;
    public static final double MOON_INCLINATION_DEG = 5.0;
    public static final double MOON_START_DEG = 150.0;
    /**
     * Mars (Nov 30): half the Overworld's circumference like the Moon, 0.38 of its gravity, its own
     * orbit round the Sun twice as far out (a year 2.83 Overworld years; was 1.5, but with the
     * lighter Sun of Dec 5 the two planets' spheres of influence would overlap), a solar day a little
     * longer (1,230 s), no axial tilt yet. Placed so the first Hohmann window from the Overworld
     * opens MARS_FIRST_WINDOW seconds into a new world.
     */
    public static final double MARS_GRAVITY = 4.2;       // data/spacemod/dimension_physics/mars.json
    public static final double MARS_RADIUS_RATIO = 0.5;
    public static final double MARS_DISTANCE_RATIO = 2.0; // of the Overworld's distance from the Sun
    public static final double MARS_SOLAR_DAY = 1230.0;
    public static final double MARS_FIRST_WINDOW = 3600.0;
    /**
     * The Sun's radius in Overworld radii: twice the Overworld's circumference (Nov 30, its surface
     * is a dimension, Planets.SUN). Was 10 (visual and impact radius only). Seen from the Overworld
     * it is about 1.4 degrees in radius (Dec 5, with the planets closer).
     */
    public static final double SUN_RADIUS_RATIO = 2.0;
    /**
     * The Nether (Dec 5): a planet in Venus's place, minecraft:the_nether made round (user: open
     * surface, the Overworld's size and gravity, Overworld-like air, no portals). Inside the
     * Overworld's orbit at a third of its distance: further out and the two spheres of influence
     * would overlap (each is about 0.44 of its orbit's radius round this light Sun). Its year is
     * about 0.19 Overworld years; a transfer window from the Overworld opens NETHER_FIRST_WINDOW
     * seconds into a new world.
     */
    public static final double NETHER_GRAVITY = OVERWORLD_GRAVITY;
    public static final double NETHER_DISTANCE_RATIO = 0.33;
    public static final double NETHER_SOLAR_DAY = 1200.0;
    public static final double NETHER_FIRST_WINDOW = 2400.0;
    /**
     * The Sun's surface gravity in Overworld gravities (Dec 5): one gravity everywhere, in space and
     * on its surface (dimension_physics/sun.json 22 m/s^2, Planets.SUN 2.0). Was a real mass of
     * 700 GM_e for orbits (175 g at the surface) capped to 2 g in its dimension, which needed the
     * speeds scaled about tenfold at the hand-off. With the year kept at 24,000 s the lighter Sun
     * puts the planets 4.3 times closer.
     */
    public static final double SUN_SURFACE_GRAVITY_RATIO = 2.0;
    /** The Sun's GM over the Overworld's: g ratio times radius ratio squared (8). */
    public static final double SUN_GM_RATIO = SUN_SURFACE_GRAVITY_RATIO * SUN_RADIUS_RATIO * SUN_RADIUS_RATIO;
    public static final double YEAR_SECONDS = 24000.0;
    public static final double DEFAULT_CIRCUMFERENCE = 16384;

    /** A 3x3 rotation, rows; applies as m * v. */
    public record Rot(D3 r0, D3 r1, D3 r2) {
        public static final Rot IDENTITY = new Rot(new D3(1, 0, 0), new D3(0, 1, 0), new D3(0, 0, 1));
        public D3 apply(D3 v) { return new D3(r0.dot(v), r1.dot(v), r2.dot(v)); }
        public D3 applyInverse(D3 v) { return new D3(r0.x() * v.x() + r1.x() * v.y() + r2.x() * v.z(), r0.y() * v.x() + r1.y() * v.y() + r2.y() * v.z(), r0.z() * v.x() + r1.z() * v.y() + r2.z() * v.z()); }
        /** turnY(node) after tilting the orbital plane by inc about +X (ascending node on +X). */
        public static Rot orbitPlane(double inc, double node) {
            // tilt: y' = y cos i + z sin i, z' = -y sin i + z cos i  (from +Z the path climbs north)
            double ci = Math.cos(inc), si = Math.sin(inc), cn = Math.cos(node), sn = Math.sin(node);
            // turnY(node): x'' = x' cn - z' sn, z'' = x' sn + z' cn
            return new Rot(new D3(cn, si * sn, -ci * sn), new D3(0, ci, si), new D3(sn, -si * cn, ci * cn));
        }
    }

    /** A circular orbit about the parent: radius a, plane, mean motion n, phase u0 at t = 0. */
    public record Circular(double a, double n, double u0, Rot plane) {
        public double u(double t) { return u0 + n * t; }
        public D3 position(double t) {
            double u = u(t);
            return plane.apply(new D3(a * Math.cos(u), 0, a * Math.sin(u)));
        }
        public D3 velocity(double t) {
            double u = u(t);
            return plane.apply(new D3(-a * n * Math.sin(u), 0, a * n * Math.cos(u)));
        }
        public double period() { return 2 * Math.PI / n; }
        /** Unit orbital angular momentum (prograde = local -Y of the plane). */
        public D3 pole() { return plane.apply(new D3(0, -1, 0)); }
    }

    public static final class Body {
        public final String name;
        public final Body parent;
        public final double mu, radius, surfaceGravity;
        /** Orbit about the parent (null for the Sun). */
        public final Circular orbit;
        /** Sphere of influence radius (infinite for the Sun). */
        public final double soi;
        /** Local inertial axes -> canonical axes. */
        public final Rot q;
        /** Sidereal spin rate (rad/s, prograde about local +Y) and the spin angle at t = 0. */
        public final double spinRate, spin0;
        final List<Body> children = new ArrayList<>();

        Body(String name, Body parent, double mu, double radius, double g, Circular orbit, Rot q, double spinRate, double spin0) {
            this.name = name; this.parent = parent; this.mu = mu; this.radius = radius; this.surfaceGravity = g;
            this.orbit = orbit; this.q = q; this.spinRate = spinRate; this.spin0 = spin0;
            this.soi = parent == null ? Double.POSITIVE_INFINITY : orbit.a() * Math.pow(mu / parent.mu, 0.4);
            if (parent != null) parent.children.add(this);
        }

        public List<Body> children() { return Collections.unmodifiableList(children); }

        /** Spin angle at t: body-fixed -> local inertial is turnY(spinAngle). */
        public double spinAngle(double t) { return spin0 + spinRate * t; }

        /** Heliocentric position at t. */
        public D3 position(double t) { return parent == null ? D3.ZERO : parent.position(t).add(orbit.position(t)); }
        /** Heliocentric velocity at t. */
        public D3 velocity(double t) { return parent == null ? D3.ZERO : parent.velocity(t).add(orbit.velocity(t)); }

        /** A canonical direction or offset in this body's local inertial frame. */
        public D3 toLocal(D3 canonical) { return q.applyInverse(canonical); }
        public D3 fromLocal(D3 local) { return q.apply(local); }

        @Override public String toString() { return name; }
    }

    public final double circumference;
    public final Body sun, overworld, moon, mars, nether;
    private final List<Body> all;

    private SolarSystem(double circumference, double gEarth, double gMoon) {
        this.circumference = circumference;
        double re = circumference / (2 * Math.PI), rm = re * MOON_RADIUS_RATIO;
        double muE = gEarth * re * re, muM = gMoon * rm * rm, muS = SUN_GM_RATIO * muE;
        sun = new Body("Sun", null, muS, SUN_RADIUS_RATIO * re, muS / Math.pow(SUN_RADIUS_RATIO * re, 2), null, Rot.IDENTITY, 0, 0);

        // Overworld: circular, in the ecliptic, prograde; period = one year. Starts at -X so the sun is
        // over longitude 0 (noon there) at t = 0, as the fixed star was.
        double nE = 2 * Math.PI / YEAR_SECONDS;
        double aE = Math.cbrt((muS + muE) / (nE * nE));
        double spinE = 2 * Math.PI / Celestial.SOLAR_DAY_SECONDS + nE; // 1/P_sid = 1/P_solar + 1/Y
        overworld = new Body("Overworld", sun, muE, re, gEarth, new Circular(aE, nE, Math.PI, Rot.IDENTITY), Rot.IDENTITY, spinE, 0);

        // Moon: circular, inclined, prograde, tidally locked: spin axis = orbit pole, sidereal spin =
        // orbital period, longitude 0 always facing the Overworld (spin angle = u + pi).
        double aM = MOON_DISTANCE_RADII * re;
        double nM = Math.sqrt((muE + muM) / (aM * aM * aM));
        Rot plane = Rot.orbitPlane(Math.toRadians(MOON_INCLINATION_DEG), 0);
        Circular mo = new Circular(aM, nM, Math.toRadians(MOON_START_DEG), plane);
        moon = new Body("Moon", overworld, muM, rm, gMoon, mo, plane, nM, mo.u0() + Math.PI);

        // Mars: circular, in the ecliptic, prograde, no tilt. Phase: the Hohmann transfer from the
        // Overworld takes T = pi sqrt(((aE + aR) / 2)^3 / muS), during which Mars moves nR T, so it
        // must lead the Overworld by pi - nR T when the burn is made; that is so at MARS_FIRST_WINDOW.
        double rr = re * MARS_RADIUS_RATIO, muR = MARS_GRAVITY * rr * rr;
        double aR = MARS_DISTANCE_RATIO * aE;
        double nR = Math.sqrt((muS + muR) / (aR * aR * aR));
        double aT = 0.5 * (aE + aR);
        double tT = Math.PI * Math.sqrt(aT * aT * aT / muS);
        double lead = Math.PI - nR * tT;
        double uR0 = Math.PI + nE * MARS_FIRST_WINDOW + lead - nR * MARS_FIRST_WINDOW;
        double spinR = 2 * Math.PI / MARS_SOLAR_DAY + nR;
        mars = new Body("Mars", sun, muR, rr, MARS_GRAVITY, new Circular(aR, nR, uR0, Rot.IDENTITY), Rot.IDENTITY, spinR, 0);
        // the Nether (Dec 5), in Venus's place: the Overworld's size and gravity, inside its orbit. As
        // far out as it can be with the two spheres of influence well apart (0.39 would touch)
        double muN = NETHER_GRAVITY * re * re;
        double aN = NETHER_DISTANCE_RATIO * aE;
        double nN = Math.sqrt((muS + muN) / (aN * aN * aN));
        double aTN = 0.5 * (aE + aN);
        double tTN = Math.PI * Math.sqrt(aTN * aTN * aTN / muS);
        double leadN = Math.PI - nN * tTN;
        double uN0 = Math.PI + nE * NETHER_FIRST_WINDOW + leadN - nN * NETHER_FIRST_WINDOW;
        double spinN = 2 * Math.PI / NETHER_SOLAR_DAY + nN;
        nether = new Body("Nether", sun, muN, re, NETHER_GRAVITY, new Circular(aN, nN, uN0, Rot.IDENTITY), Rot.IDENTITY, spinN, 0);
        all = List.of(sun, overworld, moon, mars, nether);
    }

    public static SolarSystem of(double overworldCircumference) {
        return new SolarSystem(overworldCircumference, OVERWORLD_GRAVITY, MOON_GRAVITY);
    }

    public static SolarSystem of(double overworldCircumference, double gEarth, double gMoon) {
        return new SolarSystem(overworldCircumference, gEarth, gMoon);
    }

    public List<Body> bodies() { return all; }

    public Body byName(String name) {
        for (Body b : all) if (b.name.equalsIgnoreCase(name)) return b;
        return null;
    }

    /** The innermost sphere of influence containing a heliocentric position at t. */
    public Body soiAt(D3 helio, double t) {
        Body b = sun;
        outer:
        while (true) {
            for (Body c : b.children) {
                if (helio.sub(c.position(t)).length() < c.soi) { b = c; continue outer; }
            }
            return b;
        }
    }

    /** Mean length of a body's solar day (noon to noon): 1 / (1/P_sidereal - 1/P_year), all motion prograde. */
    public double solarDay(Body b) {
        if (b == sun) return Double.POSITIVE_INFINITY;
        // the sun's direction seen from b turns prograde, once per orbit of the planet it belongs to
        // round the Sun (the Moon goes round the Sun with the Overworld: its synodic month)
        Body planet = b;
        while (planet.parent != null && planet.parent != sun) planet = planet.parent;
        return 2 * Math.PI / (b.spinRate - planet.orbit.n());
    }

    /**
     * The next Hohmann transfer window between two bodies on circular orbits about the same parent,
     * at or after t: {burn time, transfer time (s), phase angle to = from + lead (rad)}. Coplanar
     * approximation (Mars and the Overworld both lie in the ecliptic).
     */
    public double[] nextHohmann(Body from, Body to, double t) {
        double a1 = from.orbit.a(), a2 = to.orbit.a(), mu = from.parent.mu;
        double aT = 0.5 * (a1 + a2);
        double tT = Math.PI * Math.sqrt(aT * aT * aT / mu);
        double lead = Math.PI - to.orbit.n() * tT;
        double rel = to.orbit.n() - from.orbit.n(); // how fast the phase (to - from) changes
        double phase = to.orbit.u(t) - from.orbit.u(t);
        double d = lead - phase; // phase must change by d (mod 2 pi)
        double twoPi = 2 * Math.PI;
        double wait = (d / rel) % (twoPi / Math.abs(rel));
        if (wait < 0) wait += twoPi / Math.abs(rel);
        return new double[]{t + wait, tT, lead};
    }

    /** Synodic period of two bodies about the same parent (s). */
    public double synodic(Body a, Body b) {
        return 2 * Math.PI / Math.abs(a.orbit.n() - b.orbit.n());
    }

    /**
     * A ship's (or any free body's) canonical state: heliocentric position and velocity, with the
     * body whose gravity it feels. Relative states are derived, never stored on their own.
     */
    public record State(double t, D3 r, D3 v, Body ref) {
        public D3 relR() { return r.sub(ref.position(t)); }
        public D3 relV() { return v.sub(ref.velocity(t)); }

        public static State fromRelative(double t, Body ref, D3 relR, D3 relV) {
            return new State(t, relR.add(ref.position(t)), relV.add(ref.velocity(t)), ref);
        }

        /** Same instant, new reference body: r_new = r_old + p_old(t) - p_new(t) (and likewise v). */
        public State rebase(Body next) { return new State(t, r, v, next); }

        /** Two-body coast about ref to time t + dt. */
        public State coast(double dt) {
            Kepler.State k = Kepler.propagate(ref.mu, relR(), relV(), dt);
            return fromRelative(t + dt, ref, k.r(), k.v());
        }
    }

    /**
     * Patched-conic coast: advances in steps of at most maxStep, switching reference body at each
     * sphere-of-influence crossing (found by bisection to tol seconds). Stops early on an impact.
     */
    public State coast(State s, double dt, double maxStep, double tol, List<State> switches) {
        double end = s.t() + dt;
        while (s.t() < end - 1e-9) {
            double h = Math.min(maxStep, end - s.t());
            State n = s.coast(h);
            Body nb = soiAt(n.r(), n.t());
            if (nb != s.ref()) {
                double lo = 0, hi = h;
                while (hi - lo > tol) {
                    double mid = 0.5 * (lo + hi);
                    State m = s.coast(mid);
                    if (soiAt(m.r(), m.t()) == s.ref()) lo = mid; else hi = mid;
                }
                State at = s.coast(hi);
                State sw = at.rebase(soiAt(at.r(), at.t()));
                if (switches != null) switches.add(sw);
                s = sw;
                continue;
            }
            if (n.relR().length() < n.ref().radius) return n; // impact (coarse)
            s = n;
        }
        return s;
    }
}
