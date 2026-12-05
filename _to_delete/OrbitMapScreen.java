package com.spacemod.client.flight;

import com.mojang.blaze3d.systems.RenderSystem;
import com.spacemod.client.Minimap;
import com.spacemod.client.globe.GlobeRenderer;
import com.spacemod.client.map.WorldMapScreen;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.planet.CubeSphere;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector4d;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;

import java.util.Random;

/**
 * The orbit map, in 3D (KSP's map view): the planet as the textured globe, turning under the
 * orbit at its real rate and lit by the shared sun, with the orbit, apsides, ship and maneuver
 * node (NodePlanner) drawn around it. The scene is inertial (the orbit stays put while the planet
 * turns), in units of the planet radius.
 *
 * <p>Camera: drag with the right mouse (or the left, away from the path and node) to orbit, scroll
 * to zoom, C to reset. M switches to the world map (which shows the orbit over the explored
 * terrain), O or Esc closes.
 */
public class OrbitMapScreen extends Screen {
    private static final double FOV = Math.toRadians(45);
    private static final double[][] STARS = stars(500);

    // camera (kept between openings)
    private static double yaw, pitch = Math.toRadians(35), dist = -1;

    private final NodePlanner planner = new NodePlanner();
    private boolean turning;

    // this frame's projection
    private Matrix4d pv;
    private D3 eye;
    private double unit = 1; // metres per scene unit (the planet radius)

    private final NodePlanner.View view = new NodePlanner.View() {
        @Override
        public double[] project(D3 r) {
            return projectUnits(r.scale(1.0 / unit));
        }

        @Override
        public boolean hidden(D3 r) {
            return hiddenUnits(r.scale(1.0 / unit));
        }
    };

    public OrbitMapScreen() {
        super(Component.translatable("key.spacemod.orbit_map"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void tick() {
        planner.tick();
    }

    @Override
    public void removed() {
        planner.close();
        super.removed();
    }

    // ------------------------------------------------------------------ input

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        dist *= Math.pow(1.15, -sy);
        dist = Math.max(1.12, Math.min(400, dist));
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (FlightClient.ORBIT_MAP.matches(key, scan)) {
            onClose();
            return true;
        }
        if (Minimap.OPEN_MAP.matches(key, scan)) {
            Minecraft mc = Minecraft.getInstance();
            mc.setScreen(null);
            WorldMapScreen.open();
            return true;
        }
        if (key == GLFW.GLFW_KEY_C && !hasControlDown()) {
            dist = -1; // re-frame on the next draw
            return true;
        }
        if (planner.keyPressed(key)) return true;
        return super.keyPressed(key, scan, mods);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (planner.mouseClicked(mx, my, button)) return true;
        turning = button == 0 || button == 1;
        return true;
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (planner.mouseDragged(mx, my, dx, dy)) return true;
        if (turning) {
            yaw += dx * 0.01;
            pitch = Math.max(Math.toRadians(-88), Math.min(Math.toRadians(88), pitch + dy * 0.01));
        }
        return true;
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        planner.mouseReleased();
        turning = false;
        return super.mouseReleased(mx, my, button);
    }

    // ------------------------------------------------------------------ projection

    private double[] projectUnits(D3 p) {
        Vector4d v = pv.transform(new Vector4d(p.x(), p.y(), p.z(), 1.0));
        if (v.w <= 1e-9) return null;
        return new double[]{(v.x / v.w + 1) * 0.5 * width, (1 - v.y / v.w) * 0.5 * height};
    }

    /** True if the planet (unit sphere) is between the camera and p. */
    private boolean hiddenUnits(D3 p) {
        D3 d = p.sub(eye);
        double l = d.length();
        if (l < 1e-9) return false;
        d = d.scale(1.0 / l);
        double b = eye.dot(d), c = eye.dot(eye) - 1.0, disc = b * b - c;
        if (disc < 0) return false;
        double t0 = -b - Math.sqrt(disc);
        return t0 > 1e-6 && t0 < l - 1e-3;
    }

    /** Screen radius of a sphere of radius r (scene units) at the centre. */
    private double screenRadius(double r) {
        double d = eye.length();
        if (d <= r) return width;
        return Math.tan(Math.asin(r / d)) / Math.tan(FOV / 2) * height / 2;
    }

    // ------------------------------------------------------------------ drawing

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float pt) {
        g.fill(0, 0, width, height, 0xFF03050B);
        if (!planner.update(pt)) {
            g.drawCenteredString(font, "No flight data (sit in a spacecraft's seat).", width / 2, height / 2, 0xFFFFFF);
            return;
        }
        double R = planner.R, now = planner.now;
        unit = R;

        // camera
        if (dist < 0) {
            dist = Math.max(2.5, Math.min(300, planner.extent() / R * 2.8));
            D3 u = planner.s.r().normalize();
            yaw = Math.atan2(u.z(), u.x());
            pitch = Math.toRadians(35);
        }
        eye = new D3(Math.cos(pitch) * Math.cos(yaw), Math.sin(pitch), Math.cos(pitch) * Math.sin(yaw)).scale(dist);
        double near = Math.max(1e-3, (dist - 1.0) * 0.5), far = dist + 60;
        Matrix4d viewM = new Matrix4d().lookAt(eye.x(), eye.y(), eye.z(), 0, 0, 0, 0, 1, 0);
        Matrix4d proj = new Matrix4d().perspective(FOV, (double) width / height, near, far);
        pv = new Matrix4d(proj).mul(viewM);

        // stars and the sun (directions in space)
        for (double[] st : STARS) {
            double[] p = projectUnits(new D3(st[0], st[1], st[2]).scale(dist * 50).add(eye));
            if (p == null) continue;
            int c = (int) (st[3] * 255);
            if (p[0] >= 0 && p[1] >= 0 && p[0] < width && p[1] < height) {
                g.fill((int) p[0], (int) p[1], (int) p[0] + 1, (int) p[1] + 1, 0xFF000000 | c << 16 | c << 8 | Math.min(255, c + 30));
            }
        }
        D3 sunDir = Celestial.star.direction(now).normalize();
        D3 sunFar = sunDir.scale(dist * 50).add(eye);
        double[] sp = projectUnits(sunFar);
        if (sp != null && !hiddenUnits(sunFar)) {
            disc(g, (int) sp[0], (int) sp[1], 6, 0x60FFE080);
            disc(g, (int) sp[0], (int) sp[1], 3, 0xFFFFF2C0);
        }
        g.flush();

        // the globe (3D, own depth test), turned by the planet's spin: inertial = turnY(angle) body
        double angle = Celestial.rotationAngle(now);
        D3 sb = Celestial.sunBody(now);
        Matrix4f mv = new Matrix4f().set(new Matrix4d(viewM).rotateY(-angle));
        Matrix4f pr = new Matrix4f().set(proj);
        RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
        boolean globe = GlobeRenderer.drawForMap(mv, pr, new CubeSphere.V3(sb.x(), sb.y(), sb.z()));
        RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
        double[] centre = projectUnits(D3.ZERO);
        if (!globe && centre != null) {
            disc(g, (int) centre[0], (int) centre[1], screenRadius(1.0), 0xFF2F6B44);
            g.drawCenteredString(font, "(globe map not loaded yet)", (int) centre[0], (int) centre[1], 0x90FFFFFF);
        }
        if (centre != null) ring(g, centre[0], centre[1], screenRadius(planner.atmosphere / R), 0x705090D0);

        planner.drawScene(g, font, view);

        int x = 10, y = 10;
        g.fill(x - 4, y - 4, x + 340, y + 10, 0x90000000);
        g.drawString(font, "ORBIT MAP 3D   drag: rotate · scroll: zoom · C: view · M: world map · O: close", x, y - 1, 0xFFFFFF, false);
        planner.drawPanel(g, font, x, y + 18, true);
        NodePlanner.drawKeys(g, font, 10, height - 14, width, null);
    }

    // ------------------------------------------------------------------ helpers

    private static double[][] stars(int n) {
        Random r = new Random(7);
        double[][] out = new double[n][4];
        for (int i = 0; i < n; i++) {
            double z = r.nextDouble() * 2 - 1, a = r.nextDouble() * Math.PI * 2, q = Math.sqrt(1 - z * z);
            out[i][0] = q * Math.cos(a);
            out[i][1] = z;
            out[i][2] = q * Math.sin(a);
            out[i][3] = 0.25 + 0.75 * Math.pow(r.nextDouble(), 3);
        }
        return out;
    }

    private static void ring(GuiGraphics g, double cx, double cy, double radius, int color) {
        if (radius < 2 || radius > 5000) return;
        int n = (int) Math.min(720, Math.max(48, radius));
        float w = NodePlanner.thin();
        double px = cx + radius, py = cy;
        for (int i = 1; i <= n; i++) {
            double a = 2 * Math.PI * i / n;
            double x = cx + radius * Math.cos(a), y = cy + radius * Math.sin(a);
            NodePlanner.line(g, px, py, x, y, w, color);
            px = x;
            py = y;
        }
    }

    private static void disc(GuiGraphics g, int cx, int cy, double radius, int color) {
        int r = (int) Math.round(Math.min(radius, 4000));
        if (r <= 0) return;
        for (int dy = -r; dy <= r; dy++) {
            int half = (int) Math.round(Math.sqrt((double) r * r - (double) dy * dy));
            g.fill(cx - half, cy + dy, cx + half + 1, cy + dy + 1, color);
        }
    }
}
