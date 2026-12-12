package com.spacemod.client.corner;

import com.spacemod.planet.CornerFan;
import net.minecraft.world.phys.AABB;
import java.util.Objects;

/** Compare cached and reference culling for every section of a distance-12 view. */
public class CornerBoundsTest {
    // Timing is diagnostic only. Use a new view for every frame to include invalidation.
    private static long frame(boolean cached, int step) {
        var v = new CornerFan.View(512, -512, 1, -1, 490, -510 + step);
        double sum = 0;
        long start = System.nanoTime();
        for (int y = -64; y < 320; y += 16) {
            for (int x = 320; x <= 704; x += 16) for (int z = -704; z <= -320; z += 16) {
                AABB box = new AABB(x, y, z, x + 16, y + 16, z + 16);
                var out = cached ? CornerRender.drawnBox(v, box) : CornerRender.footprint(CornerRender.fan, v, box);
                if (out != null) sum += out.maxX + out.maxY;
            }
        }
        if (!Double.isFinite(sum) || sum == 0) throw new AssertionError("invalid visible bounds");
        return System.nanoTime() - start;
    }

    public static void main(String[] args) {
        int checks = 0;
        for (int gx : new int[]{-1, 1}) for (int gz : new int[]{-1, 1}) {
            for (int step : new int[]{-25, 0, 25}) {
                var view = new CornerFan.View(512, -512, gx, gz, 512 - gx * 32, -512 + step);
                for (int y = -64; y < 320; y += 16) {
                    for (int x = 320; x <= 704; x += 16) for (int z = -704; z <= -320; z += 16) {
                        AABB box = new AABB(x, y, z, x + 16, y + 16, z + 16);
                        var expected = CornerRender.footprint(CornerRender.fan, view, box);
                        var actual = CornerRender.drawnBox(view, box);
                        if (!Objects.equals(expected, actual))
                            throw new AssertionError(view + " " + box + " " + expected + " vs " + actual);
                        checks++;
                    }
                }
            }
        }
        System.out.println(checks + " corner section bounds matched");
        long[] original = new long[9], cached = new long[9];
        for (int i = 0; i < original.length; i++) {
            original[i] = frame(false, i);
            cached[i] = frame(true, i);
        }
        java.util.Arrays.sort(original);
        java.util.Arrays.sort(cached);
        System.out.printf("Median time for 15000 section bounds: %.2f ms original, %.2f ms cached%n",
                original[4] / 1e6, cached[4] / 1e6);
    }
}
