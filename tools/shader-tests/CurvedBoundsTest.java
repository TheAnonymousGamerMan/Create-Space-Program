package com.spacemod.client.globe;

import net.minecraft.world.phys.AABB;
import java.util.Arrays;
import com.spacemod.planet.CornerFan;
import com.spacemod.client.corner.CornerRender;

public class CurvedBoundsTest {
    private static AABB[] sections;
    private static int checks;
    private static volatile double checksum;

    private static boolean covers(AABB a, AABB b) {
        if (a == null || b == null) return a == b;
        return a.minX <= b.minX && a.minY <= b.minY && a.minZ <= b.minZ
                && a.maxX >= b.maxX && a.maxY >= b.maxY && a.maxZ >= b.maxZ;
    }

    private static void verify(AABB box, double x, double y, double z) {
        var expected = Curvature.computeBounds(box, x, y, z);
        var actual = Curvature.drawnBox(box, x, y, z);
        if (!covers(actual, expected) || !actual.equals(Curvature.sectionEnvelope(box, x, y, z)) || actual != Curvature.drawnBox(box, x, y, z))
            throw new AssertionError("Stale or uncached bounds for " + box);
        checks++;
    }

    private static long time(int mode, double x) {
        long start = System.nanoTime();
        double sum = 0;
        if (mode >= 2) Curvature.beginSectionScan(mode == 3);
        for (var box : sections) {
            sum += mode == 0 ? Curvature.computeBounds(box, x, 70, 3).minY
                    : Curvature.sectionBounds(box, null, x, 70, 3).minY();
        }
        if (mode >= 2) Curvature.endSectionScan();
        checksum = sum;
        return System.nanoTime() - start;
    }

    public static void main(String[] args) {
        Curvature.amount = 1;
        // Far corner (384,512) is exactly one radian at radius 640.
        Curvature.radius = 640;
        Curvature.height = 0;
        for (int sx : new int[]{-1, 1}) for (int sz : new int[]{-1, 1}) {
            for (double offset : new double[]{-1e-6, 0, 1e-6}) {
                verify(new AABB(sx * 368, 0, sz * 496, sx * 384, 16, sz * 512), offset, 0, 0);
            }
        }
        Curvature.radius = 652;
        Curvature.height = 7;
        for (int distance : new int[]{16, 20, 32, 12}) checkView(distance);
        var random = new java.util.Random(3291);
        for (int n = 0; n < 30000; n++) {
            Curvature.radius = 80 + random.nextInt(10000);
            Curvature.amount = random.nextFloat();
            Curvature.height = random.nextInt(3000) - 100;
            double x = random.nextDouble() * 1400 - 700, z = random.nextDouble() * 1400 - 700;
            double y = random.nextDouble() * 384 - 64;
            var b = new AABB(x,y,z,x+16,y+16,z+16);
            verify(b, .2, Curvature.height + 63.2, -.5);
        }
        Curvature.radius = 652;
        Curvature.amount = 1;
        Curvature.height = 7;
        checkView(32);
        benchmark();
    }

    private static void checkView(int distance) {
        Curvature.ensureSectionCapacity(distance);
        int width = 2 * distance + 1;
        sections = new AABB[width * width * 24];
        int edge = distance * 16;
        int i = 0;
        for (int y = -64; y < 320; y += 16)
            for (int x = -edge; x <= edge; x += 16)
                for (int z = -edge; z <= edge; z += 16)
                    sections[i++] = new AABB(x, y, z, x + 16, y + 16, z + 16);
        AABB[] previous = new AABB[sections.length];
        for (int n = 0; n < sections.length; n++) {
            verify(sections[n], 1, 70, 3);
            previous[n] = Curvature.drawnBox(sections[n], 1, 70, 3);
        }
        for (int n = 0; n < sections.length; n++)
            if (previous[n] != Curvature.drawnBox(sections[n], 1, 70, 3))
                throw new AssertionError("Section evicted at distance " + distance + ": " + sections[n]);
    }

    private static void scan(double x, AABB... boxes) {
        Curvature.beginSectionScan();
        for (var b : boxes) {
            if (!Curvature.drawnBox(b, x, 70, 3).equals(Curvature.sectionEnvelope(b, x, 70, 3)))
                throw new AssertionError("Stale ordered bounds");
        }
        Curvature.endSectionScan();
    }

    private static void benchmark() {
        AABB source = sections[0];
        AABB saved = Curvature.drawnBox(source, 1, 70, 3);
        var slot = Curvature.sectionBounds(source, null, 1, 70, 3);
        var moved = Curvature.sectionBounds(source, null, 2, 71, 4);
        if (slot != moved || !saved.equals(Curvature.sectionEnvelope(source, 1, 70, 3)))
            throw new AssertionError("Section storage was replaced or snapshot changed");
        AABB current = new AABB(moved.minX(), moved.minY(), moved.minZ(), moved.maxX(), moved.maxY(), moved.maxZ());
        if (!current.equals(Curvature.sectionEnvelope(source, 2, 71, 4)))
            throw new AssertionError("Incorrect frustum coordinates after moving");
        for (int gap : new int[]{1, -1, 1}) {
            var view = new CornerFan.View(0, 0, gap, -1, 1, 3);
            var same = new CornerFan.View(0, 0, gap, -1, 1, 3);
            for (var section : sections) {
                AABB flat = CornerRender.drawnBox(view, section);
                AABB expected = flat == null ? null : Curvature.computeBounds(flat, 1, 70, 3);
                var live = Curvature.sectionBounds(section, view, 1, 70, 3);
                if ((live == null) != (expected == null)) throw new AssertionError("Stale hidden section");
                AABB result = Curvature.visibleBounds(section, view, 1, 70, 3);
                AABB independent = flat == null ? null : Curvature.sectionEnvelope(flat, 1, 70, 3);
                if (!covers(result, expected) || !java.util.Objects.equals(result, independent))
                    throw new AssertionError("Stale corner projection");
                checks++;
            }
            var before = Curvature.cacheStats();
            Curvature.beginSectionScan();
            for (var section : sections) Curvature.visibleBounds(section, same, 1, 70, 3);
            Curvature.endSectionScan();
            if (Curvature.cacheStats().hits() - before.hits() != sections.length)
                throw new AssertionError("Uncached corner projection");
            Curvature.beginSectionScan(true);
            for (var section : sections) {
                AABB flat = CornerRender.drawnBox(view, section);
                AABB expected = flat == null ? null : Curvature.sectionEnvelope(flat, 1, 70, 3);
                if (!java.util.Objects.equals(expected, Curvature.visibleBounds(section, same, 1, 70, 3)))
                    throw new AssertionError("Incorrect streaming projection");
                checks++;
            }
            Curvature.endSectionScan();
            scan(1, source, sections[1], source);
        }
        verify(source, 1, 70, 3);
        long[] normal = new long[9], cached = new long[9], moving = new long[9], ordered = new long[9];
        long[] streaming = new long[normal.length];
        for (int j = 0; j < normal.length; j++) {
            double x = 1 + j * .27;
            normal[j] = time(0, x);
            moving[j] = time(1, x);
            double reference = checksum;
            cached[j] = time(1, x);
            if (reference != checksum) throw new AssertionError("changed bounds");
            time(2, x);
            long hits = Curvature.cacheStats().orderedHits();
            ordered[j] = time(2, x);
            if (reference != checksum || Curvature.cacheStats().orderedHits() - hits != sections.length)
                throw new AssertionError("Ordered scan missed or changed a section");
            streaming[j] = time(3, x);
            if (reference != checksum) throw new AssertionError("Streaming scan changed bounds");
        }
        Arrays.sort(streaming);
        System.out.printf("Moving scan per %d boxes: %.2f ms streaming%n", sections.length, streaming[4] / 1e6);
        Arrays.sort(normal);
        Arrays.sort(moving);
        Arrays.sort(cached);
        Arrays.sort(ordered);
        System.out.printf("Stationary rotation per %d boxes: %.2f ms indexed, %.2f ms ordered%n",
                sections.length, cached[4] / 1e6, ordered[4] / 1e6);
        AABB first = sections[0];
        scan(1, first, sections[1]);
        scan(1, first, sections[1]);
        scan(1, sections[1], first, sections[2]);
        scan(1, sections[1], first.move(65 * 16, 0, 0), first);
        scan(1, first, sections[1], sections[2]);
        scan(1.25, first, sections[1], sections[2]);
        verify(first.move(65 * 16, 0, 0), 1, 70, 3);
        verify(first, 1, 70, 3);
        verify(first, 1.001, 70, 3);
        verify(first, 1.001, 71, 3);
        verify(first, 1.001, 71, 4);
        Curvature.amount = 0.25f;
        verify(first, 1.001, 71, 4);
        Curvature.radius = 2608;
        verify(first, 1.001, 71, 4);
        Curvature.height = 500;
        verify(first, 1.001, 71, 4);
        Curvature.amount = 0;
        if (Curvature.drawnBox(first, 1, 70, 3) != first) throw new AssertionError("flat world");
        System.out.printf("%d curved bounds covered. Median per %d boxes %.2f ms sampled, %.2f ms moving, %.2f ms cached%n",
                checks, sections.length, normal[4] / 1e6, moving[4] / 1e6, cached[4] / 1e6);
    }
}
