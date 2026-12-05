package com.spacemod.client.weather;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.spacemod.client.sky.LocalSky;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.planet.CubeSphere.V3;
import com.spacemod.planet.Planet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;

/**
 * Clouds on the planet map (WorldMapScreen): the orbit layer's own textures (CloudShell), on a
 * mesh projected exactly as the map projects the planet (orthographic about the view centre), so
 * the map shows the same clouds in the same places as orbit and the sky, without lagging behind
 * the map when it moves. Drawn over the terrain and under the grid, orbits, nodes and markers;
 * at most 75% opaque so land and landing sites still show through; lit by the real Sun (dimmer on
 * the night side, never black). K toggles it (remembered in spacemod-clouds-client.toml).
 */
public final class MapClouds {
    private MapClouds() {}

    private static final int MESH = 48;
    private static final float MAX_OPACITY = 0.75f;
    private static long frames;
    private static double lastMs;
    private static long lastDrawMillis;

    public static boolean on() {
        try { return CloudConfig.ENABLED.get() && CloudConfig.MAP.get(); } catch (IllegalStateException e) { return false; }
    }

    /** K on the map: clouds on or off. Returns the new state. */
    public static boolean toggle() {
        boolean v = !CloudConfig.MAP.get();
        CloudConfig.MAP.set(v);
        CloudConfig.SPEC.save();
        return v;
    }

    /**
     * Draws the clouds over the map. frame = {up, east, north} unit vectors of the view, k = unit
     * sphere per GUI pixel; the planet's centre is at the screen centre.
     */
    public static void draw(GuiGraphics g, Planet planet, double[][] frame, double k, int width, int height, float pt) {
        if (!on()) return;
        CloudShell.prepare(planet);
        if (!CloudShell.ready(planet)) return;
        long t0 = System.nanoTime();
        Minecraft mc = Minecraft.getInstance();
        D3 s = mc.level == null ? null : Celestial.sunBody(planet.dimension(), Celestial.time(mc.level.getGameTime(), pt) + LocalSky.offsetSeconds);
        V3 sun = s == null ? new V3(0, 1, 0) : new V3(s.x(), s.y(), s.z()).normalize();
        double[] up = frame[0], east = frame[1], north = frame[2];
        double cx = width / 2.0, cy = height / 2.0;
        double q = Math.PI / 4;
        int m = MESH + 1;
        float[] sx = new float[m * m], sy = new float[m * m], uu = new float[m * m], vv = new float[m * m], br = new float[m * m], al = new float[m * m];
        g.flush();
        Matrix4f pose = g.pose().last().pose();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableDepthTest();
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
        int res = CloudShell.resolution();
        for (int f = 0; f < 6; f++) {
            boolean any = false;
            for (int j = 0; j < m; j++) for (int i = 0; i < m; i++) {
                double a = -q + 2 * q * i / MESH, b = -q + 2 * q * j / MESH;
                V3 p = CloudShell.dir(f, a, b);
                int o = j * m + i;
                double facing = p.x() * up[0] + p.y() * up[1] + p.z() * up[2];
                double x = p.x() * east[0] + p.y() * east[1] + p.z() * east[2];
                double y = p.x() * north[0] + p.y() * north[1] + p.z() * north[2];
                sx[o] = (float) (cx + x / k);
                sy[o] = (float) (cy - y / k);
                uu[o] = (float) (((a + q) / (2 * q) * (res - 1) + 0.5) / res);
                vv[o] = (float) (((b + q) / (2 * q) * (res - 1) + 0.5) / res);
                double day = CloudShell.smooth(-0.08, 0.16, p.dot(sun));
                br[o] = (float) (0.5 + 0.5 * day);
                // the far side is hidden; the limb fades a little so the edge isn't a hard line
                al[o] = (float) (MAX_OPACITY * CloudShell.smooth(0.0, 0.06, facing));
                if (facing > 0) any = true;
            }
            if (!any) continue;
            RenderSystem.setShaderTexture(0, CloudShell.texture(f));
            BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            int quads = 0;
            for (int j = 0; j < MESH; j++) for (int i = 0; i < MESH; i++) {
                int[] ks = {j * m + i, (j + 1) * m + i, (j + 1) * m + i + 1, j * m + i + 1};
                boolean visible = false, onScreen = false;
                for (int kk : ks) {
                    if (al[kk] > 0) visible = true;
                    if (sx[kk] > -64 && sx[kk] < width + 64 && sy[kk] > -64 && sy[kk] < height + 64) onScreen = true;
                }
                if (!visible || !onScreen) continue;
                for (int kk : ks) bb.addVertex(pose, sx[kk], sy[kk], 0).setUv(uu[kk], vv[kk]).setColor(br[kk], br[kk], Math.min(1f, br[kk] * 1.02f), al[kk]); // (over 1 wraps round: yellow clouds)
                quads++;
            }
            if (quads > 0) BufferUploader.drawWithShader(bb.buildOrThrow());
            else bb.build();
        }
        RenderSystem.enableDepthTest();
        frames++;
        lastMs = (System.nanoTime() - t0) / 1e6;
        lastDrawMillis = System.currentTimeMillis();
    }

    static String stats() {
        return String.format("%s; drawn %d frames, last %.2f ms%s", on() ? "on (K on the map turns it off)" : "off (K on the map turns it on)",
                frames, lastMs, lastDrawMillis == 0 ? "" : String.format(", %.0f s ago", (System.currentTimeMillis() - lastDrawMillis) / 1000.0));
    }
}
