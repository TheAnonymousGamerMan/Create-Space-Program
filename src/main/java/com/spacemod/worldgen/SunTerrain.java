package com.spacemod.worldgen;

import com.mojang.serialization.MapCodec;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.Planets;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

import java.util.Random;

/**
 * The Sun's surface height (absolute Y) at a block column, from the column's real point on the
 * sphere (continuous over every cube edge, corner and the seam), Nov 30.
 *
 * A lava ocean at the datum (Y 63) with a crust floating on it, more lava than land (about two
 * thirds lava, Dec 2):
 *  - granulation: plates about GRANULE blocks across, gently domed, a few blocks above the lava,
 *    with narrow lava lanes between them (Worley cells on the sphere);
 *  - supergranulation: a slow swell over about 180 blocks, mostly under the lava, so the granules
 *    gather into rafts and islands with open lava seas between them;
 *  - sunspots in two belts (8-35 degrees north and south), mostly in pairs: a flat solid umbra, a
 *    penumbra of radial ridges round it (solid ground: the safe places to land), and faculae (a
 *    bright biome) in a ring outside.
 *
 * Like MarsTerrain it only depends on (x, z) and reads the Sun's size from Planets, so it must not
 * run before the world's sizes are known. Fixed pattern.
 */
public final class SunTerrain implements DensityFunction.SimpleFunction {
    public static final SunTerrain INSTANCE = new SunTerrain();
    public static final MapCodec<SunTerrain> MAP_CODEC = MapCodec.unit(INSTANCE);
    public static final KeyDispatchDataCodec<SunTerrain> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

    public static final double DATUM = 63;
    /** Size of a granule (blocks). */
    public static final double GRANULE = 22;
    /** Width (blocks) of the lava lanes between granules, and how deep they go under the lava's surface. */
    public static final double LANE = 1.8, LANE_DEPTH = 3;
    /** Umbra height above the lava (blocks). */
    public static final double UMBRA = 3.5;
    /** The slow swell under the crust: its mean and size (blocks). Below the lava it leaves open lava seas (Dec 2: more lava than land). */
    public static final double SWELL_MEAN = -3.5, SWELL = 3.2;
    /** How many sunspots (in groups of one or two). */
    public static final int SPOT_GROUPS = 24;

    private SunTerrain() {}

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

    /** The biome as a climate value: -0.9 sunspot, 0 photosphere, +0.9 faculae (the biome source splits at -0.5 and 0.5). */
    public static final class Climate implements DensityFunction.SimpleFunction {
        public static final Climate INSTANCE = new Climate();
        public static final MapCodec<Climate> MAP_CODEC = MapCodec.unit(INSTANCE);
        public static final KeyDispatchDataCodec<Climate> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

        private Climate() {}

        @Override
        public double compute(FunctionContext context) {
            int c = Planets.get(Planets.SUN.dimension()).circumference();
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
        double t = nearestSpot(px, py, pz, radius)[0];
        return t < 1 ? -0.9 : t < 1.7 ? 0.9 : 0.0;
    }

    // ------------------------------------------------------------------ height

    public static double height(int x, int z) {
        int c = Planets.get(Planets.SUN.dimension()).circumference();
        if (c <= 0) return DATUM + 3;
        CubeSphere s = CubeSphere.of(c);
        CubeSphere.V3 p = s.point(x + SphereNoise.SAMPLE_OFFSET, z + SphereNoise.SAMPLE_OFFSET);
        return DATUM + relief(p.x(), p.y(), p.z(), s.radius());
    }

    /** Height above the lava's surface at a unit direction on a Sun of this radius. */
    public static double relief(double px, double py, double pz, double radius) {
        double qx = px * radius, qy = py * radius, qz = pz * radius;
        double swell = SWELL_MEAN + SWELL * MoonTerrain.fbm(qx / 180, qy / 180, qz / 180, 2, 401);
        double gran = granulation(qx, qy, qz) + swell;
        double[] spot = nearestSpot(px, py, pz, radius);
        double t = spot[0];
        if (t >= 1.15) return gran;
        double h;
        if (t < 0.45) {
            h = UMBRA + 0.4 * MoonTerrain.fbm(qx / 12, qy / 12, qz / 12, 2, 409);
        } else {
            // penumbra: ridges running out from the centre
            h = UMBRA - 0.8 + 0.9 * Math.cos(spot[1] * 34) * MoonTerrain.smooth((t - 0.45) / 0.15);
        }
        double w = 1 - MoonTerrain.smooth((t - 1) / 0.15);
        return gran + (h - gran) * w;
    }

    /** Granules: domed plates a few blocks above the lava, with lava lanes between them. */
    static double granulation(double qx, double qy, double qz) {
        double g = GRANULE;
        int cx = (int) Math.floor(qx / g), cy = (int) Math.floor(qy / g), cz = (int) Math.floor(qz / g);
        double f1 = Double.MAX_VALUE, f2 = Double.MAX_VALUE;
        long h1 = 0;
        for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
            int ix = cx + dx, iy = cy + dy, iz = cz + dz;
            long h = MoonTerrain.hash(ix, iy, iz, 419);
            double ox = (ix + 0.15 + 0.7 * MoonTerrain.unit(h, 1)) * g, oy = (iy + 0.15 + 0.7 * MoonTerrain.unit(h, 2)) * g,
                    oz = (iz + 0.15 + 0.7 * MoonTerrain.unit(h, 3)) * g;
            double ddx = qx - ox, ddy = qy - oy, ddz = qz - oz;
            double d = Math.sqrt(ddx * ddx + ddy * ddy + ddz * ddz);
            if (d < f1) { f2 = f1; f1 = d; h1 = h; }
            else if (d < f2) f2 = d;
        }
        double edge = (f2 - f1) / 2; // distance to the lane's middle, about
        double plate = 2.0 + 1.6 * MoonTerrain.unit(h1, 4) + 1.8 * (1 - Math.min(1, f1 / (0.75 * g)));
        if (edge >= LANE) return plate;
        return -LANE_DEPTH + (plate + LANE_DEPTH) * MoonTerrain.smooth(edge / LANE);
    }

    // ------------------------------------------------------------------ sunspots

    /** One spot: unit centre and its radius as a share of the Sun's radius. */
    record Spot(double x, double y, double z, double share) {}

    private static volatile Spot[] spots;

    static Spot[] spots() {
        Spot[] s = spots;
        if (s != null) return s;
        Random r = new Random(0x5A7L);
        java.util.List<Spot> out = new java.util.ArrayList<>();
        for (int i = 0; i < SPOT_GROUPS; i++) {
            double lat = Math.toRadians((8 + 27 * r.nextDouble()) * (r.nextBoolean() ? 1 : -1));
            double lon = 2 * Math.PI * r.nextDouble();
            double share = 0.018 + 0.03 * r.nextDouble();
            out.add(at(lat, lon, share));
            if (r.nextDouble() < 0.65) { // a follower spot to the east, a little poleward, smaller
                double gap = share * (2.6 + 1.5 * r.nextDouble());
                double lat2 = lat + Math.signum(lat) * gap * 0.3, lon2 = lon + gap / Math.cos(lat);
                out.add(at(lat2, lon2, share * (0.55 + 0.3 * r.nextDouble())));
            }
        }
        s = out.toArray(new Spot[0]);
        spots = s;
        return s;
    }

    private static Spot at(double lat, double lon, double share) {
        return new Spot(Math.cos(lat) * Math.cos(lon), Math.sin(lat), Math.cos(lat) * Math.sin(lon), share);
    }

    /** The first spot's centre (unit direction), for the test. */
    public static double[] firstSpotCentre() {
        Spot s = spots()[0];
        return new double[]{s.x, s.y, s.z};
    }

    /** Spot radius in blocks for a spot of this share on a Sun of this radius (at least 24, at most 160). */
    public static double spotRadius(double share, double radius) {
        return Math.max(24, Math.min(160, share * radius));
    }

    /**
     * {distance from the nearest spot's centre over its radius, the angle round that centre} for a
     * unit direction; {inf, 0} far from every spot.
     */
    static double[] nearestSpot(double px, double py, double pz, double radius) {
        double best = Double.POSITIVE_INFINITY, angle = 0;
        for (Spot s : spots()) {
            double dot = px * s.x + py * s.y + pz * s.z;
            if (dot < 0.9) continue;
            double d = Math.acos(Math.min(1, dot)) * radius;
            double t = d / spotRadius(s.share, radius);
            if (t < best) {
                best = t;
                // the angle round the centre: east and north at the centre
                double ex = -s.z, ez = s.x, el = Math.hypot(ex, ez);
                if (el < 1e-9) { ex = 1; ez = 0; el = 1; }
                ex /= el; ez /= el;
                double cl = Math.max(1e-9, Math.hypot(s.x, s.z));
                double nx = -s.x * s.y / cl, ny = cl, nz = -s.z * s.y / cl;
                double rx = px - s.x * dot, ry = py - s.y * dot, rz = pz - s.z * dot;
                angle = Math.atan2(rx * nx + ry * ny + rz * nz, rx * ex + rz * ez);
            }
        }
        return new double[]{best, angle};
    }
}
