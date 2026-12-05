package com.spacemod.worldgen;

import com.mojang.serialization.MapCodec;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.Planets;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * The Nether's open surface (Dec 5): its height (absolute Y) at a block column, from the column's
 * real point on the sphere (continuous over every cube edge, corner and the seam), and its biome
 * as a climate value. The user chose an open surface: no bedrock roof, the five nether biomes out
 * under the sky, and lava seas.
 *
 * Made of:
 *  - lava seas: about a third of the surface lies under the lava (sea level 63), in broad seas
 *    and inlets with shelving shores;
 *  - the biomes, in regions a few hundred blocks across, chosen like vanilla's Nether from two
 *    smooth fields (temperature and humidity) by the nearest of five points: nether wastes in
 *    the middle (0, 0), soul sand valley (0, -0.5), warped forest (0, 0.5), crimson forest
 *    (0.4, 0), basalt deltas (-0.5, 0); the biome source in the world presets has the same points;
 *  - relief that follows the biome smoothly: steep ridged mountains in the wastes (up to about 70
 *    blocks), rolling hills in the forests, broad low valleys with odd spires in the soul sand
 *    valleys, and low jagged ground in the basalt deltas, much of it just at the lava (pools).
 *
 * Only depends on (x, z) and reads the Nether's size from Planets (the Overworld's), so it must
 * not run before the world's sizes are known. Fixed pattern (the world seed does not change it).
 */
public final class NetherTerrain implements DensityFunction.SimpleFunction {
    public static final NetherTerrain INSTANCE = new NetherTerrain();
    public static final MapCodec<NetherTerrain> MAP_CODEC = MapCodec.unit(INSTANCE);
    public static final KeyDispatchDataCodec<NetherTerrain> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

    public static final double DATUM = 63;
    /** The five biomes and their (temperature, humidity) points, as in the world presets' biome source. */
    public static final String[] BIOMES = {"nether_wastes", "soul_sand_valley", "warped_forest", "crimson_forest", "basalt_deltas"};
    public static final double[][] POINTS = {{0, 0}, {0, -0.5}, {0, 0.5}, {0.4, 0}, {-0.5, 0}};
    /** Continent noise below which it is lava sea; and the climate fields' stretch. */
    static final double SEA_LEVEL_NOISE = -0.12, CLIMATE_GAIN = 1.5;

    private NetherTerrain() {}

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

    /** The biome source's temperature field (see POINTS). */
    public static final class Climate implements DensityFunction.SimpleFunction {
        public static final Climate INSTANCE = new Climate();
        public static final MapCodec<Climate> MAP_CODEC = MapCodec.unit(INSTANCE);
        public static final KeyDispatchDataCodec<Climate> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

        private Climate() {}

        @Override
        public double compute(FunctionContext context) {
            int c = Planets.get(Planets.NETHER.dimension()).circumference();
            if (c <= 0) return 0;
            CubeSphere s = CubeSphere.of(c);
            CubeSphere.V3 p = s.point(context.blockX() + SphereNoise.SAMPLE_OFFSET, context.blockZ() + SphereNoise.SAMPLE_OFFSET);
            return temperature(p.x(), p.y(), p.z(), s.radius());
        }

        @Override
        public double minValue() { return -1; }

        @Override
        public double maxValue() { return 1; }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() { return CODEC; }
    }

    /** The biome source's humidity field (see POINTS). */
    public static final class Humidity implements DensityFunction.SimpleFunction {
        public static final Humidity INSTANCE = new Humidity();
        public static final MapCodec<Humidity> MAP_CODEC = MapCodec.unit(INSTANCE);
        public static final KeyDispatchDataCodec<Humidity> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

        private Humidity() {}

        @Override
        public double compute(FunctionContext context) {
            int c = Planets.get(Planets.NETHER.dimension()).circumference();
            if (c <= 0) return 0;
            CubeSphere s = CubeSphere.of(c);
            CubeSphere.V3 p = s.point(context.blockX() + SphereNoise.SAMPLE_OFFSET, context.blockZ() + SphereNoise.SAMPLE_OFFSET);
            return humidity(p.x(), p.y(), p.z(), s.radius());
        }

        @Override
        public double minValue() { return -1; }

        @Override
        public double maxValue() { return 1; }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() { return CODEC; }
    }

    /** The temperature field at a unit-sphere point: smooth, regions a few hundred blocks across. */
    public static double temperature(double px, double py, double pz, double radius) {
        double ms = Math.max(160, radius * 0.12);
        double n = MoonTerrain.fbm(px * radius / ms + 5.1, py * radius / ms + 2.3, pz * radius / ms + 7.7, 3, 401);
        return Math.max(-1, Math.min(1, CLIMATE_GAIN * n));
    }

    /** The humidity field at a unit-sphere point (independent of temperature). */
    public static double humidity(double px, double py, double pz, double radius) {
        double ms = Math.max(160, radius * 0.12);
        double n = MoonTerrain.fbm(px * radius / ms + 11.9, py * radius / ms + 8.4, pz * radius / ms + 0.6, 3, 409);
        return Math.max(-1, Math.min(1, CLIMATE_GAIN * n));
    }

    /** The biome index (see BIOMES): the nearest point to (t, h), as the biome source picks. */
    public static int biome(double t, double h) {
        int best = 0;
        double bd = Double.POSITIVE_INFINITY;
        for (int i = 0; i < POINTS.length; i++) {
            double d = sq(t - POINTS[i][0]) + sq(h - POINTS[i][1]);
            if (d < bd) { bd = d; best = i; }
        }
        return best;
    }

    // ------------------------------------------------------------------ height

    public static double height(int x, int z) {
        int c = Planets.get(Planets.NETHER.dimension()).circumference();
        if (c <= 0) return DATUM;
        CubeSphere s = CubeSphere.of(c);
        CubeSphere.V3 p = s.point(x + SphereNoise.SAMPLE_OFFSET, z + SphereNoise.SAMPLE_OFFSET);
        return DATUM + relief(p.x(), p.y(), p.z(), s.radius());
    }

    /** Height above (or below) the lava's level at a unit-sphere point, in blocks. */
    public static double relief(double px, double py, double pz, double radius) {
        double X = px * radius, Y = py * radius, Z = pz * radius;
        // seas and land
        double cs = Math.max(220, radius * 0.18);
        double cont = MoonTerrain.fbm(X / cs + 1.3, Y / cs + 9.1, Z / cs + 4.4, 4, 433);
        double shore = MoonTerrain.smooth((cont - SEA_LEVEL_NOISE) / 0.10); // 0 sea .. 1 land

        // how much of each biome's relief applies here (smooth in the two fields, so it blends at the borders)
        double t = temperature(px, py, pz, radius), hu = humidity(px, py, pz, radius);
        double[] w = new double[5];
        double wsum = 0;
        for (int i = 0; i < 5; i++) { w[i] = Math.exp(-(sq(t - POINTS[i][0]) + sq(hu - POINTS[i][1])) / 0.02); wsum += w[i]; }
        for (int i = 0; i < 5; i++) w[i] /= wsum;

        // the biomes' relief over the lava, each from its own noise
        double hills = 4 + 18 * (0.5 + 0.5 * MoonTerrain.fbm(X / 70 + 3.1, Y / 70, Z / 70 + 1.9, 3, 451));
        double ridge = 1 - Math.abs(MoonTerrain.fbm(X / 110 + 7.3, Y / 110 + 2.2, Z / 110, 4, 463));
        double mountains = 6 + 64 * Math.pow(ridge, 2.4) + 6 * MoonTerrain.fbm(X / 24, Y / 24 + 4.4, Z / 24, 2, 467);
        double valley = 3 + 5 * (0.5 + 0.5 * MoonTerrain.fbm(X / 90, Y / 90 + 1.1, Z / 90 + 6.6, 2, 479));
        // soul sand valleys: now and then a tall thin spire (like vanilla's basalt and bone pillars)
        double sp = MoonTerrain.fbm(X / 9 + 0.5, Y / 9, Z / 9 + 0.5, 1, 487);
        valley += 26 * Math.max(0, sp - 0.72) / 0.28;
        double jag = 1.5 + 5 * Math.abs(MoonTerrain.fbm(X / 12 + 2.2, Y / 12, Z / 12 + 8.8, 2, 491)) - 2.5 * Math.max(0, MoonTerrain.fbm(X / 30, Y / 30, Z / 30 + 3.3, 2, 499));
        double land = w[0] * mountains + w[1] * valley + w[2] * hills + w[3] * hills + w[4] * jag;

        // the sea floor: shelving down from the shore, 4..22 below the lava
        double floor = -4 - 18 * MoonTerrain.smooth((SEA_LEVEL_NOISE - cont) / 0.35)
                + 3 * MoonTerrain.fbm(X / 40, Y / 40 + 5.5, Z / 40, 2, 503);
        return floor + (land - floor) * shore;
    }

    private static double sq(double a) {
        return a * a;
    }
}
