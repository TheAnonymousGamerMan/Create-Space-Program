import com.spacemod.planet.*;
import com.spacemod.seam.ChunkBudget;

public class SeamTest {
    private static void checkMotion(Atlas atlas) {
        double edge = atlas.size() / 2.0;
        for (int sx : new int[]{-1, 1}) for (int sz : new int[]{-1, 1}) {
            double x = sx * (edge - 12), z = sz * (edge - 12);
            Chart chart = Chart.at(atlas, x, z);
            var key = chart.key();
            for (int speed : new int[]{33, 38, 54, 87, 114, 200}) {
                double dx = speed * sx / (5 * Math.sqrt(2)), dz = speed * sz / (5 * Math.sqrt(2));
                var ahead = ChartMotion.predict(chart, x, z, dx, dz);
                if (ahead == null || !key.equals(chart.key())) throw new AssertionError("prediction mutated view");
                double distance = Math.hypot(ahead.x() - x, ahead.z() - z);
                if (Math.abs(distance - Math.min(48, speed / 2.0)) > 1e-7) throw new AssertionError("lead distance");
                Chart actual = Chart.at(atlas, x, z);
                for (int i = 1; i <= 100; i++)
                    actual.update(x + (ahead.x() - x) * i / 100, z + (ahead.z() - z) * i / 100);
                double[] a = actual.toCanonical(ahead.x(), ahead.z());
                double[] b = ahead.chart().toCanonical(ahead.x(), ahead.z());
                if (Math.hypot(a[0] - b[0], a[1] - b[1]) > 1e-6) throw new AssertionError("wrong predicted face");
            }
            if (ChartMotion.predict(chart, x, z, 0, 0) != null || ChartMotion.predict(chart, x, z, 90, 0) != null)
                throw new AssertionError("stationary or teleport lookahead");
        }
        Chart rotated = new Chart(atlas, CubeSphere.Face.E0, new RigidMap(2, 1024, -1024));
        rotated.update(1024, -1024);
        var t = ChartMotion.overlap(rotated, 1024, -1024, 40, 10, 2);
        if (t == null || t.x() != 984 || t.z() != -1034) throw new AssertionError("rotated overlap");
        if (ChartMotion.overlap(rotated, 1024, -1024, 50, 50, 2) != null
                || ChartMotion.overlap(rotated, 1024, -1024, edge + 1, 0, 32) != null)
            throw new AssertionError("unsafe overlap");
    }

    public static void main(String[] args) {
        for (int sign : new int[]{-1, 1}) {
            double forward = ChunkBudget.arrivalScore(sign * 16, 0, sign, 0);
            if (forward != ChunkBudget.arrivalScore(0, sign * 16, 0, sign)
                    || forward >= ChunkBudget.arrivalScore(0, 16, sign, 0)
                    || forward >= ChunkBudget.arrivalScore(-sign * 16, 0, sign, 0)
                    || forward <= ChunkBudget.arrivalScore(2, 2, sign, 0))
                throw new AssertionError("Leading strip priority");
        }
        if (ChunkBudget.ahead(50) != 0 || ChunkBudget.ahead(48.6) != 8 || ChunkBudget.ahead(40.9) != 16
                || ChunkBudget.ahead(32) != 32 || ChunkBudget.ahead(18.7) != 64)
            throw new AssertionError("prediction budgets");
        if (ChunkBudget.batch(48.6, 64, 106) != 16 || ChunkBudget.batch(18.7, 3.5f, 106) != 3
                || ChunkBudget.batch(41, 64, 106) != 24 || ChunkBudget.batch(20, 64, 14) != 40
                || ChunkBudget.batch(21.2, 64, 106) != 64
                || ChunkBudget.batch(18.5, 64, 49) != 49 || ChunkBudget.batch(20, 44, 69) != 44 || ChunkBudget.batch(30, 64, 106) != 40)
            throw new AssertionError("send limits");
        if (ChunkBudget.catchUp(48.9, 64, 104, 100) != 32
                || ChunkBudget.catchUp(48.9, 64, 104, 500) != 20
                || ChunkBudget.catchUp(48.9, 64, 104, 0) != 16
                || ChunkBudget.catchUp(50, 64, 104, 100) != 16
                || ChunkBudget.catchUp(48.9, 19, 104, 100) != 19
                || ChunkBudget.catchUp(48.9, 64, 18, 100) != 18)
            throw new AssertionError("corner catch-up quota");
        for (int tickMs = 10; tickMs <= 60; tickMs++) for (int quota = 0; quota <= 64; quota++) {
            int base = ChunkBudget.batch(tickMs, quota, 104);
            for (int cost : new int[]{1, 100, 125, 250, 500, 2001}) {
                int limit = ChunkBudget.catchUp(tickMs, quota, 104, cost);
                if (limit < base || limit > quota || limit - base > 16 || (limit - base) * cost > 2000)
                    throw new AssertionError("corner budget exceeded");
            }
        }
        if (ChunkBudget.meshes(0) != 96 || ChunkBudget.meshes(150) != 42
                || ChunkBudget.meshes(192) != 0 || ChunkBudget.meshes(65981) != 0)
            throw new AssertionError("mesh queue pressure");
        for (int x = -12; x <= 12; x++) for (int z = -12; z <= 12; z++) {
            if (ChunkBudget.inRenderRange(ChunkBudget.priority(x, z), 12) != (x*x + z*z <= 144))
                throw new AssertionError("outer ring consumed spare quota");
            boolean nearby = Math.max(Math.abs(x), Math.abs(z)) <= 3;
            if ((ChunkBudget.priority(x, z) <= ChunkBudget.priority(3, 3)) != nearby)
                throw new AssertionError("nearby priority");
        }
        if (ChunkBudget.paced(40, 10, 1250) != 20 || ChunkBudget.paced(40, 35, 1250) != 8
                || ChunkBudget.paced(40, 49, 1250) != 4 || ChunkBudget.paced(2, 49, 1250) != 2
                || ChunkBudget.paced(40, 10, 0) != 40 || ChunkBudget.paced(40, 10, 100) != 40)
            throw new AssertionError("packet work pacing");
        // Nearby terrain, last chances, remaining visible jobs, then prefetch.
        for (int radius = 4; radius <= 32; radius++) {
            int[] jobs = {
                    ChunkBudget.deliveryOrder(3, 3, radius, 2),
                    ChunkBudget.deliveryOrder(radius, 0, radius, 0),
                    ChunkBudget.deliveryOrder(radius, 1, radius, 0),
                    ChunkBudget.deliveryOrder(4, 0, radius, 1),
                    ChunkBudget.deliveryOrder(4, 0, radius, 2),
                    ChunkBudget.deliveryOrder(4, 0, radius, 3),
                    ChunkBudget.deliveryOrder(radius, 1, radius, 1),
                    ChunkBudget.deliveryOrder(radius, 1, radius, 2)
            };
            for (int i = 0; i < jobs.length; i++) {
                if (i > 0 && jobs[i] <= jobs[i-1]) throw new AssertionError("deadline order " + radius);
                if (ChunkBudget.urgent(jobs[i]) != (i <= 2))
                    throw new AssertionError("time budget exemption " + radius);
                if (ChunkBudget.spareEligible(jobs[i]) != (i <= 5))
                    throw new AssertionError("spare delivery eligibility " + radius);
            }
        }
        for (int size : new int[]{512, 1024, 2048, 4096, 8192}) {
            Atlas atlas = Atlas.of(size);
            checkMotion(atlas);
            var result = SeamChecks.run(atlas);
            System.out.println(size + " blocks: " + result);
            if (!result.passed()) throw new AssertionError("seam discontinuity");
        }
        Atlas atlas = Atlas.of(4096);
        Chart chart = Chart.at(atlas, 504, -480);
        GlobeFrame.Axes last = null;
        for (int i = 0; i <= 800; i++) {
            double x = 504 + i * 0.02;
            chart.update(x, -480);
            var axes = GlobeFrame.at(chart, atlas.sphere(), x, -480);
            double[] position = chart.toCanonical(x, -480);
            var point = atlas.sphere().point(position[0], position[1]);
            if (point.dot(axes.up()) < 1 - 1e-12) throw new AssertionError("map location mismatch");
            if (last != null && last.x().dot(axes.x()) < Math.cos(Math.toRadians(0.1)))
                throw new AssertionError("jump at x=" + x);
            last = axes;
        }
        PositionClock clock = new PositionClock();
        long ms = 1_000_000;
        long received = clock.activeTime(0);
        for (int gap : new int[]{5273, 3200, 2691, 5746}) {
            long start = clock.activeTime(200 * ms);
            clock.paused(true, 200 * ms);
            long resume = (200L + gap) * ms;
            if (!clock.fresh(received, resume)) throw new AssertionError("expired while paused");
            clock.paused(false, resume);
            if (clock.activeTime(resume) != start || !clock.fresh(received, resume + 50 * ms))
                throw new AssertionError("position gap after resume");
            if (clock.fresh(received, resume + 1800 * ms)) throw new AssertionError("real timeout masked");
            clock = new PositionClock();
        }
        System.out.println("X 512 crossing and pause checks passed");
    }
}
