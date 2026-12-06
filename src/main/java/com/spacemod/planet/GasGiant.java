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
    /** The air (Atmosphere.of): density at the cloud tops, scale height, ceiling (m above the cloud tops). */
    public static final double AIR_DENSITY = 0.06, AIR_SCALE_HEIGHT = 80, AIR_CEILING = 520;
    /** Hand-off-style heights: warp stops above HUP - 20 on the way down (TimeWarp.floorAlt), above the air. */
    public static final double HUP = 720;
    /** Below this height above the cloud tops the pressure pushes a ship back out. */
    public static final double PUSH_ALT = 60;

    public static boolean is(SolarSystem.Body b) {
        return b != null && is(b.name);
    }

    /** Jupiter or Saturn, by body name. */
    public static boolean is(String name) {
        return NAME.equals(name) || SATURN.equals(name);
    }

    /** Whether a body has rings (Saturn). */
    public static boolean ringed(SolarSystem.Body b) {
        return b != null && SATURN.equals(b.name);
    }

    /** The cloud colour of a gas giant by name (Jupiter's or Saturn's). */
    public static int colour(String name, double lat, double lon) {
        return SATURN.equals(name) ? saturnColour(lat, lon) : colour(lat, lon);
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
