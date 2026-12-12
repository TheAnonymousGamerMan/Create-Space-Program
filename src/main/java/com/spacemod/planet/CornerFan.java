package com.spacemod.planet;

/**
 * Continuous drawing of a cube corner without a duplicated fourth quadrant.
 *
 * <h2>The problem</h2>
 * Three faces meet at a corner, so walking once around it covers only 270 degrees of land, but
 * the client's flat grid has 360. The chart lays the three faces out rigidly (each face is an
 * exact copy, joined to the others along the real edges) and so is left with one quadrant (the
 * "gap", beyond both home edges) that has no face. Today that quadrant is filled with duplicated
 * continuations of the two neighbours, cut along the divider.
 *
 * <h2>The mapping</h2>
 * Around the corner (the apex) every client point of the three real quadrants has a <b>real
 * angle</b> theta in [0, 270) degrees: its polar angle on the cube surface, measured from the
 * gap's far edge. Because the three quadrants are laid out by the edge maps, theta is just the
 * client polar angle with the gap removed, and the two client rays bounding the gap are the same
 * real edge (theta = 0 and theta = 270).
 * <p>
 * Relative to the player's own real angle theta_p, alpha = theta - theta_p is wrapped into
 * (-135, 135] and drawn at screen angle psi_p + g(alpha) at the <b>same distance from the apex</b>.
 * g is odd, increasing, and:
 * <ul>
 *   <li>g(alpha) = alpha for |alpha| &lt;= a0: a sector of half-angle a0 around the player is drawn
 *       without distortion. Where the client world has that land rigidly (always, unless the
 *       sector reaches past the gap) it is drawn exactly where it is, so the player, their
 *       surroundings, collision and picking there are untouched;</li>
 *   <li>beyond a0 the slope rises smoothly (smoothstep) so that g(135) = 180: the remaining
 *       270 - 2 a0 real degrees behind the corner fill 360 - 2 a0 screen degrees;</li>
 *   <li>g(alpha + 270) = g(alpha) + 360, so the map is continuous where alpha wraps (the far
 *       side, directly behind the corner from the player) and the gap's two edges meet.</li>
 * </ul>
 * Every real point near the corner is drawn exactly once; the gap quadrant is not drawn.
 *
 * <h2>Why it can't be local</h2>
 * Going once around the corner turns a direction by 90 degrees relative to the flat plane
 * (holonomy; Gauss-Bonnet). A drawing that is exact (rigid) everywhere outside some disk around
 * the corner would have no such turn, so either there is a cut (today's divider) or the
 * stretching continues out to the horizon along some sector. This mapping puts it in the sector
 * behind the corner, away from the player, and makes it follow the player around the corner.
 *
 * <h2>Distortion</h2>
 * Radial distances are exact. Sideways (around the apex) blocks are stretched by g'(alpha):
 * 1 in the player's sector, rising smoothly to 1 + 90/(135 - a0) directly behind the corner
 * (2.06 at a0 = 50 degrees). Radial lines stay straight; lines parallel to an edge bend into
 * curves in the stretched sector.
 * <p>
 * Pure maths; no Minecraft classes. Angles in radians unless named otherwise.
 */
public final class CornerFan {

    public static final double BACK = Math.PI * 0.75;   // 135 degrees: directly behind, in real angle
    public static final double CONE = Math.PI * 1.5;    // 270 degrees of real land around a corner
    public static final double TWO_PI = Math.PI * 2;

    /** Half-angle of the undistorted sector around the player. */
    public final double a0;
    private final double k;

    public CornerFan(double protectedHalfAngleDegrees) {
        double a = Math.toRadians(Math.max(0.0, Math.min(120.0, protectedHalfAngleDegrees)));
        this.a0 = a;
        this.k = (Math.PI / 2) / (BACK - a);
    }

    // ---------------------------------------------------------------- the 1D profile

    /** Screen angle (relative to the player's direction) for real angle alpha in [-135, 135] deg. */
    public double g(double alpha) {
        double m = Math.abs(alpha);
        if (m <= a0) return alpha;
        double t = Math.min(1.0, (m - a0) / (BACK - a0));
        double extra = k * (BACK - a0) * (t * t * t - 0.5 * t * t * t * t);
        return Math.copySign(m + extra, alpha);
    }

    /** Sideways stretch at real angle alpha (g'). */
    public double stretch(double alpha) {
        double m = Math.abs(alpha);
        if (m <= a0) return 1.0;
        double t = Math.min(1.0, (m - a0) / (BACK - a0));
        return 1.0 + k * (3 * t * t - 2 * t * t * t);
    }

    /** Largest sideways stretch (directly behind the corner). */
    public double maxStretch() {
        return 1.0 + k;
    }

    /** Inverse of {@link #g} for screen angles in [-180, 180] deg. */
    public double gInverse(double screen) {
        double m = Math.abs(screen);
        if (m <= a0) return screen;
        double lo = a0, hi = BACK;
        if (m >= Math.PI) return Math.copySign(BACK, screen);
        for (int i = 0; i < 60; i++) {
            double mid = 0.5 * (lo + hi);
            if (g(mid) < m) lo = mid; else hi = mid;
        }
        return Math.copySign(0.5 * (lo + hi), screen);
    }

    // ---------------------------------------------------------------- one corner, one player

    /**
     * A corner as the client draws it: apex position, which client quadrant is the gap (signs of
     * its x and z directions from the apex), and the player's (camera's) client position.
     */
    public record View(double apexX, double apexZ, int gapX, int gapZ, double eyeX, double eyeZ) {
        /** Client polar angle of the gap's far edge (where real angle 0 starts). */
        public double gapEnd() {
            return Math.atan2(gapZ, gapX) + Math.PI / 4;
        }
    }

    public static boolean inGap(View v, double x, double z) {
        double dx = x - v.apexX(), dz = z - v.apexZ();
        return Math.signum(dx) == v.gapX() && Math.signum(dz) == v.gapZ();
    }

    /**
     * Real angle in [0, 270] deg. Points on the gap's two edge lines (vertices of the blocks
     * next to the gap) can round into the gap's range: just under 360 means 0 (the gap's far
     * edge), just over 270 means 270. Without this, such a vertex is drawn 135 degrees away.
     */
    public static double realAngle(View v, double x, double z) {
        return realAngle(Math.atan2(z - v.apexZ(), x - v.apexX()), v.gapEnd());
    }

    private static double realAngle(double psi, double gapEnd) {
        double t = mod(psi - gapEnd, TWO_PI);
        if (t > CONE) t = t > CONE + Math.PI / 4 ? t - TWO_PI : CONE;
        return Math.max(t, 0.0);
    }

    /** Real angle relative to the player's, wrapped into (-135, 135] deg. */
    public double alpha(View v, double x, double z) {
        return relative(realAngle(v, x, z) - realAngle(v, v.eyeX(), v.eyeZ()));
    }

    private static double relative(double a) {
        if (a > BACK) a -= CONE;
        else if (a <= -BACK) a += CONE;
        return a;
    }

    /** How far (radians, around the apex) the point at client (x, z) is drawn from where it is. */
    public double turn(View v, double x, double z) {
        double a = alpha(v, x, z);
        double psi = Math.atan2(z - v.apexZ(), x - v.apexX());
        double psiP = Math.atan2(v.eyeZ() - v.apexZ(), v.eyeX() - v.apexX());
        return turn(a, psi, psiP);
    }

    private double turn(double a, double psi, double psiP) {
        double t = mod(psiP + g(a) - psi + Math.PI, TWO_PI) - Math.PI;
        // Exactly zero in the player's sector (unless that sector reaches past the gap, where the
        // land is brought round from the other side of the gap).
        return Math.abs(t) < 1e-9 ? 0.0 : t;
    }

    /** Thread-confined lookup for section samples on the four-block grid.
     * Only the point's angle relative to the apex survives eye and gap changes. */
    public static final class GridAngles {
        private static final int LIMIT = 256;
        private final double[][] rows = new double[2 * LIMIT + 1][];

        private double angle(double x, double z) {
            int ix = (int)x >> 2, iz = (int)z >> 2;
            if (ix < -LIMIT || ix > LIMIT || iz < -LIMIT || iz > LIMIT
                    || x != ix * 4 || z != iz * 4 || z == 0)
                return Math.atan2(z, x);
            double[] row = rows[ix + LIMIT];
            if (row == null) rows[ix + LIMIT] = row = new double[2 * LIMIT + 1];
            double psi = row[iz + LIMIT];
            if (psi == 0) row[iz + LIMIT] = psi = Math.atan2(z, x);
            return psi;
        }
    }

    /** Reuse the eye and gap angles across all samples of one terrain view. */
    public final class Projection {
        private final View view;
        private final GridAngles grid;
        private final double gapEnd, eyeAngle, eyeReal;

        public Projection(View view) {
            this(view, null);
        }

        public Projection(View view, GridAngles grid) {
            this.view = view;
            this.grid = grid;
            gapEnd = view.gapEnd();
            eyeAngle = Math.atan2(view.eyeZ() - view.apexZ(), view.eyeX() - view.apexX());
            eyeReal = realAngle(eyeAngle, gapEnd);
        }

        public double turn(double x, double z) {
            double dx = x - view.apexX(), dz = z - view.apexZ();
            double psi = grid == null ? Math.atan2(dz, dx) : grid.angle(dx, dz);
            return CornerFan.this.turn(relative(realAngle(psi, gapEnd) - eyeReal), psi, eyeAngle);
        }

        public void warp(double x, double z, double[] out) {
            rotate(view, x, z, turn(x, z), out);
        }
    }

    /** Where client point (x, z) is drawn (screen = world-render coordinates). */
    public double[] warp(View v, double x, double z) {
        double[] out = new double[2];
        rotate(v, x, z, turn(v, x, z), out);
        return out;
    }

    private static void rotate(View v, double x, double z, double t, double[] out) {
        if (t == 0.0) {
            out[0] = x;
            out[1] = z;
            return;
        }
        double dx = x - v.apexX(), dz = z - v.apexZ(), c = Math.cos(t), s = Math.sin(t);
        out[0] = v.apexX() + c * dx - s * dz;
        out[1] = v.apexZ() + s * dx + c * dz;
    }

    /** The client point drawn at screen point (x, z): never in the gap. */
    public double[] unwarp(View v, double x, double z) {
        double dx = x - v.apexX(), dz = z - v.apexZ(), r = Math.hypot(dx, dz);
        double psiP = Math.atan2(v.eyeZ() - v.apexZ(), v.eyeX() - v.apexX());
        double rel = mod(Math.atan2(dz, dx) - psiP + Math.PI, TWO_PI) - Math.PI;
        double a = gInverse(rel);
        double theta = mod(realAngle(v, v.eyeX(), v.eyeZ()) + a, CONE);
        double psi = theta + v.gapEnd();
        return new double[]{v.apexX() + r * Math.cos(psi), v.apexZ() + r * Math.sin(psi)};
    }

    static double mod(double a, double m) {
        double r = a % m;
        return r < 0 ? r + m : r;
    }
}
