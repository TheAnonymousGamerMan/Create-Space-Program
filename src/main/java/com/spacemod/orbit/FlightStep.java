package com.spacemod.orbit;

import com.spacemod.planet.CubeSphere.Face;
import com.spacemod.planet.RigidMap;

/**
 * One physics substep of a spacecraft in the world: what to add to its velocity (and angular
 * velocity) before the physics engine steps, so that, together with the engine's own constant
 * gravity and damping, the body moves as it would under the planet's real (inverse-square)
 * gravity, following a curved planet and keeping its orientation in space.
 *
 * Method: convert the body's state to the inertial frame, propagate exactly (Kepler) by the
 * substep, convert back, and take the difference from what the engine alone would produce.
 * Everything not gravity (thrust, collisions) is added by the engine on top, unchanged.
 *
 * The engine is assumed to integrate v' = (v + dv + g dt) / (1 + damping dt), x' = x + v' dt.
 * That (semi-implicit Euler) step moves the position by the END velocity, so to land exactly on
 * the propagated position the body is given the step's AVERAGE velocity instead; the difference
 * ("bias") is remembered and taken off again when the next substep reads the velocity.
 */
public final class FlightStep {
    private FlightStep() {}

    /**
     * The body now, in its frame.
     * @param home   face the body's frame belongs to (null = nearest-face rule)
     * @param patch  face whose coordinates the body's velocity was expressed in last substep (null = the face under it)
     * @param bias   what the last substep added to the velocity beyond the true velocity (frame
     *               coordinates; {@link Out#bias}), zero the first time
     * @param t      time (s) at the start of the substep
     */
    public record In(double x, double y, double z, double vx, double vy, double vz, D3 bias, Face home, Face patch, double t, double dt) {
        public In(double x, double y, double z, double vx, double vy, double vz, Face home, Face patch, double t, double dt) {
            this(x, y, z, vx, vy, vz, D3.ZERO, home, patch, t, dt);
        }
    }

    /**
     * @param dv      velocity to add (frame coordinates, m/s)
     * @param omega   angular velocity the frame's own turning needs (frame coordinates, rad/s):
     *                the caller adds the change from the previous substep's value
     * @param patch   face the new velocity is expressed in (pass back as {@link In#patch} next time)
     * @param end     inertial state at the end of the substep
     * @param target  frame position at the end of the substep
     * @param bias    velocity the body is left with minus its true velocity (pass back as {@link In#bias})
     */
    public record Out(D3 dv, D3 omega, Face patch, Kepler.State end, D3 target, D3 targetVelocity, D3 bias) {}

    /** The body's current inertial state (and the patch / frame maps used). */
    public record Now(Kepler.State state, Face patch, RigidMap patchToFrame, RigidMap toCanon) {}

    public static Now now(PlanetFrame pf, In in) {
        RigidMap toCanon = FrameLink.toCanonical(pf.atlas, in.home(), in.x(), in.z());
        double cx = toCanon.x(in.x(), in.z()), cz = toCanon.z(in.x(), in.z());
        Face under = pf.sphere.faceOrExtension(cx, cz);
        Face patch = in.patch() != null ? in.patch() : under;
        RigidMap toFrame = FrameLink.faceToFrame(pf.atlas, toCanon, in.x(), in.z(), patch);
        RigidMap toPatch = toFrame.inverse();
        double px = toPatch.x(in.x(), in.z()), pz = toPatch.z(in.x(), in.z());
        D3 b = in.bias() == null ? D3.ZERO : in.bias();
        double vx = in.vx() - b.x(), vy = in.vy() - b.y(), vz = in.vz() - b.z();
        double pvx = toPatch.dx(vx, vz), pvz = toPatch.dz(vx, vz);
        Kepler.State s = pf.toInertial(patch, px, in.y(), pz, pvx, vy, pvz, in.t());
        return new Now(s, patch, toFrame, toCanon);
    }

    /** Physics mode: gravity only, from the body's own current state. */
    public static Out step(PlanetFrame pf, In in, double sableGravityY, double damping) {
        Now now = now(pf, in);
        Kepler.State end = Kepler.propagate(pf.mu, now.state().r(), now.state().v(), in.dt());
        return finish(pf, in, now, end, sableGravityY, damping);
    }

    /** On rails: steer the body onto a given exact end state (position reached exactly). */
    public static Out rails(PlanetFrame pf, In in, Kepler.State end, double sableGravityY, double damping) {
        Now now = now(pf, in);
        return finish(pf, in, now, end, sableGravityY, damping);
    }

    private static Out finish(PlanetFrame pf, In in, Now now, Kepler.State end, double g, double damping) {
        double t1 = in.t() + in.dt();
        D3 d1 = pf.bodyFixed(end.r(), t1).normalize();
        Face patch1 = pf.faceOf(d1);
        PlanetFrame.Local loc = pf.fromInertial(end.r(), end.v(), t1, patch1);
        RigidMap toFrame1 = loc.face() == now.patch() ? now.patchToFrame()
                : FrameLink.faceToFrame(pf.atlas, now.toCanon(), in.x(), in.z(), loc.face());
        // canonical x wraps at the seam; take the lap nearest the body
        double lx = loc.x();
        double fx = toFrame1.x(lx, loc.z()), fz = toFrame1.z(lx, loc.z());
        int c = pf.atlas.circumference();
        for (int k = 0; k < 2 && Math.abs(fx - in.x()) > c / 2.0; k++) {
            lx += Math.signum(in.x() - fx) * c;
            fx = toFrame1.x(lx, loc.z());
            fz = toFrame1.z(lx, loc.z());
        }
        D3 target = new D3(fx, loc.y(), fz);
        D3 vEnd = new D3(toFrame1.dx(loc.vx(), loc.vz()), loc.vy(), toFrame1.dz(loc.vx(), loc.vz()));
        D3 want = target.sub(new D3(in.x(), in.y(), in.z())).scale(1.0 / in.dt());
        double k = 1.0 + damping * in.dt();
        // the engine adds (0, -g, 0) * dt, then divides by k (damping): solve for what we add first
        D3 dv = new D3(want.x() * k - in.vx(), want.y() * k - in.vy() + g * in.dt(), want.z() * k - in.vz());

        // orientation: keep the attitude fixed in space while the local axes turn underneath.
        // The axes of a frame point come from the face really under it (not the velocity patch:
        // two faces' grids meet at an angle at an edge, and the patch can flip between them).
        D3[] m0 = frameBasisAt(pf, in.home(), in.x(), in.z(), in.t());
        D3[] m1 = frameBasisAt(pf, in.home(), fx, fz, t1);
        D3 omega = mirrorRate(rotationRate(m0, m1, in.dt()));
        return new Out(dv, omega, loc.face(), end, target, vEnd, want.sub(vEnd));
    }

    /**
     * The world axes at a frame point as inertial vectors: built on the face really under the
     * point (through the frame's own map to canonical coordinates), so every frame point has one
     * answer. Crossing an edge the answer jumps by the angle the two grids meet at: the flat world
     * itself bends there.
     */
    public static D3[] frameBasisAt(PlanetFrame pf, Face home, double fx, double fz, double t) {
        RigidMap toCanon = FrameLink.toCanonical(pf.atlas, home, fx, fz);
        double cx = toCanon.x(fx, fz), cz = toCanon.z(fx, fz);
        Face f = pf.sphere.faceOrExtension(cx, cz);
        return frameBasis(pf, f, toCanon.inverse(), fx, fz, t);
    }

    /**
     * The body's frame axes (+X, +Y, +Z of the frame) as inertial vectors at time t, for a frame
     * point whose coordinates come from face {@code f} through {@code patchToFrame}.
     */
    public static D3[] frameBasis(PlanetFrame pf, Face f, RigidMap patchToFrame, double fx, double fz, double t) {
        // The frame's +X and +Z directions are taken from the map itself (where a small step along
        // frame +X / +Z lands on the sphere), then made orthonormal around the local up. Building
        // them from the patch's own (east, up, south) axes instead went wrong through a turned
        // map: the patch's z axis maps to the sphere mirrored, so a frame drawn turned 90 deg past
        // a band/cap edge came out turned the other way (about 150-170 deg off).
        RigidMap toPatch = patchToFrame.inverse();
        double px = toPatch.x(fx, fz), pz = toPatch.z(fx, fz);
        D3 up = pf.basis(f, px, pz, t)[1];
        double ex = toPatch.dx(1, 0), ez = toPatch.dz(1, 0);
        double sx = toPatch.dx(0, 1), sz = toPatch.dz(0, 1);
        final double h = 0.05;
        D3 tX = surface(pf, f, px + h * ex, pz + h * ez, t).sub(surface(pf, f, px - h * ex, pz - h * ez, t));
        D3 tZ = surface(pf, f, px + h * sx, pz + h * sz, t).sub(surface(pf, f, px - h * sx, pz - h * sz, t));
        // The grid is sheared (not square) away from face centres, and across an edge the lines
        // that cross it kink while the ones along it don't. Take the nearest square pair to the
        // two grid directions, split evenly between them (2D polar decomposition), so the frame's
        // turn at an edge is the same whichever way the grid lies and only half the kink.
        D3 a = tX.sub(up.scale(tX.dot(up))).normalize();
        D3 b = tZ.sub(up.scale(tZ.dot(up))).normalize();
        D3 sum = a.add(b).normalize(), dif = a.sub(b).normalize();
        double k = Math.sqrt(0.5);
        D3 fX = sum.add(dif).scale(k);
        D3 gZ = sum.sub(dif).scale(k);
        // same handedness as the patch basis (its third axis is the mirror of the grid's +z)
        D3 fZ = gZ.scale(-1.0);
        return new D3[]{fX, up, fZ};
    }

    private static D3 surface(PlanetFrame pf, Face f, double x, double z, double t) {
        return pf.toInertial(f, x, pf.datumY, z, 0, 0, 0, t).r();
    }

    /**
     * The flat world maps onto the sphere mirrored: the grid's +X, up and +Z land on the sphere as
     * a left-handed set. The frame bases here stay right-handed by using -Z, so a body with world
     * orientation O has the inertial attitude B M O M (M = mirror of Z; a proper rotation).
     * Holding that fixed while B turns at a rate w (from rotationRate) needs the world orientation
     * to turn at M w M, which for an angular velocity (a pseudovector) is (-wx, -wy, wz). Using w
     * itself held the mirror image fixed: right for east-west motion, but a ship moving
     * north-south pitched the wrong way (twice the horizon's turn).
     */
    public static D3 mirrorRate(D3 w) {
        return new D3(-w.x(), -w.y(), w.z());
    }

    /**
     * The world-frame angular velocity that keeps an orientation fixed in space while the frame
     * axes go from m0 to m1 in dt: the rotation R = M1^T M0 (in frame coordinates), per second.
     */
    static D3 rotationRate(D3[] m0, D3[] m1, double dt) {
        // R_ij = m1_i . m0_j  (frame coordinates)
        double[][] r = new double[3][3];
        for (int i = 0; i < 3; i++)
            for (int j = 0; j < 3; j++)
                r[i][j] = m1[i].dot(m0[j]);
        double tr = r[0][0] + r[1][1] + r[2][2];
        double cosA = Math.max(-1.0, Math.min(1.0, (tr - 1.0) / 2.0));
        double angle = Math.acos(cosA);
        D3 axis = new D3(r[2][1] - r[1][2], r[0][2] - r[2][0], r[1][0] - r[0][1]);
        double s = Math.sin(angle);
        if (angle < 1e-9) return axis.scale(0.5 / dt);
        if (Math.abs(s) < 1e-9) return D3.ZERO; // half-turn in one substep: never happens in practice
        return axis.scale(angle / (2.0 * s) / dt);
    }
}
