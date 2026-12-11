package com.spacemod.content;

/**
 * Thrust vectoring for the Thruster (Dec 10, pure maths): which way, and how far, an engine swings
 * its nozzle to help the Flight Computer turn the ship, as KSP's gimbals do.
 *
 * <p>The engine pushes along its thrust axis a (unit, ship axes) at point r from the centre of mass.
 * Tilting the push by an angle d towards a unit direction g (perpendicular to a) adds a torque
 * r x (f sin d g). For a wanted torque direction t that is largest with g along t x r (with the part
 * along a removed): then r x g points along t (r x (t x r) = t r^2 - r (r . t)). An engine at the
 * centre of mass, or one whose lever only lies along a wanted torque, can't help: no gimbal.
 */
public final class Gimbal {
    private Gimbal() {}

    /** Largest swing of the nozzle (radians), and how fast it moves (radians a second). */
    public static final double MAX = Math.toRadians(6.0), RATE = Math.toRadians(40.0);

    /**
     * The wanted tilt as a vector g * angle (ship axes; perpendicular to a), for the wanted turn
     * {tx, ty, tz} (length 0..1 = share of the most), the engine's lever r = point - centre of mass
     * and thrust axis a (unit). Zero if the engine can't help.
     */
    public static double[] target(double[] turn, double[] r, double[] a) {
        return target(turn, r, a, MAX);
    }

    /** As target, with the bell's own largest swing (radians; the Thruster's tier, Dec 10). */
    public static double[] target(double[] turn, double[] r, double[] a, double max) {
        double tl = Math.sqrt(turn[0] * turn[0] + turn[1] * turn[1] + turn[2] * turn[2]);
        if (tl < 1e-6) return new double[3];
        double[] g = cross(turn, r);
        double along = g[0] * a[0] + g[1] * a[1] + g[2] * a[2];
        for (int i = 0; i < 3; i++) g[i] -= along * a[i];
        double gl = Math.sqrt(g[0] * g[0] + g[1] * g[1] + g[2] * g[2]);
        double rl = Math.sqrt(r[0] * r[0] + r[1] * r[1] + r[2] * r[2]);
        if (gl < 0.05 * tl * Math.max(rl, 1e-9) || rl < 0.25) return new double[3]; // no useful lever
        double ang = max * Math.min(1.0, tl);
        return new double[]{g[0] / gl * ang, g[1] / gl * ang, g[2] / gl * ang};
    }

    /** One step from the current tilt towards the target, at most RATE * dt. */
    public static double[] step(double[] now, double[] target, double dt) {
        double[] d = {target[0] - now[0], target[1] - now[1], target[2] - now[2]};
        double l = Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]), m = RATE * dt;
        if (l <= m) return target.clone();
        return new double[]{now[0] + d[0] / l * m, now[1] + d[1] / l * m, now[2] + d[2] / l * m};
    }

    /** The push's direction for a tilt g * angle off the thrust axis a: cos(angle) a + sin(angle) g. */
    public static double[] direction(double[] a, double[] tilt) {
        double ang = Math.sqrt(tilt[0] * tilt[0] + tilt[1] * tilt[1] + tilt[2] * tilt[2]);
        if (ang < 1e-9) return a.clone();
        double c = Math.cos(ang), s = Math.sin(ang) / ang;
        return new double[]{c * a[0] + s * tilt[0], c * a[1] + s * tilt[1], c * a[2] + s * tilt[2]};
    }

    static double[] cross(double[] u, double[] v) {
        return new double[]{u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0]};
    }
}
