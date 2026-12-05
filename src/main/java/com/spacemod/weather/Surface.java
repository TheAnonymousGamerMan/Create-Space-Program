package com.spacemod.weather;

import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;

/**
 * What it is like at ground level somewhere: dewpoint and its spread from the air temperature,
 * the surface (ground or sea) temperature, fog (how thick, which kind, how high its top reaches)
 * and an estimate of the visual range there. Sampled the same way on the server (from the state)
 * and the client (from snapshots).
 *
 * @param fogKind 0 none, 1 radiation, 2 advection, 3 frontal (the thickest one here)
 * @param fogTopY Y of the fog's top (the ground's height when there is none)
 * @param groundY the weather cell's mean ground height (sea level over the sea); real ground
 *                below it (valleys) lies deeper in the fog, hills above it poke out
 */
public record Surface(double airT, double dewpoint, double surfaceT, double fog, int fogKind, double fogTopY, double groundY,
                      double rain, double visibility) {

    public static final String[] KINDS = {"none", "radiation", "advection", "frontal"};

    public double spread() {
        return airT - dewpoint;
    }

    public String kindName() {
        return KINDS[Math.max(0, Math.min(3, fogKind))];
    }

    /** Visibility shown as "unlimited" beyond this (blocks). */
    public static final double CLEAR = 1000;

    /**
     * Estimated visual range at the surface (blocks), at the standard ranges: thick fog about 24
     * (thin fog about 80), heavy rain about 120 (light rain several hundred). Fog and rain dim the
     * view together (their extinctions add); clear air is CLEAR.
     */
    public static double visibility(double fog, double rain) {
        double ext = 0;
        if (fog > 0.02) ext += 3.0 / (24.0 / Math.max(0.05, fog));
        if (rain > 0.02) ext += 3.0 / (120.0 / Math.max(0.05, rain));
        return ext <= 3.0 / CLEAR ? CLEAR : Math.min(CLEAR, 3.0 / ext);
    }

    /** Per-cell values to sample from (server: the state; client: a snapshot). */
    public interface Cells {
        double airT(int k);
        double dewpoint(int k);
        double surfaceT(int k);
        double fog(int k);
        int fogKind(int k);
        double fogDepth(int k);
        double ground(int k); // height above sea level (0 over sea)
        double rain(int k);   // intensity 0..1
    }

    public static Surface sample(CubeGrid g, Cells c, double seaLevel, V3 d) {
        int[] cells = new int[9];
        double[] w = new double[9];
        int n = g.weights(d, cells, w);
        double t = 0, td = 0, ts = 0, fog = 0, depth = 0, ground = 0, rain = 0, best = -1;
        int kind = 0;
        for (int i = 0; i < n; i++) {
            int k = cells[i];
            t += w[i] * c.airT(k);
            td += w[i] * c.dewpoint(k);
            ts += w[i] * c.surfaceT(k);
            double fk = c.fog(k);
            fog += w[i] * fk;
            depth += w[i] * c.fogDepth(k);
            ground += w[i] * c.ground(k);
            rain += w[i] * c.rain(k);
            if (fk * w[i] > best) { best = fk * w[i]; kind = c.fogKind(k); }
        }
        if (fog < 0.02) kind = 0;
        double groundY = seaLevel + ground;
        return new Surface(t, td, ts, fog, kind, groundY + (kind == 0 ? 0 : depth), groundY, rain, visibility(fog, rain));
    }
}
