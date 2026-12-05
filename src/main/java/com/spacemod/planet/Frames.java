package com.spacemod.planet;

import com.spacemod.planet.Atlas.Side;
import com.spacemod.planet.CubeSphere.Face;

import javax.annotation.Nullable;

/**
 * Rigid frames for things that are bigger than a block and keep one frame of their own while
 * they straddle an edge (physics ships): where a point of that frame really is, and where a
 * player's view draws it. Pure maths, no game classes.
 */
public final class Frames {
    private Frames() {}

    /** How far past the edge a frame's anchor must be before the whole thing moves across. */
    public static final double CROSS_MARGIN = 1.0;

    /**
     * Map from a frame in which (x, z) may lie past the east-west seam or in the unused area
     * beside an edge, to real canonical coordinates. {@code depth[0]} receives how far (x, z) is
     * outside the real land (0 if it is on a face). Null if it is too far from any face.
     */
    @Nullable
    public static RigidMap toReal(Atlas a, double x, double z, @Nullable double[] depth) {
        CubeSphere s = a.sphere();
        long shift = Math.round(a.toCanonicalX(x) - x); // whole laps
        double xc = x + shift;
        RigidMap m = RigidMap.translation(shift, 0);
        double past = shift == 0 ? 0 : (x >= a.circumference() / 2.0 ? x - a.circumference() / 2.0 : -a.circumference() / 2.0 - x);
        if (s.faceAt(xc, z) != null) {
            if (depth != null) depth[0] = past;
            return m;
        }
        Face face = s.nearestFace(xc, z); // same rule as the terrain past edges
        if (face == null) return null;
        double best = 0;
        for (Side sd : Side.values()) best = Math.max(best, a.overshoot(face, sd, a.toHomeX(face, xc), z));
        if (face == null || best > a.size() / 2.0) return null;
        if (depth != null) depth[0] = Math.max(best, past);
        double hx = a.toHomeX(face, xc), hz = z;
        RigidMap acc = RigidMap.translation(Math.round(hx - xc), 0).after(m);
        for (int step = 0; step < 3; step++) {
            Side sx = a.overshoot(face, Side.EAST, hx, hz) > 0 ? Side.EAST : a.overshoot(face, Side.WEST, hx, hz) > 0 ? Side.WEST : null;
            Side sz = a.overshoot(face, Side.NORTH, hx, hz) > 0 ? Side.NORTH : a.overshoot(face, Side.SOUTH, hx, hz) > 0 ? Side.SOUTH : null;
            if (sx == null && sz == null) break;
            Side cross = sx != null && sz != null
                    ? (a.overshoot(face, sx, hx, hz) >= a.overshoot(face, sz, hx, hz) ? sx : sz)
                    : (sx != null ? sx : sz);
            Atlas.Edge e = a.edge(face, cross);
            double nx = e.map().x(hx, hz), nz = e.map().z(hx, hz);
            hx = nx;
            hz = nz;
            acc = e.map().after(acc);
            face = e.to();
        }
        return RigidMap.translation(Math.round(a.toCanonicalX(hx) - hx), 0).after(acc);
    }

    /** Where a point of a frame really is: the map to canonical coordinates, its real face, and how far out it was. */
    public record Real(RigidMap map, Face face, double depth) {}

    /**
     * Like {@link #toReal}, but for something whose frame belongs to {@code home} (the face it was
     * last on): it crosses the edges of that face it actually went past, the way a player's view
     * does. Near a corner the empty wedge of the flat layout borders two different edges; only the
     * frame it came from says which one it crossed. {@code depth} is how far past home's edge it is.
     */
    public static Real resolveFrom(Atlas a, Face home, double x, double z) {
        double hx = a.toHomeX(home, x), hz = z;
        RigidMap acc = RigidMap.translation(Math.round(hx - x), 0);
        Face face = home;
        double depth = 0;
        for (int step = 0; step < 3; step++) {
            double ox = 0, oz = 0;
            Side sx = null, sz = null;
            if (a.overshoot(face, Side.EAST, hx, hz) > 0) { sx = Side.EAST; ox = a.overshoot(face, Side.EAST, hx, hz); }
            else if (a.overshoot(face, Side.WEST, hx, hz) > 0) { sx = Side.WEST; ox = a.overshoot(face, Side.WEST, hx, hz); }
            if (a.overshoot(face, Side.NORTH, hx, hz) > 0) { sz = Side.NORTH; oz = a.overshoot(face, Side.NORTH, hx, hz); }
            else if (a.overshoot(face, Side.SOUTH, hx, hz) > 0) { sz = Side.SOUTH; oz = a.overshoot(face, Side.SOUTH, hx, hz); }
            if (sx == null && sz == null) break;
            if (step == 0) depth = Math.max(ox, oz);
            Side cross = sx != null && sz != null ? (ox >= oz ? sx : sz) : (sx != null ? sx : sz);
            Atlas.Edge e = a.edge(face, cross);
            double nx = e.map().x(hx, hz), nz = e.map().z(hx, hz);
            hx = nx;
            hz = nz;
            acc = e.map().after(acc);
            face = e.to();
        }
        acc = RigidMap.translation(Math.round(a.toCanonicalX(hx) - hx), 0).after(acc);
        return new Real(acc, face, depth);
    }

    /** {@link #frameToClient} for a frame that belongs to {@code home}. */
    @Nullable
    public static RigidMap frameToClient(Chart chart, Face home, double x, double z, double nearX, double nearZ) {
        Real r = resolveFrom(chart.atlas(), home, x, z);
        RigidMap c = realToClient(chart, r.map().x(x, z), r.map().z(x, z), nearX, nearZ);
        return c == null ? null : c.after(r.map());
    }

    /** The face a frame point would be given if nothing is known about where it came from. */
    public static Face guessHome(Atlas a, double x, double z) {
        double xc = a.toCanonicalX(x);
        Face f = a.sphere().faceAt(xc, z);
        return f != null ? f : a.sphere().nearestFace(xc, z);
    }

    /**
     * Map from real canonical coordinates to a player's client coordinates, valid around the real
     * point (rx, rz): the copy their chart actually draws there, nearest to (nearX, nearZ) if it
     * is drawn more than once. Works beyond their loaded chunks. Null if their view can't show it.
     */
    @Nullable
    public static RigidMap realToClient(Chart chart, double rx, double rz, double nearX, double nearZ) {
        Atlas a = chart.atlas();
        CubeSphere s = a.sphere();
        Face target = s.faceAt(rx, rz);
        if (target == null) return null;
        double hx = a.toHomeX(target, rx);
        RigidMap toHome = RigidMap.translation(Math.round(hx - rx), 0); // real -> target's home coords
        RigidMap best = null;
        double bestD = Double.MAX_VALUE;
        Face home = chart.home();
        // every way the chart's home frame can reach the target face in at most two crossings
        java.util.List<RigidMap> paths = new java.util.ArrayList<>(); // home coords -> target coords
        if (home == target) paths.add(RigidMap.IDENTITY);
        for (Side s1 : Side.values()) {
            Atlas.Edge e1 = a.edge(home, s1);
            if (e1.to() == target) paths.add(e1.map());
            for (Side s2 : Side.values()) {
                Atlas.Edge e2 = a.edge(e1.to(), s2);
                if (e2.to() == target) paths.add(e2.map().after(e1.map()));
            }
        }
        for (RigidMap p : paths) {
            RigidMap m = chart.toClient().after(p.inverse()).after(toHome);
            double cx = m.x(rx, rz), cz = m.z(rx, rz);
            Chart.Placement pl = chart.placePoint(cx, cz);
            if (pl.face() != target || pl.crossings() >= 3) continue;
            double[] h = chart.toHome(pl, cx, cz);
            if (Math.abs(h[0] - hx) > 1e-3 || Math.abs(h[1] - rz) > 1e-3) continue;
            double d = Math.hypot(cx - nearX, cz - nearZ);
            if (d < bestD) {
                bestD = d;
                best = m;
            }
        }
        return best;
    }

    /** Map from a frame (see {@link #toReal}) straight to a player's client coordinates, or null. */
    @Nullable
    public static RigidMap frameToClient(Chart chart, double x, double z, double nearX, double nearZ) {
        RigidMap real = toReal(chart.atlas(), x, z, null);
        if (real == null) return null;
        RigidMap c = realToClient(chart, real.x(x, z), real.z(x, z), nearX, nearZ);
        return c == null ? null : c.after(real);
    }
}
