package com.spacemod.orbit;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;

/**
 * How the Sun looks and how the map in space follows you (Dec 5), kept free of client classes so
 * /spacemod test sunview can check it: the Sun's true size in the sky from anywhere (about 2.8 degrees
 * across from the Overworld since the planets moved closer, Dec 5), the colour of
 * its glowing globe on the map, the body the map centres on, and the map's zoom glide.
 */
public final class SunLook {
    private SunLook() {}

    /** Smallest the Sun's disc is drawn in the sky, so it never shrinks to nothing. */
    public static final double MIN_RADIUS_DEG = 0.15;

    /**
     * The Sun's angular radius (radians) seen from {@code dist} metres from its centre: the true
     * size, asin(R/d), never less than {@link #MIN_RADIUS_DEG} and never a whole hemisphere.
     */
    public static double angularRadius(double sunRadius, double dist) {
        double a = Math.asin(Math.min(0.985, sunRadius / Math.max(dist, sunRadius + 1)));
        return Math.max(a, Math.toRadians(MIN_RADIUS_DEG));
    }

    /** The glow round the disc in the sky: four times the disc, between 3° and 80°. */
    public static double glowRadius(double alpha) {
        return Math.min(Math.toRadians(80), Math.max(Math.toRadians(3.0), 4.0 * alpha));
    }

    /**
     * The dimension the map in space centres on: the body whose sphere of influence you are in
     * ({@code frameDim}, the bubble's reference body), or the Sun's when that body has no
     * dimension of its own (round the Sun, between planets). Not the nearest body: that made the
     * map jump from planet to planet on the way (Dec 5).
     */
    public static ResourceKey<Level> mapDimension(@Nullable ResourceKey<Level> frameDim) {
        return frameDim != null ? frameDim : com.spacemod.planet.Planets.SUN.dimension();
    }

    /** Seconds for the zoom glide to close most (1 - 1/e) of the gap. */
    public static final double GLIDE_TAU = 0.15;

    /**
     * One frame of the map's zoom glide after an SOI change: {@code scale} eased toward
     * {@code target} in log space (so a thousandfold change looks as smooth as a twofold one),
     * never past it. Returns the target once within 1%.
     */
    public static double glideStep(double scale, double target, double dt) {
        double next = Math.exp(Math.log(scale) + (Math.log(target) - Math.log(scale)) * Math.min(1.0, dt / GLIDE_TAU));
        return Math.abs(Math.log(next / target)) < 0.01 ? target : next;
    }

    /**
     * The Sun's globe on the map (ARGB): a glowing photosphere, yellow-white in the middle and
     * darker orange towards the edge (limb darkening, as the real Sun looks). {@code facing} is the
     * cosine between the surface normal and the view. A surveyed colour ({@code argb}, 0 for none)
     * is brightened into the glow; elsewhere a soft granulation pattern stands in.
     */
    public static int globeColour(int argb, int bx, int bz, double facing) {
        double mu = Math.max(0.0, Math.min(1.0, facing));
        double limb = 1.0 - 0.6 * (1.0 - Math.sqrt(mu));
        double gran = 0.5 + 0.25 * Math.sin(bx * 0.045 + Math.sin(bz * 0.031) * 2.0)
                + 0.25 * Math.sin(bz * 0.052 + Math.sin(bx * 0.027) * 2.0);
        double r = 1.00, g = 0.62 + 0.30 * mu, b = 0.18 + 0.35 * mu * mu;
        double k = limb * (0.88 + 0.12 * gran);
        if (argb != 0) {
            double sr = ((argb >> 16) & 0xFF) / 255.0, sg = ((argb >> 8) & 0xFF) / 255.0, sb = (argb & 0xFF) / 255.0;
            k *= 0.75 + 0.25 * (0.4 + 0.6 * Math.max(sr, Math.max(sg, sb)));
        }
        int R = (int) Math.round(255 * Math.min(1, r * k)), G = (int) Math.round(255 * Math.min(1, g * k)), B = (int) Math.round(255 * Math.min(1, b * k));
        return 0xFF000000 | R << 16 | G << 8 | B;
    }
}
