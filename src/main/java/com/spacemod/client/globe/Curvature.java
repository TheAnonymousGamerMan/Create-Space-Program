package com.spacemod.client.globe;

import com.spacemod.planet.Planet;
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

    /**
     * Where a world box is drawn once bent (for frustum culling): bends a 3 x 3 x 2 grid of its
     * points and pads for the curve in between. Null never (a bent box is always somewhere).
     */
    @Nullable
    public static AABB drawnBox(AABB box, double camX, double camY, double camZ) {
        if (amount <= 0) return box;
        if (!(box.maxX - box.minX < 1e5 && box.maxY - box.minY < 1e5 && box.maxZ - box.minZ < 1e5)) return box; // "infinite" render boxes
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
        double[] b = new double[3];
        for (int i = 0; i <= 2; i++) {
            for (int j = 0; j <= 2; j++) {
                for (int k = 0; k <= 1; k++) {
                    double x = box.minX + (box.maxX - box.minX) * i / 2.0 - camX;
                    double z = box.minZ + (box.maxZ - box.minZ) * j / 2.0 - camZ;
                    double y = (k == 0 ? box.minY : box.maxY) - camY;
                    bendInto(x, y, z, b);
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
