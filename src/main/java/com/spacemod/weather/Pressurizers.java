package com.spacemod.weather;

import com.spacemod.planet.CubeSphere.V3;

import java.util.ArrayList;
import java.util.List;

/**
 * Low and High Pressurizers (Create machines) making weather: each running pressurizer asks for a
 * low or a high where it is, deeper the faster it turns ({@link #hpa}). Pressurizers near each other
 * are one system: their asks add up, lows and highs cancel, and the total is capped
 * ({@link #combine}). Each such group keeps one weather system anchored on it ({@link #apply}): it
 * stays centred on the group (following it on a moving ship), deepens toward the group's total over
 * about a weather hour and fills over a few hours once the pressurizers stop. A low can grow fronts
 * and storms like any other; a high's sinking air clears and dries the sky.
 */
public final class Pressurizers {
    private Pressurizers() {}

    /** A running pressurizer: where it is (unit), low (-1) or high (+1), its speed (RPM). */
    public record Source(long key, V3 at, int sign, double rpm) {}

    /** A group of pressurizers: its centre (weighted by each one's ask) and the total it asks for (hPa, capped). */
    public record Group(V3 centre, double target, int count) {}

    /** What one pressurizer asks for (hPa): 0 at rest, about a fifth of the most at 16 RPM, the most at 256 RPM. */
    public static double hpa(int sign, double rpm, double maxLow, double maxHigh) {
        double f = Math.min(1, Math.pow(Math.max(0, Math.abs(rpm)) / 256.0, 0.6));
        return sign < 0 ? -maxLow * f : maxHigh * f;
    }

    /** Groups pressurizers within joinRad (rad) of one another (chains join), adding their asks and capping the total at +-cap. */
    public static List<Group> combine(List<Source> sources, double joinRad, double cap, double maxLow, double maxHigh) {
        int n = sources.size();
        int[] group = new int[n];
        java.util.Arrays.fill(group, -1);
        List<Group> out = new ArrayList<>();
        double cosJoin = Math.cos(joinRad);
        for (int i = 0; i < n; i++) {
            if (group[i] >= 0) continue;
            List<Integer> members = new ArrayList<>();
            java.util.ArrayDeque<Integer> todo = new java.util.ArrayDeque<>();
            todo.add(i);
            group[i] = i;
            while (!todo.isEmpty()) {
                int a = todo.poll();
                members.add(a);
                for (int b = 0; b < n; b++)
                    if (group[b] < 0 && sources.get(a).at().dot(sources.get(b).at()) >= cosJoin) { group[b] = i; todo.add(b); }
            }
            double sum = 0, wx = 0, wy = 0, wz = 0, w = 0;
            for (int m : members) {
                Source s = sources.get(m);
                double h = hpa(s.sign(), s.rpm(), maxLow, maxHigh);
                sum += h;
                double wt = Math.abs(h) + 1e-6;
                wx += s.at().x() * wt; wy += s.at().y() * wt; wz += s.at().z() * wt; w += wt;
            }
            out.add(new Group(new V3(wx / w, wy / w, wz / w).normalize(), Math.max(-cap, Math.min(cap, sum)), members.size()));
        }
        return out;
    }

    /**
     * Brings the state's pressurizer systems in line with the groups: each group keeps (or gets) the
     * nearest pressurizer system within followRad, moved onto it with its target set; systems left
     * without a group aim for 0 (they fill and go). New systems start at 0 depth with the given
     * radius (rad).
     */
    public static void apply(WeatherSim.State s, List<Group> groups, double followRad, double radius) {
        List<WeatherSim.System3> anchored = new ArrayList<>();
        for (WeatherSim.System3 x : s.systems) if (x.anchor != 0) anchored.add(x);
        boolean[] used = new boolean[anchored.size()];
        for (Group gr : groups) {
            int best = -1;
            double bd = Math.cos(followRad);
            for (int i = 0; i < anchored.size(); i++) {
                if (used[i]) continue;
                WeatherSim.System3 x = anchored.get(i);
                double d = x.x * gr.centre().x() + x.y * gr.centre().y() + x.z * gr.centre().z();
                if (d >= bd) { bd = d; best = i; }
            }
            WeatherSim.System3 x;
            if (best >= 0) { x = anchored.get(best); used[best] = true; }
            else if (Math.abs(gr.target()) < 0.3) continue; // lows and highs cancelling: nothing to make
            else {
                x = new WeatherSim.System3();
                x.id = s.nextId++;
                x.anchor = x.id;
                x.life = 48;
                x.radius = radius;
                s.systems.add(x);
            }
            x.x = gr.centre().x(); x.y = gr.centre().y(); x.z = gr.centre().z();
            x.target = gr.target();
            if (x.target * x.amp < 0 && Math.abs(x.amp) < 0.3) x.amp = 0; // turned from low to high (or back)
        }
        for (int i = 0; i < anchored.size(); i++) if (!used[i]) anchored.get(i).target = 0;
    }
}
