package com.spacemod.client.sky;

import com.spacemod.orbit.SolarSystem;
import com.spacemod.planet.GasGiant;

/** Check cached ring positions and colors against the procedural samples at each zoom. */
public class RingMeshTest {
    public static void main(String[] args) {
        int samples = 0;
        for (int size : new int[]{4096, 16384}) {
            SolarSystem system = SolarSystem.of(size);
            for (String name : new String[]{"saturn", "uranus", "neptune"}) {
                var body = system.byName(name);
                double[] rows = GasGiant.ringSamples(body, 72);
                for (int pixels : new int[]{4, 40, 200}) {
                    RingMesh mesh = RingMesh.get(body, pixels);
                    if (mesh != RingMesh.get(body, pixels) || mesh.bands != rows.length - 1)
                        throw new AssertionError("cache miss or lost a ring");
                    if ((name.equals("neptune") || pixels >= 128) && mesh.sectors != 360)
                        throw new AssertionError("lost arc resolution");
                    for (int i = 0; i < rows.length; i++) {
                        for (int k = 0; k < mesh.sectors; k++) {
                            int idx = i * mesh.sectors + k;
                            double phi = 2 * Math.PI * k / mesh.sectors;
                            if (Math.abs(Math.hypot(mesh.x[idx], mesh.y[idx]) - rows[i]) > 1e-12
                                    || mesh.x[idx] != Math.cos(phi) * rows[i] || mesh.y[idx] != Math.sin(phi) * rows[i])
                                throw new AssertionError("shifted vertex");
                            float[] color = GasGiant.ring(body.name, rows[i], phi);
                            for (int channel = 0; channel < 4; channel++)
                                if (mesh.base[4 * idx + channel] != color[channel]) throw new AssertionError("ring color");
                            samples++;
                        }
                    }
                }
            }
        }
        System.out.println(samples + " ring samples passed");
    }
}
