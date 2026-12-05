import com.spacemod.orbit.*;
import java.util.function.*;
/**
 * Maneuver preview (instantaneous) vs a simulated finite burn (RK4, inverse-square gravity, constant
 * acceleration centred on the node), for orbit raising, circularisation and a plane change, at
 * several thrust levels. Burn direction during the finite burn: fixed in space along the node's dv
 * (the maneuver hold), until the planned dv has been applied.
 */
public class ManeuverTest {
    static int fails = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "ok   " : "FAIL ") + what); if (!ok) fails++; }
    static double MU, R;
    static D3 acc(D3 r, D3 thrust) { double l = r.length(); return r.scale(-MU / (l * l * l)).add(thrust); }
    static Kepler.State step(Kepler.State s, D3 a, double h) {
        D3 r = s.r(), v = s.v();
        D3 k1v = acc(r, a), k1r = v;
        D3 k2v = acc(r.fma(h / 2, k1r), a), k2r = v.fma(h / 2, k1v);
        D3 k3v = acc(r.fma(h / 2, k2r), a), k3r = v.fma(h / 2, k2v);
        D3 k4v = acc(r.fma(h, k3r), a), k4r = v.fma(h, k3v);
        return new Kepler.State(r.add(k1r.add(k2r.scale(2)).add(k3r.scale(2)).add(k4r).scale(h / 6)),
                v.add(k1v.add(k2v.scale(2)).add(k3v.scale(2)).add(k4v).scale(h / 6)));
    }
    /** Coast to t_node - tb/2, burn along dv-direction at accel a until |dv| applied, return the state at t_node + tb/2. */
    static Kepler.State finiteBurn(Kepler.State s0, double tNode, D3 dv, double a) {
        double tb = dv.length() / a;
        Kepler.State s = Kepler.propagate(MU, s0.r(), s0.v(), tNode - tb / 2);
        D3 dir = dv.normalize();
        double h = Math.min(0.01, tb / 200), done = 0;
        while (done < tb - 1e-12) { double hh = Math.min(h, tb - done); s = step(s, dir.scale(a), hh); done += hh; }
        return s;
    }
    static String apPe(Orbit o) { return String.format("Pe %.1f m, Ap %s", o.rp - R, o.closed() ? String.format("%.1f m", o.ra - R) : "escape"); }
    public static void main(String[] args) {
        R = 4096 / (2 * Math.PI); MU = 11 * R * R;
        double r0 = R + 300, vc = Math.sqrt(MU / r0);
        // an inclined circular orbit (30 deg) so normal/radial are not trivially axis-aligned
        double inc = Math.toRadians(30);
        D3 rr = new D3(r0, 0, 0), vv = new D3(0, -vc * Math.sin(inc), vc * Math.cos(inc));
        Kepler.State s0 = new Kepler.State(rr, vv);
        Orbit o0 = Orbit.of(MU, s0);
        System.out.printf("start: circular %.0f m, %.1f m/s, period %.1f s, inclination %.1f deg%n", r0 - R, vc, o0.period(), Math.toDegrees(Maneuver.inclination(s0)));
        check(Math.abs(Math.toDegrees(Maneuver.inclination(s0)) - 30) < 1e-6, "inclination of the start orbit reads 30 deg");
        Maneuver.Frame f = Maneuver.frame(s0);
        check(Math.abs(f.radial().dot(rr.normalize()) - 1) < 1e-9, "radial-out points away from the planet on a circular orbit");
        check(Math.abs(f.prograde().dot(f.normal())) < 1e-12 && Math.abs(f.radial().dot(f.normal())) < 1e-12, "prograde, normal and radial are perpendicular");

        Orbit ro = Orbit.of(MU, Maneuver.apply(s0, Maneuver.dvInertial(s0, 0, 0, 5)));
        check(ro.timeToApoapsis() < ro.timeToPeriapsis(), String.format("radial-out burn: apoapsis comes first, a quarter orbit ahead (Ap in %.1f s, Pe in %.1f s)", ro.timeToApoapsis(), ro.timeToPeriapsis()));
        // 1. orbit raising: +20 m/s prograde at t = 30 s
        double tNode = 30, dvPro = 20;
        Kepler.State n = Maneuver.atNode(MU, s0, tNode);
        D3 dv = Maneuver.dvInertial(n, dvPro, 0, 0);
        Orbit pred = Orbit.of(MU, Maneuver.apply(n, dv));
        // analytic check (vis-viva): new apoapsis of a prograde kick on a circular orbit
        double v1 = vc + dvPro, a1 = 1 / (2 / r0 - v1 * v1 / MU), ra = 2 * a1 - r0;
        check(Math.abs(pred.ra - ra) < 1e-6 && Math.abs(pred.rp - r0) < 1e-6, String.format("raise +%.0f m/s: preview %s (vis-viva Ap %.1f m)", dvPro, apPe(pred), ra - R));
        for (double acc : new double[]{20, 5, 1, 0.5}) {
            Orbit real = Orbit.of(MU, finiteBurn(s0, tNode, dv, acc));
            System.out.printf("     finite burn at %4.1f m/s^2 (%5.1f s, %4.1f deg of orbit): %s  -> Ap off by %.1f m, Pe off by %.1f m%n",
                    acc, dvPro / acc, 360 * dvPro / acc / o0.period(), apPe(real), real.ra - pred.ra, real.rp - pred.rp);
            double arc = 360 * dvPro / acc / o0.period(), rel = Math.abs(real.ra - pred.ra) / (pred.ra - r0);
            if (arc < 5) check(rel < 0.002 && Math.abs(real.rp - pred.rp) < 1, String.format("burn over %.1f deg of orbit matches the preview (Ap error %.2f%% of the raise)", arc, 100 * rel));
            if (arc >= 5) check(Maneuver.previewWarning(dvPro / acc, o0.period()) != null, String.format("burn over %.0f deg of orbit (Ap error %.1f%%) is flagged", arc, 100 * rel));
        }
        System.out.println("     preview warning at 1 m/s^2: " + Maneuver.previewWarning(dvPro / 1.0, o0.period()));
        check(Maneuver.previewWarning(dvPro / 20.0, o0.period()) == null, "no warning for a 1 s burn (4 deg)");
        System.out.println("     preview warning at 5 m/s^2: " + Maneuver.previewWarning(dvPro / 5.0, o0.period()));

        // 2. circularise at the new apoapsis
        Kepler.State afterRaise = Maneuver.apply(n, dv);
        Orbit raised = Orbit.of(MU, afterRaise);
        double tAp = raised.timeToApoapsis();
        Kepler.State atAp = Maneuver.atNode(MU, afterRaise, tAp);
        double need = Math.sqrt(MU / atAp.r().length()) - atAp.v().length();
        Orbit circ = Orbit.of(MU, Maneuver.apply(atAp, Maneuver.dvInertial(atAp, need, 0, 0)));
        check(circ.e < 1e-9, String.format("circularise at Ap (+%.2f m/s prograde): preview e = %.1e, %s", need, circ.e, apPe(circ)));
        for (double acc : new double[]{20, 2, 0.5}) {
            Orbit real = Orbit.of(MU, finiteBurn(afterRaise, tAp, Maneuver.dvInertial(atAp, need, 0, 0), acc));
            System.out.printf("     finite circularisation at %4.1f m/s^2 (%4.1f s): e %.5f, %s%n", acc, need / acc, real.e, apPe(real));
        }

        // 3. plane change: remove the 30 deg inclination at the equator crossing (the node line)
        // the start point is on the equator (y = 0), so do it right there (t = 0+) and after one orbit
        Kepler.State eq = Maneuver.atNode(MU, s0, o0.period());
        Maneuver.Frame fe = Maneuver.frame(eq);
        double v = eq.v().length();
        double dvN = -v * Math.sin(inc), dvP = v * (Math.cos(inc) - 1); // rotate v by 30 deg within the local horizontal (antinormal lowers the inclination here)
        Kepler.State pc = Maneuver.apply(eq, Maneuver.dvInertial(eq, dvP, dvN, 0));
        check(Math.toDegrees(Maneuver.inclination(pc)) < 1e-5 && Math.abs(Orbit.of(MU, pc).e) < 1e-9,
                String.format("plane change at the equator crossing (normal %+.2f, prograde %+.2f m/s, total %.2f): inclination %.6f deg, still circular",
                        dvN, dvP, Math.hypot(dvN, dvP), Math.toDegrees(Maneuver.inclination(pc))));
        check(Math.abs(Math.hypot(dvN, dvP) - 2 * v * Math.sin(inc / 2)) < 1e-9, "its total delta-v is 2 v sin(i/2)");
        // pure normal burn: turns the plane but also speeds up a little (as expected)
        Kepler.State pn = Maneuver.apply(eq, Maneuver.dvInertial(eq, 0, 10, 0));
        System.out.printf("     pure +10 m/s normal: inclination %.2f -> %.2f deg, %s%n", 30.0, Math.toDegrees(Maneuver.inclination(pn)), apPe(Orbit.of(MU, pn)));
        for (double acc : new double[]{20, 2}) {
            Kepler.State real = finiteBurn(s0, o0.period(), Maneuver.dvInertial(eq, dvP, dvN, 0), acc);
            System.out.printf("     finite plane change at %4.1f m/s^2 (%.1f s): inclination %.2f deg, e %.4f%n", acc, Math.hypot(dvN, dvP) / acc, Math.toDegrees(Maneuver.inclination(real)), Orbit.of(MU, real).e);
        }
        System.out.println(fails == 0 ? "all passed" : fails + " FAILED");
    }
}
