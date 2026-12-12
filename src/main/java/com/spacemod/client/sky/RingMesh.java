package com.spacemod.client.sky;

import com.spacemod.orbit.SolarSystem;
import com.spacemod.planet.GasGiant;
import java.util.HashMap;
import java.util.Map;

/** Render-thread cache. Ring coordinates are in planet radii so a change
 * of world size needs no invalidation. Projection and light change every frame. */
final class RingMesh {
    private static final Map<String, Map<Integer, RingMesh>> CACHE = new HashMap<>();
    final int sectors, bands;
    final double[] x, y, depth;
    final float[] base, pos, col;
    final boolean[] ok;

    static RingMesh get(SolarSystem.Body body, double pixels) {
        // Preserve the one-degree samples of Neptune's narrow arcs at every zoom.
        int count = GasGiant.NEPTUNE.equals(body.name) ? 360 : pixels < 32 ? 60 : pixels < 128 ? 120 : 360;
        var sizes = CACHE.computeIfAbsent(body.name, ignored -> new HashMap<>());
        RingMesh mesh = sizes.get(count);
        if (mesh == null) {
            mesh = new RingMesh(body, count);
            sizes.put(count, mesh);
        }
        return mesh;
    }

    private RingMesh(SolarSystem.Body body, int count) {
        sectors = count;
        double[] rows = GasGiant.ringSamples(body, 72);
        bands = rows.length - 1;
        int n = rows.length * sectors;
        x = new double[n];
        y = new double[n];
        base = new float[n * 4];
        depth = new double[n];
        pos = new float[n * 3];
        col = new float[n * 4];
        ok = new boolean[n];
        for (int i = 0; i < rows.length; i++) {
            float[] uniform = GasGiant.NEPTUNE.equals(body.name) ? null : GasGiant.ring(body.name, rows[i]);
            for (int k = 0; k < sectors; k++) {
                int idx = i * sectors + k;
                double phi = 2 * Math.PI * k / sectors;
                x[idx] = Math.cos(phi) * rows[i];
                y[idx] = Math.sin(phi) * rows[i];
                float[] color = uniform == null ? GasGiant.ring(body.name, rows[i], phi) : uniform;
                System.arraycopy(color, 0, base, 4 * idx, 4);
            }
        }
    }
}
