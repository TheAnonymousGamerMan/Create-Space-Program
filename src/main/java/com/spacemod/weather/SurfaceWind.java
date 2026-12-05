package com.spacemod.weather;

import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;

/**
 * The surface wind people feel and stations report (Nov 30). The weather's flow drifts only about a
 * metre a second on a planet this small (the speed the clouds move); the reported wind blows the
 * same way but is as strong as an Earth wind for the pressure gradient, with thunderstorm outflow.
 */
public final class SurfaceWind {
    private SurfaceWind() {}

    /**
     * Surface wind speed (m/s) for a pressure gradient G (hPa per 0.1 rad) and thunder (0..1):
     * light (about 2 m/s) where the pressure is flat, 2-8 m/s usually, 10-18 near deep lows, and
     * thunderstorm outflow on top.
     */
    public static double speed(double gradient, double thunder) {
        return 2.0 + 2.8 * gradient + 6 * Math.max(0, thunder - 0.3);
    }

    /** Gusts (m/s): a third over the mean wind, and the outflow of a thunderstorm on top. */
    public static double gust(double speed, double thunder) {
        return speed * 1.3 + 12 * Math.max(0, thunder - 0.4);
    }

    /** The pressure gradient at u (hPa per 0.1 rad), from the field 0.03 rad either side east and north. */
    public static double gradient(CubeGrid g, float[] pres, V3 u, double ex, double ez, double nx, double ny, double nz) {
        double a = 0.03;
        double pe = at(g, pres, u, ex, 0, ez, a) - at(g, pres, u, ex, 0, ez, -a);
        double pn = at(g, pres, u, nx, ny, nz, a) - at(g, pres, u, nx, ny, nz, -a);
        return 0.1 * Math.hypot(pe, pn) / (2 * a);
    }

    private static double at(CubeGrid g, float[] f, V3 u, double tx, double ty, double tz, double a) {
        V3 q = u.scale(Math.cos(a)).add(new V3(tx, ty, tz).scale(Math.sin(a))).normalize();
        int[] c = new int[9];
        double[] w = new double[9];
        int cnt = g.weights(q, c, w);
        double v = 0;
        for (int i = 0; i < cnt; i++) v += w[i] * f[c[i]];
        return v;
    }

}
