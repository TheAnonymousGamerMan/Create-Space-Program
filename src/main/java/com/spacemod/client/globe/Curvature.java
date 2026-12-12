package com.spacemod.client.globe;

import com.spacemod.planet.Planet;
import com.spacemod.planet.CornerFan;
import com.spacemod.client.corner.CornerRender;
import com.spacemod.planet.Planets;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.AABB;

import javax.annotation.Nullable;

/**
 * Bends the real world into the planet's curve as you climb, so the terrain around you meets the
 * distant globe (GlobeRenderer) instead of ending in a flat disc. Purely visual: positions,
 * collisions, block picking and the simulation stay flat.
 *
 * <p>Every world vertex (terrain, water, entities, ships, particles, outlines) already passes
 * through the vertex shaders' {@code spacemod_warp} (ShaderPatch); this adds the curve there. A
 * point at horizontal distance s from the camera and height h above sea level is drawn where it
 * would be on a sphere of radius R: at angle s / R round from the point under the camera, at
 * radius R + h (near the camera the angle is measured at the point's own height instead, fading
 * out beyond about 50-100 blocks, so things around you at altitude, like your ship, keep their size). The globe is that same sphere (centre R + camera height straight below), so fully
 * bent terrain lies on the globe's surface. The bend is blended in with the camera's height over
 * curveStartY .. curveEndY (by default the band where the globe fades in), from groundCurve on the
 * ground (Dec 10: by default the true curve there too, so a small world looks small; it was flat as
 * vanilla), and exact by the time the globe is fully shown.
 */
public final class Curvature {
    private Curvature() {}

    private static final double NEAR = 96.0;

    /**
     * Terrain edge fade (flat horizontal distance from the camera, blocks): from fadeStart the
     * terrain dissolves until nothing is left at fadeEnd, so the globe behind shows through. Only
     * while the globe is drawn; tightens from the very edge to 60..95% of render distance as the
     * globe fades in. fadeEnd <= fadeStart = off.
     */
    public static float fadeStart, fadeEnd;

    /** This frame's blend (0 = flat, 1 = the true sphere), planet radius and camera height above sea level. */
    public static float amount, radius = 1, height;

    /** Once per frame, before the level is drawn. */
    public static void beginFrame(double camY) {
        amount = 0;
        reachDown = false;
        fadeStart = fadeEnd = 0;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        boolean enabled;
        double a, b;
        try {
            enabled = GlobeConfig.CURVATURE.get();
            a = GlobeConfig.CURVE_START_Y.get();
            b = Math.max(a + 1, GlobeConfig.CURVE_END_Y.get());
        } catch (IllegalStateException e) {
            return; // config not loaded yet
        }
        if (!enabled) return;
        Planet p = Planets.round(mc.level.dimension());
        if (p == null) return;
        reachDown = true;
        minBuildY = mc.level.getMinBuildHeight();
        float globe = GlobeConfig.ENABLED.get() && GlobeClient.anyTexture() ? GlobeRenderer.alpha(camY) : 0f;
        updateReach(mc);
        if (globe > 0) {
            float dr = reach;
            fadeStart = dr * (1.0f - 0.4f * globe);
            fadeEnd = dr * (1.05f - 0.1f * globe);
        }
        double t = Math.max(0.0, Math.min(1.0, (camY - a) / (b - a)));
        // on the ground too (Dec 10: "the planet only curves when you go high and has a false
        // representation of size on a small planet"): at least groundCurve of the true curve
        double ground;
        try { ground = GlobeConfig.GROUND_CURVE.get(); } catch (IllegalStateException e) { ground = 0; }
        amount = (float) Math.max(ground, t * t * (3 - 2 * t));
        radius = (float) p.radius();
        height = (float) (camY - mc.level.getSeaLevel());
    }

    /**
     * How far (blocks) the real chunks around the camera really reach: the render distance, or less
     * when the server sends fewer (above spaceViewY it sends 3 chunks, Nov 29: the terrain then ended
     * in a hard square inside the edge fade, which was set for the full render distance). Measured
     * along the four axes from the camera's chunk (the furthest of them, so a row still arriving
     * ahead of a fast craft doesn't pull it in), eased over about half a second.
     */
    public static float reach = 128f;
    private static long reachAt;

    private static void updateReach(Minecraft mc) {
        int rd = mc.options.getEffectiveRenderDistance();
        ensureSectionCapacity(rd);
        var cam = mc.gameRenderer.getMainCamera();
        int cx = net.minecraft.core.SectionPos.blockToSectionCoord(cam.getPosition().x), cz = net.minecraft.core.SectionPos.blockToSectionCoord(cam.getPosition().z);
        var src = mc.level.getChunkSource();
        int best = 0;
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] d : dirs) {
            int k = 0;
            while (k < rd && src.hasChunk(cx + d[0] * (k + 1), cz + d[1] * (k + 1))) k++;
            best = Math.max(best, k);
        }
        float target = Math.min(rd * 16f, (best + 0.5f) * 16f);
        long now = System.nanoTime();
        float dt = reachAt == 0 ? 1f : Math.min(1f, (now - reachAt) / 1e9f);
        reachAt = now;
        reach += (target - reach) * Math.min(1f, dt * 2.5f);
        if (Math.abs(reach - target) > rd * 16f) reach = target;
    }

    /** Whether the world below should stay drawn however high the camera is (round planet, curvature on). */
    private static volatile boolean reachDown;
    private static volatile int minBuildY = -64;

    /**
     * Sections the vertical render limit should reach (SectionOcclusionGraphMixin): down to the
     * bottom of the world below a camera at block Y cameraY, or 0 to leave vanilla's limit.
     */
    public static int verticalReachSections(int cameraY) {
        if (!reachDown) return 0;
        return Math.max(0, (cameraY - minBuildY) / 16 + 2);
    }

    public static boolean on() {
        return amount > 0;
    }

    /** Where a camera-relative point is drawn (the same formula as the shader's spacemod_curve). */
    public static double[] bend(double x, double y, double z) {
        double[] out = new double[3];
        bendInto(x, y, z, out);
        return out;
    }

    private static void bendInto(double x, double y, double z, double[] out) {
        double s = Math.hypot(x, z);
        bendInto(x, y, z, s, out);
    }

    private static void bendInto(double x, double y, double z, double s, double[] out) {
        if (amount <= 0 || s < 1e-4) {
            out[0] = x;
            out[1] = y;
            out[2] = z;
            return;
        }
        double h = y + height; // above sea level
        // arc angle measured at sea level far away (ground lands on the globe), at the point's own
        // height near the camera (no stretching around you), fading out beyond about NEAR = 96 blocks
        double q = s * s / (NEAR * NEAR);
        double th = Math.min(s / (radius + h / (1 + q * q)), 3.0);
        double rr = radius + h;
        double k = rr * Math.sin(th) / s;
        double h2 = Math.sin(0.5 * th);
        double cx = x * k, cz = z * k, cy = y * Math.cos(th) - (radius + height) * 2 * h2 * h2;
        out[0] = x + (cx - x) * amount;
        out[1] = y + (cy - y) * amount;
        out[2] = z + (cz - z) * amount;
    }

    // Camera rotation changes the frustum planes but not the bent world-space
    // bounds. Cache only section cubes. The caller still tests visibility each turn.
    private static final ThreadLocal<SectionBounds> SECTIONS = ThreadLocal.withInitial(() -> new SectionBounds(33));

    // Vanilla walks an insertion-ordered graph. For steady camera positions
    // the next scan usually visits the same immutable boxes in the same order.
    public static void beginSectionScan() {
        beginSectionScan(false);
    }

    public static void beginSectionScan(boolean moving) {
        SectionBounds cache = SECTIONS.get();
        cache.streaming = moving;
        cache.cursor = moving ? -1 : 0;
    }

    public static void endSectionScan() {
        SectionBounds cache = SECTIONS.get();
        cache.cursor = -1;
        cache.streaming = false;
    }

    // Grow only when needed so brief changes in server distance don't churn arrays.
    // Cap the allocation at 32 chunks. Larger views still check full box equality.
    static void ensureSectionCapacity(int distance) {
        int width = 2 * Math.min(32, distance) + 1;
        if (width > SECTIONS.get().width) SECTIONS.set(new SectionBounds(width));
    }

    public record CacheStats(long hits, long misses, long conflicts, long cameraChanges, long projectionChanges, long orderedHits) {}
    private static final ThreadLocal<Counters> COUNTERS = ThreadLocal.withInitial(Counters::new);
    private static final class Counters {
        long hits, misses, conflicts, cameraChanges, projectionChanges, orderedHits;
    }

    public static CacheStats cacheStats() {
        Counters c = COUNTERS.get();
        return new CacheStats(c.hits, c.misses, c.conflicts, c.cameraChanges, c.projectionChanges, c.orderedHits);
    }

    /** Thread-local section result. Read immediately, before the next visibility query. */
    public static final class SectionBox {
        private double x0, y0, z0, x1, y1, z1;
        private AABB snapshot;

        private SectionBox() {}

        public double minX() { return x0; }
        public double minY() { return y0; }
        public double minZ() { return z0; }
        public double maxX() { return x1; }
        public double maxY() { return y1; }
        public double maxZ() { return z1; }

        private void set(double x0, double y0, double z0, double x1, double y1, double z1) {
            this.x0 = x0;
            this.y0 = y0;
            this.z0 = z0;
            this.x1 = x1;
            this.y1 = y1;
            this.z1 = z1;
            snapshot = null;
        }

        private AABB snapshot() {
            if (snapshot == null) snapshot = new AABB(x0, y0, z0, x1, y1, z1);
            return snapshot;
        }
    }

    private static final class SectionBounds {
        private final Counters counts = COUNTERS.get();
        private CornerFan.View view;
        private CornerFan profile;
        private final int width;
        private final AABB[] inputs;
        private final SectionBox[] outputs;
        private final long[] stamps;
        private final Column[] columns;
        private final AABB[] scanInputs;
        private final SectionBox[] scanOutputs;
        private final SectionBox scratch = new SectionBox();
        private boolean streaming;
        private int cursor = -1, valid;

        SectionBounds(int width) {
            this.width = width;
            columns = new Column[width * width];
            int size = width * width * 32;
            inputs = new AABB[size];
            outputs = new SectionBox[size];
            scanInputs = new AABB[size];
            scanOutputs = new SectionBox[size];
            stamps = new long[size];
        }

        private long stamp = 1;
        private double x, y, z;
        private float blend, planetRadius, altitude;

        @Nullable
        SectionBox get(AABB source, @Nullable CornerFan.View next, double cx, double cy, double cz) {
            CornerFan nextProfile = next == null ? null : CornerRender.fan;
            boolean moved = cx != x || cy != y || cz != z;
            boolean changed = blend != amount || radius != planetRadius || altitude != height
                    || profile != nextProfile || !java.util.Objects.equals(view, next);
            if (moved || changed) {
                if (moved) counts.cameraChanges++;
                if (changed) counts.projectionChanges++;
                x = cx;
                y = cy;
                z = cz;
                view = next;
                profile = nextProfile;
                blend = amount;
                planetRadius = radius;
                altitude = height;
                stamp++;
                valid = 0;
                cursor = -1;
            } else if (view != next) {
                // Equal records are recreated each frame. Compare by identity
                // after the first section instead of repeating the value check.
                view = next;
            }
            int index = cursor;
            if (index >= 0) {
                cursor = index + 1 < scanInputs.length ? index + 1 : -1;
                if (index < valid && scanInputs[index] == source) {
                    counts.hits++;
                    counts.orderedHits++;
                    return scanOutputs[index];
                }
            }
            int column = Math.floorMod((int) source.minX >> 4, width)
                    + width * Math.floorMod((int) source.minZ >> 4, width);
            // In a moving frustum the next frame will invalidate every entry.
            // Reuse one output instead of writing thousands of scattered slots.
            if (streaming) {
                counts.misses++;
                Column bounds = prepareColumn(column, source, next, cx, cz);
                if (bounds.flat == null) return null;
                bounds.project(source, cx, cy, cz, scratch);
                return scratch;
            }
            int slot = column + columns.length * (((int) source.minY >> 4) & 31);
            if (stamps[slot] == stamp) {
                if (source == inputs[slot] || source.equals(inputs[slot])) {
                    counts.hits++;
                    if (index >= 0) {
                        scanInputs[index] = source;
                        scanOutputs[index] = outputs[slot];
                        valid = Math.max(valid, index + 1);
                    }
                    return outputs[slot];
                }
                counts.conflicts++;
                // Reusing this slot mutates its SectionBox. Drop every saved
                // reference before that happens, including outside a scan.
                valid = 0;
                cursor = -1;
            }
            // A missing section must not create a hole in the valid prefix.
            if (index >= 0) cursor = -1;
            counts.misses++;
            Column bounds = prepareColumn(column, source, next, cx, cz);
            SectionBox result = outputs[slot];
            if (bounds.flat == null) {
                result = null;
            } else {
                if (result == null) result = new SectionBox();
                bounds.project(source, cx, cy, cz, result);
            }
            inputs[slot] = source;
            outputs[slot] = result;
            stamps[slot] = stamp;
            return result;
        }

        private Column prepareColumn(int column, AABB source, @Nullable CornerFan.View next, double cx, double cz) {
            Column bounds = columns[column];
            if (bounds == null) columns[column] = bounds = new Column();
            if (bounds.stamp != stamp || bounds.minX != source.minX || bounds.minZ != source.minZ
                    || bounds.maxX != source.maxX || bounds.maxZ != source.maxZ) {
                bounds.stamp = stamp;
                bounds.minX = source.minX;
                bounds.minZ = source.minZ;
                bounds.maxX = source.maxX;
                bounds.maxZ = source.maxZ;
                bounds.prepare(next == null ? source : CornerRender.columnFootprint(next, source), cx, cz);
            }
            return bounds;
        }
    }

    /**
     * Bounds for frustum culling. Sections use a conservative envelope where possible.
     * Other boxes use the padded 3 x 3 x 2 sample grid.
     */
    @Nullable
    public static AABB drawnBox(AABB box, double camX, double camY, double camZ) {
        return visibleBounds(box, null, camX, camY, camZ);
    }

    public static boolean isSection(AABB box) {
        return box.maxX - box.minX == 16 && box.maxY - box.minY == 16 && box.maxZ - box.minZ == 16;
    }

    /** For curved sections only. A hidden section returns null. */
    @Nullable
    public static SectionBox sectionBounds(AABB box, @Nullable CornerFan.View view, double x, double y, double z) {
        return SECTIONS.get().get(box, view, x, y, z);
    }

    // Cache the complete transformation, including hidden sections. The frustum
    // planes are still tested on every turn. A changed fan invalidates the view.
    @Nullable
    public static AABB visibleBounds(AABB source, @Nullable CornerFan.View view, double camX, double camY, double camZ) {
        if (amount > 0 && isSection(source)) {
            SectionBox result = sectionBounds(source, view, camX, camY, camZ);
            return result == null ? null : result.snapshot();
        }
        AABB box = view == null ? source : CornerRender.drawnBox(view, source);
        if (box == null || amount <= 0) return box;
        if (!(box.maxX - box.minX < 1e5 && box.maxY - box.minY < 1e5 && box.maxZ - box.minZ < 1e5)) return box;
        return computeBounds(box, camX, camY, camZ);
    }

    // Enclose the entire bent section using ranges for distance and altitude.
    // Walking invalidates the cache every frame, so avoid 18 point projections
    // per section. Keep the sampled path for singular and angle-clamped cases.
    static AABB sectionEnvelope(AABB box, double cx, double cy, double cz) {
        Column column = new Column();
        column.prepare(box, cx, cz);
        SectionBox result = new SectionBox();
        column.project(box, cx, cy, cz, result);
        return result.snapshot();
    }

    // All sections in one column share the corner warp and the horizontal
    // distances for this camera. Keep vertical projection specific to each Y.
    private static final class Column {
        long stamp;
        double minX, minZ, maxX, maxZ;
        AABB flat;
        double x0, x1, z0, z1, near2, near, far, f0, f1, pad;

        void prepare(@Nullable AABB box, double cx, double cz) {
            flat = box;
            if (box == null) return;
            x0 = box.minX - cx;
            x1 = box.maxX - cx;
            z0 = box.minZ - cz;
            z1 = box.maxZ - cz;
            double dx = Math.max(0, Math.max(x0, -x1)), dz = Math.max(0, Math.max(z0, -z1));
            near2 = dx * dx + dz * dz;
            double far2 = Math.max(x0 * x0, x1 * x1) + Math.max(z0 * z0, z1 * z1);
            near = Math.sqrt(near2);
            far = Math.sqrt(far2);
            double q0 = near2 / (NEAR * NEAR), q1 = far2 / (NEAR * NEAR);
            f0 = 1 / (1 + q1 * q1);
            f1 = 1 / (1 + q0 * q0);
            double size = Math.max(box.maxX - box.minX, box.maxZ - box.minZ);
            pad = 1.00001 + size * size / (8.0 * radius);
        }

        private void sample(AABB box, double cx, double cy, double cz, SectionBox result) {
            AABB b = computeBounds(new AABB(flat.minX, box.minY, flat.minZ, flat.maxX, box.maxY, flat.maxZ), cx, cy, cz);
            result.set(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ);
        }

        void project(AABB box, double cx, double cy, double cz, SectionBox result) {
            double y0 = box.minY - cy, y1 = box.maxY - cy;
            double h0 = y0 + height, h1 = y1 + height;
            double r = radius, origin = radius + height;
            if (near2 < 1e-8 || r + h0 <= 0 || origin + y0 <= 0 || amount < 0 || amount > 1) {
                sample(box, cx, cy, cz, result);
                return;
            }

            double lo = near / (r + h1 * (h1 >= 0 ? f1 : f0));
            double hi = far / (r + h0 * (h0 >= 0 ? f0 : f1));
            if (!(hi < 3 && lo > 0)) {
                sample(box, cx, cy, cz, result);
                return;
            }

            // Horizontal scale is (r+h)/(r+h*f) times sin(theta)/theta.
            // The ratio increases with h, and sinc decreases through this angle range.
            double s0, s1, c0, c1;
            if (hi <= 1.0) {
                // Alternating series on [0,1]. Stop after the negative term for
                // lower bounds and the positive term for upper bounds. Round
                // outward to cover floating-point evaluation error.
                double a = hi * hi, b = lo * lo;
                s0 = sincUpper(a) - a*a*a*a*a / 39916800.0 - 1e-14;
                s1 = sincUpper(b) + 1e-14;
                c0 = cosUpper(a) - a*a*a*a*a / 3628800.0 - 1e-14;
                c1 = cosUpper(b) + 1e-14;
            } else {
                s0 = Math.sin(hi) / hi;
                s1 = Math.sin(lo) / lo;
                c0 = Math.cos(hi);
                c1 = Math.cos(lo);
            }
            double k0 = (r + h0) / (r + h0 * (h0 >= 0 ? f1 : f0)) * s0;
            double k1 = (r + h1) / (r + h1 * (h1 >= 0 ? f0 : f1)) * s1;
            k0 = 1 + amount * (k0 - 1);
            k1 = 1 + amount * (k1 - 1);
            // The bent vertical coordinate is (y + origin) * cos(theta) - origin.
            double low = (origin + (c0 >= 0 ? y0 : y1)) * c0 - origin;
            double high = (origin + (c1 >= 0 ? y1 : y0)) * c1 - origin;
            result.set(cx + x0 * (x0 < 0 ? k1 : k0) - pad, cy + y0 + amount * (low - y0) - pad,
                    cz + z0 * (z0 < 0 ? k1 : k0) - pad, cx + x1 * (x1 < 0 ? k0 : k1) + pad,
                    cy + y1 + amount * (high - y1) + pad, cz + z1 * (z1 < 0 ? k0 : k1) + pad);
        }
    }

    private static double sincUpper(double q) {
        return 1 + q * (-1.0/6 + q * (1.0/120 + q * (-1.0/5040 + q * (1.0/362880))));
    }

    private static double cosUpper(double q) {
        return 1 + q * (-1.0/2 + q * (1.0/24 + q * (-1.0/720 + q * (1.0/40320))));
    }

    static AABB computeBounds(AABB box, double camX, double camY, double camZ) {
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
        double[] b = new double[3];
        for (int i = 0; i <= 2; i++) {
            for (int j = 0; j <= 2; j++) {
                double x = box.minX + (box.maxX - box.minX) * i / 2.0 - camX;
                double z = box.minZ + (box.maxZ - box.minZ) * j / 2.0 - camZ;
                double distance = Math.hypot(x, z);
                for (int k = 0; k <= 1; k++) {
                    double y = (k == 0 ? box.minY : box.maxY) - camY;
                    bendInto(x, y, z, distance, b);
                    minX = Math.min(minX, b[0]);
                    maxX = Math.max(maxX, b[0]);
                    minY = Math.min(minY, b[1]);
                    maxY = Math.max(maxY, b[1]);
                    minZ = Math.min(minZ, b[2]);
                    maxZ = Math.max(maxZ, b[2]);
                }
            }
        }
        double size = Math.max(box.maxX - box.minX, box.maxZ - box.minZ);
        double pad = 1.0 + size * size / (8.0 * radius); // the curve's sag between samples
        return new AABB(minX + camX - pad, minY + camY - pad, minZ + camZ - pad, maxX + camX + pad, maxY + camY + pad, maxZ + camZ + pad);
    }
}
