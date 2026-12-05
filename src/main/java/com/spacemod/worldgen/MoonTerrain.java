package com.spacemod.worldgen;

import com.mojang.serialization.MapCodec;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.Planets;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * The Moon's surface height (absolute Y) at a block column, from the column's real point on the
 * sphere, so the terrain is continuous over every cube edge, corner and the seam.
 *
 * Made of:
 *  - highlands and maria: a low-frequency noise on the sphere picks dark, low, smooth basins
 *    (maria, about 6 blocks below the datum) against brighter, rougher highlands (about 10 above);
 *  - craters on five scales (from ~0.9 R apart down to 12 blocks apart): each cell of a 3D grid
 *    may hold one, centred on the sphere, with a bowl, a raised rim fading out to 1.6 radii, a flat
 *    floor and a central peak on the big ones. Maria have fewer small craters (younger surface).
 *
 * The function only depends on (x, z); the noise settings wrap it in cache_2d and turn it into a
 * density with the Y gradient. It reads the Moon's size from {@link Planets} (half the
 * Overworld's), so it must not run before the world's sizes are known (they are, at server start).
 * The pattern is fixed (not seeded by the world seed) for now.
 */
public final class MoonTerrain implements DensityFunction.SimpleFunction {
    public static final MoonTerrain INSTANCE = new MoonTerrain();
    public static final MapCodec<MoonTerrain> MAP_CODEC = MapCodec.unit(INSTANCE);
    public static final KeyDispatchDataCodec<MoonTerrain> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

    /** Y of the mean surface (the datum, like the Overworld's sea level). */
    public static final double DATUM = 63;

    private MoonTerrain() {}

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

    /** The maria mask as a climate value: -1 highlands .. +1 mare (the biome source splits at 0). */
    public static final class Mare implements DensityFunction.SimpleFunction {
        public static final Mare INSTANCE = new Mare();
        public static final MapCodec<Mare> MAP_CODEC = MapCodec.unit(INSTANCE);
        public static final KeyDispatchDataCodec<Mare> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

        private Mare() {}

        @Override
        public double compute(FunctionContext context) {
            int c = Planets.get(Planets.MOON.dimension()).circumference();
            if (c <= 0) return -1;
            CubeSphere s = CubeSphere.of(c);
            CubeSphere.V3 p = s.point(context.blockX() + SphereNoise.SAMPLE_OFFSET, context.blockZ() + SphereNoise.SAMPLE_OFFSET);
            return mare(p.x() * s.radius(), p.y() * s.radius(), p.z() * s.radius(), s.radius()) * 2 - 1;
        }

        @Override
        public double minValue() { return -1; }

        @Override
        public double maxValue() { return 1; }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() { return CODEC; }
    }

    /** 0 highlands .. 1 mare at a point (blocks) on a moon of radius R. */
    static double mare(double qx, double qy, double qz, double radius) {
        double ms = Math.max(120, radius * 0.7);
        // a little domain warp and four octaves, so the basins aren't blocky value-noise shapes
        double wx = 0.35 * fbm(qx / ms + 5.2, qy / ms + 1.3, qz / ms + 7.7, 2, 51);
        double wy = 0.35 * fbm(qx / ms + 9.1, qy / ms + 3.4, qz / ms + 2.8, 2, 53);
        double wz = 0.35 * fbm(qx / ms + 4.6, qy / ms + 8.2, qz / ms + 6.1, 2, 57);
        double m = fbm(qx / ms + wx, qy / ms + wy, qz / ms + wz, 4, 11);
        return smooth((m - 0.06) / 0.16);
    }

    // ------------------------------------------------------------------ height

    public static double height(int x, int z) {
        int c = Planets.get(Planets.MOON.dimension()).circumference();
        if (c <= 0) return DATUM;
        CubeSphere s = CubeSphere.of(c);
        CubeSphere.V3 p = s.point(x + SphereNoise.SAMPLE_OFFSET, z + SphereNoise.SAMPLE_OFFSET);
        return DATUM + relief(p.x(), p.y(), p.z(), s.radius());
    }

    /** Relief (blocks above the datum) at unit-sphere point (px, py, pz) on a moon of radius R. */
    public static double relief(double px, double py, double pz, double radius) {
        double qx = px * radius, qy = py * radius, qz = pz * radius;
        // maria: big smooth basins
        double mare = mare(qx, qy, qz, radius);
        double high = 9 + 6 * fbm(qx / 70, qy / 70, qz / 70, 3, 23);
        double low = -6 + 1.2 * fbm(qx / 45, qy / 45, qz / 45, 2, 37);
        double h = high + (low - high) * mare;

        double[] spacing = {Math.max(220, radius * 0.9), Math.max(90, radius * 0.38), 70, 28, 12};
        for (int level = 0; level < spacing.length; level++) {
            double keep = level < 2 ? 0.75 : 0.75 * (1 - 0.65 * mare);
            h += craters(qx, qy, qz, radius, spacing[level], keep, level);
        }
        return Math.max(-110, Math.min(240, h));
    }

    static double craters(double qx, double qy, double qz, double radius, double sp, double keep, int level) {
        int cx = (int) Math.floor(qx / sp), cy = (int) Math.floor(qy / sp), cz = (int) Math.floor(qz / sp);
        double sum = 0;
        for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
            int ix = cx + dx, iy = cy + dy, iz = cz + dz;
            long h = hash(ix, iy, iz, level);
            if (unit(h, 0) > keep) continue;
            // centre: a random point in the cell, put on the sphere
            double ox = (ix + unit(h, 1)) * sp, oy = (iy + unit(h, 2)) * sp, oz = (iz + unit(h, 3)) * sp;
            double ol = Math.sqrt(ox * ox + oy * oy + oz * oz);
            if (ol < 1e-6 || Math.abs(ol - radius) > sp) continue; // cells far off the surface hold none
            ox *= radius / ol; oy *= radius / ol; oz *= radius / ol;
            double r = sp * (0.16 + 0.26 * unit(h, 4));
            double ddx = qx - ox, ddy = qy - oy, ddz = qz - oz;
            double d = Math.sqrt(ddx * ddx + ddy * ddy + ddz * ddz);
            if (d >= 1.6 * r) continue;
            double depth = r * (r > 100 ? 0.12 : 0.2), rim = r * 0.045;
            double t = d / r;
            double z;
            if (t < 1) {
                z = -depth * (1 - t * t) + rim * Math.pow(t, 6);
                z = Math.max(z, -depth * 0.82); // flat floor
                if (r > 45) z += depth * 0.45 * Math.exp(-(t / 0.13) * (t / 0.13)); // central peak
            } else {
                z = rim * (1 - smooth((t - 1) / 0.6));
            }
            sum += z;
        }
        return sum;
    }

    // ------------------------------------------------------------------ noise

    static double fbm(double x, double y, double z, int octaves, int seed) {
        double sum = 0, amp = 1, norm = 0;
        for (int o = 0; o < octaves; o++) {
            sum += amp * value(x, y, z, seed + o * 101);
            norm += amp;
            amp *= 0.5;
            // next octave: doubled and turned (breaks up the lattice's axis-aligned look)
            double nx = 1.6 * x + 1.2 * z, nz = -1.2 * x + 1.6 * z, ny = 2.03 * y + 0.37;
            x = nx + 0.71; y = ny; z = nz + 0.29;
        }
        return sum / norm;
    }

    /** Smooth 3D value noise in [-1, 1]. */
    private static double value(double x, double y, double z, int seed) {
        int x0 = (int) Math.floor(x), y0 = (int) Math.floor(y), z0 = (int) Math.floor(z);
        double fx = fade(x - x0), fy = fade(y - y0), fz = fade(z - z0);
        double v = 0;
        for (int i = 0; i < 8; i++) {
            int a = i & 1, b = (i >> 1) & 1, c = (i >> 2) & 1;
            double w = (a == 1 ? fx : 1 - fx) * (b == 1 ? fy : 1 - fy) * (c == 1 ? fz : 1 - fz);
            v += w * (unit(hash(x0 + a, y0 + b, z0 + c, seed), 0) * 2 - 1);
        }
        return v;
    }

    private static double fade(double t) { return t * t * t * (t * (t * 6 - 15) + 10); }

    static double smooth(double t) {
        t = Math.max(0, Math.min(1, t));
        return t * t * (3 - 2 * t);
    }

    static long hash(int x, int y, int z, int salt) {
        long h = 0x9E3779B97F4A7C15L ^ (x * 0xC2B2AE3D27D4EB4FL) ^ (y * 0x165667B19E3779F9L) ^ (z * 0xD6E8FEB86659FD93L) ^ (salt * 0xFF51AFD7ED558CCDL);
        h ^= h >>> 33; h *= 0xFF51AFD7ED558CCDL;
        h ^= h >>> 33; h *= 0xC4CEB9FE1A85EC53L;
        h ^= h >>> 33;
        return h;
    }

    /** The k-th uniform number in [0, 1) from a hash. */
    static double unit(long h, int k) {
        long v = h + k * 0x9E3779B97F4A7C15L;
        v ^= v >>> 31; v *= 0xBF58476D1CE4E5B9L; v ^= v >>> 29;
        return (v >>> 11) * 0x1.0p-53;
    }
}
