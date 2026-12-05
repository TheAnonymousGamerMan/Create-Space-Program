package com.spacemod.planet;

import com.spacemod.planet.CubeSphere.Face;
import com.spacemod.planet.CubeSphere.V3;

/**
 * Where the planet is, seen from a point of the client's flat world (pure math, no game state).
 *
 * The client world is body-fixed: a client position (x, z) is a point on the sphere through the
 * player's chart, and Y is height above sea level (Y 63 = radius R). Seen from a camera at client
 * (cx, cy, cz), the planet's centre is straight below at (cx, 63 - R, cz), and a direction p on the
 * sphere (unit vector, planet frame) appears in client space as A p, with A's rows the sphere
 * directions of client +X, up and client +Z at the point under the camera.
 *
 * The rows come from where small steps along client +X / +Z land on the sphere (through the
 * chart, i.e. exactly as the client's chunks are laid out, including turned faces), squared up
 * by a 2D polar decomposition because the grid is slightly sheared away from face centres. The
 * flat world lands on the sphere mirrored, so A is a reflection (det -1); that is correct for
 * positions (it is what the world does), only triangle winding flips.
 */
public final class GlobeFrame {
    private GlobeFrame() {}

    /** Rows of A: client +X, up, client +Z as planet-frame unit vectors; under = the point below the camera. */
    public record Axes(V3 x, V3 up, V3 z, V3 under) {
        /** Client-space direction (relative to the planet centre) of a planet-frame vector. */
        public double[] toClient(V3 p) {
            return new double[]{x.dot(p), up.dot(p), z.dot(p)};
        }

        /** Planet-frame vector of a client-space direction (A is orthonormal: inverse = transpose). */
        public V3 toPlanet(double cx, double cy, double cz) {
            return x.scale(cx).add(up.scale(cy)).add(z.scale(cz));
        }
    }

    private static final double STEP = 0.5;

    public static Axes at(Chart chart, CubeSphere sphere, double cx, double cz) {
        Chart.Placement pl = chart.placePoint(cx, cz);
        Face f = pl.face();
        RigidMap m = pl.clientToHome();
        V3 under = sphere.point(f, m.x(cx, cz), m.z(cx, cz)).normalize();
        // the same placement for the neighbours: a smooth continuation on that face
        V3 tx = sphere.point(f, m.x(cx + STEP, cz), m.z(cx + STEP, cz))
                .add(sphere.point(f, m.x(cx - STEP, cz), m.z(cx - STEP, cz)).scale(-1));
        V3 tz = sphere.point(f, m.x(cx, cz + STEP), m.z(cx, cz + STEP))
                .add(sphere.point(f, m.x(cx, cz - STEP), m.z(cx, cz - STEP)).scale(-1));
        V3 a = tx.add(under.scale(-tx.dot(under))).normalize();
        V3 b = tz.add(under.scale(-tz.dot(under))).normalize();
        V3 sum = a.add(b).normalize(), dif = a.add(b.scale(-1)).normalize();
        double k = Math.sqrt(0.5);
        V3 ax = sum.add(dif).scale(k);
        V3 az = sum.add(dif.scale(-1)).scale(k);
        return new Axes(ax, under, az, under);
    }

}
