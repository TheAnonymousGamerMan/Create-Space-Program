package com.spacemod.client.weather;

import com.spacemod.planet.CornerFan;

public final class CloudGridTest {
    public static void main(String[] args) {
        var fan = new CornerFan(45);
        int pairs = 0;
        for (int sx : new int[]{-1, 1}) for (int sz : new int[]{-1, 1}) {
            double[] gap = {-512, 1536, sx, sz};
            var view = new CornerFan.View(gap[0], gap[1], sx, sz, gap[0] - 57 * sx, gap[1] - 29 * sz);
            for (int width = 2; width <= 128; width++) {
                for (int axis = 0; axis < 2; axis++) {
                    double start = CloudGrid.origin(gap[axis] - 71, width, gap, axis);
                    if ((gap[axis] - start) % width != 0) throw new AssertionError("Grid missed apex");
                }
                int visible = 0;
                for (int i : new int[]{-1, 1}) for (int j : new int[]{-1, 1})
                    if (!CloudGrid.hidden(gap, gap[0] + i * width * 0.5, gap[1] + j * width * 0.5)) visible++;
                if (visible != 3) throw new AssertionError("Wrong apex coverage");
                if (width < 8) continue;
                double[] xs = CloudGrid.farEdges(gap[0], width, 12, gap, 0);
                double[] zs = CloudGrid.farEdges(gap[1], width, 12, gap, 1);
                for (int i = 0; i <= 12; i++) {
                    double[] a = fan.warp(view, xs[12 + sx * i], gap[1]);
                    double[] b = fan.warp(view, gap[0], zs[12 + sz * i]);
                    if (Math.hypot(a[0] - b[0], a[1] - b[1]) > 1e-7) throw new AssertionError("Far seam");
                    pairs++;
                }
            }
        }
        if (CloudGrid.farEdges(-1, 16, 2, null, 0)[2] != -12) throw new AssertionError("Flat offset");
        System.out.println("Cloud corners: " + pairs + " matched far edge pairs");
    }
}
