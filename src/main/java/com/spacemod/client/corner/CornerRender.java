package com.spacemod.client.corner;

import com.spacemod.planet.Atlas;
import com.spacemod.planet.Chart;
import com.spacemod.planet.CornerFan;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.planet.TruePosition;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import javax.annotation.Nullable;

/**
 * Per-frame state for drawing the active cube corner as a continuous fan (see {@link CornerFan}).
 * The client world (blocks, entities, collision) is unchanged; only drawing is bent, by the
 * patched world shaders ({@link ShaderPatch}), plus culling and picking that follow the bend.
 */
public final class CornerRender {
    private CornerRender() {}

    /**
     * True if the last frame was drawn with a fan. Kept between frames: section visibility is
     * also worked out on a background thread. Draws outside the level (GUI, held items) are left
     * alone because they don't use the world view matrix (FanUniforms).
     */
    public static volatile boolean active;
    /** The fan of the last frame (eye = camera), valid while active. */
    @Nullable public static volatile CornerFan.View view;
    public static volatile CornerFan fan = new CornerFan(50);
    /** The world view matrix of this frame: only draws using it are bent. */
    public static final Matrix4f viewMatrix = new Matrix4f();
    /** True only while LevelRenderer.renderLevel runs: draws after it (held items, GUI) are never bent. */
    public static boolean inLevel;
    /** This frame's world projection matrix. */
    public static final Matrix4f projMatrix = new Matrix4f();
    public static double camX, camY, camZ;
    private static double lastAngle = Double.NaN;
    /** Within this distance of the corner point the fan stops following the player's angle. */
    public static final double FREEZE = 2.5;
    /** Direction (client, unit) from the corner the fan is centred on. */
    private static double centreX = Double.NaN, centreZ = Double.NaN;
    /** Tests: draw the old way (duplicated quadrant + divider) for comparison shots. */
    public static volatile boolean forceOff;
    private static boolean wasActive;

    /** The fan for the player right now (also used outside rendering, e.g. picking), or null. */
    @Nullable
    public static CornerFan.View currentView(double eyeX, double eyeZ) {
        if (!enabled() || forceOff) return null;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return null;
        Planet planet = Planets.round(mc.level.dimension());
        TruePosition t = TruePosition.fresh();
        if (planet == null || t == null) return null;
        Chart chart = predictedChart(t, Atlas.of(planet.circumference()), eyeX, eyeZ);
        if (chart == null) return null;
        double[] apex = chart.cornerClient();
        int[] gap = chart.gapClient();
        if (apex == null || gap == null) return null;
        CornerFan.View v = new CornerFan.View(apex[0], apex[1], gap[0], gap[1], eyeX, eyeZ);
        // The chart arrives every few ticks; just after crossing it can lag behind the player.
        if (CornerFan.inGap(v, eyeX, eyeZ)) return null;
        // Right at the corner point a tiny step swings the player's angle round it (and with it
        // the whole fan): keep the fan centred where it was while within FREEZE blocks.
        double r = Math.hypot(eyeX - apex[0], eyeZ - apex[1]);
        if (r >= FREEZE || Double.isNaN(centreX)) {
            if (r > 1e-6) {
                centreX = (eyeX - apex[0]) / r;
                centreZ = (eyeZ - apex[1]) / r;
            }
        } else {
            double vx = apex[0] + centreX * FREEZE, vz = apex[1] + centreZ * FREEZE;
            CornerFan.View frozen = new CornerFan.View(apex[0], apex[1], gap[0], gap[1], vx, vz);
            if (!CornerFan.inGap(frozen, vx, vz)) v = frozen;
        }
        double d = Math.hypot(eyeX - apex[0], eyeZ - apex[1]);
        // Off once the stretched sector (at least d*sin(a0) away) is beyond what is drawn.
        double drawn = mc.options.getEffectiveRenderDistance() * 16.0 + 48.0;
        if (d * Math.sin(Math.min(fan.a0, Math.PI / 2)) > drawn) return null;
        return v;
    }

    /**
     * The view as the server will have it once it has seen the player's latest position: the
     * last view received, moved on with the same (deterministic) update the server runs. The
     * received one lags a tick or two behind the player, which right at a corner put the player
     * in the face-less quadrant for a few frames and switched the fan off.
     */
    @Nullable
    static Chart predictedChart(TruePosition t, Atlas atlas, double x, double z) {
        Chart chart = t.chart(atlas); // a new object each call
        if (chart == null) return null;
        // Use the server's own view (it is what chunks and mobs are laid out in) unless it puts
        // the player in its face-less quadrant, which only happens for the tick or two it lags.
        double[] apex = chart.cornerClient();
        int[] gap = chart.gapClient();
        if (apex == null || gap == null
                || !CornerFan.inGap(new CornerFan.View(apex[0], apex[1], gap[0], gap[1], x, z), x, z)) {
            return chart;
        }
        predictedFrames++;
        chart.update(x, z);
        return chart;
    }

    private static int predictedFrames;

    public static boolean enabled() {
        try {
            return CornerConfig.SEAMLESS.get();
        } catch (IllegalStateException e) {
            return true; // config not loaded yet
        }
    }

    public static void beginFrame(Camera camera, Matrix4f frustumMatrix, Matrix4f projectionMatrix) {
        projMatrix.set(projectionMatrix);
        double angle = configAngle();
        if (angle != lastAngle) {
            fan = new CornerFan(angle);
            lastAngle = angle;
        }
        Vec3 c = camera.getPosition();
        camX = c.x;
        camY = c.y;
        camZ = c.z;
        com.spacemod.client.globe.Curvature.beginFrame(c.y);
        viewMatrix.set(frustumMatrix);
        inLevel = true;
        view = currentView(c.x, c.z);
        active = view != null;
        diagnose(c.x, c.z);
        Minecraft mc = Minecraft.getInstance();
        if (active != wasActive) {
            wasActive = active;
            // refreshVisibility handles activation, including the first edge rebuild.
            if (!active) {
                mc.levelRenderer.needsUpdate();
                remeshEdges(mc, lastView);
            }
        }
        if (view != null) lastView = view;
        refreshVisibility(mc);
    }

    // ---- keeping vanilla's list of visible sections in step with the fan
    private static double lastApexX = Double.NaN, lastApexZ, lastTheta = Double.NaN;
    private static int lastGapX, lastGapZ;

    /**
     * Vanilla re-checks which sections are on screen only when the camera turns or its section
     * graph changes. The fan moves where sections are drawn as the player moves round the
     * corner, and the gap quadrant moves when the view changes face: re-check then too, or a
     * whole quadrant can stay missing until the camera turns.
     */
    private static void refreshVisibility(Minecraft mc) {
        CornerFan.View v = view;
        if (v == null) {
            lastApexX = Double.NaN;
            return;
        }
        boolean corner = v.apexX() != lastApexX || v.apexZ() != lastApexZ || v.gapX() != lastGapX || v.gapZ() != lastGapZ;
        double theta = CornerFan.realAngle(v, v.eyeX(), v.eyeZ());
        if (corner) {
            mc.levelRenderer.needsUpdate();
            remeshEdges(mc, v);
        }
        if (corner || Double.isNaN(lastTheta) || Math.abs(theta - lastTheta) > Math.toRadians(0.25)) {
            ((com.spacemod.mixin.client.LevelRendererAccessor) mc.levelRenderer).spacemod$setPrevCamRotX(Double.NaN);
            lastTheta = theta;
        }
        lastApexX = v.apexX();
        lastApexZ = v.apexZ();
        lastGapX = v.gapX();
        lastGapZ = v.gapZ();
    }

    @Nullable private static CornerFan.View lastView;

    /** Re-mesh the blocks along both of the gap's edges (their neighbours across it change, see GapMirror). */
    private static void remeshEdges(Minecraft mc, @Nullable CornerFan.View v) {
        if (v == null || mc.level == null) return;
        int ax = (int) Math.round(v.apexX()), az = (int) Math.round(v.apexZ()), len = 112;
        int x1 = ax + v.gapX() * len, z1 = az + v.gapZ() * len;
        // setBlocksDirty loops over every block and expands its box by one.
        // Mark exactly the same section columns once, including that padding.
        for (int x = (Math.min(ax, x1) - 2) >> 4; x <= (Math.max(ax, x1) + 2) >> 4; x++) {
            for (int z = (Math.min(az, z1) - 2) >> 4; z <= (Math.max(az, z1) + 2) >> 4; z++) {
                if (x != (ax >> 4) && x != (ax >> 4) - 1 && z != (az >> 4) && z != (az >> 4) - 1) continue;
                for (int y = mc.level.getMinSection(); y < mc.level.getMaxSection(); y++)
                    mc.levelRenderer.setSectionDirty(x, y, z);
            }
        }
    }

    /**
     * A block changed: if it sits along one of the gap's edges, the blocks along the other edge
     * at the same distance from the corner have it as their neighbour across the glue (GapMirror).
     */
    public static void blockChanged(net.minecraft.core.BlockPos pos) {
        CornerFan.View v = active ? view : null;
        Minecraft mc = Minecraft.getInstance();
        if (v == null || mc.level == null) return;
        int ax = (int) Math.round(v.apexX()), az = (int) Math.round(v.apexZ());
        int dx = pos.getX() - ax, dz = pos.getZ() - az, y = pos.getY();
        boolean alongX = (dz == 0 || dz == -1) && Integer.signum(dx) * v.gapX() >= 0; // next to the x-ray
        boolean alongZ = (dx == 0 || dx == -1) && Integer.signum(dz) * v.gapZ() >= 0; // next to the z-ray
        if (alongX) {
            // Rotate the block centre just as GapMirror does. Only its counterpart
            // and direct neighbours need rebuilding, not every block back to the apex.
            int z = az + (int) Math.floor(v.gapZ() * Math.abs(dx + 0.5));
            mc.levelRenderer.setBlocksDirty(ax - 2, y - 1, z - 1, ax + 1, y + 1, z + 1);
        }
        if (alongZ) {
            int x = ax + (int) Math.floor(v.gapX() * Math.abs(dz + 0.5));
            mc.levelRenderer.setBlocksDirty(x - 1, y - 1, az - 2, x + 1, y + 1, az + 1);
        }
    }

    // ---- diagnostics: how often the fan switches on/off near a corner, and why
    private static long diagSince = System.currentTimeMillis();
    private static int toggles, offInGap, offNoChart, offFar, frames;
    private static boolean diagWasActive;
    private static int mobsInGap;
    private static String gapExample;

    private static void diagnose(double x, double z) {
        frames++;
        if (active != diagWasActive) {
            toggles++;
            diagWasActive = active;
        }
        if (!active && enabled() && !forceOff) {
            Minecraft mc = Minecraft.getInstance();
            Planet planet = mc.level == null ? null : Planets.round(mc.level.dimension());
            TruePosition t = TruePosition.fresh();
            Chart chart = planet == null || t == null ? null : predictedChart(t, Atlas.of(planet.circumference()), x, z);
            double[] apex = chart == null ? null : chart.cornerClient();
            int[] gap = chart == null ? null : chart.gapClient();
            if (apex == null || gap == null) offNoChart++;
            else if (CornerFan.inGap(new CornerFan.View(apex[0], apex[1], gap[0], gap[1], x, z), x, z)) offInGap++;
            else offFar++;
        }
        if (active && view != null && frames % 10 == 0) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level != null) {
                for (net.minecraft.world.entity.Entity e : mc.level.entitiesForRendering()) {
                    if (e instanceof net.minecraft.world.entity.Mob && CornerFan.inGap(view, e.getX(), e.getZ())) {
                        mobsInGap++;
                        if (gapExample == null) {
                            TruePosition tp = TruePosition.fresh();
                            gapExample = e.getType().toShortString() + " #" + e.getId()
                                    + String.format(" at %.1f %.1f", e.getX(), e.getZ())
                                    + String.format("; eye %.1f %.1f, fan apex %.1f %.1f gap %d %d", view.eyeX(), view.eyeZ(), view.apexX(), view.apexZ(), view.gapX(), view.gapZ())
                                    + "; received view " + (tp == null ? "none" : tp.home() + " r" + tp.r() + " " + tp.tx() + "," + tp.tz() + " corner " + tp.cornerX() + "," + tp.cornerZ());
                        }
                    }
                }
            }
        }
        watchMobs();
        long now = System.currentTimeMillis();
        if (now - diagSince >= 5000) {
            if (mobsInGap > 0 || predictedFrames > 0) {
                com.spacemod.SpaceMod.LOGGER.debug("[spacemod corners] last 5 s: mobs drawn in the face-less quadrant {} (e.g. {}); frames using the predicted view {}",
                        mobsInGap, gapExample, predictedFrames);
            }
            mobsInGap = 0;
            gapExample = null;
            predictedFrames = 0;
            if (toggles > 0) {
                com.spacemod.SpaceMod.LOGGER.info("[spacemod corners] last 5 s: fan switched {} times over {} frames (off: in gap {} frames, no corner/view {}, far {})",
                        toggles, frames, offInGap, offNoChart, offFar);
            }
            diagSince = now;
            toggles = offInGap = offNoChart = offFar = frames = 0;
        }
    }

    // ---- mobs near the player that stop being updated on the client
    private static final java.util.Map<Integer, double[]> SEEN = new java.util.HashMap<>(); // id -> {tickCount, x, z, sinceMs}
    private static long lastWatch, lastMobLog;

    private static void watchMobs() {
        long now = System.currentTimeMillis();
        if (now - lastWatch < 500) return;
        lastWatch = now;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        java.util.Set<Integer> here = new java.util.HashSet<>();
        for (net.minecraft.world.entity.Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof net.minecraft.world.entity.Mob) || e.distanceTo(mc.player) > 32) continue;
            here.add(e.getId());
            double[] s = SEEN.get(e.getId());
            if (s == null || s[0] != e.tickCount) {
                SEEN.put(e.getId(), new double[]{e.tickCount, e.getX(), e.getZ(), now});
                continue;
            }
            if (now - s[3] > 1500 && now - lastMobLog > 1000) {
                lastMobLog = now;
                int cx = e.getBlockX() >> 4, cz = e.getBlockZ() >> 4;
                com.spacemod.SpaceMod.LOGGER.debug("[spacemod entities] client: {} #{} at {} {} not ticked for {} ms (chunk loaded {}, in face-less quadrant {})",
                        e.getType().toShortString(), e.getId(), String.format("%.1f", e.getX()), String.format("%.1f", e.getZ()), now - (long) s[3],
                        mc.level.hasChunk(cx, cz), view != null && CornerFan.inGap(view, e.getX(), e.getZ()));
            }
        }
        SEEN.keySet().retainAll(here);
        if (now - lastClientList >= 2000) {
            lastClientList = now;
            java.util.List<String> out = new java.util.ArrayList<>();
            for (net.minecraft.world.entity.Entity e : mc.level.entitiesForRendering()) {
                if (e instanceof net.minecraft.world.entity.Mob && Math.hypot(e.getX() - mc.player.getX(), e.getZ() - mc.player.getZ()) <= 24) {
                    out.add(String.format("#%d %s client %.1f %.1f", e.getId(), e.getType().toShortString(), e.getX(), e.getZ()));
                }
            }
            if (!out.isEmpty()) com.spacemod.SpaceMod.LOGGER.debug("[mob watch] client: player {} {}: {}",
                    String.format("%.1f", mc.player.getX()), String.format("%.1f", mc.player.getZ()), String.join("; ", out));
        }
    }

    private static long lastClientList;

    public static void endFrame() {
        inLevel = false;
    }

    private static double configAngle() {
        try {
            return CornerConfig.PROTECTED_ANGLE.get();
        } catch (IllegalStateException e) {
            return 50.0;
        }
    }

    // The corner warp is horizontal. A column's vertical sections share its
    // footprint, but must still be curved and tested separately at their own Y.
    // The occlusion graph also asks from a worker thread.
    private static final class Columns {
        final CornerFan.GridAngles angles = new CornerFan.GridAngles();
        CornerFan.View view;
        CornerFan profile;
        CornerFan.Projection projection;
        final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<AABB> bounds =
                new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>(1024);
    }
    private static final ThreadLocal<Columns> COLUMNS = ThreadLocal.withInitial(Columns::new);

    @Nullable
    public static AABB drawnBox(CornerFan.View v, AABB box) {
        AABB flat = columnFootprint(v, box);
        if (flat == null || (flat.minY == box.minY && flat.maxY == box.maxY)) return flat;
        if (flat.minX == box.minX && flat.maxX == box.maxX && flat.minZ == box.minZ && flat.maxZ == box.maxZ)
            return box;
        return new AABB(flat.minX, box.minY, flat.minZ, flat.maxX, box.maxY, flat.maxZ);
    }

    /** Only X/Z are valid for this lookup. The caller supplies the current section's Y range. */
    @Nullable
    public static AABB columnFootprint(CornerFan.View v, AABB box) {
        CornerFan profile = fan;
        if (box.maxX - box.minX != 16 || box.maxZ - box.minZ != 16
                || box.minX % 16 != 0 || box.minZ % 16 != 0) return footprint(profile, v, box);
        // Section and apex boundaries are chunk aligned. Reject the hidden
        // quadrant before sampling its vertices, including shared edge lines.
        if (CornerFan.inGap(v, box.minX + 8, box.minZ + 8)) return null;
        Columns cache = COLUMNS.get();
        if ((cache.view != v && !v.equals(cache.view)) || cache.profile != profile) {
            cache.bounds.clear();
            cache.view = v;
            cache.profile = profile;
            cache.projection = profile.new Projection(v, cache.angles);
        }
        long key = net.minecraft.world.level.ChunkPos.asLong((int) box.minX >> 4, (int) box.minZ >> 4);
        AABB flat = cache.bounds.get(key);
        if (flat == null) {
            flat = footprint(cache.projection, v, box);
            if (flat != null) cache.bounds.put(key, flat);
        }
        return flat;
    }

    /** Sample a 5x5 grid and pad for the curve between samples. */
    @Nullable
    static AABB footprint(CornerFan fan, CornerFan.View v, AABB box) {
        return footprint(fan.new Projection(v), v, box);
    }

    @Nullable
    private static AABB footprint(CornerFan.Projection projection, CornerFan.View v, AABB box) {
        // fast path: all four corners in the player's undistorted sector (most sections), and
        // the box not reaching round the corner point
        boolean apexInside = box.minX <= v.apexX() && v.apexX() <= box.maxX && box.minZ <= v.apexZ() && v.apexZ() <= box.maxZ;
        if (!apexInside && projection.turn(box.minX, box.minZ) == 0.0 && projection.turn(box.maxX, box.minZ) == 0.0
                && projection.turn(box.minX, box.maxZ) == 0.0 && projection.turn(box.maxX, box.maxZ) == 0.0
                && !CornerFan.inGap(v, box.minX + 0.01, box.minZ + 0.01)) {
            return box;
        }
        double minX = Double.MAX_VALUE, minZ = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
        boolean allGap = true;
        double[] w = new double[2];
        for (int i = 0; i <= 4; i++) {
            for (int j = 0; j <= 4; j++) {
                double x = box.minX + (box.maxX - box.minX) * i / 4.0, z = box.minZ + (box.maxZ - box.minZ) * j / 4.0;
                // inset a little so boxes touching the gap's edge lines (sections next to it) count as in or out
                double ix = x + (i == 0 ? 0.01 : i == 4 ? -0.01 : 0), iz = z + (j == 0 ? 0.01 : j == 4 ? -0.01 : 0);
                allGap &= CornerFan.inGap(v, ix, iz);
                projection.warp(x, z, w);
                minX = Math.min(minX, w[0]);
                maxX = Math.max(maxX, w[0]);
                minZ = Math.min(minZ, w[1]);
                maxZ = Math.max(maxZ, w[1]);
            }
        }
        if (allGap) return null;
        // Close to the corner one box can be swept round a large arc, which 9 samples miss:
        // there, use the whole circle the box can be turned around on.
        double cx = Math.max(box.minX, Math.min(v.apexX(), box.maxX)), cz = Math.max(box.minZ, Math.min(v.apexZ(), box.maxZ));
        if (Math.hypot(cx - v.apexX(), cz - v.apexZ()) < 2.5 * Math.max(box.maxX - box.minX, box.maxZ - box.minZ)) {
            double far = Math.hypot(Math.max(Math.abs(box.minX - v.apexX()), Math.abs(box.maxX - v.apexX())),
                    Math.max(Math.abs(box.minZ - v.apexZ()), Math.abs(box.maxZ - v.apexZ())));
            return new AABB(v.apexX() - far, box.minY, v.apexZ() - far, v.apexX() + far, box.maxY, v.apexZ() + far);
        }
        double pad = 0.15 * Math.max(box.maxX - box.minX, box.maxZ - box.minZ) + 2.0;
        return new AABB(minX - pad, box.minY, minZ - pad, maxX + pad, box.maxY, maxZ + pad);
    }
}
