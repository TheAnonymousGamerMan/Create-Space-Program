package com.spacemod.planet;

import com.spacemod.planet.CubeSphere.Face;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * How the six faces of the cube sphere join up, as exact rigid maps.
 *
 * Each face has "home coordinates": the canonical X/Z of its blocks, with X unwrapped so the
 * face is one continuous square (E2, which straddles the east-west seam, uses X in [6144, 10240)
 * instead of two pieces). For each side of each face, {@link #edge} gives the face on the other
 * side and the rigid map from this face's home coordinates to that face's home coordinates,
 * valid for points just past that side. The maps are read off the (tested) sphere geometry.
 */
public final class Atlas {

    public enum Side {
        EAST(1, 0), WEST(-1, 0), NORTH(0, -1), SOUTH(0, 1);

        public final int dx, dz;

        Side(int dx, int dz) {
            this.dx = dx;
            this.dz = dz;
        }

        public boolean isX() {
            return dx != 0;
        }
    }

    public record Edge(Face to, RigidMap map) {}

    private static final Map<Integer, Atlas> CACHE = new ConcurrentHashMap<>();

    public static Atlas of(int circumference) {
        return CACHE.computeIfAbsent(circumference, Atlas::new);
    }

    private final CubeSphere sphere;
    private final int size;
    private final int circumference;
    private final Map<Face, Map<Side, Edge>> edges = new EnumMap<>(Face.class);

    private Atlas(int circumference) {
        this.sphere = CubeSphere.of(circumference);
        this.size = sphere.faceSize();
        this.circumference = circumference;
        for (Face f : Face.values()) {
            Map<Side, Edge> m = new EnumMap<>(Side.class);
            for (Side s : Side.values()) m.put(s, derive(f, s));
            edges.put(f, m);
        }
    }

    public CubeSphere sphere() { return sphere; }
    public int size() { return size; }
    public int circumference() { return circumference; }

    /** West edge of the face in home coordinates. */
    public int x0(Face f) {
        return f.cx * size - size / 2;
    }

    /** North edge of the face in home coordinates. */
    public int z0(Face f) {
        return f.cz * size - size / 2;
    }

    public Edge edge(Face f, Side s) {
        return edges.get(f).get(s);
    }

    /**
     * Canonical X (as used in the world) -> this face's home X: the copy of X nearest the face's
     * centre, so points on the face and just beside it (on either side) come out continuous.
     */
    public double toHomeX(Face f, double x) {
        double c = f.cx * (double) size;
        double d = x - c;
        d -= circumference * Math.floor((d + circumference / 2.0) / circumference);
        return c + d;
    }

    /** Home X -> canonical X in [-C/2, C/2). */
    public double toCanonicalX(double x) {
        return x - circumference * Math.floor((x + circumference / 2.0) / circumference);
    }

    public int toCanonicalBlockX(int x) {
        int half = circumference / 2;
        return Math.floorMod(x + half, circumference) - half;
    }

    public int toCanonicalChunkX(int cx) {
        int n = circumference / 16;
        return Math.floorMod(cx + n / 2, n) - n / 2;
    }

    /** How far past each side a home-coordinate point is (0 if not past it). */
    public double overshoot(Face f, Side s, double x, double z) {
        int x0 = x0(f), z0 = z0(f);
        return switch (s) {
            case EAST -> Math.max(0, x - (x0 + size));
            case WEST -> Math.max(0, x0 - x);
            case NORTH -> Math.max(0, z0 - z);
            case SOUTH -> Math.max(0, z - (z0 + size));
        };
    }

    public boolean contains(Face f, double x, double z) {
        int x0 = x0(f), z0 = z0(f);
        return x >= x0 && x < x0 + size && z >= z0 && z < z0 + size;
    }

    /** Distance from a home point inside the face to its nearest side. */
    public double depth(Face f, double x, double z) {
        int x0 = x0(f), z0 = z0(f);
        return Math.min(Math.min(x - x0, x0 + size - x), Math.min(z - z0, z0 + size - z));
    }

    private Edge derive(Face f, Side s) {
        int x0 = x0(f), z0 = z0(f);
        double e = 0.25;
        // two points just past the middle of this side, a quarter of the side apart
        double[][] pts = new double[2][];
        for (int i = 0; i < 2; i++) {
            double along = size * (0.5 + 0.25 * i);
            pts[i] = switch (s) {
                case EAST -> new double[]{x0 + size + e, z0 + along};
                case WEST -> new double[]{x0 - e, z0 + along};
                case NORTH -> new double[]{x0 + along, z0 - e};
                case SOUTH -> new double[]{x0 + along, z0 + size + e};
            };
        }
        CubeSphere.Crossing c = sphere.cross(f, pts[0][0], pts[0][1]);
        Face to = c.face();
        int r = (int) Math.round(c.rotationDegrees() / 90.0);
        RigidMap rot = new RigidMap(r, 0, 0);
        double hx = toHomeX(to, c.x());
        long tx = Math.round(hx - rot.x(pts[0][0], pts[0][1]));
        long tz = Math.round(c.z() - rot.z(pts[0][0], pts[0][1]));
        RigidMap map = new RigidMap(r, tx, tz);
        // check the second point lands where the sphere says
        CubeSphere.Crossing c2 = sphere.cross(f, pts[1][0], pts[1][1]);
        double ex = toHomeX(to, c2.x()), ez = c2.z();
        double gx = map.x(pts[1][0], pts[1][1]), gz = map.z(pts[1][0], pts[1][1]);
        if (c2.face() != to || Math.abs(ex - gx) > 1e-6 || Math.abs(ez - gz) > 1e-6) {
            throw new IllegalStateException("Atlas edge " + f + " " + s + " is not rigid: expected "
                    + ex + "," + ez + " got " + gx + "," + gz);
        }
        return new Edge(to, map);
    }
}
