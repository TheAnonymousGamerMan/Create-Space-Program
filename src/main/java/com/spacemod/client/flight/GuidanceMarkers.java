package com.spacemod.client.flight;

import com.spacemod.client.sky.LocalSky;
import com.spacemod.flight.FlightNet;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.Maneuver;
import com.spacemod.planet.Atlas;
import com.spacemod.planet.Chart;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.GlobeFrame;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.planet.TruePosition;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Orbit-direction markers on the screen, KSP style: prograde / retrograde, normal / antinormal,
 * radial out / in, the maneuver burn direction and the ship's own thrust axis. Each is a direction
 * in space (inertial), turned into the body frame with the true clock (not the sky's debug offset)
 * and then into client world axes at the camera; projected with the frame's own matrices.
 */
public final class GuidanceMarkers {
    private GuidanceMarkers() {}

    enum Shape { PROGRADE, RETROGRADE, NORMAL, ANTINORMAL, RADIAL_OUT, RADIAL_IN, MANEUVER, HEADING }

    record Mark(Shape shape, int color, String label, float x, float y) {}

    private static volatile List<Mark> marks = List.of();
    private static GlobeFrame.Axes lastAxes;

    static final int GOLD = 0xFFE8D040, PURPLE = 0xFFD060F0, CYAN = 0xFF50D0FF, BLUE = 0xFF4090FF, WHITE = 0xFFFFFFFF;

    public static void init() {
        NeoForge.EVENT_BUS.addListener(RenderLevelStageEvent.class, GuidanceMarkers::onStage);
    }

    private static void onStage(RenderLevelStageEvent e) {
        if (e.getStage() != RenderLevelStageEvent.Stage.AFTER_SKY) return;
        try {
            marks = compute(e);
        } catch (RuntimeException ex) {
            marks = List.of();
        }
    }

    private static List<Mark> compute(RenderLevelStageEvent e) {
        Minecraft mc = Minecraft.getInstance();
        FlightNet.Telemetry t = FlightClient.fresh();
        if (t == null || mc.level == null || mc.options.hideGui) return List.of();
        float pt = e.getPartialTick().getGameTimeDeltaPartialTick(false);
        GlobeFrame.Axes axes = axes(mc, pt);
        if (axes == null) return List.of();
        Kepler.State s = FlightClient.now(t, pt);
        double tNow = t.t() + FlightClient.age(pt);
        Matrix4f mvp = new Matrix4f(e.getProjectionMatrix()).mul(e.getModelViewMatrix());
        int w = mc.getWindow().getGuiScaledWidth(), h = mc.getWindow().getGuiScaledHeight();
        List<Mark> out = new ArrayList<>();
        if (s.v().length() > 0.5) {
            Maneuver.Frame f = Maneuver.frame(s);
            add(out, mvp, axes, tNow, w, h, f.prograde(), Shape.PROGRADE, GOLD, "");
            add(out, mvp, axes, tNow, w, h, f.prograde().negate(), Shape.RETROGRADE, GOLD, "");
            add(out, mvp, axes, tNow, w, h, f.normal(), Shape.NORMAL, PURPLE, "");
            add(out, mvp, axes, tNow, w, h, f.normal().negate(), Shape.ANTINORMAL, PURPLE, "");
            add(out, mvp, axes, tNow, w, h, f.radial(), Shape.RADIAL_OUT, CYAN, "");
            add(out, mvp, axes, tNow, w, h, f.radial().negate(), Shape.RADIAL_IN, CYAN, "");
        }
        D3 rem = t.remaining();
        if (t.nodeActive() && rem.length() > 1e-3) {
            add(out, mvp, axes, tNow, w, h, rem.normalize(), Shape.MANEUVER, BLUE, String.format("%.1f m/s", rem.length()));
        }
        D3 head = t.heading();
        if (head != null) add(out, mvp, axes, tNow, w, h, head, Shape.HEADING, WHITE, "");
        return out;
    }

    @Nullable
    private static GlobeFrame.Axes axes(Minecraft mc, float pt) {
        LocalSky.State sky = LocalSky.get(pt);
        if (sky != null) return sky.axes();
        Planet planet = Planets.round(mc.level.dimension());
        Camera cam = mc.gameRenderer.getMainCamera();
        if (planet == null || !cam.isInitialized()) return null;
        Atlas atlas = Atlas.of(planet.circumference());
        TruePosition tp = TruePosition.fresh();
        Chart chart = tp == null ? null : tp.chart(atlas);
        if (chart != null) lastAxes = GlobeFrame.at(chart, atlas.sphere(), cam.getPosition().x, cam.getPosition().z);
        return lastAxes;
    }

    private static void add(List<Mark> out, Matrix4f mvp, GlobeFrame.Axes axes, double t, int w, int h, D3 inertial,
                            Shape shape, int color, String label) {
        D3 b = Celestial.toBody(com.spacemod.client.ClientDim.get(), inertial, t);
        double[] c = axes.toClient(new CubeSphere.V3(b.x(), b.y(), b.z()));
        Vector4f p = mvp.transform(new Vector4f((float) (c[0] * 100), (float) (c[1] * 100), (float) (c[2] * 100), 1f));
        if (p.w <= 1e-4f) return; // behind the camera
        float x = (p.x / p.w + 1f) * 0.5f * w, y = (1f - p.y / p.w) * 0.5f * h;
        if (x < -20 || y < -20 || x > w + 20 || y > h + 20) return;
        out.add(new Mark(shape, color, label, x, y));
    }

    /** Draw the markers computed for this frame (HUD layer). */
    static void draw(GuiGraphics g) {
        Minecraft mc = Minecraft.getInstance();
        for (Mark m : marks) {
            int x = Math.round(m.x()), y = Math.round(m.y()), c = m.color();
            icon(g, m.shape(), x, y, c);
            if (!m.label().isEmpty()) g.drawString(mc.font, m.label(), x + 9, y + 5, c, true);
        }
    }

    /** One marker icon centred at (x, y). */
    static void icon(GuiGraphics g, Shape shape, int x, int y, int c) {
        switch (shape) {
            case PROGRADE -> {
                ring(g, x, y, 5, c);
                g.fill(x - 1, y - 1, x + 1, y + 1, c);
                g.fill(x - 1, y - 9, x + 1, y - 6, c);
                g.fill(x - 9, y - 1, x - 6, y + 1, c);
                g.fill(x + 6, y - 1, x + 9, y + 1, c);
            }
            case RETROGRADE -> {
                ring(g, x, y, 5, c);
                for (int i = -3; i <= 3; i++) {
                    g.fill(x + i, y + i, x + i + 1, y + i + 1, c);
                    g.fill(x + i, y - i, x + i + 1, y - i + 1, c);
                }
                g.fill(x - 1, y + 6, x + 1, y + 9, c);
                g.fill(x - 9, y - 1, x - 6, y + 1, c);
                g.fill(x + 6, y - 1, x + 9, y + 1, c);
            }
            case NORMAL -> triangle(g, x, y, false, c, true);
            case ANTINORMAL -> triangle(g, x, y, true, c, false);
            case RADIAL_OUT -> {
                ring(g, x, y, 5, c);
                g.fill(x - 1, y - 9, x + 1, y - 6, c);
                g.fill(x - 1, y + 6, x + 1, y + 9, c);
                g.fill(x - 9, y - 1, x - 6, y + 1, c);
                g.fill(x + 6, y - 1, x + 9, y + 1, c);
            }
            case RADIAL_IN -> {
                ring(g, x, y, 5, c);
                g.fill(x - 1, y - 4, x + 1, y - 1, c);
                g.fill(x - 1, y + 1, x + 1, y + 4, c);
                g.fill(x - 4, y - 1, x - 1, y + 1, c);
                g.fill(x + 1, y - 1, x + 4, y + 1, c);
            }
            case MANEUVER -> {
                for (int i = 0; i <= 6; i++) {
                    g.fill(x - i, y - 6 + i, x - i + 1, y - 5 + i, c);
                    g.fill(x + i, y - 6 + i, x + i + 1, y - 5 + i, c);
                    g.fill(x - i, y + 6 - i, x - i + 1, y + 7 - i, c);
                    g.fill(x + i, y + 6 - i, x + i + 1, y + 7 - i, c);
                }
                g.fill(x - 1, y - 1, x + 2, y + 2, c);
            }
            case HEADING -> {
                g.fill(x - 10, y, x - 3, y + 1, c);
                g.fill(x + 4, y, x + 11, y + 1, c);
                g.fill(x, y - 6, x + 1, y - 2, c);
                g.fill(x, y, x + 1, y + 1, c);
            }
        }
    }

    private static void ring(GuiGraphics g, int x, int y, int r, int c) {
        for (int i = 0; i < 32; i++) {
            double a = i * Math.PI / 16;
            int px = x + (int) Math.round(r * Math.cos(a)), py = y + (int) Math.round(r * Math.sin(a));
            g.fill(px, py, px + 1, py + 1, c);
        }
    }

    private static void triangle(GuiGraphics g, int x, int y, boolean down, int c, boolean dot) {
        for (int i = 0; i <= 6; i++) {
            int row = down ? y - 4 + i : y + 4 - i;
            int half = 6 - i;
            g.fill(x - half, row, x - half + 1, row + 1, c);
            g.fill(x + half, row, x + half + 1, row + 1, c);
        }
        int base = down ? y - 4 : y + 4;
        g.fill(x - 6, base, x + 7, base + 1, c);
        if (dot) g.fill(x, y + 1, x + 1, y + 2, c);
        else {
            g.fill(x, y - 9, x + 1, y - 5, c);
        }
    }
}
