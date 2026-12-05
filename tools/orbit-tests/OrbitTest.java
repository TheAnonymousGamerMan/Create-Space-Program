import com.spacemod.orbit.*;
import com.spacemod.planet.*;
import com.spacemod.planet.CubeSphere.Face;

import java.util.*;

/**
 * Standalone checks of the orbital maths (no Minecraft): run with
 *   javac -d out -sourcepath ../../src/main/java OrbitTest.java (plus the planet/orbit sources)
 *   java -cp out OrbitTest
 */
public class OrbitTest {
    static int failures = 0, checks = 0;

    static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL: " + what);
        }
    }

    static final double G = 11.0, DATUM = 63.0;

    public static void main(String[] args) {
        for (int c : new int[]{4096, 16384}) {
            PlanetFrame pf = new PlanetFrame(c, G, DATUM, 2 * Math.PI / 1200.0);
            System.out.printf("%n=== circumference %d: R = %.1f m, mu = %.4g m^3/s^2, rotation %.3f m/s at the equator%n",
                    c, pf.radius, pf.mu, pf.omega * pf.radius);
            kepler(pf);
            frames(pf);
            physicsMode(pf);
            rails(pf);
            saveLoad(pf);
            surface(pf);
            launchToOrbit(pf);
            attitudeSave(pf);
        }
        System.out.printf("%n%d checks, %d failures%n", checks, failures);
        System.exit(failures == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------ Kepler

    static void kepler(PlanetFrame pf) {
        double mu = pf.mu, R = pf.radius;
        // circular, 400 m up
        double r0 = R + 400;
        D3 r = new D3(r0, 0, 0), v = new D3(0, 0, Math.sqrt(mu / r0));
        Orbit o = Orbit.of(mu, r, v);
        double T = o.period();
        Kepler.State back = Kepler.propagate(mu, r, v, T);
        double maxDr = 0;
        for (int i = 1; i <= 64; i++) maxDr = Math.max(maxDr, Math.abs(Kepler.propagate(mu, r, v, T * i / 64).r().length() - r0));
        System.out.printf("circular h=400: v=%.2f m/s, T=%.1f s, e=%.2g; after one period %.2g m off; radius varies %.2g m%n",
                v.length(), T, o.e, back.r().sub(r).length(), maxDr);
        check(back.r().sub(r).length() < 1e-5 && maxDr < 1e-6, "circular orbit closes");
        check(o.impact(R) == null, "circular orbit doesn't hit");

        // elliptical: periapsis 350 m up, apoapsis 1500 m up, start at periapsis
        double rp = R + 350, ra = R + 1500, a = (rp + ra) / 2;
        double vp = Math.sqrt(mu * (2 / rp - 1 / a));
        r = new D3(0, 0, rp);
        v = new D3(vp * Math.cos(0.3), vp * Math.sin(0.3), 0); // inclined plane
        o = Orbit.of(mu, r, v);
        System.out.printf("ellipse: Pe %.1f m, Ap %.1f m (wanted 350 / 1500), T=%.1f s, time to Ap %.1f s (T/2 = %.1f)%n",
                o.rp - R, o.ra - R, o.period(), o.timeToApoapsis(), o.period() / 2);
        check(Math.abs(o.rp - rp) < 1e-6 && Math.abs(o.ra - ra) < 1e-6, "ellipse apsides");
        check(Math.abs(o.timeToApoapsis() - o.period() / 2) < 1e-6, "time to apoapsis from periapsis = T/2");
        double e0 = o.energy;
        D3 h0 = r.cross(v);
        double worstE = 0, worstH = 0;
        Kepler.State s = new Kepler.State(r, v);
        for (int i = 0; i < 500; i++) {
            s = Kepler.propagate(mu, s.r(), s.v(), 3.7);
            Orbit oi = Orbit.of(mu, s.r(), s.v());
            worstE = Math.max(worstE, Math.abs(oi.energy - e0) / Math.abs(e0));
            worstH = Math.max(worstH, s.r().cross(s.v()).sub(h0).length() / h0.length());
        }
        System.out.printf("ellipse, 500 steps of 3.7 s: energy drift %.2g, angular momentum drift %.2g (relative)%n", worstE, worstH);
        check(worstE < 1e-9 && worstH < 1e-9, "ellipse conserves energy and angular momentum");
        // time to periapsis after moving a quarter period
        Kepler.State q = Kepler.propagate(mu, r, v, o.period() / 4);
        Orbit oq = Orbit.of(mu, q.r(), q.v());
        check(Math.abs(oq.timeToPeriapsis() - 3 * o.period() / 4) < 1e-6, "time to periapsis after T/4");

        // escape: 1.2 x escape speed at 400 m
        r0 = R + 400;
        double vesc = Math.sqrt(2 * mu / r0);
        r = new D3(r0, 0, 0);
        v = new D3(0, 0, 1.2 * vesc);
        o = Orbit.of(mu, r, v);
        boolean grows = true;
        double prev = r0;
        for (int i = 1; i <= 50; i++) {
            double rr = Kepler.propagate(mu, r, v, i * 20.0).r().length();
            grows &= rr > prev;
            prev = rr;
        }
        System.out.printf("escape (1.2 x %.1f m/s): e=%.3f, energy %.1f J/kg > 0, Ap infinite: %b, radius after 1000 s: %.0f m%n",
                vesc, o.e, o.energy, Double.isInfinite(o.ra), prev);
        check(o.e > 1 && o.energy > 0 && Double.isInfinite(o.ra) && grows && o.impact(R) == null, "escape trajectory");
        check(Double.isNaN(o.timeToApoapsis()), "no apoapsis when escaping");

        // impact: 300 m up, horizontal at half circular speed
        r0 = R + 300;
        r = new D3(0, r0, 0);
        v = new D3(0.5 * Math.sqrt(mu / r0), 0, 0);
        o = Orbit.of(mu, r, v);
        Orbit.Impact hit = o.impact(R);
        Kepler.State at = Kepler.propagate(mu, r, v, hit.time());
        System.out.printf("suborbital: impact after %.2f s, radius there %.6f m (R = %.6f), predicted point off by %.2g m%n",
                hit.time(), at.r().length(), R, at.r().sub(hit.position()).length());
        check(Math.abs(at.r().length() - R) < 1e-4 && at.r().sub(hit.position()).length() < 1e-3, "impact time and place");
        // straight down from rest
        o = Orbit.of(mu, new D3(R + 200, 0, 0), new D3(-1e-9, 0, 1e-9));
        hit = o.impact(R);
        // reference: integrate the radial fall r'' = -mu / r^2 with tiny RK4 steps
        double fall = 0, rf = R + 200, vf = 0, hstep = 1e-4;
        while (rf > R) {
            double k1r = vf, k1v = -mu / (rf * rf);
            double k2r = vf + hstep / 2 * k1v, k2v = -mu / Math.pow(rf + hstep / 2 * k1r, 2);
            double k3r = vf + hstep / 2 * k2v, k3v = -mu / Math.pow(rf + hstep / 2 * k2r, 2);
            double k4r = vf + hstep * k3v, k4v = -mu / Math.pow(rf + hstep * k3r, 2);
            rf += hstep / 6 * (k1r + 2 * k2r + 2 * k3r + k4r);
            vf += hstep / 6 * (k1v + 2 * k2v + 2 * k3v + k4v);
            fall += hstep;
        }
        check(hit != null && Math.abs(hit.time() - fall) < 1e-3, "falling straight down hits (" + (hit == null ? "none" : String.format("%.4f vs %.4f s", hit.time(), fall)) + ")");
        // hyperbola that hits
        r = new D3(R + 3000, 0, 0);
        v = new D3(-1.5 * Math.sqrt(2 * mu / (R + 3000)), 5, 0);
        o = Orbit.of(mu, r, v);
        hit = o.impact(R);
        check(o.e > 1 && hit != null && Math.abs(Kepler.propagate(mu, r, v, hit.time()).r().length() - R) < 1e-3, "inbound hyperbola hits");
        // sampled path stops at the impact
        List<D3> path = Orbit.of(mu, new D3(0, R + 300, 0), new D3(0.5 * Math.sqrt(mu / (R + 300)), 0, 0)).sample(200, R, 10 * R);
        check(Math.abs(path.get(path.size() - 1).length() - R) < 1e-6, "sampled path ends at the ground");
    }

    // ------------------------------------------------------------------ world <-> inertial

    static void frames(PlanetFrame pf) {
        Random rnd = new Random(1);
        Atlas a = pf.atlas;
        double worstP = 0, worstV = 0;
        int n = 0;
        for (Face f : Face.values()) {
            for (int i = 0; i < 4000; i++) {
                double s = a.size();
                // anywhere on the face, including right at edges and corners, plus 2 blocks past
                double x = a.x0(f) - 2 + rnd.nextDouble() * (s + 4);
                double z = a.z0(f) - 2 + rnd.nextDouble() * (s + 4);
                double y = 63 + rnd.nextDouble() * 3000;
                double vx = rnd.nextGaussian() * 80, vy = rnd.nextGaussian() * 40, vz = rnd.nextGaussian() * 80;
                double t = rnd.nextDouble() * 1e5;
                Kepler.State st = pf.toInertial(f, x, y, z, vx, vy, vz, t);
                PlanetFrame.Local l = pf.fromInertial(st.r(), st.v(), t, f);
                double dx = a.toHomeX(f, l.x()) - a.toHomeX(f, x);
                worstP = Math.max(worstP, Math.max(Math.abs(dx), Math.max(Math.abs(l.z() - z), Math.abs(l.y() - y))));
                worstV = Math.max(worstV, Math.max(Math.abs(l.vx() - vx), Math.max(Math.abs(l.vy() - vy), Math.abs(l.vz() - vz))));
                n++;
            }
        }
        System.out.printf("world -> inertial -> world, %d random states on all faces (edges, corners, 2 blocks past): position %.2g m, velocity %.2g m/s%n",
                n, worstP, worstV);
        check(worstP < 1e-6 && worstV < 1e-5, "frame round trip");

        // speed is preserved: a 1 m/s step along the grid at the face centre is 1 m/s at sea level
        Kepler.State st = pf.toInertial(Face.E0, 0, 63, 0, 1, 0, 0, 0);
        double ground = pf.surfaceVelocity(st.r(), st.v(), 0).length();
        check(Math.abs(ground - 1) < 1e-6, "1 block/s at sea level on the face centre = 1 m/s (" + ground + ")");
        // the skew near a corner: grid axes there are not perpendicular
        double cx = a.x0(Face.E0) + 1, cz = a.z0(Face.E0) + 1;
        D3[] j = pf.jacobian(Face.E0, cx, cz);
        double ang = Math.toDegrees(Math.acos(j[0].normalize().dot(j[1].normalize())));
        System.out.printf("grid axes 1 block from a cube corner meet at %.1f degrees on the sphere (90 on the flat world)%n", ang);
    }

    // ------------------------------------------------------------------ physics mode (engine emulation)

    /** A body in the world as the physics engine and SableAdapter.crossEdges move it. */
    static final class Body {
        double x, y, z, vx, vy, vz;
        Face home, patch;
        D3[] att = {new D3(1, 0, 0), new D3(0, 1, 0), new D3(0, 0, 1)}; // body axes in frame coordinates
        D3 lastOmega = D3.ZERO;
        D3 bias = D3.ZERO;
        int crossings;
    }

    static Body place(PlanetFrame pf, Kepler.State s, double t) {
        PlanetFrame.Local l = pf.fromInertial(s.r(), s.v(), t, null);
        Body b = new Body();
        b.x = l.x(); b.y = l.y(); b.z = l.z(); b.vx = l.vx(); b.vy = l.vy(); b.vz = l.vz();
        b.home = l.face();
        b.patch = l.face();
        return b;
    }

    static final int SUBSTEPS = 4;
    static final double SABLE_G = 11.0, DAMP = 0.09;

    /** One game tick: substeps (correction + engine), then the edge crossing rule. */
    static void tick(PlanetFrame pf, Body b, double t0, boolean rails, Kepler.State railsRef, double railsEpoch) {
        double dt = 1.0 / 20.0 / SUBSTEPS;
        for (int k = 0; k < SUBSTEPS; k++) {
            double t = t0 + k * dt;
            FlightStep.In in = new FlightStep.In(b.x, b.y, b.z, b.vx, b.vy, b.vz, b.bias, b.home, b.patch, t, dt);
            FlightStep.Out out;
            if (rails) {
                Kepler.State end = Kepler.propagate(pf.mu, railsRef.r(), railsRef.v(), t + dt - railsEpoch);
                out = FlightStep.rails(pf, in, end, SABLE_G, DAMP);
            } else {
                out = FlightStep.step(pf, in, SABLE_G, DAMP);
            }
            // engine
            double k1 = 1 + DAMP * dt;
            b.vx = (b.vx + out.dv().x()) / k1;
            b.vy = (b.vy + out.dv().y() - SABLE_G * dt) / k1;
            b.vz = (b.vz + out.dv().z()) / k1;
            b.x += b.vx * dt; b.y += b.vy * dt; b.z += b.vz * dt;
            b.patch = out.patch();
            b.bias = out.bias();
            // orientation: integrate the frame-turning rate (the body has no spin of its own)
            D3 w = out.omega();
            for (int i = 0; i < 3; i++) b.att[i] = rotate(b.att[i], w, dt);
            b.lastOmega = w;
        }
        cross(pf.atlas, b);
    }

    static D3 rotate(D3 v, D3 w, double dt) {
        double ang = w.length() * dt;
        if (ang < 1e-15) return v;
        D3 k = w.normalize();
        return v.scale(Math.cos(ang)).add(k.cross(v).scale(Math.sin(ang))).add(k.scale(k.dot(v) * (1 - Math.cos(ang))));
    }

    /** SableAdapter.crossEdges, for one body. */
    static void cross(Atlas a, Body b) {
        double half = a.circumference() / 2.0;
        if (b.x >= -half && b.x < half) {
            Face here = a.sphere().faceAt(b.x, b.z);
            if (here != null) {
                b.home = here;
                return;
            }
        }
        Frames.Real r = Frames.resolveFrom(a, b.home, b.x, b.z);
        if (r.face() == b.home) {
            double past = Math.max(b.x - half, -half - b.x);
            if (past >= Frames.CROSS_MARGIN && !r.map().isIdentity()) teleport(b, r.map(), b.home);
            return;
        }
        if (r.depth() < Frames.CROSS_MARGIN) return;
        if (r.map().isIdentity()) {
            b.home = r.face();
            return;
        }
        teleport(b, r.map(), r.face());
    }

    static void teleport(Body b, RigidMap m, Face home) {
        double nx = m.x(b.x, b.z), nz = m.z(b.x, b.z);
        double nvx = m.dx(b.vx, b.vz), nvz = m.dz(b.vx, b.vz);
        b.x = nx; b.z = nz; b.vx = nvx; b.vz = nvz;
        for (int i = 0; i < 3; i++) b.att[i] = new D3(m.dx(b.att[i].x(), b.att[i].z()), b.att[i].y(), m.dz(b.att[i].x(), b.att[i].z()));
        b.bias = new D3(m.dx(b.bias.x(), b.bias.z()), b.bias.y(), m.dz(b.bias.x(), b.bias.z()));
        b.home = home;
        b.crossings++;
    }

    static Kepler.State inertial(PlanetFrame pf, Body b, double t) {
        return FlightStep.now(pf, new FlightStep.In(b.x, b.y, b.z, b.vx, b.vy, b.vz, b.bias, b.home, b.patch, t, 0)).state();
    }

    /**
     * Body axes in inertial space, measured directly: where small steps along the world +X, up and
     * +Z land on the sphere (through the same frame -> face map positions use), with no handedness
     * convention of FlightStep's involved. The grid is sheared away from face centres, so the two
     * ground directions are first made square, split evenly between them (2D polar decomposition:
     * the nearest rotation). Body axes (world vectors) are then carried through that map.
     */
    static D3[] inertialAttitude(PlanetFrame pf, Body b, double t) {
        D3 tX = trueDirection(pf, b, new D3(1, 0, 0), t), tZ = trueDirection(pf, b, new D3(0, 0, 1), t);
        D3 up = trueDirection(pf, b, new D3(0, 1, 0), t).normalize();
        D3 a = tX.sub(up.scale(tX.dot(up))).normalize(), c = tZ.sub(up.scale(tZ.dot(up))).normalize();
        D3 sum = a.add(c).normalize(), dif = a.sub(c).normalize();
        double k = Math.sqrt(0.5);
        D3 pX = sum.add(dif).scale(k), pZ = sum.sub(dif).scale(k);
        D3[] out = new D3[3];
        for (int i = 0; i < 3; i++) out[i] = pX.scale(b.att[i].x()).add(up.scale(b.att[i].y())).add(pZ.scale(b.att[i].z()));
        return out;
    }

    static D3 trueDirection(PlanetFrame pf, Body b, D3 v, double t) {
        double h = 0.05;
        return framePoint(pf, b, b.x + h * v.x(), b.y + h * v.y(), b.z + h * v.z(), t)
                .sub(framePoint(pf, b, b.x - h * v.x(), b.y - h * v.y(), b.z - h * v.z(), t));
    }

    static D3 framePoint(PlanetFrame pf, Body b, double x, double y, double z, double t) {
        RigidMap toCanon = FrameLink.toCanonical(pf.atlas, b.home, b.x, b.z);
        double cx = toCanon.x(b.x, b.z), cz = toCanon.z(b.x, b.z);
        Face f = pf.sphere.faceOrExtension(cx, cz);
        RigidMap toPatch = FrameLink.faceToFrame(pf.atlas, toCanon, b.x, b.z, f).inverse();
        return pf.toInertial(f, toPatch.x(x, z), y, toPatch.z(x, z), 0, 0, 0, t).r();
    }

    static void physicsMode(PlanetFrame pf) {
        double R = pf.radius, mu = pf.mu;
        record Case(String name, double alt, double incl, double speedFactor, double lon) {}
        for (Case cs : List.of(
                new Case("equatorial circular", 400, 0, 1.0, 10),
                new Case("polar circular (caps, corners)", 400, 90, 1.0, 44),
                new Case("inclined 50 deg ellipse", 350, 50, 1.12, 30),
                new Case("through a corner (35.26 deg incl.)", 500, 35.26, 1.0, 45))) {
            double r0 = R + cs.alt;
            double lat = 0, lon = Math.toRadians(cs.lon);
            D3 rr = new D3(Math.cos(lat) * Math.cos(lon), Math.sin(lat), Math.cos(lat) * Math.sin(lon)).scale(r0);
            D3 east = new D3(-Math.sin(lon), 0, Math.cos(lon));
            D3 north = new D3(0, 1, 0);
            double inc = Math.toRadians(cs.incl);
            D3 dir = east.scale(Math.cos(inc)).add(north.scale(Math.sin(inc)));
            D3 v = dir.scale(cs.speedFactor * Math.sqrt(mu / r0));
            Orbit o = Orbit.of(mu, rr, v);
            double T = o.period();
            double t0 = 1000.0;
            Body b = place(pf, new Kepler.State(rr, v), t0);
            D3[] att0 = inertialAttitude(pf, b, t0);
            int ticks = (int) Math.round(3 * T * 20);
            double worst = 0, worstAtt = 0, worstAltErr = 0;
            for (int i = 0; i < ticks; i++) {
                double t = t0 + i / 20.0;
                tick(pf, b, t, false, null, 0);
                double t1 = t + 1 / 20.0;
                Kepler.State exact = Kepler.propagate(mu, rr, v, t1 - t0);
                Kepler.State got = inertial(pf, b, t1);
                worst = Math.max(worst, got.r().sub(exact.r()).length());
                worstAltErr = Math.max(worstAltErr, Math.abs(got.r().length() - exact.r().length()));
                D3[] att = inertialAttitude(pf, b, t1);
                for (int k = 0; k < 3; k++) worstAtt = Math.max(worstAtt, Math.toDegrees(Math.acos(Math.min(1, att[k].dot(att0[k])))));
            }
            Orbit end = Orbit.of(mu, inertial(pf, b, t0 + ticks / 20.0));
            System.out.printf("physics mode, %-36s 3 orbits (%.0f s, %d edge teleports): position off by up to %.2f m (altitude %.2f m), Pe/Ap %.1f/%.1f -> %.1f/%.1f m, attitude drift %.2f deg%n",
                    cs.name + ":", 3 * T, b.crossings, worst, worstAltErr, o.rp - R, o.ra - R, end.rp - R, end.ra - R, worstAtt);
            check(worst < 0.5, "physics mode follows the orbit (" + cs.name + ")");
            check(worstAtt < 1.0, "attitude stays fixed in space (" + cs.name + ")");
        }
    }

    static void rails(PlanetFrame pf) {
        double R = pf.radius, mu = pf.mu;
        double r0 = R + 450;
        double lon = Math.toRadians(20);
        D3 rr = new D3(Math.cos(lon), 0, Math.sin(lon)).scale(r0);
        D3 v = new D3(0, Math.sin(Math.toRadians(60)), Math.cos(Math.toRadians(60))).scale(Math.sqrt(mu / r0) * 1.05);
        Orbit o = Orbit.of(mu, rr, v);
        double t0 = 500;
        Body b = place(pf, new Kepler.State(rr, v), t0);
        int ticks = (int) Math.round(2 * o.period() * 20);
        double worst = 0, worstJump = 0, worstTurn = 0, worstAtt = 0;
        double px = b.x, pz = b.z;
        D3[] att0 = inertialAttitude(pf, b, t0), attPrev = att0;
        for (int i = 0; i < ticks; i++) {
            double t = t0 + i / 20.0;
            int before = b.crossings;
            tick(pf, b, t, true, new Kepler.State(rr, v), t0);
            Kepler.State exact = Kepler.propagate(mu, rr, v, t + 1 / 20.0 - t0);
            worst = Math.max(worst, inertial(pf, b, t + 1 / 20.0).r().sub(exact.r()).length());
            if (b.crossings == before) worstJump = Math.max(worstJump, Math.hypot(b.x - px, b.z - pz));
            px = b.x;
            pz = b.z;
            D3[] att = inertialAttitude(pf, b, t + 1 / 20.0);
            for (int k = 0; k < 3; k++) {
                worstAtt = Math.max(worstAtt, Math.toDegrees(Math.acos(Math.min(1, att[k].dot(att0[k])))));
                worstTurn = Math.max(worstTurn, Math.toDegrees(Math.acos(Math.min(1, att[k].dot(attPrev[k])))));
            }
            attPrev = att;
        }
        System.out.printf("rails attitude: drift from start up to %.3f deg, largest change in one tick %.3f deg%n", worstAtt, worstTurn);
        check(worstAtt < 1.0 && worstTurn < 0.5, "rails keep the attitude fixed in space (edges included)");
        System.out.printf("rails, 2 orbits of a 60 deg ellipse (%d edge teleports): position off by up to %.3g m; largest move in one tick %.2f m (speed %.1f m/s)%n",
                b.crossings, worst, worstJump, v.length());
        check(worst < 0.05, "rails follow the exact orbit");
    }

    // ------------------------------------------------------------------ save / load, surface

    static void saveLoad(PlanetFrame pf) {
        double mu = pf.mu, R = pf.radius;
        D3 r = new D3(0, 0, R + 600), v = new D3(Math.sqrt(mu / (R + 600)) * 0.97, 10, 0);
        double epoch = 12345.6;
        // saved: the state at the epoch as doubles (what the ship's data tag holds)
        double[] saved = {r.x(), r.y(), r.z(), v.x(), v.y(), v.z(), epoch};
        // reloaded 3 game hours later (server time keeps counting the ticks it ran)
        double now = epoch + 3 * 3600;
        Kepler.State a = Kepler.propagate(mu, new D3(saved[0], saved[1], saved[2]), new D3(saved[3], saved[4], saved[5]), now - saved[6]);
        // reference: propagated in many small steps without saving
        Kepler.State b = new Kepler.State(r, v);
        double t = epoch;
        while (t < now - 1e-9) {
            double dt = Math.min(7.3, now - t);
            b = Kepler.propagate(mu, b.r(), b.v(), dt);
            t += dt;
        }
        System.out.printf("save/load: reloaded 3 h later, analytic jump vs %d small steps: %.2g m apart%n", (int) ((now - epoch) / 7.3), a.r().sub(b.r()).length());
        check(a.r().sub(b.r()).length() < 1e-3, "save/load continuity");
    }

    static void surface(PlanetFrame pf) {
        // at rest on the ground: inertial velocity is the ground's (planet rotation)
        double t = 777;
        Kepler.State s = pf.toInertial(Face.E1, pf.atlas.x0(Face.E1) + 100, 70, 37, 0, 0, 0, t);
        D3 ground = pf.surfaceVelocity(s.r(), s.v(), t);
        double expected = pf.omega * Math.hypot(s.r().x(), s.r().z());
        System.out.printf("resting on the ground: orbital speed %.3f m/s (rotation %.3f), speed relative to the ground %.2g m/s%n",
                s.v().length(), expected, ground.length());
        check(Math.abs(s.v().length() - expected) < 1e-9 && ground.length() < 1e-9, "resting ship has only the ground's speed");
        // a launch: physics-mode body going straight up from the surface keeps the ground's eastward speed
        Body b = place(pf, s, t);
        b.vy = 60;
        Kepler.State s0 = inertial(pf, b, t);
        for (int i = 0; i < 100; i++) tick(pf, b, t + i / 20.0, false, null, 0);
        Kepler.State s1 = inertial(pf, b, t + 5);
        Kepler.State exact = Kepler.propagate(pf.mu, s0.r(), s0.v(), 5);
        System.out.printf("vertical launch at 60 m/s, 5 s of physics mode vs exact: %.3f m apart; drift east relative to the ground %.3f m/s%n",
                s1.r().sub(exact.r()).length(), b.vx);
        check(s1.r().sub(exact.r()).length() < 0.01, "launch matches the exact ballistic path");
    }

    // ------------------------------------------------------------------ surface to orbit

    /**
     * A powered ascent in physics mode (thrust added like the engines do, on top of the
     * correction; Sable's drag kept inside the atmosphere), a gravity turn, engine cut-off, a
     * coast to above the atmosphere, then rails. Checks the switch is seamless and the orbit holds.
     */
    static void launchToOrbit(PlanetFrame pf) {
        double R = pf.radius, mu = pf.mu;
        double t = 2000;
        // on the ground at 30N, at rest relative to the ground
        D3 dir = new D3(Math.cos(Math.toRadians(30)) * Math.cos(0.4), Math.sin(Math.toRadians(30)), Math.cos(Math.toRadians(30)) * Math.sin(0.4));
        PlanetFrame.Local l0 = pf.fromInertial(dir.scale(R + 10).turnY(pf.angle(t)), D3.ZERO, t, null);
        Kepler.State ground = pf.toInertial(l0.face(), l0.x(), l0.y(), l0.z(), 0, 0, 0, t);
        Body b = place(pf, ground, t);
        double atmTop = 320, dt = 1.0 / 20.0 / SUBSTEPS;
        double targetAlt = 420;
        int tick = 0;
        boolean engines = true;
        double maxAlt = 0;
        // ascent: thrust 2.2 g straight up until 120 m, then tip towards the ground's east, cut when Ap reaches the target
        while (engines && tick < 20 * 120) {
            for (int k = 0; k < SUBSTEPS; k++) {
                double tt = t + tick / 20.0 + k * dt;
                FlightStep.In in = new FlightStep.In(b.x, b.y, b.z, b.vx, b.vy, b.vz, b.bias, b.home, b.patch, tt, dt);
                double damp = b.y > atmTop ? DAMP : 0;
                FlightStep.Out out = FlightStep.step(pf, in, SABLE_G, damp);
                double alt = b.y - 63;
                double pitch = Math.toRadians(Math.min(85, Math.max(0, (alt - 60) / 3.0))); // gravity turn
                // "east" along the frame: the patch's +X at this point (good enough for a test ascent)
                double a = 2.2 * SABLE_G;
                double ax = a * Math.sin(pitch), ay = a * Math.cos(pitch);
                double k1 = 1 + DAMP * dt;
                double kd = b.y > atmTop ? 1 : k1; // inside the atmosphere Sable's drag acts (not compensated)
                b.vx = (b.vx + out.dv().x() + ax * dt) / kd;
                b.vy = (b.vy + out.dv().y() + ay * dt - SABLE_G * dt) / kd;
                b.vz = (b.vz + out.dv().z()) / kd;
                if (b.y > atmTop) { b.vx = b.vx * kd / k1; b.vy = b.vy * kd / k1; b.vz = b.vz * kd / k1; }
                b.x += b.vx * dt; b.y += b.vy * dt; b.z += b.vz * dt;
                b.patch = out.patch();
                b.bias = out.bias();
            }
            cross(pf.atlas, b);
            tick++;
            Orbit o = Orbit.of(mu, inertial(pf, b, t + tick / 20.0));
            if (o.closed() && o.ra - R >= targetAlt) engines = false;
        }
        Orbit coast = Orbit.of(mu, inertial(pf, b, t + tick / 20.0));
        // circularise at apoapsis: coast there, then one prograde burn (as an instant velocity change)
        double tAp = coast.timeToApoapsis();
        int coastTicks = (int) Math.round(tAp * 20);
        for (int i = 0; i < coastTicks; i++) { tick(pf, b, t + tick / 20.0, false, null, 0); tick++; }
        Kepler.State atAp = inertial(pf, b, t + tick / 20.0);
        double vCirc = Math.sqrt(mu / atAp.r().length());
        D3 prograde = atAp.v().sub(atAp.r().normalize().scale(atAp.v().dot(atAp.r().normalize()))).normalize();
        D3 newV = prograde.scale(vCirc);
        // apply as a frame velocity change (what thrust does): convert the wanted inertial velocity back to the frame
        FlightStep.Now now = FlightStep.now(pf, new FlightStep.In(b.x, b.y, b.z, b.vx, b.vy, b.vz, b.bias, b.home, b.patch, t + tick / 20.0, 0));
        PlanetFrame.Local lw = pf.fromInertial(atAp.r(), newV, t + tick / 20.0, now.patch());
        RigidMap toFrame = now.patchToFrame();
        b.vx = toFrame.dx(lw.vx(), lw.vz()) + b.bias.x();
        b.vz = toFrame.dz(lw.vx(), lw.vz()) + b.bias.z();
        b.vy = lw.vy() + b.bias.y();
        Kepler.State start = inertial(pf, b, t + tick / 20.0);
        Orbit circ = Orbit.of(mu, start);
        // coast one second in physics, then switch to rails with the state the server would record
        double lastStep = 0;
        for (int i = 0; i < 20; i++) {
            double qx = b.x, qy = b.y, qz = b.z;
            int before = b.crossings;
            tick(pf, b, t + tick / 20.0, false, null, 0);
            tick++;
            if (b.crossings == before) lastStep = Math.sqrt((b.x - qx) * (b.x - qx) + (b.y - qy) * (b.y - qy) + (b.z - qz) * (b.z - qz));
        }
        double tRails = t + tick / 20.0;
        Kepler.State railsRef = inertial(pf, b, tRails);
        double jump = 0, worst = 0;
        double px = b.x, py = b.y, pz = b.z;
        int orbitTicks = (int) Math.round(circ.period() * 20);
        for (int i = 0; i < orbitTicks; i++) {
            double tt = tRails + i / 20.0;
            int before = b.crossings;
            tick(pf, b, tt, true, railsRef, tRails);
            if (i == 0) jump = Math.sqrt((b.x - px) * (b.x - px) + (b.y - py) * (b.y - py) + (b.z - pz) * (b.z - pz));
            Kepler.State ex = Kepler.propagate(mu, start.r(), start.v(), tt + 1 / 20.0 - (tRails - 1.0));
            worst = Math.max(worst, inertial(pf, b, tt + 1 / 20.0).r().sub(ex.r()).length());
        }
        Orbit end = Orbit.of(mu, inertial(pf, b, tRails + orbitTicks / 20.0));
        System.out.printf("launch: engines cut at %.0f s (Ap %.0f m), circularised at %.0f m: Pe/Ap %.1f/%.1f m; " +
                        "physics -> rails: last physics tick moved %.3f blocks, first rails tick %.3f blocks; after one orbit on rails Pe/Ap %.1f/%.1f m, off the continuous path by %.3f m%n",
                tick / 20.0, coast.ra - R, atAp.r().length() - R, circ.rp - R, circ.ra - R, lastStep, jump, end.rp - R, end.ra - R, worst);
        check(circ.rp - R > 300, "launch reaches a stable orbit");
        check(Math.abs(jump - lastStep) < 0.01, "no jump when switching from physics to rails");
        check(worst < 0.05, "rails continue the physics-mode path");
    }

    /** The attitude saved with an orbit (inertial) and restored somewhere else on the planet. */
    static void attitudeSave(PlanetFrame pf) {
        Random rnd = new Random(5);
        double worst = 0;
        for (int i = 0; i < 2000; i++) {
            D3 att = new D3(rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian()).normalize(); // a body axis, inertial
            D3 dir = new D3(rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian()).normalize();
            double t = rnd.nextDouble() * 1e4;
            Face f = pf.faceOf(dir);
            CubeSphere.V3 dv = new CubeSphere.V3(dir.x(), dir.y(), dir.z());
            double x = pf.sphere.x(f, dv), z = pf.sphere.z(f, dv);
            D3[] m = FlightStep.frameBasis(pf, f, RigidMap.IDENTITY, x, z, t);
            // world (frame) components = M^T att; back = M world
            D3 w = new D3(m[0].dot(att), m[1].dot(att), m[2].dot(att));
            D3 back = m[0].scale(w.x()).add(m[1].scale(w.y())).add(m[2].scale(w.z()));
            worst = Math.max(worst, back.sub(att).length());
        }
        System.out.printf("attitude save/restore through the local axes, 2000 random places and times: %.2g off%n", worst);
        check(worst < 1e-9, "attitude round trip");
    }
}
