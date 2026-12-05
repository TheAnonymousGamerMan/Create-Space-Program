/** Curvature.bend (copied formula) against the globe's sphere: fully bent points lie on it; near the camera nothing moves. */
public class CurveTest {
    static float amount = 1, radius = 652, height = 137; // camera at Y 200 over sea level 63
    static double[] bend(double x, double y, double z) {
        double s = Math.hypot(x, z);
        if (amount <= 0 || s < 1e-4) return new double[]{x, y, z};
        double hh = y + height, q = s * s / 9216.0, th = Math.min(s / (radius + hh / (1 + q * q)), 3.0), rr = radius + hh, k = rr * Math.sin(th) / s, h2 = Math.sin(0.5 * th);
        double cx = x * k, cz = z * k, cy = y * Math.cos(th) - (radius + height) * 2 * h2 * h2;
        return new double[]{x + (cx - x) * amount, y + (cy - y) * amount, z + (cz - z) * amount};
    }
    public static void main(String[] a) {
        int fails = 0;
        double cyC = -(radius + height); // globe centre, camera-relative (GlobeRenderer: straight below at R + height)
        for (double s : new double[]{16, 100, 192, 400}) for (double hy : new double[]{0, 40}) { // ground at sea level, and a 40 m hill
            double[] b = bend(s * 0.6, hy - height, s * 0.8);
            double r = Math.sqrt(b[0] * b[0] + (b[1] - cyC) * (b[1] - cyC) + b[2] * b[2]);
            double arc = radius * Math.acos((b[1] - cyC) / r);
            double horiz = Math.hypot(b[0], b[2]);
            // ground: exactly on the globe; raised points near the camera keep their true horizontal distance, far ones follow the sphere within 3%
            boolean ok = Math.abs(r - (radius + hy)) < 1e-6 && (hy == 0 ? Math.abs(arc - s) < 1e-6 : s < 50 ? Math.abs(horiz - s) < 0.02 * s : Math.abs(arc - s) < 0.03 * s);
            System.out.printf("%s point %3.0f blocks away, %2.0f above sea: lands at radius %.6f (want %.0f), arc %.6f, dropped %.2f blocks%n",
                    ok ? "ok  " : "FAIL", s, hy, r, radius + hy, arc, (hy - height) - b[1]);
            if (!ok) fails++;
        }
        for (double[] p : new double[][]{{3, -1.6, 2}, {8, 0, 6}, {0, -2, 16}}) {
            double[] q = bend(p[0], p[1], p[2]);
            double moved = Math.sqrt((q[0] - p[0]) * (q[0] - p[0]) + (q[1] - p[1]) * (q[1] - p[1]) + (q[2] - p[2]) * (q[2] - p[2]));
            double horiz = Math.hypot(q[0], q[2]) / Math.hypot(p[0], p[2]);
            boolean ok = moved < 0.25 && Math.abs(horiz - 1) < 0.002;
            System.out.printf("%s ship block %.1f blocks away at camera height: moves %.3f blocks, horizontal scale %.4f%n", ok ? "ok  " : "FAIL",
                    Math.sqrt(p[0] * p[0] + p[1] * p[1] + p[2] * p[2]), moved, horiz);
            if (!ok) fails++;
        }
        float f = (float) (radius + height); // float precision of the stable form
        float th = 100f / radius, h2 = (float) Math.sin(0.5f * th);
        float dropF = (float) (-height * Math.cos(th)) - f * 2f * h2 * h2;
        double dropD = bend(60, -height, 80)[1];
        System.out.printf("%s 32-bit float drop at 100 blocks: %.5f vs double %.5f%n", Math.abs(dropF - dropD) < 1e-3 ? "ok  " : "FAIL", dropF, dropD);
        System.out.println(fails == 0 ? "all passed" : fails + " FAILED");
    }
}
