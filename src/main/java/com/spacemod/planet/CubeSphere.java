package com.spacemod.planet;

import javax.annotation.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The planet as a "cube sphere": six square faces of {@code S} x {@code S} blocks, inflated onto
 * a sphere (equiangular mapping, so blocks stay close to square everywhere).
 *
 * Layout in the dimension's X/Z plane (north = -Z), S = circumference / 4:
 * <pre>
 *              +-------+
 *              |   N   |              N cap:  x in [-S/2, S/2), z in [-3S/2, -S/2)
 *   +----------+-------+-------+----------+
 *   |    E3    |  E0   |  E1   |    E2    |  band: z in [-S/2, S/2), all x, wraps every 4S
 *   +----------+-------+-------+----------+
 *              |   S   |              S cap:  x in [-S/2, S/2), z in [S/2, 3S/2)
 *              +-------+
 * </pre>
 * E0 (longitude 0) touches both caps directly. E1, E2 and E3 meet the caps along edges that are
 * rotated 90, 180 and 270 degrees. Everything else in the plane is unused; it is generated as an
 * extension of the band (a preview of the cap seen from that side).
 *
 * Sphere axes: +X3 = (lat 0, lon 0), +Y3 = north pole, +Z3 = (lat 0, lon 90 E).
 * Pure math, no Minecraft classes, so it can be tested standalone.
 */
public final class CubeSphere {

    public record V3(double x, double y, double z) {
        public V3 add(V3 o) { return new V3(x + o.x, y + o.y, z + o.z); }
        public V3 scale(double s) { return new V3(x * s, y * s, z * s); }
        public double dot(V3 o) { return x * o.x + y * o.y + z * o.z; }
        public V3 cross(V3 o) { return new V3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x); }
        public double length() { return Math.sqrt(dot(this)); }
        public V3 normalize() { double l = length(); return l < 1e-12 ? this : scale(1.0 / l); }
    }

    private static final V3 PX = new V3(1, 0, 0), NX = new V3(-1, 0, 0);
    private static final V3 PY = new V3(0, 1, 0), NY = new V3(0, -1, 0);
    private static final V3 PZ = new V3(0, 0, 1), NZ = new V3(0, 0, -1);

    /** A face: centre in the plane (in units of S) and its 3D frame. t1 = canonical +X, t2 = canonical -Z. */
    public enum Face {
        E0(0, 0, PX, PZ, PY),
        E1(1, 0, PZ, NX, PY),
        E2(2, 0, NX, NZ, PY),
        E3(-1, 0, NZ, PX, PY),
        N(0, -1, PY, PZ, NX),
        S(0, 1, NY, PZ, PX);

        final int cx, cz;
        final V3 n, t1, t2;

        Face(int cx, int cz, V3 n, V3 t1, V3 t2) {
            this.cx = cx;
            this.cz = cz;
            this.n = n;
            this.t1 = t1;
            this.t2 = t2;
        }

        public boolean isBand() {
            return cz == 0;
        }
    }

    /** The 8 cube corners, as unit vectors. */
    private static final V3[] CORNERS = new V3[8];

    static {
        int i = 0;
        for (int a = -1; a <= 1; a += 2)
            for (int b = -1; b <= 1; b += 2)
                for (int c = -1; c <= 1; c += 2)
                    CORNERS[i++] = new V3(a, b, c).normalize();
    }

    // Face constants refer to the axes on CubeSphere. Defer enumeration until
    // both classes are initialized, then reuse the same order for every lookup.
    private static final class Faces {
        private static final Face[] ALL = Face.values();
    }

    private static final Map<Integer, CubeSphere> CACHE = new ConcurrentHashMap<>();

    public static CubeSphere of(int circumference) {
        return CACHE.computeIfAbsent(circumference, CubeSphere::new);
    }

    private final int circumference;
    private final int faceSize;
    private final double half;
    private final double radius;

    private CubeSphere(int circumference) {
        this.circumference = circumference;
        this.faceSize = circumference / 4;
        this.half = faceSize / 2.0;
        this.radius = circumference / (2.0 * Math.PI);
    }

    public int circumference() { return circumference; }
    public int faceSize() { return faceSize; }
    /** Radius of the sphere in blocks (equator length / 2 pi). */
    public double radius() { return radius; }

    /** The east-west band (faces E0..E3) that wraps around. */
    public boolean inBand(double z) {
        return z >= -half && z < half;
    }

    /** X wrapped into [-2S, 2S). */
    public double wrapX(double x) {
        return x - circumference * Math.floor((x + circumference / 2.0) / circumference);
    }

    /** The face that owns this canonical position, or null for the unused parts of the plane. */
    public Face faceAt(double x, double z) {
        x = wrapX(x);
        if (inBand(z)) return bandFace(x);
        if (x >= -half && x < half) {
            if (z >= -3 * half && z < -half) return Face.N;
            if (z >= half && z < 3 * half) return Face.S;
        }
        return null;
    }

    /** The band face in this X column (used to extrapolate unused areas). */
    public Face bandFace(double x) {
        x = wrapX(x);
        if (x >= -half && x < half) return Face.E0;
        if (x >= half && x < 3 * half) return Face.E1;
        if (x >= -3 * half && x < -half) return Face.E3;
        return Face.E2;
    }

    /** Owning face, or for unused areas the band face it extends. */
    public Face faceOrExtension(double x, double z) {
        Face f = faceAt(x, z);
        return f != null ? f : bandFace(x);
    }

    /** Face-local coordinates in [-1, 1] (outside that range = extrapolated). */
    public double u(Face f, double x) {
        double dx = x - f.cx * faceSize;
        dx -= circumference * Math.floor((dx + circumference / 2.0) / circumference);
        return dx / half;
    }

    public double v(Face f, double z) {
        return -(z - f.cz * faceSize) / half;
    }

    /**
     * Unit vector on the sphere for a canonical position. An unused position continues the
     * NEAREST face across its edge, turned the right way: it is exactly the point you reach by
     * walking off that face. World generation relies on this: vanilla interpolates each 4-block
     * cell from its corners, and the last cell along a face's east or south edge takes one corner
     * from just past the edge, which must be that face's own continuation.
     */
    public V3 point(double x, double z) {
        Face f = faceAt(x, z);
        if (f != null) return point(f, x, z);
        Face near = nearestFace(x, z);
        Crossing c = cross(near, x, z);
        if (faceAt(c.x(), c.z()) == c.face()) return point(c.face(), c.x(), c.z());
        return point(near, x, z); // far from any face: never visible, just extrapolate
    }

    /**
     * The face whose square is nearest to (x, z) (distance outside it, in face units). Ties go to
     * the first face in {@link Face} order, so the answer is deterministic; ties only happen in
     * the 90-degree wedge diagonally past a corner.
     */
    public Face nearestFace(double x, double z) {
        Face best = Face.E0;
        double bestD = Double.MAX_VALUE;
        for (Face g : Faces.ALL) {
            double du = Math.max(0.0, Math.abs(u(g, x)) - 1.0);
            double dv = Math.max(0.0, Math.abs(v(g, z)) - 1.0);
            double d = du * du + dv * dv;
            if (d < bestD) {
                bestD = d;
                best = g;
            }
        }
        return best;
    }

    /**
     * Where a position in an unused area really is: the same continuation as {@link #point}
     * (the nearest face, carried across its edge). Null for positions on a face, and for
     * positions whose continuation doesn't land on a face (deep in a corner wedge or far out).
     */
    @Nullable
    public Crossing realPosition(double x, double z) {
        if (faceAt(x, z) != null) return null;
        Crossing c = cross(nearestFace(x, z), x, z);
        return faceAt(c.x(), c.z()) == c.face() ? c : null;
    }

    /**
     * {@link #realPosition} for a block: {x, z, quarterTurns}, where quarterTurns (0..3) is how
     * far the block (and anything with a direction in it) turns on the way. Null as above.
     */
    @Nullable
    public int[] realBlock(int bx, int bz) {
        Crossing c = realPosition(bx + 0.5, bz + 0.5);
        if (c == null) return null;
        int q = (int) Math.round(c.rotationDegrees() / 90.0) & 3;
        return new int[]{(int) Math.floor(c.x()), (int) Math.floor(c.z()), q};
    }

    /** Unit vector on the sphere for a position measured in a given face's frame (may extrapolate). */
    public V3 point(Face f, double x, double z) {
        // Keep extrapolation away from the 90-degree singularity of tan().
        double u = clamp(u(f, x), -1.9, 1.9);
        double v = clamp(v(f, z), -1.9, 1.9);
        double a = Math.tan(u * Math.PI / 4.0);
        double b = Math.tan(v * Math.PI / 4.0);
        return f.n.add(f.t1.scale(a)).add(f.t2.scale(b)).normalize();
    }

    /** The face a sphere point lies on. */
    public Face faceOf(V3 p) {
        Face best = Face.E0;
        double bestDot = -2;
        for (Face f : Faces.ALL) {
            double d = p.dot(f.n);
            if (d > bestDot) {
                bestDot = d;
                best = f;
            }
        }
        return best;
    }

    /** Canonical X of a sphere point on a given face. */
    public double x(Face f, V3 p) {
        double u = Math.atan(p.dot(f.t1) / p.dot(f.n)) * 4.0 / Math.PI;
        return wrapX(f.cx * faceSize + u * half);
    }

    /** Canonical Z of a sphere point on a given face. */
    public double z(Face f, V3 p) {
        double v = Math.atan(p.dot(f.t2) / p.dot(f.n)) * 4.0 / Math.PI;
        return f.cz * faceSize - v * half;
    }

    // ------------------------------------------------------------------ lat / lon

    public static double latitude(V3 p) {
        return Math.toDegrees(Math.asin(clamp(p.y(), -1, 1)));
    }

    public static double longitude(V3 p) {
        return Math.toDegrees(Math.atan2(p.z(), p.x()));
    }

    public double latitude(double x, double z) {
        return latitude(point(x, z));
    }

    public double longitude(double x, double z) {
        return longitude(point(x, z));
    }

    public static V3 fromLatLon(double latDeg, double lonDeg) {
        double lat = Math.toRadians(latDeg), lon = Math.toRadians(lonDeg);
        return new V3(Math.cos(lat) * Math.cos(lon), Math.sin(lat), Math.cos(lat) * Math.sin(lon));
    }

    // ------------------------------------------------------------------ corners

    /** Distance in blocks (along the surface) to the nearest cube corner. */
    public double cornerDistance(V3 p) {
        double best = -1;
        for (V3 c : CORNERS) best = Math.max(best, p.dot(c));
        return Math.acos(clamp(best, -1, 1)) * radius;
    }

    // ------------------------------------------------------------------ crossing between faces

    /** Where an entity that left face {@code from} and is now at (x, z) really is. */
    public record Crossing(Face face, double x, double z, double rotationDegrees) {
        /** Rotates a horizontal vector (dx, dz) the way this crossing turns directions. */
        public double[] rotate(double dx, double dz) {
            double t = Math.toRadians(rotationDegrees);
            double c = Math.round(Math.cos(t)), s = Math.round(Math.sin(t));
            return new double[]{dx * c - dz * s, dx * s + dz * c};
        }
    }

    /**
     * Maps a position just past an edge of {@code from} onto the face it actually entered.
     *
     * Along every edge the two faces' block grids line up 1:1 (equiangular mapping), so crossing
     * is an exact rigid move: a turn of 0/90/180/270 degrees plus a shift. {@code rotationDegrees}
     * is that turn: a direction at angle a (measured from +X toward +Z) on the old face points at
     * a + rotation on the new one, and yaw changes by the same amount.
     */
    public Crossing cross(Face from, double x, double z) {
        double u = u(from, x), v = v(from, z);
        double cu = clamp(u, -1, 1), cv = clamp(v, -1, 1);
        // The point where the edge was crossed, in the old face's coordinates.
        double xe = from.cx * faceSize + cu * half;
        double ze = from.cz * faceSize - cv * half;
        double ox = (u - cu) * half;          // overshoot along +X
        double oz = -(v - cv) * half;         // overshoot along +Z
        boolean acrossX = Math.abs(u - cu) >= Math.abs(v - cv); // crossed an east/west edge

        V3 p = point(from, xe, ze);
        Face to = neighbourAcross(from, p);
        double nx = x(to, p), nz = z(to, p);

        // Walk one block along the edge (it lies on both faces) to see how the grid turns.
        double sx = acrossX ? xe : xe + (cu > 0 ? -1 : 1);
        double sz = acrossX ? ze + (cv > 0 ? 1 : -1) : ze;
        V3 q = point(from, sx, sz);
        double dx = x(to, q) - nx;
        dx -= circumference * Math.floor((dx + circumference / 2.0) / circumference);
        double dz = z(to, q) - nz;
        double before = Math.toDegrees(Math.atan2(sz - ze, sx - xe));
        double after = Math.toDegrees(Math.atan2(dz, dx));
        double rot = Math.round((after - before) / 90.0) * 90.0;
        rot = ((rot % 360) + 360) % 360;

        Crossing c = new Crossing(to, nx, nz, rot);
        double[] o = c.rotate(ox, oz);
        return new Crossing(to, wrapX(nx + o[0]), nz + o[1], rot);
    }

    /** The face on the other side of {@code from}'s edge at sphere point p. */
    private Face neighbourAcross(Face from, V3 p) {
        Face best = null;
        double bestDot = -2;
        for (Face f : Faces.ALL) {
            if (f == from) continue;
            double d = p.dot(f.n);
            if (d > bestDot) {
                bestDot = d;
                best = f;
            }
        }
        return best;
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
