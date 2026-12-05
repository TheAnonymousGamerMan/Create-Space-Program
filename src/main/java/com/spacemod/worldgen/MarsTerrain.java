package com.spacemod.worldgen;

import com.mojang.serialization.MapCodec;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.Planets;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * Mars's surface height (absolute Y) at a block column, from the column's real point on the
 * sphere (continuous over every cube edge, corner and the seam), Nov 30.
 *
 * Made of:
 *  - the dichotomy: smooth northern lowlands (about 12 below the datum) against rougher, cratered
 *    southern highlands (about 14 above), along a wavy boundary near 20-35 degrees north;
 *  - shield volcanoes: one great one (Olympus-like) and three in a row on a bulge (Tharsis-like)
 *    near the equator in the west, one more (Elysium-like) in the east; broad, gentle cones with a
 *    caldera, up to 0.15 R (at most 120 blocks) high;
 *  - a great canyon (Valles Marineris-like) running east from the volcanoes along the equator:
 *    flat floored, steep walled, tapering at both ends;
 *  - craters on three scales, softened (older, eroded), fewer on the lowlands;
 *  - small domes under the polar caps (their ice and snow come from the biomes and surface rule).
 *
 * Like MoonTerrain the function only depends on (x, z) and reads Mars's size from Planets (half
 * the Overworld's), so it must not run before the world's sizes are known. Fixed pattern.
 */
public final class MarsTerrain implements DensityFunction.SimpleFunction {
    public static final MarsTerrain INSTANCE = new MarsTerrain();
    public static final MapCodec<MarsTerrain> MAP_CODEC = MapCodec.unit(INSTANCE);
    public static final KeyDispatchDataCodec<MarsTerrain> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

    public static final double DATUM = 63;
    /** Latitude (degrees, before its wobble) beyond which the polar caps lie. */
    public static final double CAP_LAT = 77;

    private MarsTerrain() {}

    @Override
    public double compute(FunctionContext context) {
        return height(context.blockX(), context.blockZ());
    }

    @Override
    public double minValue() { return -64; }

    @Override
    public double maxValue() { return 320; }

    @Override
    public KeyDispatchDataCodec<? extends DensityFunction> codec() { return CODEC; }

    /** The biome as a climate value: -0.9 polar cap, 0 highlands, +0.9 lowlands (the biome source splits at -0.5 and 0.5). */
    public static final class Climate implements DensityFunction.SimpleFunction {
        public static final Climate INSTANCE = new Climate();
        public static final MapCodec<Climate> MAP_CODEC = MapCodec.unit(INSTANCE);
        public static final KeyDispatchDataCodec<Climate> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

        private Climate() {}

        @Override
        public double compute(FunctionContext context) {
            int c = Planets.get(Planets.MARS.dimension()).circumference();
            if (c <= 0) return 0;
            CubeSphere s = CubeSphere.of(c);
            CubeSphere.V3 p = s.point(context.blockX() + SphereNoise.SAMPLE_OFFSET, context.blockZ() + SphereNoise.SAMPLE_OFFSET);
            return climate(p.x(), p.y(), p.z(), s.radius());
        }

        @Override
        public double minValue() { return -1; }

        @Override
        public double maxValue() { return 1; }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() { return CODEC; }
    }

    public static double climate(double px, double py, double pz, double radius) {
        if (polar(px, py, pz, radius)) return -0.9;
        return lowland(px, py, pz, radius) > 0.5 ? 0.9 : 0.0;
    }

    /** Inside a polar cap: beyond CAP_LAT, its edge wobbling by about 3 degrees. */
    public static boolean polar(double px, double py, double pz, double radius) {
        double lat = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, py))));
        double ms = Math.max(60, radius * 0.25);
        double wobble = 3.0 * MoonTerrain.fbm(px * radius / ms + 3.3, py * radius / ms, pz * radius / ms + 8.1, 2, 211);
        return Math.abs(lat) > CAP_LAT + wobble;
    }

    /** 0 highlands .. 1 lowlands: the northern plains, behind a wavy boundary. */
    public static double lowland(double px, double py, double pz, double radius) {
        double ms = Math.max(140, radius * 0.8);
        double n = MoonTerrain.fbm(px * radius / ms + 1.7, py * radius / ms + 4.2, pz * radius / ms + 2.9, 3, 131);
        return MoonTerrain.smooth((py - 0.42 + 0.35 * n) / 0.16);
    }

    // ------------------------------------------------------------------ height

    public static double height(int x, int z) {
        int c = Planets.get(Planets.MARS.dimension()).circumference();
        if (c <= 0) return DATUM;
        CubeSphere s = CubeSphere.of(c);
        CubeSphere.V3 p = s.point(x + SphereNoise.SAMPLE_OFFSET, z + SphereNoise.SAMPLE_OFFSET);
        return DATUM + relief(p.x(), p.y(), p.z(), s.radius());
    }

    /** {latitude, longitude, height share, radius share} of each shield volcano. */
    static final double[][] VOLCANOES = {
            {18, -134, 1.00, 1.00},  // the great one
            {-9, -112, 0.55, 0.45},  // the row of three
            {1, -104, 0.58, 0.45},
            {11, -96, 0.52, 0.42},
            {25, 147, 0.45, 0.50},   // the eastern one
    };
    /** The canyon: from (lat, lon) to (lat, lon), degrees. */
    static final double[] CANYON = {-6, -82, -10, -28};

    /**
     * Height of the great volcano (blocks): 0.15 R, at most 120. Was 0.42 R (Nov 30): on the 4096
     * test world (R 326) it stood 137 blocks high on a base 200 blocks across and bent the whole
     * globe out of round seen from orbit.
     */
    public static double volcanoHeight(double radius) {
        return Math.min(120, 0.15 * radius);
    }

    /** Base radius of the great volcano (blocks). */
    public static double volcanoBase(double radius) {
        return Math.min(260, 0.45 * radius);
    }

    /** Depth and half width of the canyon at its middle (blocks). */
    public static double canyonDepth(double radius) {
        return Math.min(60, 0.1 * radius);
    }

    public static double canyonWidth(double radius) {
        return Math.max(14, 0.05 * radius);
    }

    /** Relief (blocks above the datum) at unit-sphere point (px, py, pz) on a planet of radius R. */
    public static double relief(double px, double py, double pz, double radius) {
        double qx = px * radius, qy = py * radius, qz = pz * radius;
        double low = lowland(px, py, pz, radius);
        double high = 14 + 7 * MoonTerrain.fbm(qx / 80, qy / 80, qz / 80, 3, 141);
        double plain = -12 + 1.5 * MoonTerrain.fbm(qx / 50, qy / 50, qz / 50, 2, 143);
        double h = high + (plain - high) * low;
        // a broad bulge under the row of volcanoes
        h += Math.min(25, 0.04 * radius) * bump(px, py, pz, 0, -110, 0.55);

        double hv = volcanoHeight(radius), rv = volcanoBase(radius);
        for (double[] v : VOLCANOES) h += shield(px, py, pz, radius, v[0], v[1], hv * v[2], rv * v[3]);
        h += canyon(px, py, pz, radius);

        double[] spacing = {Math.max(220, radius * 0.9), Math.max(90, radius * 0.38), 45};
        for (int level = 0; level < spacing.length; level++) {
            double keep = 0.55 * (1 - 0.6 * low);
            h += 0.6 * MoonTerrain.craters(qx, qy, qz, radius, spacing[level], keep, 10 + level);
        }
        h += 1.5 * MoonTerrain.fbm(qx / 18, qy / 18, qz / 18, 2, 151);
        // the polar caps sit on low domes
        h += 8 * MoonTerrain.smooth((Math.abs(py) - 0.96) / 0.035);
        return Math.max(-110, Math.min(240, h));
    }

    static double[] dir(double latDeg, double lonDeg) {
        double la = Math.toRadians(latDeg), lo = Math.toRadians(lonDeg);
        return new double[]{Math.cos(la) * Math.cos(lo), Math.sin(la), Math.cos(la) * Math.sin(lo)};
    }

    /** Angle (radians) between a point and a direction. */
    private static double angle(double px, double py, double pz, double[] d) {
        double dot = px * d[0] + py * d[1] + pz * d[2];
        return Math.acos(Math.max(-1, Math.min(1, dot)));
    }

    /** A smooth 0..1 hill of angular radius w (radians) round (lat, lon). */
    private static double bump(double px, double py, double pz, double lat, double lon, double w) {
        double a = angle(px, py, pz, dir(lat, lon)) / w;
        return a >= 1 ? 0 : (1 - a * a) * (1 - a * a);
    }

    /** A shield volcano: a broad cone (concave flanks), a steep foot scarp, a caldera at the top. */
    static double shield(double px, double py, double pz, double radius, double lat, double lon, double height, double base) {
        double d = angle(px, py, pz, dir(lat, lon)) * radius; // blocks along the ground
        double t = d / base;
        if (t >= 1.15) return 0;
        double z;
        if (t < 1) z = height * Math.pow(1 - t, 1.7) + 0.06 * height * MoonTerrain.smooth((1 - t) / 0.08);
        else z = 0.06 * height * (1 - MoonTerrain.smooth((t - 1) / 0.15));
        double cr = 0.09; // caldera radius (share of the base)
        if (t < cr) {
            double rim = height * Math.pow(1 - cr, 1.7);
            z = Math.min(z, rim - 0.12 * height * MoonTerrain.smooth((cr - t) / 0.03));
        }
        return z;
    }

    /** The canyon's depth (negative) at a point: a flat floor, steep walls, tapering at the ends. */
    static double canyon(double px, double py, double pz, double radius) {
        double[] a = dir(CANYON[0], CANYON[1]), b = dir(CANYON[2], CANYON[3]);
        // the great circle through a and b: its pole n; distance off it and position along it
        double nx = a[1] * b[2] - a[2] * b[1], ny = a[2] * b[0] - a[0] * b[2], nz = a[0] * b[1] - a[1] * b[0];
        double nl = Math.sqrt(nx * nx + ny * ny + nz * nz);
        nx /= nl; ny /= nl; nz /= nl;
        double off = Math.asin(Math.max(-1, Math.min(1, px * nx + py * ny + pz * nz))) * radius; // blocks off the line
        double span = Math.acos(Math.max(-1, Math.min(1, a[0] * b[0] + a[1] * b[1] + a[2] * b[2])));
        // position along the arc: the point projected into the circle's plane, measured from a
        double sx = px - nx * (px * nx + py * ny + pz * nz), sy = py - ny * (px * nx + py * ny + pz * nz), sz = pz - nz * (px * nx + py * ny + pz * nz);
        double sl = Math.sqrt(sx * sx + sy * sy + sz * sz);
        if (sl < 1e-9) return 0;
        double ca = (sx * a[0] + sy * a[1] + sz * a[2]) / sl;
        // a x s along n: positive in the direction of b
        double cx = a[1] * sz - a[2] * sy, cy = a[2] * sx - a[0] * sz, cz = a[0] * sy - a[1] * sx;
        double sa = (cx * nx + cy * ny + cz * nz) / sl;
        double u = Math.atan2(sa, ca) / span; // 0 at a, 1 at b
        if (u < -0.1 || u > 1.1) return 0;
        double ends = MoonTerrain.smooth((u + 0.1) / 0.25) * MoonTerrain.smooth((1.1 - u) / 0.25);
        double width = canyonWidth(radius) * (0.6 + 0.4 * ends);
        double depth = canyonDepth(radius) * ends;
        // wavy walls
        double wob = 0.25 * width * MoonTerrain.fbm(u * 9, 0.5, off / 40, 2, 161);
        double k = Math.abs(off + wob) / width;
        if (k >= 1.3) return 0;
        // flat floor to 0.55, steep walls to 1, a shallow slope beyond
        double z = k < 0.55 ? 1 : k < 1 ? 1 - MoonTerrain.smooth((k - 0.55) / 0.45) * 0.9 : 0.1 * (1 - MoonTerrain.smooth((k - 1) / 0.3));
        return -depth * z;
    }
}
