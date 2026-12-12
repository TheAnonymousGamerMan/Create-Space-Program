import com.spacemod.orbit.AutoBurnControl;
import com.spacemod.orbit.D3;

/** Offline pulse tests. The in-game /spacemod test autoburn also exercises steering and Sable. */
public class AutoBurnControlTest {
    private static final D3 UP = new D3(0, 1, 0);
    private static final double A = 74.07, DT = 0.05;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    private static void burn(double target, double accel, double extra) {
        double left = target, assist = 0;
        for (int i = 0; i < 1000; i++) {
            D3 rem = UP.scale(left);
            if (AutoBurnControl.finished(rem)) {
                check(Math.abs(left) <= 0.02, "outside tolerance");
                return;
            }
            double throttle = AutoBurnControl.throttle(rem, UP, accel, assist);
            check(throttle > 0 && throttle <= 1, "invalid throttle or overshoot at " + left);
            double engine = throttle * accel * DT;
            double measured = engine + extra;
            assist = AutoBurnControl.assist(measured, engine, extra / DT);
            left -= measured;
        }
        throw new AssertionError("burn stalled at " + left);
    }

    public static void main(String[] args) {
        check(!AutoBurnControl.due(0.10, 6, A) && AutoBurnControl.due(0.05, 6, A), "start tick");
        check(!AutoBurnControl.finished(UP.scale(-0.041)), "overshoot reported as success");
        check(!AutoBurnControl.finished(new D3(0.021, 0, 0)), "sideways miss");
        check(AutoBurnControl.throttle(UP.negate(), UP, A, 0) == 0, "wrong direction");
        check(AutoBurnControl.assist(50, 1, 0) == 0, "collision in vacuum");
        double pulse = AutoBurnControl.throttle(new D3(0.012, 0.051, 0), UP, A, 0);
        check(Math.abs(pulse * A * DT - 0.051) < 1e-10, "minimum throttle overshoot");
        burn(6, A, 0);
        burn(6, A, 0.025);
        burn(6, A, 0.041);
        for (double a : new double[]{0.5, 2, 18, A, 250, 1500})
            for (double dv : new double[]{0.021, 0.049, 0.05, 0.051, 0.072, 0.5, 6, 15})
                burn(dv, a, 0);
        System.out.println("all passed");
    }
}
