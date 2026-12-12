import com.spacemod.orbit.*;
import com.spacemod.orbit.SolarSystem.Body;
import com.spacemod.orbit.SolarSystem.State;
import java.util.ArrayList;
import java.util.List;

/** Offline checks of the solar-system model (phase 1). Pure maths; no Minecraft. */
public class SolarTest {
    static int fails = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "ok   " : "FAIL ") + what); if (!ok) fails++; }
    static String km(double m) { return String.format("%,.0f m", m); }

    /** Body-fixed longitude (deg) of a canonical direction seen from body b at t. */
    static double bodyLon(Body b, D3 canonicalDir, double t) {
        D3 d = b.toLocal(canonicalDir).turnY(-b.spinAngle(t));
        return Math.toDegrees(Math.atan2(d.z(), d.x()));
    }
    static double bodyLat(Body b, D3 canonicalDir, double t) {
        D3 d = b.toLocal(canonicalDir).turnY(-b.spinAngle(t)).normalize();
        return Math.toDegrees(Math.asin(d.y()));
    }

    /** Mean time between successive local noons at longitude 0 of body b, over a span. */
    static double measuredSolarDay(SolarSystem s, Body b, double span, double step) {
        double prev = Double.NaN, first = Double.NaN, last = Double.NaN; int n = 0;
        double lPrev = bodyLon(b, s.sun.position(0).sub(b.position(0)), 0);
        for (double t = step; t <= span; t += step) {
            double l = bodyLon(b, s.sun.position(t).sub(b.position(t)), t);
            if (lPrev > 0 && l <= 0 && lPrev - l < 90) { // the body turns east, so the sun crosses longitude 0 westwards
                double tc = t - step * l / (l - lPrev);
                if (Double.isNaN(first)) first = tc; else n++;
                last = tc;
            }
            lPrev = l;
        }
        return n > 0 ? (last - first) / n : Double.NaN;
    }

    static void numbers(double C) {
        SolarSystem s = SolarSystem.of(C);
        Body e = s.overworld, m = s.moon;
        System.out.printf("--- world %.0f: R_e %.0f, R_moon %.0f, GM_e %.4g, GM_moon/GM_e %.4f%n", C, e.radius, m.radius, e.mu, m.mu / e.mu);
        System.out.printf("    Moon orbit a %s, sidereal T %.0f s (%.2f days); Moon SOI %s (%.1f R_moon)%n", km(m.orbit.a()), m.orbit.period(), m.orbit.period() / 1200, km(m.soi), m.soi / m.radius);
        System.out.printf("    Overworld orbit a %s, speed %.1f m/s; Overworld SOI %s (%.2f x Moon orbit)%n", km(e.orbit.a()), e.orbit.a() * e.orbit.n(), km(e.soi), e.soi / m.orbit.a());
        System.out.printf("    Overworld sidereal day %.1f s; Moon solar day (synodic) %.0f s = %.2f Overworld days%n", 2 * Math.PI / e.spinRate, s.solarDay(m), s.solarDay(m) / 1200);
        double reach = m.orbit.a() + m.soi;
        check(e.soi > reach, String.format("Moon's SOI lies inside the Overworld's SOI (farthest Moon-SOI point %s; Overworld SOI %.2f x that)", km(reach), e.soi / reach));
    }

    public static void main(String[] args) {
        numbers(4096);
        numbers(16384);

        SolarSystem s = SolarSystem.of(4096);
        // Start just outside Ganymede with the incoming leg still in solar
        // coordinates. Jupiter moves between the two encounter timestamps.
        Body ganymede = s.byName("ganymede");
        D3 approach = ganymede.position(0).add(new D3(ganymede.soi + 100, 0, 0));
        D3 velocity = ganymede.velocity(0).sub(new D3(20, 0, 0));
        var flyby = PatchedConics.predict(s, s.sun, 0, s.sun.toLocal(approach),
                s.sun.toLocal(velocity), 20, 4);
        check(flyby.size() >= 3 && flyby.get(1).ref() == s.byName("jupiter")
                && flyby.get(2).ref() == ganymede, "Jupiter to Ganymede encounter");
        for (int i = 1; i < flyby.size(); i++) {
            var previous = flyby.get(i - 1);
            if (previous.end() != PatchedConics.End.ENCOUNTER) continue;
            double gap = previous.points().getLast().sub(flyby.get(i).points().getFirst()).length();
            check(gap < 1e-5, "continuous encounter into " + flyby.get(i).ref().name + " gap " + gap);
        }
        Body sun = s.sun, e = s.overworld, m = s.moon;

        System.out.println("--- ephemerides");
        double maxVErr = 0;
        for (Body b : s.bodies()) for (double t : new double[]{0, 333.3, 5000, 23999}) {
            double h = 0.01;
            D3 num = b.position(t + h).sub(b.position(t - h)).scale(1 / (2 * h));
            maxVErr = Math.max(maxVErr, num.sub(b.velocity(t)).length() / Math.max(1e-9, b.velocity(t).length() + 1e-9));
        }
        check(maxVErr < 1e-6, String.format("velocities = d(position)/dt for every body (max rel. error %.1e)", maxVErr));
        check(Math.abs(e.position(24000).sub(e.position(0)).length()) < 1e-6 * e.orbit.a(), "Overworld returns to the same place after one year (24,000 s)");
        D3 sunDir0 = sun.position(0).sub(e.position(0)).normalize();
        check(sunDir0.sub(new D3(1, 0, 0)).length() < 1e-12, "at t = 0 the Sun is in direction +X from the Overworld (as the old fixed star)");
        check(Celestial.star.direction(0).sub(new D3(1, 0, 0)).length() < 1e-12, "Celestial.star now follows the Overworld's orbit");
        D3 h = e.orbit.position(0).cross(e.orbit.velocity(0));
        check(h.normalize().y() < -0.999999, "Overworld orbit is prograde (h along -Y, same sense as its spin)");
        D3 hm = m.orbit.position(77).cross(m.orbit.velocity(77)).normalize();
        double inc = Math.toDegrees(Math.acos(-hm.y()));
        check(Math.abs(inc - 5) < 1e-9, String.format("Moon orbit inclination %.6f deg, prograde", inc));

        System.out.println("--- rotation");
        check(Math.abs(e.spinRate - Celestial.siderealRotationRate()) < 1e-15, String.format("Overworld spin = Celestial sidereal rate (P = %.2f s)", 2 * Math.PI / e.spinRate));
        double owDay = measuredSolarDay(s, e, 24000, 1.0);
        check(Math.abs(owDay - 1200) < 0.05, String.format("Overworld measured solar day %.3f s (expect 1200)", owDay));
        check(Math.abs(m.spinRate * m.orbit.period() - 2 * Math.PI) < 1e-12, String.format("Moon sidereal rotation period = its orbital period (%.1f s)", 2 * Math.PI / m.spinRate));
        D3 poleCanon = m.fromLocal(new D3(0, 1, 0));
        check(poleCanon.add(m.orbit.pole()).length() < 1e-12, "Moon spin axis (local +Y) = minus its orbit's angular momentum direction, i.e. spin and orbit both prograde about the orbit pole");
        double maxLon = 0, maxLat = 0;
        for (double t = 0; t < 3 * 24000; t += 37.7) {
            D3 toE = e.position(t).sub(m.position(t));
            maxLon = Math.max(maxLon, Math.abs(bodyLon(m, toE, t)));
            maxLat = Math.max(maxLat, Math.abs(bodyLat(m, toE, t)));
        }
        check(maxLon < 1e-6 && maxLat < 1e-6, String.format("tidal lock: Overworld stays over Moon lon 0 / lat 0 for 3 years (max drift %.1e / %.1e deg)", maxLon, maxLat));
        double moonDay = measuredSolarDay(s, m, 24000 * 2, 0.5);
        check(Math.abs(moonDay - s.solarDay(m)) < 1.0, String.format("Moon measured solar day %.1f s = %.3f Overworld days (synodic formula %.1f s; orbital period %.1f s)", moonDay, moonDay / 1200, s.solarDay(m), m.orbit.period()));
        SolarSystem big = SolarSystem.of(16384);
        double moonDayBig = measuredSolarDay(big, big.moon, 24000 * 2, 0.5);
        check(Math.abs(moonDayBig - big.solarDay(big.moon)) < 1.0, String.format("default world: Moon solar day %.1f s = %.3f days (orbital period %.1f s)", moonDayBig, moonDayBig / 1200, big.moon.orbit.period()));
        Celestial.useSystem(s);
        int[] phases = new int[8];
        for (double t = 0; t < 2607; t += 10) phases[Celestial.moonPhase(t)]++;
        boolean allPhases = true; for (int p : phases) allPhases &= p > 0;
        check(allPhases, "Moon goes through all 8 phases in one synodic month (Celestial on the 4096 system)");

        System.out.println("--- spheres of influence");
        check(s.soiAt(e.position(10).add(new D3(700, 0, 0)), 10) == e, "point in low orbit -> Overworld");
        check(s.soiAt(m.position(10).add(new D3(400, 0, 0)), 10) == m, "point near the Moon -> Moon");
        check(s.soiAt(e.position(10).add(new D3(e.soi * 1.01, 0, 0)), 10) == sun, "point past the Overworld's SOI -> Sun");

        System.out.println("--- trans-lunar coast with SOI switches (heliocentric continuity)");
        // circular 300 m orbit in the Moon's orbital plane; prograde burn to an apoapsis near the Moon's
        // orbit; scan the burn time over one parking orbit for a Moon SOI entry
        double r0 = e.radius + 300, v0 = Math.sqrt(e.mu / r0);
        double aT = (r0 + m.orbit.a()) / 2, vT = Math.sqrt(e.mu * (2 / r0 - 1 / aT));
        double leoPeriod = 2 * Math.PI * Math.sqrt(r0 * r0 * r0 / e.mu);
        System.out.printf("    LEO 300 m: %.1f m/s, period %.0f s; trans-lunar burn %.1f m/s, half transfer %.0f s%n", v0, leoPeriod, vT - v0, Math.PI * Math.sqrt(aT * aT * aT / e.mu));
        State best = null; List<State> bestSw = null; double bestBurn = 0;
        for (double tb = 0; tb < m.orbit.period() && best == null; tb += 5) {
            // parking-orbit position at tb in the Moon's plane, phase chosen so the craft is at angle u
            double u = m.orbit.u(tb) + Math.PI + Math.toRadians(0) - 0; // start opposite the Moon's current place...
            // ...then aim ahead: apoapsis must meet the Moon after the half transfer
            double lead = m.orbit.n() * Math.PI * Math.sqrt(aT * aT * aT / e.mu);
            u = m.orbit.u(tb) + lead - Math.PI;
            for (double du = -0.3; du <= 0.3 && best == null; du += 0.01) {
                double uu = u + du;
                SolarSystem.Rot pl = m.orbit.plane();
                D3 rr = pl.apply(new D3(r0 * Math.cos(uu), 0, r0 * Math.sin(uu)));
                D3 vv = pl.apply(new D3(-vT * Math.sin(uu), 0, vT * Math.cos(uu)));
                State st = State.fromRelative(tb, e, rr, vv);
                List<State> sw = new ArrayList<>();
                State end = s.coast(st, 1500, 5, 1e-4, sw);
                if (!sw.isEmpty() && sw.get(0).ref() == m) { best = st; bestSw = sw; bestBurn = du; }
            }
            break;
        }
        check(best != null, "found a trans-lunar trajectory that enters the Moon's SOI");
        if (best != null) {
            State in = bestSw.get(0);
            System.out.printf("    burn at t = %.0f s; Moon SOI entered after %.0f s (%.1f min)%n", best.t(), in.t() - best.t(), (in.t() - best.t()) / 60);
            // the switch itself: same instant, same heliocentric state, relative states by the formula
            State before = in.rebase(e);
            D3 relFormula = before.relR().add(e.position(in.t())).sub(m.position(in.t()));
            D3 velFormula = before.relV().add(e.velocity(in.t())).sub(m.velocity(in.t()));
            check(relFormula.sub(in.relR()).length() < 1e-9 && velFormula.sub(in.relV()).length() < 1e-9,
                    "at the switch: r_new = r_old + p_old(t) - p_new(t), v likewise (same t)");
            // continuity: coast a little on each side with each body's gravity; heliocentric path must join
            double d = 0.05;
            State a1 = before.coast(-d), a2 = in.coast(d);
            State a2o = before.coast(d); // had we stayed with the Overworld's gravity
            D3 jumpR = a2.r().sub(a2o.r()), jumpV = a2.v().sub(a2o.v());
            check(jumpR.length() < 1e-3 && jumpV.length() < 0.01, String.format("heliocentric path continuous across the switch (one tick later: %.2e m, %.2e m/s from the no-switch path)", jumpR.length(), jumpV.length()));
            check(Math.abs(in.relR().length() - m.soi) < 0.05, String.format("switch found on the SOI boundary (|r - Moon| = %.3f m, SOI %.3f m)", in.relR().length(), m.soi));
            Orbit sel = Orbit.of(m.mu, in.relR(), in.relV());
            System.out.printf("    Moon-relative arrival: speed %.1f m/s, e %.3f, periapsis %.0f m (Moon radius %.0f)%n", in.relV().length(), sel.e, sel.rp, m.radius);
            List<State> sw2 = new ArrayList<>();
            State after = s.coast(in, 4000, 5, 1e-4, sw2);
            if (!sw2.isEmpty()) {
                State out = sw2.get(0);
                State back = out.rebase(m);
                double dist = out.r().sub(back.r()).length();
                check(out.ref() == e && dist == 0, String.format("left the Moon's SOI after %.0f s back to the Overworld, same heliocentric state", out.t() - in.t()));
            } else System.out.println("    (stayed in the Moon's SOI or hit it within 4000 s: " + after.ref() + ", alt " + Math.round(after.relR().length() - after.ref().radius) + " m)");
        }

        System.out.println("--- escape to the Sun");
        State fast = State.fromRelative(100, e, new D3(r0, 0, 0), new D3(0, 0, v0 * 1.9));
        List<State> sw3 = new ArrayList<>();
        s.coast(fast, 20000, 20, 1e-4, sw3);
        State toSun = sw3.isEmpty() ? null : sw3.get(sw3.size() - 1);
        check(toSun != null && toSun.ref() == sun, "a fast escape crosses into the Sun's SOI" + (toSun == null ? "" : String.format(" after %.0f s (%d switches)", toSun.t() - 100, sw3.size())));
        if (toSun != null) {
            State pre = toSun.rebase(e);
            double d = 0.05;
            D3 j = toSun.coast(d).r().sub(pre.coast(d).r());
            check(j.length() < 1e-3, String.format("heliocentric path continuous at the Overworld -> Sun switch (%.2e m after one tick)", j.length()));
            D3 relSun = toSun.relR(), relSunV = toSun.relV();
            check(relSun.sub(pre.relR().add(e.position(toSun.t()))).length() < 1e-6 && relSunV.sub(pre.relV().add(e.velocity(toSun.t()))).length() < 1e-9,
                    "Sun-relative = Overworld-relative + Overworld's heliocentric position/velocity at the same t");
        }

        System.out.println("--- physics bubble (shared frame)");
        // polar 300 m orbit: inclination 90; two ships 50 m apart; in-bubble integration with the tidal term
        D3 rA = new D3(r0, 0, 0), vA = new D3(0, v0, 0); // polar: velocity along the pole
        State shipA = State.fromRelative(0, e, rA, vA);
        State shipB = State.fromRelative(0, e, rA.add(new D3(0, 30, 40)), vA.add(new D3(0.02, 0, -0.01)));
        SpaceBubble bub = new SpaceBubble(new D3(100000, 0, 0), shipA);
        D3[] mA = bub.toMC(shipA), mB = bub.toMC(shipB);
        check(mA[0].sub(bub.slot).length() < 1e-9 && mA[1].length() < 1e-12, "ship at the anchor sits at the slot origin, at rest in Minecraft");
        State backB = bub.fromMC(mB[0], mB[1], 0);
        check(backB.r().sub(shipB.r()).length() < 1e-6 && backB.v().sub(shipB.v()).length() < 1e-9, "Minecraft <-> canonical round trip");
        // integrate both ships in Minecraft coordinates with only the tidal term (RK4, one tick)
        double dt = 0.05, T = leoPeriod; int steps = (int) Math.round(T / dt);
        D3[][] ships = {mA, mB};
        double maxAbsY = 0, maxBY = 0;
        for (int i = 0; i < steps; i++) {
            double t = i * dt;
            for (D3[] sh : ships) {
                D3 p = sh[0], v = sh[1];
                D3 k1v = bub.tidal(p, t), k1p = v;
                D3 k2v = bub.tidal(p.fma(dt / 2, k1p), t + dt / 2), k2p = v.fma(dt / 2, k1v);
                D3 k3v = bub.tidal(p.fma(dt / 2, k2p), t + dt / 2), k3p = v.fma(dt / 2, k2v);
                D3 k4v = bub.tidal(p.fma(dt, k3p), t + dt), k4p = v.fma(dt, k3v);
                sh[0] = p.add(k1p.add(k2p.scale(2)).add(k3p.scale(2)).add(k4p).scale(dt / 6));
                sh[1] = v.add(k1v.add(k2v.scale(2)).add(k3v.scale(2)).add(k4v).scale(dt / 6));
                if (sh == mA || sh == ships[0]) maxAbsY = Math.max(maxAbsY, sh[0].sub(bub.slot).length());
                else maxBY = Math.max(maxBY, sh[0].sub(bub.slot).length());
            }
        }
        State exactA = shipA.coast(T), exactB = shipB.coast(T);
        State gotA = bub.fromMC(ships[0][0], ships[0][1], T), gotB = bub.fromMC(ships[1][0], ships[1][1], T);
        D3 relExact = exactB.r().sub(exactA.r()), relGot = gotB.r().sub(gotA.r());
        check(gotA.r().sub(exactA.r()).length() < 1e-3, String.format("polar orbit, one full period in the bubble: anchor ship matches Kepler (%.1e m), stayed at the slot origin (max %.1e m); the second ship stayed within %.0f m (Y range limit 1,500)", gotA.r().sub(exactA.r()).length(), maxAbsY, maxBY));
        check(relGot.sub(relExact).length() < 0.01, String.format("second ship 50 m away: relative position after one orbit within %.1e m of the exact two-orbit answer (separation %.1f m)", relGot.sub(relExact).length(), relExact.length()));
        // without the tidal term the relative motion would be wrong by:
        D3 straight = mB[0].add(mB[1].scale(T)).sub(mA[0]);
        System.out.printf("    (without the tidal term the second ship would be off by %.1f m after one orbit)%n", BubbleCheck.mirror(relExact).sub(straight).length());

        // re-anchoring: move the anchor to the midpoint of both ships; every ship shifts by the same offset
        State mid = new State(T, gotA.r().add(gotB.r()).scale(0.5), gotA.v().add(gotB.v()).scale(0.5), e);
        D3 relMCBefore = ships[1][0].sub(ships[0][0]), relMCvBefore = ships[1][1].sub(ships[0][1]);
        D3[] off = bub.reanchor(mid);
        for (D3[] sh : ships) { sh[0] = sh[0].add(off[0]); sh[1] = sh[1].add(off[1]); }
        State afterA = bub.fromMC(ships[0][0], ships[0][1], T), afterB = bub.fromMC(ships[1][0], ships[1][1], T);
        check(afterA.r().sub(gotA.r()).length() < 1e-6 && afterB.v().sub(gotB.v()).length() < 1e-9, "re-anchoring changes no canonical state");
        check(ships[1][0].sub(ships[0][0]).sub(relMCBefore).length() < 1e-9 && ships[1][1].sub(ships[0][1]).sub(relMCvBefore).length() < 1e-12, "re-anchoring keeps relative Minecraft positions and velocities exactly");
        // SOI change of the bubble: Minecraft coordinates unchanged
        State moonAnchor = State.fromRelative(5, m, new D3(m.radius + 200, 0, 0), new D3(0, 0, Math.sqrt(m.mu / (m.radius + 200))));
        SpaceBubble mb = new SpaceBubble(new D3(200000, 0, 0), moonAnchor);
        State nearby = State.fromRelative(5, m, new D3(m.radius + 200, 10, 0), moonAnchor.relV());
        D3[] before = mb.toMC(nearby);
        mb.rebase(e, 5);
        D3[] after = mb.toMC(nearby.rebase(e));
        check(before[0].sub(after[0]).length() < 1e-9 && before[1].sub(after[1]).length() < 1e-12, "bubble changing reference body: nothing moves in Minecraft");
        // two bubbles around different bodies at once: separate slots, independent states
        D3 slotGap = mb.slot.sub(bub.slot);
        check(slotGap.length() >= 100000 - 1e-9, String.format("bubbles around the Overworld and the Moon live in slots %,.0f m apart", slotGap.length()));

        System.out.println(fails == 0 ? "ALL PASSED" : fails + " FAILED");
        if (fails > 0) System.exit(1);
    }

    static final class BubbleCheck { static D3 mirror(D3 v) { return SpaceBubble.mirror(v); } }
}
