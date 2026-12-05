import com.spacemod.orbit.*;
/** Imitation of the Flight Computer hold law (same formula as FlightComputerBlockEntity.holdRate) on a rigid body, at 60 substeps/s. */
public class HoldTest {
    static D3 rot(D3 v, D3 w, double dt) { double a = w.length() * dt; if (a < 1e-15) return v; D3 k = w.normalize();
        return v.scale(Math.cos(a)).add(k.cross(v).scale(Math.sin(a))).add(k.scale(k.dot(v) * (1 - Math.cos(a)))); }
    static D3 holdRate(D3 axis, D3 target, double rate, double acc) {
        D3 turn = axis.cross(target); double s = turn.length(), c = axis.dot(target), ang = Math.atan2(s, c);
        if (ang < 1e-4) return D3.ZERO;
        if (s < 1e-6) turn = axis.cross(new D3(0, 1, 0)).length() > 0.1 ? axis.cross(new D3(0, 1, 0)) : axis.cross(new D3(1, 0, 0));
        return turn.normalize().scale(Math.min(rate, Math.min(Math.sqrt(2 * 0.6 * acc * ang), 2 * ang)));
    }
    public static void main(String[] a) {
        double rate = 0.8, acc = 1.5, dt = 1 / 60.0; int fails = 0;
        for (double start : new double[]{10, 90, 180}) {
            D3 axis = new D3(1, 0, 0), w = D3.ZERO, target = rot(axis, new D3(0, 0, 1), Math.toRadians(start) * (start == 180 ? 1 : 1));
            if (start == 180) target = axis.negate();
            double tIn = -1, maxOver = 0; boolean reached = false;
            for (int i = 0; i < 60 * 30; i++) {
                D3 want = holdRate(axis, target, rate, acc), err = want.sub(w);
                if (err.length() > acc * dt) err = err.scale(acc * dt / err.length());
                w = w.add(err); axis = rot(axis, w, dt).normalize();
                double ang = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, axis.dot(target)))));
                if (!reached && ang < 1) { reached = true; tIn = i * dt; }
                if (reached) maxOver = Math.max(maxOver, ang);
            }
            boolean ok = reached && maxOver < 2;
            System.out.printf("%s turn %3.0f deg: within 1 deg after %.1f s, worst afterwards %.2f deg%n", ok ? "ok  " : "FAIL", start, tIn, maxOver);
            if (!ok) fails++;
        }
        // tracking prograde on the test orbit: target turns at 2 pi / 85 s
        double om = 2 * Math.PI / 85.3;
        D3 axis = new D3(1, 0, 0), w = D3.ZERO, n = new D3(0, 1, 0);
        double lagSum = 0; int cnt = 0;
        for (int i = 0; i < 60 * 60; i++) {
            D3 target = rot(new D3(1, 0, 0), n, om * i * dt);
            D3 want = holdRate(axis, target, rate, acc), err = want.sub(w);
            if (err.length() > acc * dt) err = err.scale(acc * dt / err.length());
            w = w.add(err); axis = rot(axis, w, dt).normalize();
            if (i > 60 * 20) { lagSum += Math.toDegrees(Math.acos(Math.min(1, axis.dot(rot(new D3(1, 0, 0), n, om * (i + 1) * dt))))); cnt++; }
        }
        double lag = lagSum / cnt;
        System.out.printf("%s tracking prograde on an 85 s orbit: steady lag %.2f deg%n", lag < 3 ? "ok  " : "FAIL", lag);
        if (lag >= 3) fails++;
        System.out.println(fails == 0 ? "all passed" : fails + " FAILED");
    }
}
