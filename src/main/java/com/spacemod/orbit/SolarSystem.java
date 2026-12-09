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
    /**
     * Jupiter (Dec 6): a gas giant you orbit but can't land on (user: no landing, big but light, no
     * moons yet). 2.5 times the Overworld's size; a tenth of the Sun's mass (much more and the Sun
     * could no longer be the fixed centre of the patched conics), so about 1.4 m/s^2 at the cloud
     * tops. Five times the Overworld's distance: its sphere of influence (about 0.4 of its orbit's
     * radius) stays well clear of Mars's. A fast spin (a day of 500 s), like the real one's 10 h.
     */
    public static final double JUPITER_MASS_OF_SUN = 0.1;
    public static final double JUPITER_RADIUS_RATIO = 2.5;
    public static final double JUPITER_DISTANCE_RATIO = 5.0;
    public static final double JUPITER_SOLAR_DAY = 500.0;
    public static final double JUPITER_FIRST_WINDOW = 4800.0;
    /**
     * Saturn (Dec 6): a gas giant a bit smaller than Jupiter (0.85 of its radius) and lighter (0.3
     * of its mass), at 10 times the Overworld's distance (real 9.5), its spin axis tilted 26.7
     * degrees (as the real one) so its rings open up seen from the inner planets. Orbit only.
     */
    public static final double SATURN_MASS_OF_SUN = 0.03;
    public static final double SATURN_RADIUS_RATIO = 0.85 * JUPITER_RADIUS_RATIO;
    public static final double SATURN_DISTANCE_RATIO = 10.0;
    public static final double SATURN_SOLAR_DAY = 540.0;
    public static final double SATURN_FIRST_WINDOW = 7200.0;
    public static final double SATURN_TILT_DEG = 26.7, SATURN_NODE_DEG = 40.0;
    /** Its rings (look only, user): inner and outer edge, in Saturn radii (the real C ring to the A ring). */
    public static final double RING_INNER = 1.24, RING_OUTER = 2.27;
    /**
     * Uranus (Dec 6): an ice giant on its side (axis tilted 98 degrees, as the real one, user's
     * choice), 0.4 of Jupiter's radius, at 20 times the Overworld's distance (real 19.2). Its mass is
     * 0.02 of the Sun's (2/3 of Saturn's; the real one is 0.15 of Saturn's): heavy enough that its five
     * moons' spheres of influence stay apart. Orbit only, faint narrow rings (look only).
     */
    public static final double URANUS_MASS_OF_SUN = 0.02;
    public static final double URANUS_RADIUS_RATIO = 0.4 * JUPITER_RADIUS_RATIO;
    public static final double URANUS_DISTANCE_RATIO = 20.0;
    public static final double URANUS_SOLAR_DAY = 620.0;
    public static final double URANUS_FIRST_WINDOW = 9600.0;
    public static final double URANUS_TILT_DEG = 98.0, URANUS_NODE_DEG = 167.0;
    /**
     * Neptune (Dec 6): the last giant, a little smaller than Uranus (0.39 of Jupiter's radius, as the
     * real one) and a little heavier (0.024 of the Sun's mass, user: "like Uranus, a bit smaller"), at
     * 33 times the Overworld's distance (real 30.1; at 30 its sphere of influence touched Uranus's), its axis tilted 28.3 degrees. Deep blue with the
     * Great Dark Spot; faint rings with the Adams ring's bright arcs (look only). Orbit only.
     */
    public static final double NEPTUNE_MASS_OF_SUN = 0.024;
    public static final double NEPTUNE_RADIUS_RATIO = 0.39 * JUPITER_RADIUS_RATIO;
    public static final double NEPTUNE_DISTANCE_RATIO = 33.0;
    public static final double NEPTUNE_SOLAR_DAY = 600.0;
    public static final double NEPTUNE_FIRST_WINDOW = 12000.0;
    public static final double NEPTUNE_TILT_DEG = 28.3, NEPTUNE_NODE_DEG = 220.0;
    /**
     * Triton (Dec 6, user: "Triton only"): half the Overworld's circumference, its real gravity
     * (0.78 m/s^2), 14.4 Neptune radii out on a backwards (retrograde) orbit tipped 157 degrees from
     * Neptune's equator, tidally locked. Airless (its nitrogen haze is far too thin to count).
     */
    public static final double TRITON_RADIUS_RATIO = 0.5, TRITON_GRAVITY = 0.78, TRITON_DISTANCE_RADII = 14.4,
            TRITON_INCLINATION_DEG = 157.0, TRITON_START_DEG = 120.0;
    /**
     * Pluto (Dec 6), the dwarf planet past Neptune, landable (user: "Pluto + Charon"): a quarter of
     * the Overworld's circumference, its real gravity 0.62 m/s^2, at 44 times the Overworld's distance
     * (real 39.5; Neptune is at 33 here, and at 42 the two spheres of influence overlapped),
     * its orbit tilted 17.1 degrees out of the planets' plane (user: "tilted 17 degrees"; a circle, so
     * it never comes inside Neptune's orbit), its axis turned over 119.6 degrees from its orbit's pole.
     * It spins once per Charon orbit, the two facing each other for ever: Charon hangs still in its sky.
     */
    public static final double PLUTO_RADIUS_RATIO = 0.25, PLUTO_GRAVITY = 0.62, PLUTO_DISTANCE_RATIO = 44.0;
    public static final double PLUTO_INCLINATION_DEG = 17.1, PLUTO_NODE_DEG = 110.0, PLUTO_OBLIQUITY_DEG = 119.6;
    public static final double PLUTO_FIRST_WINDOW = 13200.0;
    /**
     * Charon: an eighth of the Overworld's circumference (about half of Pluto's, as the real one),
     * 0.45 m/s^2 (real 0.29, raised so walking works), 16.5 Pluto radii out in Pluto's equator, tidally
     * locked.
     */
    public static final double CHARON_RADIUS_RATIO = 0.125, CHARON_GRAVITY = 0.45, CHARON_DISTANCE_RADII = 16.5, CHARON_START_DEG = 0.0;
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
    public final Body sun, overworld, moon, mars, nether, jupiter, io, europa, ganymede, callisto, saturn, titan, enceladus,
            uranus, miranda, ariel, umbriel, titania, oberon, neptune, triton, pluto, charon;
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
        // Jupiter (Dec 6): a gas giant, 2.5 times the Overworld's size and a tenth of the Sun's mass,
        // well beyond Mars; no dimension (orbit only)
        double muJ = JUPITER_MASS_OF_SUN * muS, rJ = JUPITER_RADIUS_RATIO * re;
        double aJ = JUPITER_DISTANCE_RATIO * aE;
        double nJ = Math.sqrt((muS + muJ) / (aJ * aJ * aJ));
        double aTJ = 0.5 * (aE + aJ);
        double tTJ = Math.PI * Math.sqrt(aTJ * aTJ * aTJ / muS);
        double leadJ = Math.PI - nJ * tTJ;
        double uJ0 = Math.PI + nE * JUPITER_FIRST_WINDOW + leadJ - nJ * JUPITER_FIRST_WINDOW;
        double spinJ = 2 * Math.PI / JUPITER_SOLAR_DAY + nJ;
        jupiter = new Body("Jupiter", sun, muJ, rJ, muJ / (rJ * rJ), new Circular(aJ, nJ, uJ0, Rot.IDENTITY), Rot.IDENTITY, spinJ, 0);
        // Jupiter's four big moons (Dec 6): each a small airless world of its own, tidally locked
        // (longitude 0 facing Jupiter), on circular orbits in Jupiter's equator (the ecliptic here)
        io = jovian("Io", JovianMoon.IO, re, rJ);
        europa = jovian("Europa", JovianMoon.EUROPA, re, rJ);
        ganymede = jovian("Ganymede", JovianMoon.GANYMEDE, re, rJ);
        callisto = jovian("Callisto", JovianMoon.CALLISTO, re, rJ);
        // Saturn (Dec 6): beyond Jupiter, tilted, with Titan and Enceladus
        double muSa = SATURN_MASS_OF_SUN * muS, rSa = SATURN_RADIUS_RATIO * re;
        double aSa = SATURN_DISTANCE_RATIO * aE;
        double nSa = Math.sqrt((muS + muSa) / (aSa * aSa * aSa));
        double aTS = 0.5 * (aE + aSa);
        double tTS = Math.PI * Math.sqrt(aTS * aTS * aTS / muS);
        double leadS = Math.PI - nSa * tTS;
        double uS0 = Math.PI + nE * SATURN_FIRST_WINDOW + leadS - nSa * SATURN_FIRST_WINDOW;
        double spinS = 2 * Math.PI / SATURN_SOLAR_DAY + nSa;
        Rot tilt = Rot.orbitPlane(Math.toRadians(SATURN_TILT_DEG), Math.toRadians(SATURN_NODE_DEG));
        saturn = new Body("Saturn", sun, muSa, rSa, muSa / (rSa * rSa), new Circular(aSa, nSa, uS0, Rot.IDENTITY), tilt, spinS, 0);
        titan = kronian("Titan", KronianMoon.TITAN, re, rSa);
        enceladus = kronian("Enceladus", KronianMoon.ENCELADUS, re, rSa);
        // Uranus (Dec 6): beyond Saturn, on its side, with its five large moons in its equator
        double muU = URANUS_MASS_OF_SUN * muS, rU = URANUS_RADIUS_RATIO * re;
        double aU = URANUS_DISTANCE_RATIO * aE;
        double nU = Math.sqrt((muS + muU) / (aU * aU * aU));
        double aTU = 0.5 * (aE + aU);
        double tTU = Math.PI * Math.sqrt(aTU * aTU * aTU / muS);
        double leadU = Math.PI - nU * tTU;
        double uU0 = Math.PI + nE * URANUS_FIRST_WINDOW + leadU - nU * URANUS_FIRST_WINDOW;
        // retrograde-looking spin (tilt over 90): about its pole, which points 98 degrees from the ecliptic's
        double spinU = 2 * Math.PI / URANUS_SOLAR_DAY + nU;
        Rot sideways = Rot.orbitPlane(Math.toRadians(URANUS_TILT_DEG), Math.toRadians(URANUS_NODE_DEG));
        uranus = new Body("Uranus", sun, muU, rU, muU / (rU * rU), new Circular(aU, nU, uU0, Rot.IDENTITY), sideways, spinU, 0);
        miranda = uranian("Miranda", UranianMoon.MIRANDA, re, rU);
        ariel = uranian("Ariel", UranianMoon.ARIEL, re, rU);
        umbriel = uranian("Umbriel", UranianMoon.UMBRIEL, re, rU);
        titania = uranian("Titania", UranianMoon.TITANIA, re, rU);
        oberon = uranian("Oberon", UranianMoon.OBERON, re, rU);
        // Neptune (Dec 6): beyond Uranus, with Triton going round it backwards
        double muNe = NEPTUNE_MASS_OF_SUN * muS, rNe = NEPTUNE_RADIUS_RATIO * re;
        double aNe = NEPTUNE_DISTANCE_RATIO * aE;
        double nNe = Math.sqrt((muS + muNe) / (aNe * aNe * aNe));
        double aTNe = 0.5 * (aE + aNe);
        double tTNe = Math.PI * Math.sqrt(aTNe * aTNe * aTNe / muS);
        double leadNe = Math.PI - nNe * tTNe;
        double uNe0 = Math.PI + nE * NEPTUNE_FIRST_WINDOW + leadNe - nNe * NEPTUNE_FIRST_WINDOW;
        double spinNe = 2 * Math.PI / NEPTUNE_SOLAR_DAY + nNe;
        Rot tiltNe = Rot.orbitPlane(Math.toRadians(NEPTUNE_TILT_DEG), Math.toRadians(NEPTUNE_NODE_DEG));
        neptune = new Body("Neptune", sun, muNe, rNe, muNe / (rNe * rNe), new Circular(aNe, nNe, uNe0, Rot.IDENTITY), tiltNe, spinNe, 0);
        triton = triton(re, rNe);
        // Pluto (Dec 6): beyond Neptune on a tilted circle, Charon round it in its equator, the two
        // locked face to face (Pluto spins at Charon's orbital rate, longitude 0 towards Charon)
        double rP = PLUTO_RADIUS_RATIO * re, muP = PLUTO_GRAVITY * rP * rP;
        double aP = PLUTO_DISTANCE_RATIO * aE;
        double nP = Math.sqrt((muS + muP) / (aP * aP * aP));
        double aTP = 0.5 * (aE + aP);
        double tTP = Math.PI * Math.sqrt(aTP * aTP * aTP / muS);
        double leadP = Math.PI - nP * tTP;
        double uP0 = Math.PI + nE * PLUTO_FIRST_WINDOW + leadP - nP * PLUTO_FIRST_WINDOW;
        Rot plutoOrbit = Rot.orbitPlane(Math.toRadians(PLUTO_INCLINATION_DEG), Math.toRadians(PLUTO_NODE_DEG));
        Rot plutoAxis = Rot.orbitPlane(Math.toRadians(PLUTO_INCLINATION_DEG + PLUTO_OBLIQUITY_DEG), Math.toRadians(PLUTO_NODE_DEG));
        double rC = CHARON_RADIUS_RATIO * re, muC = CHARON_GRAVITY * rC * rC;
        double aC = CHARON_DISTANCE_RADII * rP;
        double nC = Math.sqrt((muP + muC) / (aC * aC * aC));
        Circular charonOrbit = new Circular(aC, nC, Math.toRadians(CHARON_START_DEG), plutoAxis);
        pluto = new Body("Pluto", sun, muP, rP, PLUTO_GRAVITY, new Circular(aP, nP, uP0, plutoOrbit), plutoAxis, nC, charonOrbit.u0());
        charon = new Body("Charon", pluto, muC, rC, CHARON_GRAVITY, charonOrbit, plutoAxis, nC, charonOrbit.u0() + Math.PI);
        all = List.of(sun, overworld, moon, mars, nether, jupiter, io, europa, ganymede, callisto, saturn, titan, enceladus,
                uranus, miranda, ariel, umbriel, titania, oberon, neptune, triton, pluto, charon);
    }

    public static SolarSystem of(double overworldCircumference) {
        return new SolarSystem(overworldCircumference, OVERWORLD_GRAVITY, MOON_GRAVITY);
    }

    public static SolarSystem of(double overworldCircumference, double gEarth, double gMoon) {
        return new SolarSystem(overworldCircumference, gEarth, gMoon);
    }

    public List<Body> bodies() { return all; }

    /**
     * Jupiter's moons (Dec 6): size (half the Overworld's radius, like our Moon: a power of two so
     * the world's circumference stays whole), real surface gravity, distance in Jupiter radii (the
     * real order, spread out so their spheres of influence stay apart round this light Jupiter:
     * real ones are 5.9, 9.4, 15.0 and 26.4) and where each starts round it.
     */
    public enum JovianMoon {
        IO(0.5, 1.80, 5.9, 20), EUROPA(0.5, 1.31, 11.5, 140), GANYMEDE(0.5, 1.43, 21.0, 250), CALLISTO(0.5, 1.24, 38.0, 330);

        public final double radiusRatio, gravity, distanceRadii, startDeg;

        JovianMoon(double radiusRatio, double gravity, double distanceRadii, double startDeg) {
            this.radiusRatio = radiusRatio;
            this.gravity = gravity;
            this.distanceRadii = distanceRadii;
            this.startDeg = startDeg;
        }
    }

    private Body jovian(String name, JovianMoon m, double re, double rJ) {
        double r = m.radiusRatio * re, mu = m.gravity * r * r;
        double a = m.distanceRadii * rJ;
        double n = Math.sqrt((jupiter.mu + mu) / (a * a * a));
        Circular orb = new Circular(a, n, Math.toRadians(m.startDeg), Rot.IDENTITY);
        return new Body(name, jupiter, mu, r, m.gravity, orb, Rot.IDENTITY, n, orb.u0() + Math.PI);
    }

    /**
     * Saturn's moons (Dec 6): size (Titan half the Overworld's radius like our Moon, Enceladus a
     * quarter), gravity (Titan's real 0.14 g; Enceladus's real 0.012 g raised to 0.6 m/s^2 so you
     * don't float off it for half a minute at every step), distance in Saturn radii (real: 20.3
     * and 3.95), how far its orbit is tipped from Saturn's equator (Titan's 15 degrees, real 0.3, so
     * its sky shows the rings open rather than edge-on) and where it starts.
     */
    public enum KronianMoon {
        TITAN(0.5, 1.51, 20.3, 15.0, 60), ENCELADUS(0.25, 0.6, 3.95, 0.0, 200);

        public final double radiusRatio, gravity, distanceRadii, inclinationDeg, startDeg;

        KronianMoon(double radiusRatio, double gravity, double distanceRadii, double inclinationDeg, double startDeg) {
            this.radiusRatio = radiusRatio;
            this.gravity = gravity;
            this.distanceRadii = distanceRadii;
            this.inclinationDeg = inclinationDeg;
            this.startDeg = startDeg;
        }
    }

    /** Tidally locked, in Saturn's equator tipped by the moon's inclination about the same line of nodes. */
    private Body kronian(String name, KronianMoon m, double re, double rS) {
        double r = m.radiusRatio * re, mu = m.gravity * r * r;
        double a = m.distanceRadii * rS;
        double n = Math.sqrt((saturn.mu + mu) / (a * a * a));
        Rot plane = Rot.orbitPlane(Math.toRadians(SATURN_TILT_DEG + m.inclinationDeg), Math.toRadians(SATURN_NODE_DEG));
        Circular orb = new Circular(a, n, Math.toRadians(m.startDeg), plane);
        return new Body(name, saturn, mu, r, m.gravity, orb, plane, n, orb.u0() + Math.PI);
    }

    /**
     * Uranus's five large moons (Dec 6): size (Miranda, Ariel and Umbriel a quarter of the
     * Overworld's radius, Titania and Oberon half), gravity (real values raised to at least
     * 0.5 m/s^2 so you don't float), distance in Uranus radii (spread out from the real 5.1 / 7.5 /
     * 10.4 / 17.1 / 22.8 so the spheres of influence stay apart), where each starts. All in Uranus's
     * equator, so they too go round on its side.
     */
    public enum UranianMoon {
        MIRANDA(0.25, 0.5, 5.0, 30), ARIEL(0.25, 0.8, 9.0, 140), UMBRIEL(0.25, 0.7, 15.0, 250),
        TITANIA(0.5, 0.9, 34.0, 330), OBERON(0.5, 0.85, 90.0, 80);

        public final double radiusRatio, gravity, distanceRadii, startDeg;

        UranianMoon(double radiusRatio, double gravity, double distanceRadii, double startDeg) {
            this.radiusRatio = radiusRatio;
            this.gravity = gravity;
            this.distanceRadii = distanceRadii;
            this.startDeg = startDeg;
        }
    }

    /** Tidally locked, in Uranus's equator (its 98-degree tilt). */
    private Body uranian(String name, UranianMoon m, double re, double rU) {
        double r = m.radiusRatio * re, mu = m.gravity * r * r;
        double a = m.distanceRadii * rU;
        double n = Math.sqrt((uranus.mu + mu) / (a * a * a));
        Rot plane = Rot.orbitPlane(Math.toRadians(URANUS_TILT_DEG), Math.toRadians(URANUS_NODE_DEG));
        Circular orb = new Circular(a, n, Math.toRadians(m.startDeg), plane);
        return new Body(name, uranus, mu, r, m.gravity, orb, plane, n, orb.u0() + Math.PI);
    }

    /**
     * Triton: tidally locked, its orbit tipped TRITON_INCLINATION_DEG from Neptune's equator about the
     * same line of nodes (over 90 degrees: it goes round backwards, against Neptune's spin).
     */
    private Body triton(double re, double rN) {
        double r = TRITON_RADIUS_RATIO * re, mu = TRITON_GRAVITY * r * r;
        double a = TRITON_DISTANCE_RADII * rN;
        double n = Math.sqrt((neptune.mu + mu) / (a * a * a));
        Rot plane = Rot.orbitPlane(Math.toRadians(NEPTUNE_TILT_DEG + TRITON_INCLINATION_DEG), Math.toRadians(NEPTUNE_NODE_DEG));
        Circular orb = new Circular(a, n, Math.toRadians(TRITON_START_DEG), plane);
        return new Body("Triton", neptune, mu, r, TRITON_GRAVITY, orb, plane, n, orb.u0() + Math.PI);
    }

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

    /**
     * Mean length of a body's solar day (noon to noon): 1 / (1/P_sidereal -+ 1/P_year). Over a year
     * the Sun goes once round the body's spin axis, the same way as the spin when the axis leans
     * less than 90 degrees from the ecliptic's pole, the other way when more (Dec 6: Triton, going
     * round Neptune backwards with its axis turned over, has a shorter solar day than its spin; and
     * Uranus's moons, their axes 98 degrees over).
     */
    public double solarDay(Body b) {
        if (b == sun) return Double.POSITIVE_INFINITY;
        // the sun's direction seen from b turns once per orbit of the planet it belongs to round the
        // Sun (the Moon goes round the Sun with the Overworld: its synodic month)
        Body planet = b;
        while (planet.parent != null && planet.parent != sun) planet = planet.parent;
        double way = b.fromLocal(new D3(0, 1, 0)).y() >= 0 ? 1 : -1;
        return 2 * Math.PI / (b.spinRate - way * planet.orbit.n());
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
