package com.spacemod.planet;

import com.spacemod.planet.Atlas.Side;
import com.spacemod.planet.CubeSphere.Face;
import com.spacemod.planet.CubeSphere.V3;

/** Sample every directed edge without moving the player or changing any live chart. */
public final class SeamChecks {
    private SeamChecks() {}

    public record Result(double maxTurn, int samples, int missing, int remapped) {
        public boolean passed() {
            return maxTurn < 0.1 && missing == 0 && remapped == 0;
        }
    }

    public static Result run(Atlas atlas) {
        int n = atlas.size(), samples = 0, missing = 0, remapped = 0;
        double turn = 0;
        for (Face face : Face.values()) for (Side side : Side.values()) {
            for (double fraction : new double[]{0, 0.001, 0.01, 0.03125, 0.25, 0.5, 0.99, 0.999}) {
                double x = atlas.x0(face) + n * (side.isX() ? (1 + side.dx) * 0.5 : fraction);
                double z = atlas.z0(face) + n * (side.isX() ? fraction : (1 + side.dz) * 0.5);
                Chart chart = new Chart(atlas, face, RigidMap.IDENTITY);
                double ax = x - 0.01 * side.dx, az = z - 0.01 * side.dz;
                double bx = x + 0.01 * side.dx, bz = z + 0.01 * side.dz;
                chart.update(ax, az);
                var before = GlobeFrame.at(chart, atlas.sphere(), ax, az);
                chart.update(bx, bz);
                var raw = GlobeFrame.at(chart, atlas.sphere(), bx, bz);
                var after = GlobeFrame.follow(before, raw, 0.02);
                turn = Math.max(turn, angle(before.x(), after.x()));
                turn = Math.max(turn, angle(before.z(), after.z()));
                // Outside the singular vertex, check the underlying frame independently too.
                if (Math.min(fraction, 1 - fraction) * n >= 1)
                    turn = Math.max(turn, angle(before.x(), raw.x()));

                if (fraction != 0.01 && fraction != 0.5) continue;
                // Compare the exact same client chunks immediately before and after a home switch.
                Chart old = new Chart(atlas, face, RigidMap.IDENTITY);
                double start = 0, end = 4.1;
                for (int i = 0; i < 16; i++) {
                    double mid = (start + end) / 2;
                    Chart probe = new Chart(atlas, face, RigidMap.IDENTITY);
                    probe.update(x + side.dx * mid, z + side.dz * mid);
                    if (probe.home() == face) start = mid;
                    else end = mid;
                }
                old.update(x + side.dx * start, z + side.dz * start);
                chart.update(x + side.dx * end, z + side.dz * end);
                if (old.home() != face || chart.home() == face) throw new IllegalStateException("missing face switch");
                int cx = (int) Math.floor((x + side.dx * end) / 16);
                int cz = (int) Math.floor((z + side.dz * end) / 16);
                for (int i = -12; i <= 12; i++) for (int j = -12; j <= 12; j++) {
                    if (i * i + j * j > 144) continue;
                    int u = cx + i, v = cz + j;
                    var p = old.placeChunk(u, v);
                    var q = chart.placeChunk(u, v);
                    samples++;
                    RigidMap m = q.clientToHome();
                    if (!q.resolved() || !atlas.contains(q.face(), m.chunkX(u, v) * 16 + 8, m.chunkZ(u, v) * 16 + 8)) missing++;
                    if (p.face() != q.face() || !p.clientToHome().equals(m)) remapped++;
                }
            }
        }
        return new Result(turn, samples, missing, remapped);
    }

    private static double angle(V3 a, V3 b) {
        return Math.toDegrees(Math.acos(Math.clamp(a.dot(b), -1, 1)));
    }
}
