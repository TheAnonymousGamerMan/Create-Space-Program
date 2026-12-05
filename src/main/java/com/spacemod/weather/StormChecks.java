package com.spacemod.weather;

import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Storm-tracking checks on made-up fields (no simulation): a storm moving at a known speed across a
 * cube edge, its wind only half its real motion (so the track has to do the work), must keep one
 * identity, get its motion within 25% and 20 degrees, and give an arrival estimate at a place
 * ahead of it within 20% (plus a fifth of an hour) of the truth; a place off its path gets no
 * predicted impact; a storm that doesn't move never arrives at a distant place; two storms side by
 * side stay two.
 */
public final class StormChecks {
    private StormChecks() {}

    public static void run(CubeGrid g, List<String> lines, List<String> problems) {
        int n = g.cells;
        // a storm crossing the +X/+Z cube edge, moving along the equator: rotation about +Y
        double speed = 0.065; // rad per weather hour, about the steering speed
        V3 axis = new V3(0, 1, 0);
        V3 start = new V3(Math.cos(Math.PI / 4 - 0.12), 0.15, Math.sin(Math.PI / 4 - 0.12)).normalize();
        double radius = 0.08;
        StormTracker tr = new StormTracker();
        float[] rain = new float[n], thunder = new float[n], temp = new float[n], wx = new float[n], wy = new float[n], wz = new float[n];
        java.util.Arrays.fill(temp, 20);
        for (int k = 0; k < n; k++) {
            // wind: half the storm's real motion (solid rotation about the axis)
            V3 p = new V3(g.cx[k], g.cy[k], g.cz[k]);
            V3 v = axis.cross(p).scale(-speed * 0.5 / Math.sqrt(1 - start.y() * start.y()));
            wx[k] = (float) v.x(); wy[k] = (float) v.y(); wz[k] = (float) v.z();
        }
        Set<Integer> ids = new HashSet<>();
        StormTracker.Storm last = null;
        V3 centre = start;
        double h = 0;
        for (int i = 0; i <= 30; i++) {
            h = i * 0.1;
            centre = rotate(start, axis, -speed * h / Math.sqrt(1 - start.y() * start.y()));
            blob(g, rain, thunder, centre, radius, 1.0, 0.8, true);
            List<StormTracker.Storm> ss = tr.update(g, rain, thunder, temp, wx, wy, wz, h);
            for (StormTracker.Storm s : ss) ids.add(s.id());
            if (!ss.isEmpty()) last = ss.get(0);
        }
        if (last == null) { problems.add("storm tracking: the test storm wasn't found"); return; }
        V3 trueV = axis.cross(centre).scale(-speed / Math.sqrt(1 - start.y() * start.y()));
        V3 est = new V3(last.vx(), last.vy(), last.vz());
        double angle = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, est.dot(trueV) / Math.max(1e-12, est.length() * trueV.length())))));
        double ratio = est.length() / trueV.length();
        double off = Math.acos(Math.max(-1, Math.min(1, last.centre().dot(centre))));
        // a place ahead on its path
        double dist = 0.35;
        V3 ahead = StormTracker.ahead(centre, trueV, dist / trueV.length());
        double truth = Math.max(0, (dist - last.radius()) / trueV.length());
        double[] arr = StormTracker.arrival(last, ahead, 12);
        // a place off its path, to the side by three times its size
        V3 side = trueV.cross(centre).normalize();
        V3 aside = centre.scale(Math.cos(3 * last.radius() + 0.1)).add(side.scale(Math.sin(3 * last.radius() + 0.1))).normalize();
        double[] miss = StormTracker.arrival(last, aside, 12);
        lines.add(String.format("  storm tracking (made-up storm crossing a cube edge, wind half its real motion): %d identity over 3 h; centre within %.3f rad of the truth; motion %.0f%% of the real speed, %.0f deg off; arrival at a place 0.35 rad ahead estimated %.2f h (truth %.2f h); a place to the side: %s",
                ids.size(), off, ratio * 100, angle, arr[0], truth, Double.isNaN(miss[0]) ? "no predicted impact" : String.format("arrives in %.2f h", miss[0])));
        if (ids.size() != 1) problems.add("storm tracking: the moving storm got " + ids.size() + " identities instead of one");
        if (off > 0.5 * radius + g.h) problems.add("storm tracking: the storm's centre is off");
        if (ratio < 0.75 || ratio > 1.25 || angle > 20) problems.add(String.format("storm tracking: motion %.0f%% of real, %.0f deg off", ratio * 100, angle));
        if (Double.isNaN(arr[0]) || Math.abs(arr[0] - truth) > 0.2 * truth + 0.2) problems.add("storm tracking: arrival estimate off (" + arr[0] + " h, truth " + String.format("%.2f", truth) + " h)");
        if (!Double.isNaN(miss[0])) problems.add("storm tracking: predicted impact at a place off the storm's path");

        // a storm that doesn't move, no wind: never arrives at a place 0.5 rad away
        StormTracker still = new StormTracker();
        float[] calm = new float[n];
        V3 c2 = new V3(0.3, 0.8, -0.5).normalize();
        StormTracker.Storm s2 = null;
        for (int i = 0; i <= 15; i++) {
            blob(g, rain, thunder, c2, radius, 0.9, 0, true);
            List<StormTracker.Storm> ss = still.update(g, rain, thunder, temp, calm, calm, calm, i * 0.1);
            if (!ss.isEmpty()) s2 = ss.get(0);
        }
        V3 far = Fronts.move(c2, 45, 0.5);
        double[] a2 = s2 == null ? new double[]{Double.NaN} : StormTracker.arrival(s2, far, 12);
        double[] over = s2 == null ? new double[]{Double.NaN} : StormTracker.arrival(s2, c2, 12);
        lines.add(String.format("  a storm standing still: speed %.4f rad/h; a place 0.5 rad away: %s; under it: %s",
                s2 == null ? Double.NaN : s2.speed(), Double.isNaN(a2[0]) ? "no predicted impact" : String.format("arrives in %.2f h", a2[0]),
                over[0] == 0 ? "over it now" : "NOT over it"));
        if (s2 == null || !Double.isNaN(a2[0]) || over[0] != 0) problems.add("storm tracking: a storm standing still was predicted to arrive, or not over its own place");

        // two storms side by side stay two
        StormTracker two = new StormTracker();
        V3 a = new V3(-0.6, 0.5, 0.62).normalize(), b = Fronts.move(a, 90, 0.35);
        int count = 0;
        for (int i = 0; i <= 5; i++) {
            java.util.Arrays.fill(rain, 0); java.util.Arrays.fill(thunder, 0);
            blob(g, rain, thunder, a, radius, 0.9, 0.6, false);
            blob(g, rain, thunder, b, radius, 0.9, 0.6, false);
            count = two.update(g, rain, thunder, temp, calm, calm, calm, i * 0.1).size();
        }
        lines.add("  two storms side by side: tracked as " + count);
        if (count != 2) problems.add("storm tracking: two storms side by side were tracked as " + count);
    }

    /** A round storm: rain and thunder falling off from the centre (clear elsewhere when clear is true). */
    private static void blob(CubeGrid g, float[] rain, float[] thunder, V3 c, double r, double peakRain, double peakThunder, boolean clear) {
        for (int k = 0; k < g.cells; k++) {
            double d = Math.acos(Math.max(-1, Math.min(1, g.cx[k] * c.x() + g.cy[k] * c.y() + g.cz[k] * c.z())));
            double f = Math.exp(-(d / r) * (d / r) * 1.5);
            if (clear) { rain[k] = 0; thunder[k] = 0; }
            rain[k] = (float) Math.max(rain[k], peakRain * f);
            thunder[k] = (float) Math.max(thunder[k], peakThunder * f);
        }
    }

    private static V3 rotate(V3 p, V3 axis, double ang) {
        // Rodrigues
        V3 k = axis.normalize();
        return p.scale(Math.cos(ang)).add(k.cross(p).scale(Math.sin(ang))).add(k.scale(k.dot(p) * (1 - Math.cos(ang)))).normalize();
    }
}
