package com.spacemod.planet;

import com.spacemod.planet.CubeSphere.Face;
import com.spacemod.planet.CubeSphere.V3;

/**
 * A coarse cell grid over a cube-sphere planet, laid out like the planet's own faces (the same
 * equiangular mapping as CubeSphere: n x n cells per face, 6 n^2 in all), for fields that live on
 * the whole planet independently of chunks: the weather (Nov 29).
 *
 * Everything that crosses a face edge is worked out once from 3D geometry, so the 12 edges and 8
 * corners need no special cases:
 *  - each cell's 4 corners are points on the unit sphere; neighbouring cells, on the same face or
 *    across an edge, share their corner points exactly (both are CubeSphere.point of the same
 *    edge point);
 *  - each cell has exactly 4 sides, each shared with exactly one neighbour (at a cube corner 3
 *    cells meet at a point, but every side still has one cell across it); the neighbour across a
 *    side is found by stepping just over the side's midpoint;
 *  - a side has a length (radians on the unit sphere) and an outward normal: the unit tangent at
 *    its midpoint pointing away from the cell. Across the same side the neighbour's normal is
 *    exactly opposite, so anything exchanged across it (a flux) is exactly antisymmetric.
 * Areas are the true spherical areas of the cells (they sum to 4 pi).
 *
 * Vector fields (wind) are stored as 3D tangent vectors in the planet's body-fixed frame, not in a
 * face's own axes, so nothing turns at a face edge; where two cells' vectors meet (a side, an
 * interpolation point) each is projected onto the tangent plane there and keeps its length.
 * Operators: interpolation (tent weights on angular distance over a cell and its 3x3
 * neighbourhood: continuous everywhere), gradient and divergence (Green-Gauss over the 4 sides),
 * and conservative transport (upwind fluxes across the sides).
 */
public final class CubeGrid {
    public final int n, cells;
    /** Cell centres (unit vectors). */
    public final double[] cx, cy, cz;
    /** Spherical area of each cell (steradians). */
    public final double[] area;
    /** Per cell and side (k * 4 + s; sides: 0 -u, 1 +u, 2 -v, 3 +v): the cell across, the side's length (rad), its outward normal at the midpoint. */
    public final int[] nb;
    public final double[] len, nx, ny, nz, mx, my, mz;
    /** Each cell's 3x3 neighbourhood (itself first; 8 others, or 7 next to a cube corner; -1 = none). */
    public final int[] near;
    /** Per cell: unit tangents along +u (e1) and +v (e2) of its face, for compact encoding of vectors. */
    public final double[] e1x, e1y, e1z, e2x, e2y, e2z;
    /** Typical cell size (rad). */
    public final double h;
    /** Per cell: how far (rad) its interpolation weight reaches (REACH x its own size). */
    public final double[] reach;
    private static final double REACH = 1.2;
    /** Per side (k * 4 + s): the interpolation cells and weights at its midpoint (9 each). */
    private final int[] sideCell;
    private final double[] sideW;
    /** Per cell: least-squares gradient coefficients over its 3x3 neighbourhood (see gradient). */
    private final double[] lsq;

    private static final java.util.Map<Integer, CubeGrid> CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    public static CubeGrid of(int n) {
        return CACHE.computeIfAbsent(n, CubeGrid::new);
    }

    private CubeGrid(int n) {
        this.n = n;
        this.cells = 6 * n * n;
        cx = new double[cells]; cy = new double[cells]; cz = new double[cells];
        area = new double[cells];
        nb = new int[cells * 4];
        len = new double[cells * 4]; nx = new double[cells * 4]; ny = new double[cells * 4]; nz = new double[cells * 4];
        mx = new double[cells * 4]; my = new double[cells * 4]; mz = new double[cells * 4];
        near = new int[cells * 9];
        e1x = new double[cells]; e1y = new double[cells]; e1z = new double[cells];
        e2x = new double[cells]; e2y = new double[cells]; e2z = new double[cells];
        h = Math.PI / 2 / n;
        reach = new double[cells];
        sideCell = new int[cells * 4 * 9];
        sideW = new double[cells * 4 * 9];
        lsq = new double[cells * 9 * 3];
        for (Face f : Face.values()) {
            for (int j = 0; j < n; j++) {
                for (int i = 0; i < n; i++) {
                    int k = index(f, i, j);
                    V3 c = point(f, uc(i), uc(j));
                    cx[k] = c.x(); cy[k] = c.y(); cz[k] = c.z();
                    V3 a = point(f, ue(i), ue(j)), b = point(f, ue(i + 1), ue(j)), d = point(f, ue(i + 1), ue(j + 1)), e = point(f, ue(i), ue(j + 1));
                    area[k] = tri(a, b, d) + tri(a, d, e);
                    // sides: 0 -u (a..e), 1 +u (b..d), 2 -v (a..b), 3 +v (e..d)
                    side(k, 0, c, a, e);
                    side(k, 1, c, b, d);
                    side(k, 2, c, a, b);
                    side(k, 3, c, e, d);
                    V3 du = point(f, uc(i) + 1e-4, uc(j)).add(point(f, uc(i) - 1e-4, uc(j)).scale(-1));
                    V3 dv = point(f, uc(i), uc(j) + 1e-4).add(point(f, uc(i), uc(j) - 1e-4).scale(-1));
                    V3 t1 = tangent(c, du), t2 = tangent(c, dv);
                    e1x[k] = t1.x(); e1y[k] = t1.y(); e1z[k] = t1.z();
                    e2x[k] = t2.x(); e2y[k] = t2.y(); e2z[k] = t2.z();
                }
            }
        }
        // neighbours across each side
        for (int k = 0; k < cells; k++) {
            for (int s = 0; s < 4; s++) {
                int q = k * 4 + s;
                V3 m = new V3(mx[q], my[q], mz[q]);
                V3 out = m.add(new V3(nx[q], ny[q], nz[q]).scale(h * 0.25)).normalize();
                nb[q] = cellOf(out);
            }
        }
        // 3x3 neighbourhoods: itself, the 4 across its sides, and the cells across those cells' sides
        // that touch this cell's corners (the diagonals; at a cube corner one of them doesn't exist)
        for (int k = 0; k < cells; k++) {
            int[] list = new int[9];
            java.util.Arrays.fill(list, -1);
            int cnt = 0;
            list[cnt++] = k;
            for (int s = 0; s < 4; s++) if (!contains(list, cnt, nb[k * 4 + s])) list[cnt++] = nb[k * 4 + s];
            for (int s = 0; s < 4; s++) {
                int m = nb[k * 4 + s];
                for (int t = 0; t < 4 && cnt < 9; t++) {
                    int o = nb[m * 4 + t];
                    if (contains(list, cnt, o)) continue;
                    // a diagonal: next to two of this cell's side neighbours
                    int touching = 0;
                    for (int s2 = 0; s2 < 4; s2++) {
                        int m2 = nb[k * 4 + s2];
                        for (int t2 = 0; t2 < 4; t2++) if (nb[m2 * 4 + t2] == o) touching++;
                    }
                    if (touching >= 2) list[cnt++] = o;
                }
            }
            System.arraycopy(list, 0, near, k * 9, 9);
        }
        for (int k = 0; k < cells; k++) reach[k] = REACH * Math.sqrt(area[k]);
        // interpolation weights at every side's midpoint (the same for the cells on both sides)
        int[] cs = new int[9];
        double[] ws = new double[9];
        for (int q = 0; q < cells * 4; q++) {
            java.util.Arrays.fill(cs, -1);
            java.util.Arrays.fill(ws, 0);
            weights(new V3(mx[q], my[q], mz[q]), cs, ws);
            System.arraycopy(cs, 0, sideCell, q * 9, 9);
            System.arraycopy(ws, 0, sideW, q * 9, 9);
        }
        // least-squares gradient: each neighbour's centre as a tangent-plane displacement (its angle
        // along the great circle towards it) in the cell's own (e1, e2); the 2x2 normal equations
        // are solved once, leaving per neighbour the weights that turn (f_m - f_k) into the
        // gradient's e1 and e2 parts
        for (int k = 0; k < cells; k++) {
            double s11 = 0, s12 = 0, s22 = 0;
            double[][] d = new double[9][];
            for (int t = 1; t < 9; t++) {
                int m = near[k * 9 + t];
                if (m < 0) continue;
                double dot = cx[k] * cx[m] + cy[k] * cy[m] + cz[k] * cz[m];
                double tx = cx[m] - dot * cx[k], ty = cy[m] - dot * cy[k], tz = cz[m] - dot * cz[k];
                double tl = Math.sqrt(tx * tx + ty * ty + tz * tz), ang = Math.acos(Math.max(-1, Math.min(1, dot)));
                double a = (tx * e1x[k] + ty * e1y[k] + tz * e1z[k]) / tl * ang, b = (tx * e2x[k] + ty * e2y[k] + tz * e2z[k]) / tl * ang;
                d[t] = new double[]{a, b};
                s11 += a * a; s12 += a * b; s22 += b * b;
            }
            double det = s11 * s22 - s12 * s12;
            for (int t = 1; t < 9; t++) {
                if (d[t] == null) continue;
                double a = d[t][0], b = d[t][1];
                lsq[(k * 9 + t) * 3] = (s22 * a - s12 * b) / det;  // -> d f / d e1
                lsq[(k * 9 + t) * 3 + 1] = (s11 * b - s12 * a) / det; // -> d f / d e2
            }
        }
    }

    private static boolean contains(int[] a, int cnt, int v) {
        for (int i = 0; i < cnt; i++) if (a[i] == v) return true;
        return false;
    }

    private void side(int k, int s, V3 c, V3 a, V3 b) {
        int q = k * 4 + s;
        V3 m = a.add(b).normalize();
        mx[q] = m.x(); my[q] = m.y(); mz[q] = m.z();
        len[q] = Math.acos(Math.max(-1, Math.min(1, a.dot(b))));
        // outward: the tangent at m across the side (perpendicular to it), pointing away from c
        V3 nrm = a.cross(b).normalize(); // normal of the side's great circle
        if (nrm.dot(c) > 0) nrm = nrm.scale(-1); // pointing away from the cell's centre
        nx[q] = nrm.x(); ny[q] = nrm.y(); nz[q] = nrm.z();
    }

    private static V3 tangent(V3 at, V3 d) {
        return d.add(at.scale(-d.dot(at))).normalize();
    }

    /** Spherical triangle area (Van Oosterom - Strackee). */
    private static double tri(V3 a, V3 b, V3 c) {
        double num = a.dot(b.cross(c));
        double den = 1 + a.dot(b) + b.dot(c) + c.dot(a);
        return Math.abs(2 * Math.atan2(num, den));
    }

    private double uc(int i) { return -1.0 + (i + 0.5) * 2.0 / n; }
    private double ue(int i) { return -1.0 + i * 2.0 / n; }

    /** Unit vector at face parameters (u, v) in [-1, 1] (CubeSphere's equiangular map). */
    public static V3 point(Face f, double u, double v) {
        double a = Math.tan(u * Math.PI / 4.0), b = Math.tan(v * Math.PI / 4.0);
        return f.n.add(f.t1.scale(a)).add(f.t2.scale(b)).normalize();
    }

    public int index(Face f, int i, int j) {
        return (f.ordinal() * n + j) * n + i;
    }

    public Face face(int k) { return Face.values()[k / (n * n)]; }
    public int i(int k) { return k % n; }
    public int j(int k) { return (k / n) % n; }

    /** Face parameters (u, v) of a cell's centre. */
    public double u(int k) { return uc(i(k)); }
    public double v(int k) { return uc(j(k)); }

    /** The cell containing a direction (any length). */
    public int cellOf(V3 p) {
        Face best = Face.E0;
        double bestDot = -2;
        for (Face f : Face.values()) {
            double d = p.dot(f.n);
            if (d > bestDot) { bestDot = d; best = f; }
        }
        double u = Math.atan(p.dot(best.t1) / bestDot) * 4.0 / Math.PI, v = Math.atan(p.dot(best.t2) / bestDot) * 4.0 / Math.PI;
        int i = Math.min(n - 1, Math.max(0, (int) Math.floor((u + 1) / 2 * n)));
        int j = Math.min(n - 1, Math.max(0, (int) Math.floor((v + 1) / 2 * n)));
        return index(best, i, j);
    }

    public V3 centre(int k) { return new V3(cx[k], cy[k], cz[k]); }

    /** A cell centre as a canonical block position {x, z} on a planet of this circumference. */
    public int[] block(int k, int circumference) {
        Face f = face(k);
        double faceSize = circumference / 4.0, half = faceSize / 2.0;
        double x = f.cx * faceSize + u(k) * half, z = f.cz * faceSize - v(k) * half;
        x -= circumference * Math.floor((x + circumference / 2.0) / circumference);
        return new int[]{(int) Math.floor(x), (int) Math.floor(z)};
    }

    // ------------------------------------------------------------------ interpolation

    /**
     * Tent weights for a point: up to 9 cells and their weights (summing to 1), each falling to 0
     * at REACH times that cell's own size from its centre. Each weight depends only on the point
     * and that cell (not on which cell the point is in), and every cell that can reach a point is
     * in the 3x3 neighbourhood of the point's cell, so the result is continuous everywhere, across
     * face edges and corners too (Nov 29: a fixed reach let cells outside the neighbourhood reach
     * points near the smaller corner cells, a small jump). Returns the count.
     */
    public int weights(V3 p, int[] cellsOut, double[] w) {
        V3 u = p.normalize();
        int k = cellOf(u);
        int cnt = 0;
        double sum = 0;
        for (int t = 0; t < 9; t++) {
            int c = near[k * 9 + t];
            if (c < 0) continue;
            double ang = Math.acos(Math.max(-1, Math.min(1, u.x() * cx[c] + u.y() * cy[c] + u.z() * cz[c])));
            double wt = Math.max(0.0, 1.0 - ang / reach[c]);
            if (wt <= 0) continue;
            cellsOut[cnt] = c;
            w[cnt] = wt;
            sum += wt;
            cnt++;
        }
        if (sum <= 0) { cellsOut[0] = k; w[0] = 1; return 1; }
        for (int t = 0; t < cnt; t++) w[t] /= sum;
        return cnt;
    }

    /** A scalar field at a point. */
    public double sample(double[] field, V3 p) {
        int[] c = new int[9];
        double[] w = new double[9];
        int cnt = weights(p, c, w);
        double s = 0;
        for (int t = 0; t < cnt; t++) s += w[t] * field[c[t]];
        return s;
    }

    /**
     * A tangent vector field at a point: each cell's vector projected onto the tangent plane at
     * the point (keeping its length), then weighted. Returns {x, y, z}.
     */
    public double[] sampleVector(double[] fx, double[] fy, double[] fz, V3 p) {
        V3 u = p.normalize();
        int[] c = new int[9];
        double[] w = new double[9];
        int cnt = weights(u, c, w);
        double sx = 0, sy = 0, sz = 0;
        for (int t = 0; t < cnt; t++) {
            double[] v = project(fx[c[t]], fy[c[t]], fz[c[t]], u.x(), u.y(), u.z());
            sx += w[t] * v[0]; sy += w[t] * v[1]; sz += w[t] * v[2];
        }
        return new double[]{sx, sy, sz};
    }

    /** A vector projected onto the tangent plane at unit point (px, py, pz), keeping its length. */
    public static double[] project(double vx, double vy, double vz, double px, double py, double pz) {
        double d = vx * px + vy * py + vz * pz;
        double tx = vx - d * px, ty = vy - d * py, tz = vz - d * pz;
        double l0 = Math.sqrt(vx * vx + vy * vy + vz * vz), l1 = Math.sqrt(tx * tx + ty * ty + tz * tz);
        if (l1 < 1e-15) return new double[]{0, 0, 0};
        double k = l0 / l1;
        return new double[]{tx * k, ty * k, tz * k};
    }

    // ------------------------------------------------------------------ operators (unit sphere; scale by the radius outside)

    /**
     * Gradient of a scalar field per cell (per radian; tangent vectors): a least-squares fit over
     * the cell's 3x3 neighbourhood in its own tangent plane (exact for a field linear along the
     * surface, and no worse at face edges and corners, where the cells meet at an angle; Green-Gauss
     * over the 4 sides was 25% off there, Nov 29).
     */
    public void gradient(double[] f, double[] gx, double[] gy, double[] gz) {
        for (int k = 0; k < cells; k++) {
            double a = 0, b = 0;
            for (int t = 1; t < 9; t++) {
                int m = near[k * 9 + t];
                if (m < 0) continue;
                double df = f[m] - f[k];
                a += lsq[(k * 9 + t) * 3] * df;
                b += lsq[(k * 9 + t) * 3 + 1] * df;
            }
            gx[k] = a * e1x[k] + b * e2x[k];
            gy[k] = a * e1y[k] + b * e2y[k];
            gz[k] = a * e1z[k] + b * e2z[k];
        }
    }

    /**
     * A tangent vector field's component along a side's outward normal, at the side's midpoint:
     * the field interpolated there (each cell's vector projected onto the tangent plane at the
     * midpoint). The cells on both sides see the same value with opposite sign.
     */
    public double normalFlow(double[] vx, double[] vy, double[] vz, int k, int s) {
        int q = k * 4 + s;
        double px = mx[q], py = my[q], pz = mz[q], sx = 0, sy = 0, sz = 0;
        for (int t = 0; t < 9; t++) {
            int c = sideCell[q * 9 + t];
            if (c < 0) continue;
            double w = sideW[q * 9 + t];
            if (w == 0) continue;
            double[] v = project(vx[c], vy[c], vz[c], px, py, pz);
            sx += w * v[0]; sy += w * v[1]; sz += w * v[2];
        }
        return sx * nx[q] + sy * ny[q] + sz * nz[q];
    }

    /**
     * Divergence per cell (per radian): the trace of the surface gradient of the vector's three
     * components (each by the least-squares gradient), exact for a field linear in position. (Side
     * fluxes / area was off by about 0.12 |w| per radian whatever the grid size, Nov 29.)
     */
    public void divergence(double[] vx, double[] vy, double[] vz, double[] out) {
        for (int k = 0; k < cells; k++) {
            double ax = 0, bx = 0, ay = 0, by = 0, az = 0, bz = 0;
            for (int t = 1; t < 9; t++) {
                int m = near[k * 9 + t];
                if (m < 0) continue;
                double wa = lsq[(k * 9 + t) * 3], wb = lsq[(k * 9 + t) * 3 + 1];
                double dx = vx[m] - vx[k], dy = vy[m] - vy[k], dz = vz[m] - vz[k];
                ax += wa * dx; bx += wb * dx;
                ay += wa * dy; by += wb * dy;
                az += wa * dz; bz += wb * dz;
            }
            // grad(w_x) . x-axis + grad(w_y) . y-axis + grad(w_z) . z-axis
            out[k] = ax * e1x[k] + bx * e2x[k] + ay * e1y[k] + by * e2y[k] + az * e1z[k] + bz * e2z[k];
        }
    }

    /**
     * Moves a concentration field with a wind (radians per unit time on the unit sphere) over dt:
     * first-order upwind fluxes across each shared side, each side once, so sum(field * area) is
     * conserved exactly (to rounding). Sub-steps as needed to stay stable (Courant <= 0.5).
     */
    public void advect(double[] field, double[] vx, double[] vy, double[] vz, double dt) {
        int sides = cells * 4;
        double[] flow = new double[sides]; // normal flow x length, per side, from k outwards
        double maxC = 0;
        for (int k = 0; k < cells; k++) {
            for (int s = 0; s < 4; s++) {
                int q = k * 4 + s, m = nb[q];
                if (m <= k) continue;
                double fl = normalFlow(vx, vy, vz, k, s) * len[q];
                flow[q] = fl;
                for (int t = 0; t < 4; t++) if (nb[m * 4 + t] == k) flow[m * 4 + t] = -fl; // the same side seen from m
            }
        }
        for (int k = 0; k < cells; k++) {
            double out = 0;
            for (int s = 0; s < 4; s++) if (flow[k * 4 + s] > 0) out += flow[k * 4 + s];
            maxC = Math.max(maxC, out * dt / area[k]);
        }
        int steps = Math.max(1, (int) Math.ceil(maxC / 0.5));
        double sub = dt / steps;
        double[] d = new double[cells];
        for (int it = 0; it < steps; it++) {
            java.util.Arrays.fill(d, 0);
            for (int k = 0; k < cells; k++) {
                for (int s = 0; s < 4; s++) {
                    int q = k * 4 + s, m = nb[q];
                    if (m <= k) continue; // each side once (from the lower index)
                    double fl = flow[q];
                    double amount = fl * sub * (fl > 0 ? field[k] : field[m]);
                    d[k] -= amount;
                    d[m] += amount;
                }
            }
            for (int k = 0; k < cells; k++) field[k] += d[k] / area[k];
        }
    }

    /** Area-weighted total of a field (unit sphere). */
    public double total(double[] field) {
        double s = 0;
        for (int k = 0; k < cells; k++) s += field[k] * area[k];
        return s;
    }
}
