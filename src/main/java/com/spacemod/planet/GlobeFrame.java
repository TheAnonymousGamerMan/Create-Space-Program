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
 * chart, including turned faces). Near an edge, favour the tangent running along it, which
 * agrees on both faces. Away from edges give the two grid directions equal weight. The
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
        // The perpendicular grid lines kink at the edge. Fade their influence to zero
        // before crossing, swapping weights when the chart turns the face by 90 degrees.
        double x = m.x(cx, cz), z = m.z(cx, cz);
        double wx = weight(sphere.u(f, x)), wz = weight(sphere.v(f, z));
        if ((m.r & 1) != 0) {
            double tmp = wx;
            wx = wz;
            wz = tmp;
        }
        if (wx + wz < 1e-14) wx = wz = 1; // exactly at the vertex
        V3 ax = a.scale(wx).add(b.cross(under).scale(wz)).normalize();
        V3 az = under.cross(ax).normalize();
        return new Axes(ax, under, az, under);
    }

    /**
     * Three faces meet at a vertex and there is no unique horizontal direction there.
     * Carry the last heading onto the new tangent plane and limit excess twist per block.
     * A stationary player keeps their heading, while a teleport starts a fresh frame.
     */
    public static Axes follow(Axes previous, Axes target, double distance) {
        if (previous == null || !(distance < 48) || previous.up.dot(target.up) < 0.9) return target;
        V3 up = target.up;
        V3 x = previous.x.add(up.scale(-previous.x.dot(up))).normalize();
        V3 z = up.cross(x);
        double angle = Math.atan2(target.x.dot(z), target.x.dot(x));
        double limit = Math.toRadians(2 * distance);
        if (Math.abs(angle) <= limit) return target;
        double step = Math.copySign(limit, angle);
        V3 next = x.scale(Math.cos(step)).add(z.scale(Math.sin(step)));
        return new Axes(next, up, up.cross(next), target.under);
    }

    private static double weight(double coordinate) {
        double d = Math.clamp(8 * (1 - Math.abs(coordinate)), 0, 1);
        return d * d * (3 - 2 * d);
    }

}
