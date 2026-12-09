package com.spacemod.planet;

import com.spacemod.orbit.D3;
import com.spacemod.orbit.SolarSystem;

/**
 * Jupiter, the gas giant (Dec 6): a body you orbit but can't land on (user: "no landing: orbit
 * only"). It has no dimension. Ships in space round it feel its thick air from 520 m above the
 * cloud tops down (aerobraking, Flight.spaceDrag); deeper than PUSH_ALT above the cloud tops the
 * pressure pushes a ship back out (radial speed turned outward), so nothing ever sinks into the
 * planet. How its banded clouds look (colour by latitude and longitude, the Great Red Spot) is
 * also here, shared by the sky, the map and the test. Pure maths.
 */
public final class GasGiant {
    // Saturn (Dec 6) shares all of this; NAME stays Jupiter's
    private GasGiant() {}

    public static final String NAME = "Jupiter";
    /** Saturn (Dec 6): the second gas giant, the same rules (air, push-back), paler bands and its rings. */
    public static final String SATURN = "Saturn";
    /** Uranus (Dec 6): the third, on its side (98 degrees), pale cyan with faint bands and narrow dark rings. */
    public static final String URANUS = "Uranus";
    /** Neptune (Dec 6): the fourth, deep blue with the Great Dark Spot, faint rings with bright arcs. */
    public static final String NEPTUNE = "Neptune";
    /** The air (Atmosphere.of): density at the cloud tops, scale height, ceiling (m above the cloud tops). */
    public static final double AIR_DENSITY = 0.06, AIR_SCALE_HEIGHT = 80, AIR_CEILING = 520;
    /** Hand-off-style heights: warp stops above HUP - 20 on the way down (TimeWarp.floorAlt), above the air. */
    public static final double HUP = 720;
    /** Below this height above the cloud tops the pressure pushes a ship back out. */
    public static final double PUSH_ALT = 60;

    public static boolean is(SolarSystem.Body b) {
        return b != null && is(b.name);
    }

    /** Jupiter, Saturn or Uranus, by body name. */
    public static boolean is(String name) {
        return NAME.equals(name) || SATURN.equals(name) || URANUS.equals(name) || NEPTUNE.equals(name);
    }

    /** Whether a body has rings (Saturn, Uranus, Neptune). */
    public static boolean ringed(SolarSystem.Body b) {
        return b != null && (SATURN.equals(b.name) || URANUS.equals(b.name) || NEPTUNE.equals(b.name));
    }

    /** Inner edge of a ringed giant's rings, in its radii. */
    public static double ringInner(SolarSystem.Body b) {
        return URANUS.equals(b.name) ? URANUS_RING_INNER : NEPTUNE.equals(b.name) ? NEPTUNE_RING_INNER : SolarSystem.RING_INNER;
    }

    /** Outer edge of a ringed giant's rings, in its radii. */
    public static double ringOuter(SolarSystem.Body b) {
        return URANUS.equals(b.name) ? URANUS_RING_OUTER : NEPTUNE.equals(b.name) ? NEPTUNE_RING_OUTER : SolarSystem.RING_OUTER;
    }

    /** Neptune's rings: from the Galle ring (1.69 radii) to the Adams ring (2.54), edges with a little room. */
    public static final double NEPTUNE_RING_INNER = 1.64, NEPTUNE_RING_OUTER = 2.58;

    /** Uranus's rings: from ring 6 (1.64 radii) to the epsilon ring (2.00), edges with a little room. */
    public static final double URANUS_RING_INNER = 1.62, URANUS_RING_OUTER = 2.02;

    /**
     * The radii (in the giant's radii) at which to sample its rings for drawing, sorted: Saturn's
     * evenly (n + 1 of them); Uranus's clustered on each narrow ring (7 across each), so a few
     * dozen rows show rings a hundredth of a radius wide, with nothing drawn in the gaps.
     */
    public static double[] ringSamples(SolarSystem.Body b, int n) {
        if (NEPTUNE.equals(b.name)) {
            // the broad faint Galle (1.67-1.76) and Lassell (2.16-2.30) rings evenly, the narrow
            // Le Verrier (2.148), Arago (2.31) and Adams (2.541) rings 7 rows across each
            java.util.TreeSet<Double> rows = new java.util.TreeSet<>();
            for (int k = 0; k <= 6; k++) rows.add(1.66 + 0.11 * k / 6.0);
            for (int k = 0; k <= 7; k++) rows.add(2.165 + 0.135 * k / 7.0);
            for (double[] r : new double[][]{{2.148, 0.006}, {2.31, 0.005}, {2.541, 0.007}})
                for (int k = 0; k < 7; k++) rows.add(r[0] + r[1] * 2.2 * (k - 3) / 3.0);
            double[] out = new double[rows.size()];
            int i = 0;
            for (double r : rows) out[i++] = r;
            return out;
        }
        if (URANUS.equals(b.name)) {
            double[] c = URANUS_RING_CENTRES, w = URANUS_RING_HALF;
            double[] out = new double[c.length * 7];
            for (int i = 0; i < c.length; i++)
                for (int k = 0; k < 7; k++) out[i * 7 + k] = c[i] + w[i] * 2.2 * (k - 3) / 3.0;
            return out;
        }
        double ri = ringInner(b), ro = ringOuter(b);
        double[] out = new double[n + 1];
        for (int i = 0; i <= n; i++) out[i] = ri + (ro - ri) * i / n;
        return out;
    }

    /** Uranus's rings: centres (radii) and half widths as drawn (6, 5, 4, alpha, beta, eta, gamma, delta, epsilon). */
    static final double[] URANUS_RING_CENTRES = {1.637, 1.652, 1.666, 1.750, 1.786, 1.834, 1.863, 1.900, 2.000};
    static final double[] URANUS_RING_HALF = {0.004, 0.004, 0.004, 0.005, 0.005, 0.004, 0.004, 0.005, 0.008};
    static final double[] URANUS_RING_OPACITY = {0.40, 0.40, 0.45, 0.55, 0.50, 0.30, 0.50, 0.55, 0.80};

    /** The rings of a ringed giant by name, {r, g, b, opacity} at rr of its radii (Neptune's arcs left out). */
    public static float[] ring(String name, double rr) {
        return ring(name, rr, Double.NaN);
    }

    /**
     * The rings by name at rr of its radii and phi, the angle round the ring plane from its first
     * axis (GasGiant.ringPlane, radians): only Neptune's depend on it (the Adams ring's arcs); NaN
     * leaves the arcs out.
     */
    public static float[] ring(String name, double rr, double phi) {
        if (NEPTUNE.equals(name)) return neptuneRing(rr, phi);
        return URANUS.equals(name) ? uranusRing(rr) : ring(rr);
    }

    /** The Adams ring's arcs (Courage, Liberte, Egalite, Fraternite): from and to, degrees round the ring. */
    static final double[][] NEPTUNE_ARCS = {{0, 2}, {8, 14}, {18, 25}, {29, 39}};

    /**
     * Neptune's rings (Dec 6, look only): very faint dusty reddish-grey rings, the broad Galle ring
     * (1.67-1.76), the narrow Le Verrier ring (2.148), the broad faint Lassell ring out to the narrow
     * Arago ring (2.31) and the narrow Adams ring (2.541) with its four bright arcs over 40 degrees.
     */
    public static float[] neptuneRing(double rr, double phi) {
        if (rr < NEPTUNE_RING_INNER || rr > NEPTUNE_RING_OUTER) return new float[]{0, 0, 0, 0};
        double op = 0;
        op = Math.max(op, 0.06 * smooth((rr - 1.67) / 0.01) * smooth((1.76 - rr) / 0.01)); // Galle
        op = Math.max(op, 0.04 * smooth((rr - 2.15) / 0.01) * smooth((2.31 - rr) / 0.005)); // Lassell
        op = Math.max(op, 0.28 * Math.exp(-Math.pow((rr - 2.148) / 0.006, 4))); // Le Verrier
        op = Math.max(op, 0.15 * Math.exp(-Math.pow((rr - 2.31) / 0.005, 4))); // Arago
        double adams = Math.exp(-Math.pow((rr - 2.541) / 0.007, 4));
        double arc = 0;
        if (!Double.isNaN(phi)) {
            double deg = ((Math.toDegrees(phi) % 360) + 360) % 360;
            for (double[] a : NEPTUNE_ARCS) arc = Math.max(arc, smooth((deg - a[0]) / 1.0) * smooth((a[1] - deg) / 1.0));
        }
        op = Math.max(op, (0.25 + 0.55 * arc) * adams);
        float g = (float) (0.46 + 0.12 * arc * adams);
        return new float[]{g, g * 0.92F, g * 0.86F, (float) Math.max(0, Math.min(1, op))};
    }

    /**
     * Uranus's rings (Dec 6, look only): narrow dark grey rings (6, 5, 4, alpha, beta, eta, gamma,
     * delta) and the brighter, wider epsilon ring at 2.00 radii, with near-empty gaps between.
     * Real ones are a few km wide; each is drawn at least 0.008 radii wide so it shows.
     */
    public static float[] uranusRing(double rr) {
        if (rr < URANUS_RING_INNER || rr > URANUS_RING_OUTER) return new float[]{0, 0, 0, 0};
        double op = 0;
        for (int i = 0; i < URANUS_RING_CENTRES.length; i++) {
            double x = (rr - URANUS_RING_CENTRES[i]) / URANUS_RING_HALF[i];
            op = Math.max(op, URANUS_RING_OPACITY[i] * Math.exp(-x * x * x * x));
        }
        double eps = Math.exp(-sq((rr - 2.0) / 0.01));
        float g = (float) (0.42 + 0.14 * eps);
        double edge = smooth((rr - URANUS_RING_INNER) / 0.005) * smooth((URANUS_RING_OUTER - rr) / 0.005);
        return new float[]{g, g, g + 0.03F, (float) Math.max(0, Math.min(1, op * edge))};
    }

    /** The cloud colour of a gas giant by name (Jupiter's, Saturn's or Uranus's). */
    public static int colour(String name, double lat, double lon) {
        if (URANUS.equals(name)) return uranusColour(lat, lon);
        if (NEPTUNE.equals(name)) return neptuneColour(lat, lon);
        return SATURN.equals(name) ? saturnColour(lat, lon) : colour(lat, lon);
    }

    /**
     * Neptune's clouds (Dec 6): a deep azure blue with soft darker and lighter bands, a darker band
     * round the south pole, the Great Dark Spot at 22 degrees south with white high clouds along its
     * edge, a small bright "Scooter" further south and thin white streaks in the mid latitudes.
     */
    public static int neptuneColour(double lat, double lon) {
        double deg = Math.toDegrees(lat);
        double wob = 0.6 * Math.sin(lon * 4 + deg * 0.13);
        double d = deg + wob;
        double band = 0.5 + 0.5 * Math.sin(d * 0.16 + 0.4) * Math.cos(d * 0.05);
        double r = 0.30 - 0.05 * band, g = 0.47 - 0.06 * band, bl = 0.84 - 0.05 * band;
        // a darker band round the south pole at 60-70 S
        double south = Math.exp(-sq((deg + 64) / 5)) * 0.5;
        r += (0.18 - r) * south;
        g += (0.30 - g) * south;
        bl += (0.66 - bl) * south;
        // the Great Dark Spot and its white companion clouds
        double dl = wrap(lon - 0.9), sx = dl / Math.toRadians(17), sy = (deg + 22) / 6.0;
        double rr = sx * sx + sy * sy;
        double spot = Math.exp(-rr * 1.5);
        r += (0.12 - r) * spot;
        g += (0.20 - g) * spot;
        bl += (0.50 - bl) * spot;
        double comp = Math.exp(-sq((sy + 1.5) / 0.35) - sq(sx / 1.3)) * 0.9; // along its south edge
        // the Scooter and thin streaks
        double scooter = Math.exp(-sq(wrap(lon + 1.7) / 0.08) - sq((deg + 42) / 1.5));
        double streak = Math.max(Math.exp(-sq((deg - 27) / 0.8)), Math.exp(-sq((deg + 50) / 0.7))) * (0.5 + 0.5 * Math.sin(lon * 3 + 1.1));
        double w = Math.max(Math.max(comp, scooter * 0.9), streak * 0.6);
        r += (0.92 - r) * w;
        g += (0.95 - g) * w;
        bl += (0.98 - bl) * w;
        return clamp255(r) << 16 | clamp255(g) << 8 | clamp255(bl);
    }

    /**
     * Uranus's clouds (Dec 6): an almost plain pale cyan, faint bands a few percent darker, a
     * brighter polar cap and collar towards each pole and a few small bright clouds.
     */
    public static int uranusColour(double lat, double lon) {
        double deg = Math.toDegrees(lat);
        double wob = 0.4 * Math.sin(lon * 3 + deg * 0.11);
        double d = deg + wob;
        double band = 0.5 + 0.5 * Math.sin(d * 0.21) * Math.cos(d * 0.07);
        double r = 0.66 - 0.04 * band, g = 0.87 - 0.03 * band, bl = 0.90 - 0.02 * band;
        // brighter, whiter towards the poles (the polar caps and collars)
        double cap = smooth((Math.abs(deg) - 55) / 25);
        double collar = Math.exp(-sq((Math.abs(deg) - 50) / 3)) * 0.5;
        double w = Math.max(cap * 0.7, collar);
        r += (0.82 - r) * w;
        g += (0.93 - g) * w;
        bl += (0.94 - bl) * w;
        // a few bright clouds in the mid latitudes
        double c1 = Math.exp(-sq(wrap(lon - 1.1) / 0.12) - sq((deg - 32) / 2.5));
        double c2 = Math.exp(-sq(wrap(lon + 2.0) / 0.09) - sq((deg + 27) / 2.0));
        double c = Math.max(c1, c2) * 0.8;
        r += (0.95 - r) * c;
        g += (0.98 - g) * c;
        bl += (0.98 - bl) * c;
        return clamp255(r) << 16 | clamp255(g) << 8 | clamp255(bl);
    }

    /**
     * Saturn's clouds (Dec 6): soft butterscotch zones and belts with little contrast, a pale wide
     * equatorial zone, a few thin darker belts, greyer blue towards the poles and the hexagon round
     * the north pole (its edge 13 degrees from the pole, six straight sides).
     */
    public static int saturnColour(double lat, double lon) {
        double deg = Math.toDegrees(lat);
        double wob = 0.5 * Math.sin(lon * 4 + deg * 0.17) + 0.25 * Math.sin(lon * 9 - deg * 0.29);
        double d = deg + wob;
        double[][] bands = {
                {0, 9, 0.0}, {14, 4, 0.55}, {-14, 4, 0.60}, {22, 2.5, 0.35}, {-23, 3, 0.40},
                {31, 3, 0.45}, {-32, 3, 0.40}, {41, 3, 0.35}, {-42, 3, 0.35}, {52, 4, 0.30}, {-53, 4, 0.30}};
        double belt = 0.12;
        for (double[] b : bands) {
            double x = (d - b[0]) / b[1];
            double w = Math.exp(-x * x * x * x);
            belt = belt * (1 - w) + b[2] * w;
        }
        belt += 0.03 * Math.sin(d * 3.3 + 0.4 * Math.sin(lon * 2));
        double r = 0.94 - 0.16 * belt, g = 0.86 - 0.22 * belt, bl = 0.66 - 0.26 * belt;
        // greyer and bluer towards the poles
        double pole = smooth((Math.abs(deg) - 50) / 30);
        r += (0.66 - r) * pole;
        g += (0.68 - g) * pole;
        bl += (0.66 - bl) * pole;
        // the north polar hexagon: a darker blue-grey band whose edge is a hexagon
        if (deg > 60) {
            double colat = 90 - deg;
            double sector = Math.toRadians(60), a = ((lon % sector) + sector) % sector - sector / 2;
            double edge = 13.0 * Math.cos(sector / 2) / Math.cos(a); // straight sides between six corners
            double band = Math.exp(-sq((colat - edge) / 1.4));
            r += (0.52 - r) * band;
            g += (0.58 - g) * band;
            bl += (0.62 - bl) * band;
            if (colat < edge) { // inside: a calm blue-grey cap with a dark eye
                double eye = Math.exp(-sq(colat / 2.5));
                r += (0.48 - r) * (0.5 + 0.4 * eye);
                g += (0.55 - g) * (0.5 + 0.4 * eye);
                bl += (0.62 - bl) * (0.5 + 0.4 * eye);
            }
        }
        return clamp255(r) << 16 | clamp255(g) << 8 | clamp255(bl);
    }

    /**
     * Saturn's rings at a distance from its centre (in Saturn radii), {r, g, b, opacity}: the faint
     * C ring (1.24-1.53), the bright B ring (to 1.95), the dark Cassini Division (to 2.03), the A
     * ring (to 2.27) with the Encke Gap near its outer edge, and fine ringlets throughout. Opacity 0
     * outside.
     */
    public static float[] ring(double rr) {
        if (rr < SolarSystem.RING_INNER || rr > SolarSystem.RING_OUTER) return new float[]{0, 0, 0, 0};
        double op, r, g, b;
        if (rr < 1.53) { // C ring: thin, greyish brown
            op = 0.10 + 0.12 * smooth((rr - 1.24) / 0.29);
            r = 0.62; g = 0.56; b = 0.48;
        } else if (rr < 1.95) { // B ring: the brightest, densest in its middle
            op = 0.70 + 0.22 * Math.exp(-sq((rr - 1.75) / 0.12));
            r = 0.90; g = 0.84; b = 0.70;
        } else if (rr < 2.03) { // the Cassini Division
            op = 0.06;
            r = 0.55; g = 0.52; b = 0.48;
        } else { // A ring, with the Encke Gap
            op = 0.55 - 0.15 * smooth((rr - 2.10) / 0.17);
            if (Math.abs(rr - 2.214) < 0.006) op = 0.05;
            r = 0.84; g = 0.79; b = 0.68;
        }
        // ringlets: fine light and dark lines
        double rip = 0.5 + 0.5 * Math.sin(rr * 410) * Math.sin(rr * 157 + 1.3);
        op *= 0.82 + 0.18 * rip;
        double edge = smooth((rr - SolarSystem.RING_INNER) / 0.01) * smooth((SolarSystem.RING_OUTER - rr) / 0.01);
        return new float[]{(float) r, (float) g, (float) b, (float) Math.max(0, Math.min(1, op * edge))};
    }

    /** Unit vectors spanning a ringed body's ring plane (its equator), canonical axes: {e1, e2}. */
    public static D3[] ringPlane(SolarSystem.Body b) {
        return new D3[]{b.fromLocal(new D3(1, 0, 0)), b.fromLocal(new D3(0, 0, 1))};
    }

    /**
     * The radial speed (m/s, + outward) a ship should have after the pressure has had its say, at a
     * height h above the cloud tops with radial speed vr: unchanged above PUSH_ALT; below it any
     * inward speed is turned round (kept 35%) and the ship is pushed out at least 1 m/s, up to
     * 5 m/s at the cloud tops and below.
     */
    public static double pushedRadialSpeed(double h, double vr) {
        if (h >= PUSH_ALT) return vr;
        double depth = Math.min(1.0, (PUSH_ALT - h) / PUSH_ALT);
        double out = 1.0 + 4.0 * depth;
        return Math.max(out, vr < 0 ? -0.35 * vr : vr);
    }

    /** A canonical direction in Jupiter's body-fixed frame (its pole is the ecliptic's; it spins). */
    public static D3 bodyFixed(SolarSystem.Body j, D3 canonical, double t) {
        return j.toLocal(canonical).turnY(-j.spinAngle(t));
    }

    /**
     * The cloud colour (RGB) at a body-fixed latitude and longitude (radians): pale zones and
     * red-brown belts, with wavy turbulent edges, darker blue-grey poles and the Great Red Spot at
     * 22 degrees south.
     */
    public static int colour(double lat, double lon) {
        double deg = Math.toDegrees(lat);
        // the bands' edges wander a little (slow waves, a few eddies)
        double wob = 1.1 * Math.sin(lon * 5 + deg * 0.21) + 0.5 * Math.sin(lon * 11 - deg * 0.37);
        double d = deg + wob;
        // belts (dark, warm) and zones (pale): centre latitude, half width, belt strength
        double[][] bands = {
                {0, 6, 0.10}, {10.5, 4.5, 0.95}, {-10.5, 5, 1.0}, {19, 3.5, 0.20}, {-19, 3.5, 0.15},
                {26, 4, 0.70}, {-27, 4.5, 0.65}, {35, 3.5, 0.50}, {-36, 3.5, 0.45}, {45, 5, 0.40}, {-46, 5, 0.40}};
        double belt = 0.15;
        for (double[] b : bands) {
            double x = (d - b[0]) / b[1];
            double w = Math.exp(-x * x * x * x); // flat-topped bands with soft edges
            belt = belt * (1 - w) + b[2] * w;
        }
        // fine streaks inside the bands
        belt += 0.04 * Math.sin(d * 2.1 + 0.6 * Math.sin(lon * 3));
        double r = 0.95 - 0.28 * belt, g = 0.89 - 0.42 * belt, bl = 0.78 - 0.50 * belt;
        // towards the poles: duller, browner grey
        double pole = smooth((Math.abs(deg) - 42) / 35);
        r += (0.60 - r) * pole;
        g += (0.56 - g) * pole;
        bl += (0.52 - bl) * pole;
        // the Great Red Spot, with a pale ring round it
        double dl = wrap(lon - Math.toRadians(-60)), sx = dl / Math.toRadians(16), sy = (deg + 22) / 7.0;
        double rr = sx * sx + sy * sy;
        double ring = Math.exp(-(rr - 1.6) * (rr - 1.6) * 3) * 0.6;
        r += (0.97 - r) * ring;
        g += (0.92 - g) * ring;
        bl += (0.84 - bl) * ring;
        double spot = Math.exp(-rr * 1.3);
        r += (0.78 - r) * spot;
        g += (0.36 - g) * spot;
        bl += (0.24 - bl) * spot;
        int R = clamp255(r), G = clamp255(g), B = clamp255(bl);
        return R << 16 | G << 8 | B;
    }

    private static double wrap(double a) {
        a = (a + Math.PI) % (2 * Math.PI);
        if (a < 0) a += 2 * Math.PI;
        return a - Math.PI;
    }

    private static double smooth(double x) {
        x = Math.max(0, Math.min(1, x));
        return x * x * (3 - 2 * x);
    }

    private static double sq(double a) {
        return a * a;
    }

    private static int clamp255(double v) {
        return (int) Math.round(255 * Math.max(0, Math.min(1, v)));
    }
}
