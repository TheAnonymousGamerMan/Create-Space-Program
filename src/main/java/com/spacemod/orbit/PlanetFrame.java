package com.spacemod.orbit;

import com.spacemod.planet.Atlas;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.CubeSphere.Face;

/**
 * Conversion between a round planet's world (flat cube-sphere layout, Y up) and the inertial
 * frame orbits are computed in.
 *
 * <ul>
 * <li>Units: 1 block = 1 m, 1 tick = 1/20 s. Time t is in seconds (world game time / 20).</li>
 * <li>Inertial frame: centred on the planet, axes of {@link CubeSphere}'s 3D space (pole = +Y),
 *     not rotating. The planet turns about +Y by {@code omega * t} (east = growing longitude).</li>
 * <li>Position: a canonical (x, z) on a face gives the direction from the centre
 *     ({@link CubeSphere#point(Face, double, double)}); the distance is R + (y - datumY), so sea
 *     level (datumY) is the reference sphere of radius R = C / 2pi.</li>
 * <li>Velocity: horizontal world velocity is mapped through the derivatives of that direction
 *     (taken numerically), never by assuming the flat grid measures true distance: near cube
 *     corners the grid is skewed by up to 30 degrees.</li>
 * </ul>
 * All maps are evaluated on an explicit face ("patch"), extended a little past its edges, so a
 * state and its conversion back use the same coordinates.
 */
public final class PlanetFrame {
    public final Atlas atlas;
    public final CubeSphere sphere;
    /** Radius of the datum sphere (sea level), m. */
    public final double radius;
    /** World Y of the datum sphere. */
    public final double datumY;
    /** Rotation rate (rad/s, about +Y); 0 = not rotating. */
    public final double omega;
    /** Gravitational parameter GM (m^3/s^2) = surface gravity * R^2. */
    public final double mu;
    public final double surfaceGravity;

    private static final double H = 0.5; // finite-difference step (blocks)

    public PlanetFrame(int circumference, double surfaceGravity, double datumY, double omega) {
        this.atlas = Atlas.of(circumference);
        this.sphere = atlas.sphere();
        this.radius = sphere.radius();
        this.datumY = datumY;
        this.omega = omega;
        this.surfaceGravity = surfaceGravity;
        this.mu = surfaceGravity * radius * radius;
    }

    /** The planet's turn at time t. */
    public double angle(double t) {
        return omega * t;
    }

    public double radiusAtY(double y) {
        return radius + (y - datumY);
    }

    public double yAtRadius(double r) {
        return datumY + (r - radius);
    }

    /** Unit direction (body-fixed) of a point in a face's coordinates (extended past its edges). */
    public D3 dir(Face f, double x, double z) {
        CubeSphere.V3 p = sphere.point(f, x, z);
        return new D3(p.x(), p.y(), p.z());
    }

    /** d dir / dx and d dir / dz on a face (per block). */
    public D3[] jacobian(Face f, double x, double z) {
        D3 d = dir(f, x, z);
        D3 jx = dir(f, x + H, z).sub(dir(f, x - H, z)).scale(1.0 / (2 * H));
        D3 jz = dir(f, x, z + H).sub(dir(f, x, z - H)).scale(1.0 / (2 * H));
        // chords of the unit sphere lean inwards by O(H^2): keep the exact tangent directions
        return new D3[]{jx.sub(d.scale(jx.dot(d))), jz.sub(d.scale(jz.dot(d)))};
    }

    /** Planet rotation's velocity at a body-fixed point: omega x r for omega along -Y (see {@link D3#turnY}). */
    private D3 spin(D3 rBodyFixed) {
        return new D3(-rBodyFixed.z(), 0, rBodyFixed.x()).scale(omega);
    }

    /** World state (on patch f) to inertial position and velocity at time t. */
    public Kepler.State toInertial(Face f, double x, double y, double z, double vx, double vy, double vz, double t) {
        D3 d = dir(f, x, z);
        double rr = radiusAtY(y);
        D3[] j = jacobian(f, x, z);
        D3 rBf = d.scale(rr);
        D3 vBf = d.scale(vy).add(j[0].scale(rr * vx)).add(j[1].scale(rr * vz));
        double th = angle(t);
        return new Kepler.State(rBf.turnY(th), vBf.add(spin(rBf)).turnY(th));
    }

    /** A world state on a face patch. */
    public record Local(Face face, double x, double y, double z, double vx, double vy, double vz) {}

    /** The face a body-fixed direction is on. */
    public Face faceOf(D3 dBodyFixed) {
        return sphere.faceOf(new CubeSphere.V3(dBodyFixed.x(), dBodyFixed.y(), dBodyFixed.z()));
    }

    /** Body-fixed position of an inertial one at time t. */
    public D3 bodyFixed(D3 rInertial, double t) {
        return rInertial.turnY(-angle(t));
    }

    /** Velocity relative to the ground (body-fixed frame) of an inertial state. */
    public D3 surfaceVelocity(D3 r, D3 v, double t) {
        D3 rBf = bodyFixed(r, t);
        return v.turnY(-angle(t)).sub(spin(rBf));
    }

    /**
     * Inertial state at time t to a world state on face f's patch (null = the face the point is
     * on). x is canonical (wrapped) for the face.
     */
    public Local fromInertial(D3 r, D3 v, double t, Face patch) {
        double th = angle(t);
        D3 rBf = r.turnY(-th);
        D3 vBf = v.turnY(-th).sub(spin(rBf));
        double rr = rBf.length();
        D3 d = rBf.scale(1.0 / rr);
        Face f = patch != null ? patch : faceOf(d);
        D3 centre = faceCentre(f);
        if (d.dot(centre) < 0.3) f = faceOf(d); // far outside that patch: use the real face
        CubeSphere.V3 dv = new CubeSphere.V3(d.x(), d.y(), d.z());
        double x = sphere.x(f, dv), z = sphere.z(f, dv);
        double vy = vBf.dot(d);
        D3 tan = vBf.sub(d.scale(vy)).scale(1.0 / rr);
        D3[] j = jacobian(f, x, z);
        double a11 = j[0].dot(j[0]), a12 = j[0].dot(j[1]), a22 = j[1].dot(j[1]);
        double b1 = j[0].dot(tan), b2 = j[1].dot(tan);
        double det = a11 * a22 - a12 * a12;
        double vx = (b1 * a22 - b2 * a12) / det;
        double vz = (a11 * b2 - a12 * b1) / det;
        return new Local(f, x, yAtRadius(rr), z, vx, vy, vz);
    }

    /** Body-fixed direction of a face's centre. */
    public D3 faceCentre(Face f) {
        double s = atlas.size();
        return dir(f, atlas.x0(f) + s / 2.0, atlas.z0(f) + s / 2.0);
    }

    /**
     * The world axes at a point (east = +X, up = +Y, south = +Z of the patch), as inertial unit
     * vectors at time t: the closest orthonormal frame to the (possibly skewed) grid, built from
     * up and the east direction.
     */
    public D3[] basis(Face f, double x, double z, double t) {
        D3 up = dir(f, x, z);
        D3 jx = jacobian(f, x, z)[0];
        D3 east = jx.sub(up.scale(jx.dot(up))).normalize();
        D3 south = east.cross(up);
        double th = angle(t);
        return new D3[]{east.turnY(th), up.turnY(th), south.turnY(th)};
    }
}
