package com.spacemod.worldgen;

import com.mojang.serialization.MapCodec;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * Jupiter's four moons (Dec 6), each its own small airless world: the surface height (absolute Y)
 * and the biome (a climate value: -0.9, 0 or 0.9) of a block column, from its real point on the
 * sphere (continuous over every cube edge, corner and the seam), like MarsTerrain. Fixed patterns
 * (the world seed doesn't change them).
 *
 *  - Io: young sulphur plains (no craters), dark volcanic paterae with glowing floors, a few
 *    tall isolated mountains, white sulphur-dioxide frost round the poles and in patches.
 *  - Europa: very flat bright ice crossed by brown double-ridged cracks (lineae) and patches of
 *    jumbled blue "chaos" ice.
 *  - Ganymede: old dark cratered terrain against lighter bands of parallel grooves, frosty poles.
 *  - Callisto: dark and saturated with craters, with a great multi-ringed basin (Valhalla-like)
 *    whose bright centre is the only light ground.
 *
 * Climate: Io 0.9 patera, 0 plains, -0.9 frost; Europa 0.9 lineae, 0 ice, -0.9 chaos; Ganymede 0.9
 * dark, 0 grooved, -0.9 polar; Callisto 0 dark, -0.9 bright. Only depends on (x, z) and reads the
 * moon's size from Planets, so it must not run before the world's sizes are known.
 */
public final class JovianTerrain {
    private JovianTerrain() {}

    public static final double DATUM = 63;

    public enum Style {
        IO, EUROPA, GANYMEDE, CALLISTO;

        public final Height height = new Height(this);
        public final Climate climate = new Climate(this);

        public Planet planet() {
            return switch (this) {
                case IO -> Planets.IO;
                case EUROPA -> Planets.EUROPA;
                case GANYMEDE -> Planets.GANYMEDE;
                case CALLISTO -> Planets.CALLISTO;
            };
        }
    }

    public static final class Height implements DensityFunction.SimpleFunction {
        final Style style;
        public final MapCodec<Height> mapCodec;
        final KeyDispatchDataCodec<Height> codec;

        Height(Style style) {
            this.style = style;
            this.mapCodec = MapCodec.unit(this);
            this.codec = KeyDispatchDataCodec.of(mapCodec);
        }

        @Override
        public double compute(FunctionContext context) {
            return height(style, context.blockX(), context.blockZ());
        }

        @Override
        public double minValue() { return -64; }

        @Override
        public double maxValue() { return 320; }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() { return codec; }
    }

    public static final class Climate implements DensityFunction.SimpleFunction {
        final Style style;
        public final MapCodec<Climate> mapCodec;
        final KeyDispatchDataCodec<Climate> codec;

        Climate(Style style) {
            this.style = style;
            this.mapCodec = MapCodec.unit(this);
            this.codec = KeyDispatchDataCodec.of(mapCodec);
        }

        @Override
        public double compute(FunctionContext context) {
            int c = Planets.get(style.planet().dimension()).circumference();
            if (c <= 0) return 0;
            CubeSphere s = CubeSphere.of(c);
            CubeSphere.V3 p = s.point(context.blockX() + SphereNoise.SAMPLE_OFFSET, context.blockZ() + SphereNoise.SAMPLE_OFFSET);
            return climate(style, p.x(), p.y(), p.z(), s.radius());
        }

        @Override
        public double minValue() { return -1; }

        @Override
        public double maxValue() { return 1; }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() { return codec; }
    }

    public static double height(Style style, int x, int z) {
        int c = Planets.get(style.planet().dimension()).circumference();
        if (c <= 0) return DATUM;
        CubeSphere s = CubeSphere.of(c);
        CubeSphere.V3 p = s.point(x + SphereNoise.SAMPLE_OFFSET, z + SphereNoise.SAMPLE_OFFSET);
        return DATUM + relief(style, p.x(), p.y(), p.z(), s.radius());
    }

    /** Height above the datum (blocks) at a unit-sphere point. */
    public static double relief(Style style, double px, double py, double pz, double radius) {
        return switch (style) {
            case IO -> io(px, py, pz, radius);
            case EUROPA -> europa(px, py, pz, radius);
            case GANYMEDE -> ganymede(px, py, pz, radius);
            case CALLISTO -> callisto(px, py, pz, radius);
        };
    }

    public static double climate(Style style, double px, double py, double pz, double radius) {
        double X = px * radius, Y = py * radius, Z = pz * radius;
        switch (style) {
            case IO -> {
                if (pateraDepth(px, py, pz, radius) > 0.5) return 0.9;
                // frost in patches, growing into caps towards the poles (ragged edges, no straight line)
                double frost = MoonTerrain.fbm(X / 140 + 3.3, Y / 140, Z / 140 + 1.1, 3, 611) + 1.3 * MoonTerrain.smooth((Math.abs(py) - 0.62) / 0.3);
                return frost > 0.55 ? -0.9 : 0.0;
            }
            case EUROPA -> {
                if (linea(X, Y, Z) > 0.35) return 0.9;
                return chaos(X, Y, Z) > 0.5 ? -0.9 : 0.0;
            }
            case GANYMEDE -> {
                if (Math.abs(py) + 0.12 * MoonTerrain.fbm(X / 90, Y / 90, Z / 90 + 6.2, 3, 691) > 0.86) return -0.9;
                return grooved(X, Y, Z) > 0.5 ? 0.0 : 0.9;
            }
            case CALLISTO -> {
                return basinDistance(px, py, pz) < 0.13 + 0.02 * MoonTerrain.fbm(X / 40, Y / 40, Z / 40, 2, 697) ? -0.9 : 0.0;
            }
        }
        return 0;
    }

    /** The biome a climate value picks (as the moon's biome source does). */
    public static String biomeName(Style style, double climate) {
        String[] b = switch (style) {
            case IO -> new String[]{"io_frost", "io_plains", "io_patera"};
            case EUROPA -> new String[]{"europa_chaos", "europa_ice", "europa_lineae"};
            case GANYMEDE -> new String[]{"ganymede_polar", "ganymede_grooved", "ganymede_dark"};
            case CALLISTO -> new String[]{"callisto_bright", "callisto_dark", "callisto_dark"};
        };
        return climate < -0.5 ? b[0] : climate > 0.5 ? b[2] : b[1];
    }

    // ------------------------------------------------------------------ Io

    /** Io's paterae: fixed volcanic depressions (centre unit vectors and radii in blocks scaled with the moon). */
    private static final double[][] PATERAE = spots(40, 719, 0.02, 0.05);
    /** Io's isolated mountains. */
    private static final double[][] MASSIFS = spots(8, 733, 0.03, 0.06);

    /** How deep inside a patera a point is: 1 at its floor, 0 outside. */
    static double pateraDepth(double px, double py, double pz, double radius) {
        double best = 0;
        for (double[] s : PATERAE) {
            double d = angle(px, py, pz, s) / s[3];
            if (d < 1) best = Math.max(best, 1 - MoonTerrain.smooth((d - 0.7) / 0.3));
        }
        return best;
    }

    static double io(double px, double py, double pz, double radius) {
        double X = px * radius, Y = py * radius, Z = pz * radius;
        double h = 3 * MoonTerrain.fbm(X / 90, Y / 90 + 2.2, Z / 90, 4, 601) + 1.5 * MoonTerrain.fbm(X / 25, Y / 25, Z / 25 + 4.1, 2, 607);
        // paterae: flat floors 7 down with a low rim
        for (double[] s : PATERAE) {
            double d = angle(px, py, pz, s) / s[3];
            if (d < 1.3) {
                double floor = -7 * (1 - MoonTerrain.smooth((d - 0.75) / 0.25));
                double rim = 2.5 * Math.exp(-sq((d - 1.0) / 0.12));
                h += floor + rim;
            }
        }
        // isolated mountains: steep blocky massifs, up to about 55 high
        for (double[] s : MASSIFS) {
            double d = angle(px, py, pz, s) / s[3];
            if (d < 1) {
                double top = 25 + 30 * s[4];
                h += top * Math.pow(1 - MoonTerrain.smooth(d), 1.6) * (0.85 + 0.15 * MoonTerrain.fbm(X / 12, Y / 12, Z / 12, 2, 613));
            }
        }
        return h;
    }

    // ------------------------------------------------------------------ Europa

    /** A crack: 1 on its line, 0 away (the zero set of a stretched noise field, so long curving lines). */
    static double linea(double X, double Y, double Z) {
        double best = 0;
        for (int k = 0; k < 3; k++) {
            double s = 260 + 140 * k;
            double n = MoonTerrain.fbm(X / s + 7.1 * k, Y / s + 3.3, Z / s - 2.9 * k, 2, 631 + k * 7);
            double w = 0.025;
            best = Math.max(best, Math.max(0, 1 - Math.abs(n) / w));
        }
        return best;
    }

    static double chaos(double X, double Y, double Z) {
        return MoonTerrain.fbm(X / 220 + 1.7, Y / 220 + 5.5, Z / 220, 3, 653) > 0.38 ? 1 : 0;
    }

    static double europa(double px, double py, double pz, double radius) {
        double X = px * radius, Y = py * radius, Z = pz * radius;
        double h = 1.5 * MoonTerrain.fbm(X / 120, Y / 120, Z / 120 + 9.1, 3, 641);
        // double ridges along the cracks: two crests with a groove between
        double l = linea(X, Y, Z);
        h += 3.0 * l * (1 - 0.7 * Math.exp(-sq((1 - l) / 0.12)));
        // chaos: jumbled blocks of raised ice
        if (chaos(X, Y, Z) > 0.5) h += 2 + 3 * Math.abs(MoonTerrain.fbm(X / 9, Y / 9, Z / 9, 2, 659));
        return h;
    }

    // ------------------------------------------------------------------ Ganymede

    static double grooved(double X, double Y, double Z) {
        return MoonTerrain.fbm(X / 300 + 4.4, Y / 300, Z / 300 + 2.2, 3, 671) > 0.0 ? 1 : 0;
    }

    static double ganymede(double px, double py, double pz, double radius) {
        double X = px * radius, Y = py * radius, Z = pz * radius;
        double h = 4 * MoonTerrain.fbm(X / 150, Y / 150, Z / 150, 4, 661);
        double band = MoonTerrain.fbm(X / 300 + 4.4, Y / 300, Z / 300 + 2.2, 3, 671);
        double g = MoonTerrain.smooth(band / 0.1 + 0.5); // 0 dark .. 1 grooved
        // grooves: parallel ridges, their direction turning slowly across the band
        double dir = MoonTerrain.fbm(X / 500, Y / 500 + 1.9, Z / 500, 2, 677) * 3.0;
        double along = X * Math.cos(dir) + Z * Math.sin(dir) + Y * 0.3;
        h += g * 2.2 * Math.sin(along / 7.0);
        // the dark terrain keeps its craters; the grooved bands are younger and smoother
        h += (1 - 0.8 * g) * (MoonTerrain.craters(X, Y, Z, radius, 160, 0.5, 3) + MoonTerrain.craters(X, Y, Z, radius, 55, 0.4, 4) * 0.7);
        return h;
    }

    // ------------------------------------------------------------------ Callisto

    /** The great basin's centre: 15 deg N, 56 deg W. */
    private static final double[] BASIN = unit(15, -56);

    static double basinDistance(double px, double py, double pz) {
        return angle(px, py, pz, BASIN); // radians
    }

    static double callisto(double px, double py, double pz, double radius) {
        double X = px * radius, Y = py * radius, Z = pz * radius;
        double h = 2 * MoonTerrain.fbm(X / 140, Y / 140, Z / 140, 3, 681);
        // saturated craters, three sizes
        h += MoonTerrain.craters(X, Y, Z, radius, 200, 0.85, 5) + MoonTerrain.craters(X, Y, Z, radius, 70, 0.8, 6) + 0.6 * MoonTerrain.craters(X, Y, Z, radius, 24, 0.7, 7);
        // the multi-ring basin: a smooth bright centre and rings of scarps out to about 0.45 radians
        double d = basinDistance(px, py, pz);
        if (d < 0.5) {
            double fade = 1 - MoonTerrain.smooth((d - 0.35) / 0.15);
            double centre = 1 - MoonTerrain.smooth(d / 0.13);
            h = h * (1 - 0.8 * centre) - 3 * centre;
            double ring = d * radius / 38.0; // a scarp every 38 blocks
            double saw = ring - Math.floor(ring);
            h += fade * (1 - centre) * 3.0 * MoonTerrain.smooth(saw / 0.15) * (1 - saw);
        }
        return h;
    }

    // ------------------------------------------------------------------ helpers

    /** n fixed random places on the sphere {x, y, z, angular radius (rad), random 0..1}. */
    private static double[][] spots(int n, long seed, double rMin, double rMax) {
        java.util.Random r = new java.util.Random(seed);
        double[][] out = new double[n][];
        for (int i = 0; i < n; i++) {
            double z = r.nextDouble() * 2 - 1, a = r.nextDouble() * 2 * Math.PI, q = Math.sqrt(1 - z * z);
            out[i] = new double[]{q * Math.cos(a), z, q * Math.sin(a), rMin + (rMax - rMin) * r.nextDouble(), r.nextDouble()};
        }
        return out;
    }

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
