package com.spacemod.worldgen;

import com.mojang.serialization.MapCodec;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

import java.util.ArrayList;
import java.util.List;

/**
 * Saturn's two moons (Dec 6), each its own world: the surface height (absolute Y) and the biome
 * (a climate value: -0.9, 0 or 0.9) of a block column, from its real point on the sphere
 * (continuous over every cube edge, corner and the seam), as JovianTerrain. Fixed patterns.
 *
 *  - Titan: long dark dunes running east-west across the warm equatorial belt, bright rugged
 *    highlands (one great region like Xanadu at 100 W on the equator and smaller patches), and
 *    dark hydrocarbon lakes and seas round the north pole (a few round the south pole): below the
 *    datum, so its sea (water, coloured dark by the lake biome) fills them. Elsewhere the ground
 *    stays well above the sea.
 *  - Enceladus: bright smooth ice, old cratered plains in the north, young smooth plains in the
 *    south crossed by four parallel "tiger stripes" (trenches with raised banks, blue ice) round the
 *    south pole, with geyser vents along them (GeyserClient sprays from VENTS).
 *
 * Climate: Titan 0.9 lakes, 0 dunes, -0.9 highlands; Enceladus 0.9 stripes, 0 plains, -0.9
 * cratered. Only depends on (x, z) and reads the moon's size from Planets.
 */
public final class SaturnTerrain {
    private SaturnTerrain() {}

    public static final double DATUM = 63;

    public enum Style {
        TITAN, ENCELADUS;

        public final Height height = new Height(this);
        public final Climate climate = new Climate(this);

        public Planet planet() {
            return this == TITAN ? Planets.TITAN : Planets.ENCELADUS;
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
        return style == Style.TITAN ? titan(px, py, pz, radius) : enceladus(px, py, pz, radius);
    }

    public static double climate(Style style, double px, double py, double pz, double radius) {
        double X = px * radius, Y = py * radius, Z = pz * radius;
        if (style == Style.TITAN) {
            if (titan(px, py, pz, radius) < 1.5 && lakeZone(py) > 0.01) return 0.9; // lakes and their shores
            return highland(px, py, pz, X, Y, Z) > 0.5 ? -0.9 : 0.0;
        }
        if (stripe(px, py, pz, radius) > 0.25) return 0.9;
        return cratered(py, X, Y, Z) > 0.5 ? -0.9 : 0.0;
    }

    /** The biome a climate value picks (as the moon's biome source does). */
    public static String biomeName(Style style, double climate) {
        String[] b = style == Style.TITAN
                ? new String[]{"titan_highlands", "titan_dunes", "titan_lakes"}
                : new String[]{"enceladus_cratered", "enceladus_plains", "enceladus_stripes"};
        return climate < -0.5 ? b[0] : climate > 0.5 ? b[2] : b[1];
    }

    // ------------------------------------------------------------------ Titan

    /** Xanadu-like highland centre: the equator at 100 W. */
    private static final double[] XANADU = unit(-5, -100);

    /** 0 lowland .. 1 highland. */
    static double highland(double px, double py, double pz, double X, double Y, double Z) {
        double n = MoonTerrain.fbm(X / 260 + 2.7, Y / 260, Z / 260 + 8.3, 3, 811);
        double x = 1 - MoonTerrain.smooth(angle(px, py, pz, XANADU) / 0.55 - 0.3);
        return MoonTerrain.smooth((n + 0.9 * x - 0.32) / 0.12);
    }

    /** How much a latitude belongs to the lake country: 1 round the north pole, a little round the south. */
    public static double lakeZone(double py) {
        double north = MoonTerrain.smooth((py - 0.80) / 0.12);
        double south = 0.4 * MoonTerrain.smooth((-py - 0.92) / 0.06);
        return Math.max(north, south);
    }

    static double titan(double px, double py, double pz, double radius) {
        double X = px * radius, Y = py * radius, Z = pz * radius;
        // plains a safe way above the sea
        double h = 8 + 3 * MoonTerrain.fbm(X / 140, Y / 140 + 1.3, Z / 140, 4, 801);
        // highlands: rugged, bright, 15-35 up
        double hl = highland(px, py, pz, X, Y, Z);
        h += hl * (16 + 12 * MoonTerrain.fbm(X / 60, Y / 60, Z / 60 + 3.1, 4, 821) + 6 * Math.abs(MoonTerrain.fbm(X / 18, Y / 18, Z / 18, 2, 827)));
        // dunes: long parallel ridges running east-west (along lines of latitude) in the equatorial
        // belt, a crest every 26 blocks, wavering a little and fading in and out
        double belt = 1 - MoonTerrain.smooth((Math.abs(py) - 0.42) / 0.16);
        double field = MoonTerrain.smooth((MoonTerrain.fbm(X / 300 + 5.1, Y / 300, Z / 300, 2, 831) + 0.35) / 0.3);
        double lat = Math.asin(Math.max(-1, Math.min(1, py))) * radius;
        double phase = (lat + 9 * MoonTerrain.fbm(X / 150, Y / 150, Z / 150 + 7.7, 2, 837)) / 26.0 * 2 * Math.PI;
        double crest = 0.5 + 0.5 * Math.sin(phase);
        h += belt * field * (1 - hl) * 6.0 * crest * crest;
        // lakes and seas: the ground sinks below the sea in blobs, mostly round the north pole
        double zone = lakeZone(py);
        if (zone > 0) {
            double blob = MoonTerrain.fbm(X / 110 + 1.9, Y / 110, Z / 110 - 4.4, 3, 841);
            double sea = MoonTerrain.smooth((blob + 0.05 + 0.55 * zone - 0.45) / 0.10) * zone;
            h = h * (1 - sea) + sea * (-6 - 6 * MoonTerrain.smooth((blob + 0.4 * zone - 0.2) / 0.3));
        }
        return h;
    }

    // ------------------------------------------------------------------ Enceladus

    /** The tiger stripes: four, spacing in radians, half length (rad), turned this far round the pole. */
    private static final double STRIPE_SPACING = 0.075, STRIPE_HALF_LENGTH = 0.24, STRIPE_TURN = Math.toRadians(30);

    /** A point near the south pole in the stripes' frame {across, along} (radians), or null far from it. */
    private static double[] stripeFrame(double px, double py, double pz) {
        if (py > -0.6) return null;
        // the south pole's tangent plane: across = turned x, along = turned z (gnomonic, small angles)
        double k = -1.0 / py;
        double gx = px * k, gz = pz * k;
        double c = Math.cos(STRIPE_TURN), s = Math.sin(STRIPE_TURN);
        return new double[]{gx * c - gz * s, gx * s + gz * c};
    }

    /** 1 on a stripe's centre line, falling to 0 some 10 blocks away (blocks: scaled by radius). */
    public static double stripe(double px, double py, double pz, double radius) {
        double[] f = stripeFrame(px, py, pz);
        if (f == null) return 0;
        double best = 0;
        for (int i = 0; i < 4; i++) {
            double off = (i - 1.5) * STRIPE_SPACING;
            double across = Math.abs(f[0] - off) * radius; // blocks
            double ends = MoonTerrain.smooth((STRIPE_HALF_LENGTH - Math.abs(f[1] + 0.03 * Math.sin(i * 2.1))) / 0.04);
            best = Math.max(best, ends * Math.max(0, 1 - across / 10.0));
        }
        return best;
    }

    static double cratered(double py, double X, double Y, double Z) {
        return py + 0.35 * MoonTerrain.fbm(X / 110, Y / 110, Z / 110, 3, 861) > -0.25 ? 1 : 0;
    }

    static double enceladus(double px, double py, double pz, double radius) {
        double X = px * radius, Y = py * radius, Z = pz * radius;
        double h = 3 + 2 * MoonTerrain.fbm(X / 90, Y / 90 + 4.2, Z / 90, 4, 851);
        // the north: old craters (smaller and fewer towards the young south)
        double old = MoonTerrain.smooth((py + 0.35 * MoonTerrain.fbm(X / 110, Y / 110, Z / 110, 3, 861) + 0.35) / 0.25);
        double sp = Math.max(40, radius * 0.12);
        h += old * (MoonTerrain.craters(X, Y, Z, radius, sp, 0.7, 8) + 0.6 * MoonTerrain.craters(X, Y, Z, radius, sp * 0.35, 0.7, 9));
        // the south: smooth plains with long gentle ridges, and the tiger stripes
        h += (1 - old) * 1.5 * Math.sin((X * 0.7 + Z * 0.7) / 23.0) * MoonTerrain.fbm(X / 120, Y / 120, Z / 120, 2, 857);
        double[] f = stripeFrame(px, py, pz);
        if (f != null) {
            for (int i = 0; i < 4; i++) {
                double off = (i - 1.5) * STRIPE_SPACING;
                double across = Math.abs(f[0] - off) * radius;
                double ends = MoonTerrain.smooth((STRIPE_HALF_LENGTH - Math.abs(f[1] + 0.03 * Math.sin(i * 2.1))) / 0.04);
                if (ends <= 0) continue;
                double trench = -7 * Math.exp(-sq(across / 3.0));
                double banks = 3.5 * Math.exp(-sq((across - 6.5) / 2.5));
                h += ends * (trench + banks);
            }
        }
        return h;
    }

    /**
     * The geyser vents (unit vectors on the moon): seven along each stripe, on its centre line.
     */
    public static List<double[]> vents() {
        List<double[]> out = new ArrayList<>();
        double c = Math.cos(STRIPE_TURN), s = Math.sin(STRIPE_TURN);
        for (int i = 0; i < 4; i++) {
            double off = (i - 1.5) * STRIPE_SPACING;
            for (int k = 0; k < 7; k++) {
                double along = -0.8 * STRIPE_HALF_LENGTH + 1.6 * STRIPE_HALF_LENGTH * k / 6.0 - 0.03 * Math.sin(i * 2.1);
                // stripe frame -> tangent plane at the south pole -> the sphere
                double gx = off * c + along * s, gz = -off * s + along * c;
                double l = Math.sqrt(gx * gx + gz * gz + 1);
                out.add(new double[]{gx / l, -1 / l, gz / l});
            }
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
