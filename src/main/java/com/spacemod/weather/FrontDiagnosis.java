package com.spacemod.weather;

import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;

/**
 * The fronts as a chart would draw them (W2/W3), found from the fields alone, so the chart shows
 * what the weather really did and nothing twice: a front is where the temperature contrast is
 * sharpest (largest gradient across it, at least minContrast over a front's width), and its kind
 * comes from how the boundary moves against the air masses: the change of temperature on the
 * boundary over the last hour (tPrev, dtHours ago), less the change all round it (the day's
 * heating or cooling), measured in boundary widths per hour of advance:
 * <ul>
 * <li>cold: it is cooling there (the cold air is arriving);</li>
 * <li>warm: it is warming there (the warm air is arriving);</li>
 * <li>stationary: neither;</li>
 * <li>occluded: next to a deep low, with cooler air on both sides than in its warm sector.</li>
 * </ul>
 * Humidity is not used. Pure: runs on the server (tests) and the client (charts).
 */
public final class FrontDiagnosis {
    private FrontDiagnosis() {}

    public static final byte NONE = 0, COLD = 1, WARM = 2, STATIONARY = 3, OCCLUDED = 4;
    public static final String[] NAMES = {"none", "cold", "warm", "stationary", "occluded"};

    /** Per cell: kind (0 none), contrast across a front's width (deg C), the boundary's advance (rad per hour, + toward the cold side). */
    public record Result(byte[] kind, float[] contrast, float[] across) {}

    /**
     * t now, tPrev dtHours ago (null: no motion known, every boundary counts as stationary), the
     * pressure anomaly p (for occlusions; may be null), u the steering speed (rad/h).
     */
    public static Result diagnose(CubeGrid g, float[] t, float[] tPrev, double dtHours, float[] p, double u, double minContrast) {
        int n = g.cells;
        double[] tt = new double[n], gx = new double[n], gy = new double[n], gz = new double[n], mag = new double[n];
        for (int k = 0; k < n; k++) tt[k] = t[k];
        g.gradient(tt, gx, gy, gz);
        for (int k = 0; k < n; k++) mag[k] = Math.sqrt(gx[k] * gx[k] + gy[k] * gy[k] + gz[k] * gz[k]);
        byte[] kind = new byte[n];
        float[] contrast = new float[n], across = new float[n];
        double width = 2 * Fronts.WIDTH, step = 0.8 * g.h;
        // the temperature change, less its local mean (the day's warming or cooling all round)
        double[] dT = new double[n], dLocal = new double[n];
        if (tPrev != null) {
            for (int k = 0; k < n; k++) dT[k] = (t[k] - tPrev[k]) / Math.max(1e-6, dtHours);
            int[][] within = within(g, 0.22);
            for (int k = 0; k < n; k++) {
                double sum = 0;
                for (int m : within[k]) sum += dT[m];
                dLocal[k] = sum / Math.max(1, within[k].length);
            }
        }
        for (int k = 0; k < n; k++) {
            double c = mag[k] * width;
            contrast[k] = (float) c;
            if (c < minContrast) continue;
            V3 x = new V3(g.cx[k], g.cy[k], g.cz[k]);
            V3 dir = new V3(gx[k], gy[k], gz[k]).scale(1 / mag[k]); // toward the warm side
            V3 warmer = x.scale(Math.cos(step)).add(dir.scale(Math.sin(step))).normalize();
            V3 colder = x.scale(Math.cos(step)).add(dir.scale(-Math.sin(step))).normalize();
            // the sharpest place across the zone
            if (g.sample(mag, warmer) > mag[k] || g.sample(mag, colder) > mag[k]) continue;
            // advance toward the cold side, rad/h: warming here means the boundary moves toward the cold side
            double adv = tPrev == null ? 0 : (dT[k] - dLocal[k]) / mag[k];
            across[k] = (float) adv;
            double m = adv / Math.max(1e-9, 0.12 * u);
            kind[k] = m < -1 ? COLD : m > 1 ? WARM : STATIONARY;
        }
        // occluded: boundaries close to a deep low whose air on both sides is cooler than its warm sector
        for (int k = 0; k < n; k++) {
            if (kind[k] == NONE || p == null) continue;
            int low = -1;
            double best = -10;
            for (int t9 = 0; t9 < 9; t9++) {
                int m = g.near[k * 9 + t9];
                if (m >= 0 && p[m] < best) { best = p[m]; low = m; }
            }
            if (low < 0) continue;
            // the warmest air within a few cells of here
            double warmest = -999;
            V3 x = new V3(g.cx[k], g.cy[k], g.cz[k]);
            for (int m : within(g, 0.3)[k]) warmest = Math.max(warmest, t[m]);
            V3 dir = new V3(gx[k], gy[k], gz[k]).scale(1 / Math.max(1e-9, mag[k]));
            double warmSide = g.sample(tt, x.scale(Math.cos(1.5 * g.h)).add(dir.scale(Math.sin(1.5 * g.h))).normalize());
            if (best < -10 && warmSide < warmest - 4) kind[k] = OCCLUDED;
        }
        return new Result(kind, contrast, across);
    }

    private static final java.util.Map<String, int[][]> WITHIN = new java.util.concurrent.ConcurrentHashMap<>();

    /** Per cell, the cells whose centres lie within an angle (rad) of its centre (itself included); worked out once per grid size. */
    static int[][] within(CubeGrid g, double angle) {
        return WITHIN.computeIfAbsent(g.n + ":" + angle, key -> {
            int n = g.cells;
            double c = Math.cos(angle);
            int[][] out = new int[n][];
            int[] buf = new int[n];
            for (int k = 0; k < n; k++) {
                int cnt = 0;
                for (int m = 0; m < n; m++) if (g.cx[m] * g.cx[k] + g.cy[m] * g.cy[k] + g.cz[m] * g.cz[k] >= c) buf[cnt++] = m;
                out[k] = java.util.Arrays.copyOf(buf, cnt);
            }
            return out;
        });
    }
}
