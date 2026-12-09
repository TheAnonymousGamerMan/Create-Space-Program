package com.spacemod.worldgen;

import com.mojang.serialization.MapCodec;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * Uranus's five big moons (Dec 6), each its own airless world: the surface height (absolute Y)
 * and the biome (a climate value: -0.9, 0 or 0.9) of a block column, from its real point on the
 * sphere (continuous over every cube edge, corner and the seam), as SaturnTerrain. Fixed patterns.
 *
 *  - Miranda: old cratered plains broken by three huge "coronae" (ovals of concentric ridges and
 *    grooves, like Inverness, Arden and Elsinore) and Verona Rupes, a cliff some 80 blocks tall.
 *  - Ariel: cratered plains cut by long flat-floored canyons (chasmata) with a ridge down the
 *    middle, and smoother bright ridged plains.
 *  - Umbriel: the darkest, old heavily cratered ground everywhere, rough highlands, and Wunda, a
 *    bright ring on a crater's floor near the equator.
 *  - Titania: craters, a few very long deep canyons (like Messina Chasma) and bright frost round
 *    the poles and on the canyons' walls.
 *  - Oberon: big craters with dark floors and a great lone mountain near the equator.
 *
 * Climate (-0.9 / 0 / 0.9): Miranda coronae / plains / cliffs; Ariel ridged / plains / chasmata;
 * Umbriel highlands / plains / Wunda; Titania frost / plains / canyons; Oberon mountain / plains /
 * dark craters. Only depends on (x, z) and reads the moon's size from Planets.
 */
public final class UranusTerrain {
    private UranusTerrain() {}

    public static final double DATUM = 63;

    public enum Style {
        MIRANDA, ARIEL, UMBRIEL, TITANIA, OBERON;

        public final Height height = new Height(this);
        public final Climate climate = new Climate(this);

        public Planet planet() {
            return switch (this) {
                case MIRANDA -> Planets.MIRANDA;
                case ARIEL -> Planets.ARIEL;
                case UMBRIEL -> Planets.UMBRIEL;
                case TITANIA -> Planets.TITANIA;
                case OBERON -> Planets.OBERON;
            };
        }

        /** The moon's lowercase name (dimension path and the density functions' prefix). */
        public String id() {
            return name().toLowerCase(java.util.Locale.ROOT);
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
            case MIRANDA -> miranda(px, py, pz, radius);
            case ARIEL -> ariel(px, py, pz, radius);
            case UMBRIEL -> umbriel(px, py, pz, radius);
            case TITANIA -> titania(px, py, pz, radius);
            case OBERON -> oberon(px, py, pz, radius);
        };
    }

    public static double climate(Style style, double px, double py, double pz, double radius) {
        double X = px * radius, Y = py * radius, Z = pz * radius;
        switch (style) {
            case MIRANDA -> {
                if (cliffZone(px, py, pz) > 0.3) return 0.9;
                return corona(px, py, pz) > 0.2 ? -0.9 : 0.0;
            }
            case ARIEL -> {
                if (canyon(px, py, pz, radius, ARIEL_CANYONS, 18) > 0.2) return 0.9;
                return MoonTerrain.fbm(X / 200 + 3.3, Y / 200, Z / 200, 3, 911) > 0.15 ? -0.9 : 0.0;
            }
            case UMBRIEL -> {
                if (angle(px, py, pz, WUNDA) < WUNDA_RADIUS * 1.1) return 0.9; // Wunda's floor and bright ring
                return MoonTerrain.fbm(X / 180, Y / 180 + 6.1, Z / 180, 3, 921) > 0.12 ? -0.9 : 0.0;
            }
            case TITANIA -> {
                if (canyon(px, py, pz, radius, TITANIA_CANYONS, 22) > 0.2) return 0.9;
                return Math.abs(py) + 0.15 * MoonTerrain.fbm(X / 150, Y / 150, Z / 150, 2, 931) > 0.72 ? -0.9 : 0.0;
            }
            default -> {
                if (mountain(px, py, pz) > 0.08) return -0.9;
                return oberonCraters(X, Y, Z, radius) < -1.5 ? 0.9 : 0.0;
            }
        }
    }

    /** The biome a climate value picks (as the moon's biome source does). */
    public static String biomeName(Style style, double climate) {
        String[] b = switch (style) {
            case MIRANDA -> new String[]{"miranda_coronae", "miranda_plains", "miranda_cliffs"};
            case ARIEL -> new String[]{"ariel_ridged", "ariel_plains", "ariel_chasmata"};
            case UMBRIEL -> new String[]{"umbriel_highlands", "umbriel_plains", "umbriel_wunda"};
            case TITANIA -> new String[]{"titania_frost", "titania_plains", "titania_canyons"};
            case OBERON -> new String[]{"oberon_mountain", "oberon_plains", "oberon_craters"};
        };
        return climate < -0.5 ? b[0] : climate > 0.5 ? b[2] : b[1];
    }

    /** All fifteen biome names, three per moon. */
    public static String[] biomes(Style style) {
        return new String[]{biomeName(style, -0.9), biomeName(style, 0), biomeName(style, 0.9)};
    }

    // ------------------------------------------------------------------ Miranda

    /** The three coronae: centre (lat, lon in degrees) and angular radius (rad). */
    private static final double[][] CORONAE = {{-35, 30, 0.42}, {-20, 150, 0.50}, {-40, 270, 0.48}};
    private static final double[][] CORONA_CENTRES = {unit(-35, 30), unit(-20, 150), unit(-40, 270)};

    /** 0 outside, 1 well inside a corona. */
    static double corona(double px, double py, double pz) {
        double best = 0;
        for (int i = 0; i < CORONAE.length; i++) {
            double a = angle(px, py, pz, CORONA_CENTRES[i]);
            best = Math.max(best, MoonTerrain.smooth((CORONAE[i][2] - a) / 0.05));
        }
        return best;
    }

    /** Verona Rupes: a great circle through two points; the cliff runs between them. */
    private static final double[] VERONA_A = unit(-5, 60), VERONA_B = unit(-30, 95);
    private static final double[] VERONA_N = normal(VERONA_A, VERONA_B), VERONA_MID = mid(VERONA_A, VERONA_B);
    private static final double VERONA_HALF = angleBetween(VERONA_A, VERONA_B) / 2;

    /** 1 along the cliff (within some 30 blocks of it at full size), fading at its ends. */
    static double cliffZone(double px, double py, double pz) {
        double ends = MoonTerrain.smooth((VERONA_HALF - angle(px, py, pz, VERONA_MID)) / 0.06);
        double across = Math.abs(px * VERONA_N[0] + py * VERONA_N[1] + pz * VERONA_N[2]);
        return ends * (1 - MoonTerrain.smooth(across / 0.09));
    }

    static double miranda(double px, double py, double pz, double radius) {
        double X = px * radius, Y = py * radius, Z = pz * radius;
        double h = 20 + 3 * MoonTerrain.fbm(X / 90, Y / 90, Z / 90 + 2.2, 4, 901);
        double sp = Math.max(40, radius * 0.14);
        double cor = corona(px, py, pz);
        // the old plains: craters (none inside the coronae, which are young)
        h += (1 - cor) * (MoonTerrain.craters(X, Y, Z, radius, sp, 0.7, 31) + 0.6 * MoonTerrain.craters(X, Y, Z, radius, sp * 0.4, 0.7, 32));
        // the coronae: concentric ridges and grooves every 16 blocks, a raised rim
        for (int i = 0; i < CORONAE.length; i++) {
            double a = angle(px, py, pz, CORONA_CENTRES[i]);
            double in = MoonTerrain.smooth((CORONAE[i][2] - a) / 0.05);
            if (in <= 0) continue;
            double d = a * radius + 6 * MoonTerrain.fbm(X / 70, Y / 70, Z / 70, 2, 905 + i);
            h += in * (5 * Math.sin(d / 16.0 * 2 * Math.PI) + 4 * Math.exp(-sq((CORONAE[i][2] - a) * radius / 20.0)));
        }
        // Verona Rupes: the ground on one side of the great circle drops 80 blocks within a few blocks
        double ends = MoonTerrain.smooth((VERONA_HALF - angle(px, py, pz, VERONA_MID)) / 0.06);
        if (ends > 0) {
            double side = (px * VERONA_N[0] + py * VERONA_N[1] + pz * VERONA_N[2]) * radius; // blocks across
            double step = MoonTerrain.smooth((side + 3) / 6.0); // 0 on the low side, 1 on the high
            double fade = 1 - MoonTerrain.smooth((Math.abs(side) - 80) / 120.0); // the drop fades away from the cliff
            h += ends * fade * (40 * step - 40);
        }
        return h;
    }

    // ------------------------------------------------------------------ canyons (Ariel, Titania)

    /** Canyon arcs: {lat A, lon A, lat B, lon B} (degrees). */
    private static final double[][] ARIEL_CANYONS = {
            {-10, 0, 25, 70}, {-30, 40, 5, 130}, {15, 160, -20, 240}, {-5, 250, 30, 320}, {-45, 300, -15, 20}};
    private static final double[][] TITANIA_CANYONS = {{-60, -20, 10, 60}, {-15, 120, 40, 200}, {-35, 230, 0, 330}};

    /** 1 on a canyon's floor, falling to 0 a little beyond its walls; halfWidth in blocks. */
    static double canyon(double px, double py, double pz, double radius, double[][] arcs, double halfWidth) {
        double best = 0;
        for (double[] arc : arcs) {
            double[] a = unit(arc[0], arc[1]), b = unit(arc[2], arc[3]);
            double[] n = normal(a, b), m = mid(a, b);
            double ends = MoonTerrain.smooth((angleBetween(a, b) / 2 - angle(px, py, pz, m)) / 0.05);
            if (ends <= 0) continue;
            double across = Math.abs(px * n[0] + py * n[1] + pz * n[2]) * radius;
            best = Math.max(best, ends * (1 - MoonTerrain.smooth((across - halfWidth) / 6.0)));
        }
        return best;
    }

    /** A canyon's cut (blocks, mostly < 0): steep walls, a flat floor, optionally a ridge down the middle. */
    static double canyonCut(double px, double py, double pz, double radius, double[][] arcs, double halfWidth, double depth, boolean ridge) {
        double cut = 0;
        for (double[] arc : arcs) {
            double[] a = unit(arc[0], arc[1]), b = unit(arc[2], arc[3]);
            double[] n = normal(a, b), m = mid(a, b);
            double ends = MoonTerrain.smooth((angleBetween(a, b) / 2 - angle(px, py, pz, m)) / 0.05);
            if (ends <= 0) continue;
            double across = Math.abs(px * n[0] + py * n[1] + pz * n[2]) * radius;
            double floor = 1 - MoonTerrain.smooth((across - halfWidth) / 5.0);
            double c = -depth * floor + (ridge ? 0.35 * depth * Math.exp(-sq(across / 3.5)) : 0)
                    + 2.5 * Math.exp(-sq((across - halfWidth - 6) / 3.0)); // raised lips
            cut += ends * c;
        }
        return cut;
    }

    static double ariel(double px, double py, double pz, double radius) {
        double X = px * radius, Y = py * radius, Z = pz * radius;
        double h = 22 + 3 * MoonTerrain.fbm(X / 100, Y / 100 + 1.7, Z / 100, 4, 912);
        double sp = Math.max(40, radius * 0.13);
        double ridged = MoonTerrain.smooth((MoonTerrain.fbm(X / 200 + 3.3, Y / 200, Z / 200, 3, 911) - 0.1) / 0.1);
        h += (1 - 0.6 * ridged) * (MoonTerrain.craters(X, Y, Z, radius, sp, 0.6, 41) + 0.5 * MoonTerrain.craters(X, Y, Z, radius, sp * 0.4, 0.6, 42));
        // the ridged plains: low parallel ridges
        h += ridged * 2.5 * Math.abs(Math.sin((X * 0.6 - Z * 0.8 + Y * 0.2) / 14.0));
        h += canyonCut(px, py, pz, radius, ARIEL_CANYONS, 18, 16, true);
        return h;
    }

    // ------------------------------------------------------------------ Umbriel

    /** Wunda: a crater 10 degrees north at 270 E with a bright ring on its floor. */
    private static final double[] WUNDA = unit(10, 270);
    private static final double WUNDA_RADIUS = 0.11; // rad

    /** 1 on Wunda's bright ring. */
    static double wundaRing(double px, double py, double pz) {
        double a = angle(px, py, pz, WUNDA);
        return Math.exp(-sq((a - WUNDA_RADIUS * 0.75) / 0.022));
    }

    static double umbriel(double px, double py, double pz, double radius) {
        double X = px * radius, Y = py * radius, Z = pz * radius;
        double h = 22 + 3 * MoonTerrain.fbm(X / 80, Y / 80, Z / 80 + 5.5, 4, 922);
        double high = MoonTerrain.smooth((MoonTerrain.fbm(X / 180, Y / 180 + 6.1, Z / 180, 3, 921) - 0.07) / 0.1);
        h += high * (10 + 5 * MoonTerrain.fbm(X / 40, Y / 40, Z / 40, 3, 923));
        double sp = Math.max(36, radius * 0.11);
        h += MoonTerrain.craters(X, Y, Z, radius, sp, 0.85, 51) + 0.7 * MoonTerrain.craters(X, Y, Z, radius, sp * 0.4, 0.85, 52)
                + 0.4 * MoonTerrain.craters(X, Y, Z, radius, sp * 0.15, 0.8, 53);
        // Wunda: a wide shallow bowl with a raised bright ring on its floor
        double a = angle(px, py, pz, WUNDA), t = a / WUNDA_RADIUS;
        if (t < 1.6) {
            double bowl = t < 1 ? -8 * (1 - t * t) : 0;
            double rim = 4 * Math.exp(-sq((t - 1) / 0.12));
            h += bowl + rim + 3 * wundaRing(px, py, pz);
        }
        return h;
    }

    // ------------------------------------------------------------------ Titania

    static double titania(double px, double py, double pz, double radius) {
        double X = px * radius, Y = py * radius, Z = pz * radius;
        double h = 24 + 4 * MoonTerrain.fbm(X / 120, Y / 120, Z / 120 + 0.9, 4, 932);
        double sp = Math.max(50, radius * 0.12);
        h += MoonTerrain.craters(X, Y, Z, radius, sp, 0.6, 61) + 0.6 * MoonTerrain.craters(X, Y, Z, radius, sp * 0.35, 0.65, 62);
        h += canyonCut(px, py, pz, radius, TITANIA_CANYONS, 22, 26, false);
        return h;
    }

    // ------------------------------------------------------------------ Oberon

    /** The great mountain: 5 degrees south at 0 E, angular radius (rad). */
    private static final double[] MOUNTAIN = unit(-5, 0);
    private static final double MOUNTAIN_RADIUS = 0.2;

    /** 0 off the mountain, 1 at its top. */
    static double mountain(double px, double py, double pz) {
        double t = angle(px, py, pz, MOUNTAIN) / MOUNTAIN_RADIUS;
        return t >= 1 ? 0 : (1 - t) * (1 - t);
    }

    static double oberonCraters(double X, double Y, double Z, double radius) {
        double sp = Math.max(60, radius * 0.16);
        return MoonTerrain.craters(X, Y, Z, radius, sp, 0.8, 71) + 0.5 * MoonTerrain.craters(X, Y, Z, radius, sp * 0.35, 0.75, 72);
    }

    static double oberon(double px, double py, double pz, double radius) {
        double X = px * radius, Y = py * radius, Z = pz * radius;
        double h = 22 + 3 * MoonTerrain.fbm(X / 110, Y / 110 + 2.4, Z / 110, 4, 942);
        h += oberonCraters(X, Y, Z, radius);
        // the mountain: 90 blocks tall, rough flanks
        double m = mountain(px, py, pz);
        h += m * (90 + 8 * MoonTerrain.fbm(X / 30, Y / 30, Z / 30, 3, 943));
        return h;
    }

    // ------------------------------------------------------------------ helpers

    private static double[] unit(double latDeg, double lonDeg) {
        double la = Math.toRadians(latDeg), lo = Math.toRadians(lonDeg);
        return new double[]{Math.cos(la) * Math.cos(lo), Math.sin(la), Math.cos(la) * Math.sin(lo)};
    }

    private static double[] normal(double[] a, double[] b) {
        double x = a[1] * b[2] - a[2] * b[1], y = a[2] * b[0] - a[0] * b[2], z = a[0] * b[1] - a[1] * b[0];
        double l = Math.sqrt(x * x + y * y + z * z);
        return new double[]{x / l, y / l, z / l};
    }

    private static double[] mid(double[] a, double[] b) {
        double x = a[0] + b[0], y = a[1] + b[1], z = a[2] + b[2], l = Math.sqrt(x * x + y * y + z * z);
        return new double[]{x / l, y / l, z / l};
    }

    private static double angleBetween(double[] a, double[] b) {
        return Math.acos(Math.max(-1, Math.min(1, a[0] * b[0] + a[1] * b[1] + a[2] * b[2])));
    }

    private static double angle(double px, double py, double pz, double[] s) {
        return Math.acos(Math.max(-1, Math.min(1, px * s[0] + py * s[1] + pz * s[2])));
    }

    private static double sq(double a) {
        return a * a;
    }
}
