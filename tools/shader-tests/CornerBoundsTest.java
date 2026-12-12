package com.spacemod.client.corner;

import com.spacemod.planet.CornerFan;
import net.minecraft.world.phys.AABB;
import java.util.Objects;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;

/** Compare cached and reference culling for every section of a distance-12 view. */
public class CornerBoundsTest {
    // Timing is diagnostic only. Use a new view for every frame to include invalidation.
    private static long frame(boolean cached, int step, int radius) {
        var v = new CornerFan.View(512, -512, 1, -1, 490, -510 + step);
        double sum = 0;
        long start = System.nanoTime();
        for (int y = -64; y < 320; y += 16) {
            for (int x = 512-radius; x <= 512+radius; x += 16) for (int z = -512-radius; z <= -512+radius; z += 16) {
                AABB box = new AABB(x, y, z, x + 16, y + 16, z + 16);
                var out = cached ? CornerRender.drawnBox(v, box) : CornerRender.footprint(CornerRender.fan, v, box);
                if (out != null) sum += out.maxX + out.maxY;
            }
        }
        if (!Double.isFinite(sum) || sum == 0) throw new AssertionError("invalid visible bounds");
        return System.nanoTime() - start;
    }

    private static void testTerrainLists() {
        var visible = new ObjectArrayList<>(java.util.List.of(1, 2, 3, 4, 5));
        var terrain = new TerrainSections<Integer>();
        terrain.collect(visible, n -> n % 2 == 0);
        if (!terrain.matches(visible) || !terrain.drawList().equals(java.util.List.of(2, 4))
                || !visible.equals(java.util.List.of(1, 2, 3, 4, 5)))
            throw new AssertionError("Terrain selection changed the order or source list");
        var reverse = terrain.drawList().listIterator(terrain.drawList().size());
        if (reverse.previous() != 4 || reverse.previous() != 2 || reverse.hasPrevious())
            throw new AssertionError("Translucent draw order changed");
        visible.add(6);
        if (terrain.matches(visible)) throw new AssertionError("Missed visibility update");
        terrain.collect(visible, n -> false);
        if (!terrain.matches(visible) || !terrain.drawList().isEmpty())
            throw new AssertionError("Empty terrain pass retained sections");
        terrain.clear();
        if (terrain.matches(visible)) throw new AssertionError("Stale frame");
        terrain.collect(visible, n -> true);
        if (!terrain.drawList().equals(visible)) throw new AssertionError("New meshes missing");
        var dirty = new java.util.HashSet<>(java.util.List.of(1, 3));
        terrain.collect(visible, dirty::contains);
        dirty.remove(1);
        dirty.add(6);
        terrain.collect(visible, dirty::contains);
        if (!terrain.drawList().equals(java.util.List.of(3, 6)))
            throw new AssertionError("Dirty candidates did not refresh for unchanged visible list");
    }

    public static void main(String[] args) {
        var light = new ColumnLighting();
        var engine = new Object();
        for (int pass = 0; pass < 2; pass++) {
            light.reset();
            for (int y = -4; y < 20; y++) for (int x = -32; x <= 32; x++) for (int z = -32; z <= 32; z++) {
                boolean ready = ((x + z + pass) & 1) == 0;
                byte state = light.lookup(engine, x, z);
                if (y == -4) {
                    if (state != ColumnLighting.UNKNOWN) throw new AssertionError("Stale lighting across passes");
                    light.store(x, z, ready);
                } else if (state != (ready ? ColumnLighting.READY : ColumnLighting.WAITING))
                    throw new AssertionError("Wrong column lighting");
            }
            if (light.hits() != 65 * 65 * 23 || light.checks() != 65 * 65 * 24)
                throw new AssertionError("Lighting reuse count");
        }
        if (light.lookup(engine, 65, 0) != ColumnLighting.UNKNOWN
                || light.lookup(new Object(), 0, 0) != ColumnLighting.UNKNOWN)
            throw new AssertionError("Reused lighting across a slot collision or engine change");
        testTerrainLists();
        int checks = 0;
        var grid = new CornerFan.GridAngles();
        for (int gx : new int[]{-1, 1}) for (int gz : new int[]{-1, 1}) {
            for (int step : new int[]{-25, 0, 25}) {
                var view = new CornerFan.View(512, -512, gx, gz, 512 - gx * 32, -512 + step);
                var projection = CornerRender.fan.new Projection(view, grid);
                double[] point = new double[2];
                for (double dx : new double[]{-1028, -1024, -0.5, 0, 1024, 1028}) {
                    for (double dz : new double[]{-1024, 0, 0.25, 1024}) {
                        double x = view.apexX() + dx, z = view.apexZ() + dz;
                        projection.warp(x, z, point);
                        if (!java.util.Arrays.equals(point, CornerRender.fan.warp(view, x, z)))
                            throw new AssertionError("Grid boundary mismatch at " + x + ", " + z);
                    }
                }
                for (int x = 320; x <= 704; x += 4) for (int z = -704; z <= -320; z += 4) {
                    projection.warp(x, z, point);
                    if (!java.util.Arrays.equals(point, CornerRender.fan.warp(view, x, z)))
                        throw new AssertionError("Corner sample changed at " + x + ", " + z);
                }
                for (int y = -64; y < 320; y += 16) {
                    for (int x = 320; x <= 704; x += 16) for (int z = -704; z <= -320; z += 16) {
                        AABB box = new AABB(x, y, z, x + 16, y + 16, z + 16);
                        var expected = CornerRender.footprint(CornerRender.fan, view, box);
                        var flat = CornerRender.columnFootprint(view, box);
                        var tested = flat == null ? null : new AABB(flat.minX, box.minY, flat.minZ, flat.maxX, box.maxY, flat.maxZ);
                        if (!Objects.equals(expected, tested))
                            throw new AssertionError("Wrong column or height for " + box);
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
            original[i] = frame(false, i, 192);
            cached[i] = frame(true, i, 192);
        }
        java.util.Arrays.sort(original);
        java.util.Arrays.sort(cached);
        System.out.printf("Median time for 15000 section bounds: %.2f ms original, %.2f ms cached%n",
                original[4] / 1e6, cached[4] / 1e6);
        for (int i = 0; i < cached.length; i++) cached[i] = frame(true, i, 512);
        java.util.Arrays.sort(cached);
        System.out.printf("Moving corner view at distance 32: %.2f ms%n", cached[4] / 1e6);
    }
}
