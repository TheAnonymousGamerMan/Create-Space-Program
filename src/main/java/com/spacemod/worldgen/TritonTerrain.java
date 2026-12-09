package com.spacemod.worldgen;

import com.mojang.serialization.MapCodec;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.Planets;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

import java.util.ArrayList;
import java.util.List;

/**
 * Triton, Neptune's big moon (Dec 6), its own airless world: the surface height (absolute Y) and
 * the biome (a climate value: -0.9, 0 or 0.9) of a block column, from its real point on the sphere
 * (continuous over every cube edge, corner and the seam), as SaturnTerrain. Fixed patterns.
 *
 *  - The south polar cap: bright pinkish nitrogen frost from the pole up to about 20 degrees south,
 *    smooth, with geyser vents scattered over it (GeyserClient sprays tall dark plumes from vents()).
 *  - Cantaloupe terrain over the western northern lands: tightly packed round dimples some 30 blocks
 *    across, crossed by long double ridges.
 *  - The eastern lands: smooth plains with a few great flat walled plains (frozen lakes of icy lava,
 *    like Ruach and Tuonela Planitia), terraced rims, and only a few small craters (a young surface).
 *
 * Climate: -0.9 cap, 0 cantaloupe, 0.9 plains. Only depends on (x, z) and reads the moon's size from
 * Planets.
 */
public final class TritonTerrain {
    private TritonTerrain() {}

    public static final double DATUM = 63;

    public static final Height HEIGHT = new Height();
    public static final Climate CLIMATE = new Climate();

    public static final class Height implements DensityFunction.SimpleFunction {
        public final MapCodec<Height> mapCodec = MapCodec.unit(this);
        final KeyDispatchDataCodec<Height> codec = KeyDispatchDataCodec.of(mapCodec);

        @Override
        public double compute(FunctionContext context) {
            return height(context.blockX(), context.blockZ());
        }

        @Override
        public double minValue() { return -64; }

        @Override
        public double maxValue() { return 320; }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() { return codec; }
    }

    public static final class Climate implements DensityFunction.SimpleFunction {
        public final MapCodec<Climate> mapCodec = MapCodec.unit(this);
        final KeyDispatchDataCodec<Climate> codec = KeyDispatchDataCodec.of(mapCodec);

        @Override
        public double compute(FunctionContext context) {
            int c = Planets.get(Planets.TRITON.dimension()).circumference();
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
        public KeyDispatchDataCodec<? extends DensityFunction> codec() { return codec; }
    }

    public static double height(int x, int z) {
        int c = Planets.get(Planets.TRITON.dimension()).circumference();
        if (c <= 0) return DATUM;
        CubeSphere s = CubeSphere.of(c);
        CubeSphere.V3 p = s.point(x + SphereNoise.SAMPLE_OFFSET, z + SphereNoise.SAMPLE_OFFSET);
        return DATUM + relief(p.x(), p.y(), p.z(), s.radius());
    }

    public static double climate(double px, double py, double pz, double radius) {
        if (cap(px, py, pz, radius) > 0.5) return -0.9;
        return cantaloupe(px, py, pz, radius) > 0.5 ? 0.0 : 0.9;
    }

    /** The biome a climate value picks (as the moon's biome source does). */
    public static String biomeName(double climate) {
        return climate < -0.5 ? "triton_cap" : climate > 0.5 ? "triton_plains" : "triton_cantaloupe";
    }

    // ------------------------------------------------------------------ regions

    /** 1 on the south polar cap (south of about 20 S, its edge wavy), 0 off it. */
    public static double cap(double px, double py, double pz, double radius) {
        double edge = -0.34 + 0.08 * MoonTerrain.fbm(px * radius / 220, py * radius / 220 + 3.3, pz * radius / 220, 3, 1011);
        return MoonTerrain.smooth((edge - py) / 0.03);
    }

    /** 1 in the cantaloupe lands (western longitudes, -175 to -15 degrees), 0 in the eastern plains. */
    public static double cantaloupe(double px, double py, double pz, double radius) {
        double lon = Math.toDegrees(Math.atan2(pz, px));
        double wob = 14 * MoonTerrain.fbm(px * radius / 260 + 7.1, py * radius / 260, pz * radius / 260, 3, 1021);
        double l = lon + wob;
        return MoonTerrain.smooth((l + 175) / 8) * MoonTerrain.smooth((-15 - l) / 8);
    }

    // ------------------------------------------------------------------ height

    /** The walled plains: centre (lat, lon degrees) and angular radius (rad). */
    private static final double[][] PLAINS = {{25, 30, 0.16}, {10, 75, 0.12}, {38, 120, 0.14}, {-5, 150, 0.10}};
    private static final double[][] PLAIN_CENTRES = {unit(25, 30), unit(10, 75), unit(38, 120), unit(-5, 150)};

    /** Height above the datum (blocks) at a unit-sphere point. */
    public static double relief(double px, double py, double pz, double radius) {
        double X = px * radius, Y = py * radius, Z = pz * radius;
        double h = 20 + 2.5 * MoonTerrain.fbm(X / 110, Y / 110 + 2.6, Z / 110, 4, 1031);
        double capW = cap(px, py, pz, radius), cant = cantaloupe(px, py, pz, radius) * (1 - capW);
        double plains = (1 - capW) * (1 - cant);
        // cantaloupe: packed dimples and long double ridges
        if (cant > 0) {
            double dim = dimples(X, Y, Z, 30);
            double r1 = ridge(px, py, pz, radius, unit(30, -110), 4.0), r2 = ridge(px, py, pz, radius, unit(-60, -40), 4.0);
            h += cant * (-5 * dim + 4 * Math.max(r1, r2));
        }
        // the eastern plains: a few small craters and the flat walled plains
        if (plains > 0) {
            double sp = Math.max(60, radius * 0.18);
            h += plains * 0.6 * MoonTerrain.craters(X, Y, Z, radius, sp, 0.12, 81);
            for (int i = 0; i < PLAINS.length; i++) {
                double a = angle(px, py, pz, PLAIN_CENTRES[i]), t = a / PLAINS[i][2];
                if (t > 1.4) continue;
                double inside = 1 - MoonTerrain.smooth((t - 0.92) / 0.08); // a flat floor at 14
                double rim = 6 * Math.exp(-sq((t - 1.0) / 0.07)) + 3 * Math.exp(-sq((t - 1.12) / 0.06)); // terraced walls
                h = h * (1 - plains * inside) + plains * inside * 14 + plains * rim;
            }
        }
        // the polar cap: smoother, a frost layer a few blocks thick over the ground
        if (capW > 0) {
            double smoothGround = 22 + 1.2 * MoonTerrain.fbm(X / 160, Y / 160, Z / 160 + 9.9, 3, 1041);
            h = h * (1 - capW) + capW * smoothGround;
        }
        return h;
    }

    /** 1 at the bottom of a dimple, 0 at its edges: jittered cells sp blocks across. */
    static double dimples(double X, double Y, double Z, double sp) {
        int cx = (int) Math.floor(X / sp), cy = (int) Math.floor(Y / sp), cz = (int) Math.floor(Z / sp);
        double f1 = 1e9;
        for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
            long hh = MoonTerrain.hash(cx + dx, cy + dy, cz + dz, 1051);
            double ox = (cx + dx + MoonTerrain.unit(hh, 1)) * sp - X, oy = (cy + dy + MoonTerrain.unit(hh, 2)) * sp - Y,
                    oz = (cz + dz + MoonTerrain.unit(hh, 3)) * sp - Z;
            f1 = Math.min(f1, ox * ox + oy * oy + oz * oz);
        }
        double d = Math.sqrt(f1) / (0.55 * sp);
        return Math.max(0, 1 - d * d);
    }

    /** A double ridge along the great circle with this pole: 1 on each crest, w blocks apart from the line. */
    static double ridge(double px, double py, double pz, double radius, double[] n, double w) {
        double across = Math.abs(px * n[0] + py * n[1] + pz * n[2]) * radius;
        return Math.exp(-sq((across - w) / 2.0));
    }

    // ------------------------------------------------------------------ geysers

    /**
     * The geyser vents (unit vectors on the moon): 14 scattered over the cap between 45 and 65
     * degrees south, fixed.
     */
    public static List<double[]> vents() {
        List<double[]> out = new ArrayList<>();
        for (int i = 0; i < 14; i++) {
            long h = MoonTerrain.hash(i, 7, 3, 1061);
            double lat = -45 - 20 * MoonTerrain.unit(h, 1), lon = 360 * MoonTerrain.unit(h, 2) - 180;
            out.add(unit(lat, lon));
        }
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private static double[] unit(double latDeg, double lonDeg) {
        double la = Math.toRadians(latDeg), lo = Math.toRadians(lonDeg);
        return new double[]{Math.cos(la) * Math.cos(lo), Math.sin(la), Math.cos(la) * Math.sin(lo)};
    }

    private static double angle(double px, double py, double pz, double[] s) {
        return Math.acos(Math.max(-1, Math.min(1, px * s[0] + py * s[1] + pz * s[2])));
    }

    private static double sq(double a) {
        return a * a;
    }
}
