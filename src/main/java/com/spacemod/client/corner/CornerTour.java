package com.spacemod.client.corner;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.spacemod.SpaceMod;
import com.spacemod.planet.Atlas;
import com.spacemod.planet.Chart;
import com.spacemod.planet.CornerFan;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.CubeSphere.Face;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.planet.TruePosition;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Test tour of the cube corners: {@code /spacemod test corners [corner 0-7]} (singleplayer, cheats on).
 * For each corner and each of its 3 faces: look around 360 degrees 6 and 2 blocks from the corner,
 * look straight down from above it, then walk from 30 blocks out on that face through the corner
 * into each of the other two faces. Screenshots (480 px wide) go to screenshots/cornertour/;
 * numeric checks while walking are logged as "[corner tour]".
 */
public final class CornerTour {
    private CornerTour() {}

    private interface Step {
        /** Returns true when done. */
        boolean tick();
    }

    private static final Deque<Step> STEPS = new ArrayDeque<>();
    private static Path dir;
    private static boolean hideGuiBefore;
    private static int shots;
    // walking checks
    private static int walkTicks, fanMissing, realJumps, chartChanges, blocksCompared, screenJumps, inGap;
    private static double worstScreenJump, worstRealStep;

    public static void registerCommand(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("test").then(Commands.literal("corners")
                .executes(c -> start(-1))
                .then(Commands.argument("corner", IntegerArgumentType.integer(0, 7)).executes(c -> start(IntegerArgumentType.getInteger(c, "corner")))))));
    }

    private static int start(int only) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null) return 0;
        Planet planet = Planets.round(mc.level.dimension());
        if (planet == null) {
            p.displayClientMessage(Component.literal("Not on a round planet"), false);
            return 0;
        }
        Atlas a = Atlas.of(planet.circumference());
        STEPS.clear();
        shots = walkTicks = fanMissing = realJumps = chartChanges = blocksCompared = screenJumps = inGap = 0;
        worstScreenJump = worstRealStep = 0;
        dir = mc.gameDirectory.toPath().resolve("screenshots").resolve("cornertour");
        try {
            Files.createDirectories(dir);
        } catch (Exception e) {
            SpaceMod.LOGGER.error("[corner tour] can't create {}", dir, e);
        }
        hideGuiBefore = mc.options.hideGui;
        cmd("gamemode spectator");
        List<List<double[]>> corners = cubeCorners(a);
        for (int ci = 0; ci < corners.size(); ci++) {
            if (only >= 0 && ci != only) continue;
            for (double[] fc : corners.get(ci)) plan(a, ci, fc);
        }
        STEPS.add(() -> {
            mc.options.hideGui = hideGuiBefore;
            cmd("gamemode creative");
            SpaceMod.LOGGER.info("[corner tour] done: {} screenshots in {}", shots, dir);
            SpaceMod.LOGGER.info("[corner tour] walking: {} ticks, fan missing {} ticks, player in gap {} ticks, real position jumps {} (largest step {} blocks)",
                    walkTicks, fanMissing, inGap, realJumps, String.format("%.3f", worstRealStep));
            SpaceMod.LOGGER.info("[corner tour] chart changes while walking: {}; blocks compared across them {}; moved on screen {} (largest {} blocks)",
                    chartChanges, blocksCompared, screenJumps, String.format("%.6f", worstScreenJump));
            if (mc.player != null) mc.player.displayClientMessage(Component.literal("Corner tour done: " + shots + " screenshots, see log"), false);
            return true;
        });
        SpaceMod.LOGGER.info("[corner tour] starting: {} steps", STEPS.size());
        return 1;
    }

    /** The 8 cube corners, each as its 3 face corners {face ordinal, home x, home z, sx, sz}. */
    private static List<List<double[]>> cubeCorners(Atlas a) {
        Map<String, List<double[]>> byPoint = new HashMap<>();
        List<String> order = new ArrayList<>();
        for (Face f : Face.values()) {
            for (int sx : new int[]{-1, 1}) {
                for (int sz : new int[]{-1, 1}) {
                    double hx = sx < 0 ? a.x0(f) : a.x0(f) + a.size(), hz = sz < 0 ? a.z0(f) : a.z0(f) + a.size();
                    // a point just inside, so the face is unambiguous
                    CubeSphere.V3 pt = a.sphere().point(a.toCanonicalX(hx - sx * 0.01), hz - sz * 0.01);
                    String key = Math.round(pt.x() * 100) + "," + Math.round(pt.y() * 100) + "," + Math.round(pt.z() * 100);
                    if (!byPoint.containsKey(key)) order.add(key);
                    byPoint.computeIfAbsent(key, k -> new ArrayList<>()).add(new double[]{f.ordinal(), hx, hz, sx, sz});
                }
            }
        }
        List<List<double[]>> out = new ArrayList<>();
        for (String k : order) out.add(byPoint.get(k));
        return out;
    }

    private static void plan(Atlas a, int corner, double[] fc) {
        Face f = Face.values()[(int) fc[0]];
        double hx = fc[1], hz = fc[2];
        int sx = (int) fc[3], sz = (int) fc[4];
        String tag = "c" + corner + "_" + f;
        Minecraft mc = Minecraft.getInstance();
        // go there (long teleport: the view starts over there), wait for land
        double x6 = a.toCanonicalX(hx - sx * 6.5), z6 = hz - sz * 6.5;
        STEPS.add(once(() -> {
            mc.options.hideGui = true;
            cmd(String.format("tp @s %.2f 200 %.2f", x6, z6));
        }));
        STEPS.add(waitFor(60, 600, () -> mc.levelRenderer.hasRenderedAllSections() && CornerRender.currentView(mc.player.getX(), mc.player.getZ()) != null));
        // look around 6 blocks out, then 2 blocks out
        for (double d : new double[]{6.5, 2.0}) {
            STEPS.add(place(d, 0));
            STEPS.add(waitFor(10, 200, () -> mc.levelRenderer.hasRenderedAllSections()));
            int n = d > 3 ? 8 : 4;
            for (int i = 0; i < n; i++) {
                float yawOff = i * 360f / n;
                String label = String.format("%s_look_d%.0f_%03d", tag, d, (int) yawOff);
                STEPS.add(once(() -> faceCorner(yawOff, 12f)));
                STEPS.add(waitTicks(4));
                STEPS.add(once(() -> shot(label)));
                if (i == 0) {
                    // the same view drawn the old way (duplicated quadrant, divider), to compare
                    STEPS.add(once(() -> CornerRender.forceOff = true));
                    STEPS.add(waitFor(6, 100, () -> mc.levelRenderer.hasRenderedAllSections()));
                    STEPS.add(once(() -> shot(label + "_old")));
                    STEPS.add(once(() -> CornerRender.forceOff = false));
                    STEPS.add(waitFor(6, 100, () -> mc.levelRenderer.hasRenderedAllSections()));
                }
            }
        }
        // straight down from above the corner area
        STEPS.add(place(4.0, 70));
        STEPS.add(waitFor(10, 200, () -> mc.levelRenderer.hasRenderedAllSections()));
        STEPS.add(once(() -> faceCorner(0, 90f)));
        STEPS.add(waitTicks(4));
        STEPS.add(once(() -> shot(tag + "_down")));
        STEPS.add(once(() -> CornerRender.forceOff = true));
        STEPS.add(waitFor(6, 100, () -> mc.levelRenderer.hasRenderedAllSections()));
        STEPS.add(once(() -> shot(tag + "_down_old")));
        STEPS.add(once(() -> CornerRender.forceOff = false));
        // walk through the corner into each of the other two quadrants
        for (int other = 0; other < 2; other++) {
            int o = other;
            STEPS.add(place(30.0, 0));
            STEPS.add(waitFor(10, 200, () -> mc.levelRenderer.hasRenderedAllSections()));
            STEPS.add(walk(tag + "_walk" + o, o));
        }
    }

    // ---------------------------------------------------------------- steps

    private static Step once(Runnable r) {
        return () -> {
            r.run();
            return true;
        };
    }

    private static Step waitTicks(int n) {
        int[] left = {n};
        return () -> --left[0] <= 0;
    }

    private static Step waitFor(int min, int max, BooleanSupplier ready) {
        int[] t = {0};
        return () -> {
            t[0]++;
            return t[0] >= max || (t[0] >= min && ready.getAsBoolean());
        };
    }

    public static void onClientTick() {
        if (STEPS.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            STEPS.clear();
            return;
        }
        Step s = STEPS.peek();
        if (s.tick()) STEPS.remove(s);
    }

    private static void cmd(String c) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.connection.sendCommand(c);
    }

    // ---------------------------------------------------------------- moving and looking

    private static CornerFan.View view() {
        LocalPlayer p = Minecraft.getInstance().player;
        return CornerRender.currentView(p.getX(), p.getZ());
    }

    /**
     * Put the player d blocks from the corner on their face's diagonal, `up` blocks above the
     * ground, once that chunk has arrived (up to 10 s).
     */
    private static Step place(double d, double up) {
        int[] t = {0};
        return () -> {
            LocalPlayer p = Minecraft.getInstance().player;
            CornerFan.View v = view();
            if (v == null) return ++t[0] > 200;
            // home quadrant is diagonally opposite the gap
            double x = v.apexX() - v.gapX() * d / Math.sqrt(2), z = v.apexZ() - v.gapZ() * d / Math.sqrt(2);
            double g = ground(x, z);
            if (Double.isNaN(g)) {
                if (++t[0] > 200) SpaceMod.LOGGER.warn("[corner tour] no ground at {}, {}", x, z);
                return t[0] > 200;
            }
            setPos(p, x, g + up, z);
            return true;
        };
    }

    /** Top of the highest solid or liquid block, scanning down; NaN if the chunk isn't here yet. */
    private static double ground(double x, double z) {
        Minecraft mc = Minecraft.getInstance();
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        if (!mc.level.hasChunk(bx >> 4, bz >> 4)) return Double.NaN;
        net.minecraft.core.BlockPos.MutableBlockPos pos = new net.minecraft.core.BlockPos.MutableBlockPos();
        for (int y = mc.level.getMaxBuildHeight() - 1; y > mc.level.getMinBuildHeight(); y--) {
            pos.set(bx, y, bz);
            var state = mc.level.getBlockState(pos);
            if (!state.isAir() && (state.blocksMotion() || !state.getFluidState().isEmpty())) return y + 1.05;
        }
        return Double.NaN;
    }

    private static void setPos(LocalPlayer p, double x, double y, double z) {
        p.setPos(x, y, z);
        p.xo = p.xOld = x;
        p.yo = p.yOld = y;
        p.zo = p.zOld = z;
        p.setDeltaMovement(0, 0, 0);
    }

    /** Face the corner, turned by yawOff degrees, looking pitch degrees down. */
    private static void faceCorner(float yawOff, float pitch) {
        LocalPlayer p = Minecraft.getInstance().player;
        CornerFan.View v = view();
        float yaw = v == null ? p.getYRot() : yawToward(v.apexX() - p.getX(), v.apexZ() - p.getZ());
        look(p, yaw + yawOff, pitch);
    }

    private static float yawToward(double dx, double dz) {
        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }

    private static void look(LocalPlayer p, float yaw, float pitch) {
        p.setYRot(yaw);
        p.yRotO = yaw;
        p.setXRot(pitch);
        p.xRotO = pitch;
        p.yHeadRot = p.yHeadRotO = yaw;
    }

    private static void shot(String name) {
        Minecraft mc = Minecraft.getInstance();
        try (NativeImage full = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            int w = 480, h = Math.max(1, full.getHeight() * w / full.getWidth());
            try (NativeImage small = new NativeImage(w, h, false)) {
                full.resizeSubRectTo(0, 0, full.getWidth(), full.getHeight(), small);
                small.writeToFile(dir.resolve(name + ".png"));
                shots++;
            }
        } catch (Exception e) {
            SpaceMod.LOGGER.warn("[corner tour] screenshot {} failed: {}", name, e.toString());
        }
    }

    // ---------------------------------------------------------------- walking with checks

    /**
     * Walk 0.4 blocks per tick straight to the corner, then straight out into quadrant `which`
     * (0 or 1: the two neighbours of the home quadrant), 18 blocks, checking each tick.
     */
    private static Step walk(String tag, int which) {
        Minecraft mc = Minecraft.getInstance();
        double[] target = new double[2];
        double[] dirOut = new double[2];
        int[] phase = {0};
        int[] ticks = {0};
        double[] lastReal = {Double.NaN, 0, 0};
        Chart[] lastChart = {null};
        return () -> {
            LocalPlayer p = mc.player;
            CornerFan.View v = view();
            ticks[0]++;
            walkTicks++;
            if (ticks[0] > 400) return true;
            if (v == null) {
                fanMissing++;
                return false;
            }
            if (phase[0] == 0) {
                target[0] = v.apexX();
                target[1] = v.apexZ();
                // out along the middle of a neighbouring quadrant: (gap.x, -gap.z) or (-gap.x, gap.z)
                double ox = which == 0 ? v.gapX() : -v.gapX(), oz = which == 0 ? -v.gapZ() : v.gapZ();
                dirOut[0] = ox / Math.sqrt(2);
                dirOut[1] = oz / Math.sqrt(2);
                phase[0] = 1;
            }
            double px = p.getX(), pz = p.getZ();
            double nx, nz;
            if (phase[0] == 1) {
                double dx = target[0] - px, dz = target[1] - pz, d = Math.hypot(dx, dz);
                // pass the corner 0.7 blocks to the side of the apex (not through the exact point)
                if (d <= 0.75) {
                    phase[0] = 2;
                    nx = px;
                    nz = pz;
                } else {
                    double s = Math.min(0.4, d - 0.7);
                    nx = px + dx / d * s;
                    nz = pz + dz / d * s;
                }
            } else {
                nx = px + dirOut[0] * 0.4;
                nz = pz + dirOut[1] * 0.4;
            }
            double dist = Math.hypot(nx - target[0], nz - target[1]);
            float yaw = yawToward(nx - px, nz - pz);
            if (Math.hypot(nx - px, nz - pz) < 1e-6) yaw = p.getYRot();
            double gy = ground(nx, nz);
            setPos(p, nx, Double.isNaN(gy) ? p.getY() : gy, nz);
            look(p, yaw, 10f);
            check(v, nx, nz, lastReal, lastChart);
            // pictures before, at and after the corner
            int t = ticks[0];
            if (phase[0] == 1 && (Math.abs(dist - 16) < 0.21 || Math.abs(dist - 6) < 0.21)) shotLater(tag + String.format("_in%02d", Math.round(dist)));
            if (phase[0] == 2 && (Math.abs(dist - 1.5) < 0.21 || Math.abs(dist - 6) < 0.21 || Math.abs(dist - 16) < 0.21))
                shotLater(tag + String.format("_out%02d", Math.round(dist)));
            return phase[0] == 2 && dist >= 18;
        };
    }

    /** Screenshot after the frame for this tick is drawn. */
    private static void shotLater(String name) {
        STEPS.addFirst(new Step() {
            int n = 0;

            @Override
            public boolean tick() {
                if (++n < 3) return false;
                shot(name);
                return true;
            }
        });
    }

    private static void check(CornerFan.View v, double x, double z, double[] lastReal, Chart[] lastChart) {
        Minecraft mc = Minecraft.getInstance();
        Planet planet = Planets.round(mc.level.dimension());
        TruePosition tp = TruePosition.fresh();
        if (planet == null || tp == null) return;
        Atlas a = Atlas.of(planet.circumference());
        Chart chart = tp.chart(a);
        if (chart == null) return;
        if (CornerFan.inGap(v, x, z)) inGap++;
        // the player's real position moves smoothly
        double[] real = chart.toCanonical(x, z);
        CubeSphere.V3 pt = a.sphere().point(real[0], real[1]);
        if (!Double.isNaN(lastReal[0])) {
            CubeSphere.V3 prev = new CubeSphere.V3(lastReal[0], lastReal[1], lastReal[2]);
            double step = Math.acos(Math.min(1, prev.dot(pt))) * a.sphere().radius();
            worstRealStep = Math.max(worstRealStep, step);
            if (step > 0.75) realJumps++;
        }
        lastReal[0] = pt.x();
        lastReal[1] = pt.y();
        lastReal[2] = pt.z();
        // when the view (chart) changes, nothing near the corner may move on screen
        Chart before = lastChart[0];
        lastChart[0] = chart;
        if (before == null || before.key().equals(chart.key())) return;
        chartChanges++;
        Map<String, double[]> s0 = screen(a, before, x, z), s1 = screen(a, chart, x, z);
        if (s0 == null || s1 == null) return;
        for (var e : s0.entrySet()) {
            double[] q = s1.get(e.getKey());
            if (q == null) continue;
            blocksCompared++;
            double d = Math.hypot(q[0] - e.getValue()[0], q[1] - e.getValue()[1]);
            worstScreenJump = Math.max(worstScreenJump, d);
            if (d > 0.01) screenJumps++;
        }
    }

    private static Map<String, double[]> screen(Atlas a, Chart c, double eyeX, double eyeZ) {
        double[] apex = c.cornerClient();
        int[] gap = c.gapClient();
        if (apex == null || gap == null) return null;
        CornerFan.View v = new CornerFan.View(apex[0], apex[1], gap[0], gap[1], eyeX, eyeZ);
        if (CornerFan.inGap(v, eyeX, eyeZ)) return null;
        Map<String, double[]> m = new HashMap<>();
        for (int dx = -20; dx < 20; dx++) {
            for (int dz = -20; dz < 20; dz++) {
                double x = apex[0] + dx + 0.5, z = apex[1] + dz + 0.5;
                if (CornerFan.inGap(v, x, z)) continue;
                double[] r = c.toCanonical(x, z);
                CubeSphere.V3 pt = a.sphere().point(r[0], r[1]);
                m.put(Math.round(pt.x() * 2e6) + "," + Math.round(pt.y() * 2e6) + "," + Math.round(pt.z() * 2e6), CornerRender.fan.warp(v, x, z));
            }
        }
        return m;
    }
}
