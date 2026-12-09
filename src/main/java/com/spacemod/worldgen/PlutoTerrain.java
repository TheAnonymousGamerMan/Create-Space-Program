package com.spacemod.worldgen;

import com.mojang.serialization.MapCodec;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * Pluto and Charon (Dec 6), each its own airless world: the surface height (absolute Y) and the
 * biome (a climate value: -0.9, 0 or 0.9) of a block column, from its real point on the sphere
 * (continuous over every cube edge, corner and the seam), as SaturnTerrain. Fixed patterns.
 * Longitude 0 is the side facing the other one (the two are locked face to face).
 *
 *  - Pluto: Sputnik Planitia, the heart's western lobe, a wide flat basin of nitrogen ice some 8
 *    blocks below the plains on the side away from Charon, its floor split into convection cells by
 *    shallow troughs; jumbled blocky water-ice mountains (like Hillary and Tenzing Montes) along its
 *    western edge; Cthulhu, a long dark red cratered belt along the equator west of it; cratered
 *    uplands elsewhere.
 *  - Charon: Mordor, a dark red cap round its north pole; a belt of great canyons (like Serenity
 *    and Mandjet Chasma) across its middle, 25 blocks deep; rough cratered lands north of it and the
 *    smoother Vulcan Planitia to the south with Kubrick Mons, a mountain standing in a moat.
 *
 * Climate (-0.9 / 0 / 0.9): Pluto cthulhu / uplands / sputnik; Charon mordor / plains / canyons.
 * Only depends on (x, z) and reads the world's size from Planets.
 */
public final class PlutoTerrain {
    private PlutoTerrain() {}

    public static final double DATUM = 63;

    public enum Style {
        PLUTO, CHARON;

        public final Height height = new Height(this);
        public final Climate climate = new Climate(this);

        public Planet planet() {
            return this == PLUTO ? Planets.PLUTO : Planets.CHARON;
        }

        public String id() {
            return this == PLUTO ? "pluto" : "charon";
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
        return style == Style.PLUTO ? pluto(px, py, pz, radius) : charon(px, py, pz, radius);
    }

    public static double climate(Style style, double px, double py, double pz, double radius) {
        if (style == Style.PLUTO) {
            if (sputnik(px, py, pz, radius) > 0.5) return 0.9;
            return cthulhu(px, py, pz, radius) > 0.5 ? -0.9 : 0.0;
        }
        if (mordor(px, py, pz, radius) > 0.5) return -0.9;
        return canyon(px, py, pz, radius) > 0.3 ? 0.9 : 0.0;
    }

    /** The biome a climate value picks (as the world's biome source does). */
    public static String biomeName(Style style, double climate) {
        String[] b = style == Style.PLUTO
                ? new String[]{"pluto_cthulhu", "pluto_uplands", "pluto_sputnik"}
                : new String[]{"charon_mordor", "charon_plains", "charon_canyons"};
        return climate < -0.5 ? b[0] : climate > 0.5 ? b[2] : b[1];
    }

    // ------------------------------------------------------------------ Pluto

    /** Sputnik Planitia: centre (25 N, 175 E: away from Charon), angular radius (rad). */
    public static final double[] SPUTNIK = unit(25, 175);
    public static final double SPUTNIK_RADIUS = 0.36;

    /** 1 on Sputnik's floor, 0 outside (its edge wavy). */
    public static double sputnik(double px, double py, double pz, double radius) {
        double a = angle(px, py, pz, SPUTNIK) + 0.05 * MoonTerrain.fbm(px * radius / 140, py * radius / 140, pz * radius / 140 + 4.4, 3, 1111);
        // a little longer north-south than east-west (a teardrop)
        double stretch = 1 + 0.25 * (py - SPUTNIK[1]);
        return MoonTerrain.smooth((SPUTNIK_RADIUS * stretch - a) / 0.03);
    }

    /** 1 in Cthulhu: the dark belt along the equator from 20 to 150 E, its edges ragged. */
    public static double cthulhu(double px, double py, double pz, double radius) {
        double lat = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, py)))), lon = Math.toDegrees(Math.atan2(pz, px));
        double n = 24 * MoonTerrain.fbm(px * radius / 110 + 2.2, py * radius / 110, pz * radius / 110, 4, 1121);
        double band = MoonTerrain.smooth((20 - Math.abs(lat + 8 + 0.4 * n)) / 4);
        double span = MoonTerrain.smooth((lon - 20 + n) / 8) * MoonTerrain.smooth((150 - lon + n) / 8);
        return band * span;
    }

    static double pluto(double px, double py, double pz, double radius) {
        double X = px * radius, Y = py * radius, Z = pz * radius;
        double h = 22 + 3 * MoonTerrain.fbm(X / 100, Y / 100 + 1.1, Z / 100, 4, 1131);
        double sp = Math.max(40, radius * 0.13);
        double sput = sputnik(px, py, pz, radius);
        double dark = cthulhu(px, py, pz, radius);
        // craters everywhere but on Sputnik's young ice; thicker in Cthulhu
        h += (1 - sput) * (0.8 + 0.5 * dark) * (MoonTerrain.craters(X, Y, Z, radius, sp, 0.6, 91) + 0.6 * MoonTerrain.craters(X, Y, Z, radius, sp * 0.4, 0.6, 92));
        // Sputnik: a flat floor at 14 with convection cells ~26 blocks across (shallow troughs between)
        if (sput > 0) {
            double cell = TritonTerrain.dimples(X, Y, Z, 26);
            double floor = 14 + 1.2 * cell; // the cells' middles bulge a little, the troughs between are low
            h = h * (1 - sput) + sput * floor;
        }
        // the mountains along Sputnik's western edge: jumbled blocks up to 40 high, in a band just outside it
        double a = angle(px, py, pz, SPUTNIK);
        double rim = Math.exp(-sq((a - SPUTNIK_RADIUS - 0.06) / 0.05));
        double lon = Math.atan2(pz, px), west = MoonTerrain.smooth((Math.toRadians(175) - wrapPos(lon)) / 0.15 + 0.3);
        if (rim * west > 0.01) {
            double blocks = Math.max(0, MoonTerrain.fbm(X / 22, Y / 22, Z / 22 + 6.6, 3, 1141) + 0.15);
            double jag = Math.floor(blocks * 6) / 6; // stepped: blocky
            h += rim * west * 70 * jag;
        }
        return h;
    }

    // ------------------------------------------------------------------ Charon

    /** 1 on Mordor, the red north polar cap (north of about 68 N). */
    public static double mordor(double px, double py, double pz, double radius) {
        double n = 0.03 * MoonTerrain.fbm(px * radius / 90, py * radius / 90, pz * radius / 90 + 1.7, 3, 1151);
        return MoonTerrain.smooth((py - 0.93 + n) / 0.02);
    }

    /** The canyons: arcs {lat A, lon A, lat B, lon B} (degrees) across the middle of Charon. */
    private static final double[][] CANYONS = {{5, -60, 15, 40}, {-2, 10, 12, 110}, {10, 90, 0, 200}, {8, 170, 18, 260}};

    /** 1 on a canyon's floor, 0 beyond its walls. */
    public static double canyon(double px, double py, double pz, double radius) {
        return UranusTerrain.canyon(px, py, pz, radius, CANYONS, 14);
    }

    /** Kubrick Mons: a mountain in a moat on Vulcan Planitia (5 S, 30 E). */
    private static final double[] KUBRICK = unit(-5, 30);

    static double charon(double px, double py, double pz, double radius) {
        double X = px * radius, Y = py * radius, Z = pz * radius;
        double h = 22 + 2.5 * MoonTerrain.fbm(X / 90, Y / 90, Z / 90 + 3.9, 4, 1161);
        // north of the canyons: rough, cratered; south: the smooth Vulcan plains, fewer craters
        double north = MoonTerrain.smooth((py - 0.05) / 0.15);
        double sp = Math.max(36, radius * 0.15);
        h += (0.35 + 0.65 * north) * (MoonTerrain.craters(X, Y, Z, radius, sp, 0.6, 93) + 0.6 * MoonTerrain.craters(X, Y, Z, radius, sp * 0.4, 0.6, 94));
        h += north * 4 * MoonTerrain.fbm(X / 40, Y / 40, Z / 40, 3, 1163);
        h += UranusTerrain.canyonCut(px, py, pz, radius, CANYONS, 14, 25, false);
        // Kubrick Mons: a 30-block peak inside a ring-shaped moat
        double t = angle(px, py, pz, KUBRICK) * radius / 40.0;
        if (t < 3) h += 30 * Math.exp(-t * t * 2.2) - 6 * Math.exp(-sq((t - 1.25) / 0.3));
        // Mordor: a smooth, very slightly sunken cap
        double m = mordor(px, py, pz, radius);
        h = h * (1 - 0.6 * m) + m * 0.6 * 20;
        return h;
    }

    // ------------------------------------------------------------------ helpers

    private static double wrapPos(double lon) {
        return lon < 0 ? lon + 2 * Math.PI : lon;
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
