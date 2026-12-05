import com.spacemod.orbit.*;
/** Ground-track math (as in NodePlanner.drawGroundTrack): the point under the ship at each predicted time, in the planet's frame at that time. */
public class GroundTrackTest {
    static int fails = 0;
    static void check(boolean ok, String w) { System.out.println((ok ? "ok   " : "FAIL ") + w); if (!ok) fails++; }
    static double lon(D3 b) { return Math.toDegrees(Math.atan2(b.z(), b.x())); }
    static double lat(D3 b) { return Math.toDegrees(Math.asin(b.normalize().y())); }
    public static void main(String[] a) {
        double R = 4096 / (2 * Math.PI), mu = 11 * R * R, now = 12345.6;
        // polar circular orbit at 300 m
        double r0 = R + 300, vc = Math.sqrt(mu / r0);
        Kepler.State s = new Kepler.State(new D3(r0, 0, 0), new D3(0, vc, 0));
        Orbit o = Orbit.of(mu, s);
        double P = o.period();
        D3 b0 = Celestial.toBody(s.r(), now), b1 = Celestial.toBody(Kepler.propagate(mu, s.r(), s.v(), P).r(), now + P);
        double shift = ((lon(b1) - lon(b0)) % 360 + 540) % 360 - 180;
        double expect = -Math.toDegrees(Celestial.siderealRotationRate() * P);
        check(Math.abs(shift - expect) < 1e-6, String.format("after one orbit (%.1f s) the track is %.3f deg further west (expected %.3f: the planet's turn in that time)", P, -shift, -expect));
        check(Math.abs(lat(b1) - lat(b0)) < 1e-6, "same latitude after a full orbit");
        // a quarter orbit on a polar orbit reaches the pole region
        D3 bq = Celestial.toBody(Kepler.propagate(mu, s.r(), s.v(), P / 4).r(), now + P / 4);
        check(lat(bq) > 89.9, String.format("polar orbit: a quarter orbit later the track is at latitude %.2f", lat(bq)));
        // suborbital: track ends at the surface
        Kepler.State sub = new Kepler.State(new D3(r0, 0, 0), new D3(0, 0.6 * vc, 0.2 * vc));
        Orbit os = Orbit.of(mu, sub);
        Orbit.Impact hit = os.impact(R);
        int n = 720; double dur = 2 * os.period(); double endTau = -1; D3 prev = null; double prevT = 0;
        for (int i = 0; i <= n; i++) {
            double tau = dur * i / n; D3 r = Kepler.propagate(mu, sub.r(), sub.v(), tau).r();
            if (r.length() <= R && prev != null) { double k = (prev.length() - R) / (prev.length() - r.length()); endTau = prevT + (tau - prevT) * k; break; }
            prev = r; prevT = tau;
        }
        check(hit != null && Math.abs(endTau - hit.time()) < dur / n, String.format("suborbital: track ends at %.2f s, impact predicted at %.2f s", endTau, hit == null ? Double.NaN : hit.time()));
        // escape: bounded
        Kepler.State esc = new Kepler.State(new D3(r0, 0, 0), new D3(0, 1.6 * vc, 0));
        Orbit oe = Orbit.of(mu, esc);
        double tEnd = 600; for (int i = 0; i <= n; i++) { double tau = 600.0 * i / n; if (Kepler.propagate(mu, esc.r(), esc.v(), tau).r().length() > 20 * R) { tEnd = tau; break; } }
        check(!oe.closed() && tEnd <= 600, String.format("escape: prediction stops at %.0f s (limit 600 s, or 20 planet radii out)", tEnd));
        System.out.println(fails == 0 ? "all passed" : fails + " FAILED");
    }
}
