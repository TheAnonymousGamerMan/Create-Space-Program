package com.spacemod.client.weather;

import com.mojang.blaze3d.platform.NativeImage;
import com.spacemod.SpaceMod;
import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.weather.WeatherLocal;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.glfw.GLFW;

/**
 * Debug map of the planet's weather (Nov 29): the whole planet as longitude across, latitude up
 * (360 x 180), from the latest snapshot, with one layer at a time (Tab / arrows): rain (radar
 * colours; snow in blue, storms in magenta), cloud, temperature, pressure (with isobars every
 * 4 hPa and the weather systems' centres, H and L), wind (speed, and arrows). Land and sea under
 * it, your position marked. A debugging view of the simulation; the Weather Radar block (next
 * milestone) is the player-facing one.
 */
public final class WeatherMapScreen extends Screen {
    static boolean dirty = true;
    private static int layer;
    private static final String[] LAYERS = {"rain (radar)", "cloud", "temperature", "pressure (analysis)", "wind"};
    private static final int W = 360, H = 180;

    private DynamicTexture texture;
    private ResourceLocation id;
    private int painted = -1;

    public WeatherMapScreen() {
        super(Component.literal("Weather map"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (key == GLFW.GLFW_KEY_TAB || key == GLFW.GLFW_KEY_RIGHT) { layer = (layer + 1) % LAYERS.length; dirty = true; return true; }
        if (key == GLFW.GLFW_KEY_LEFT) { layer = (layer + LAYERS.length - 1) % LAYERS.length; dirty = true; return true; }
        return super.keyPressed(key, scan, mods);
    }

    @Override
    public void removed() {
        if (id != null) Minecraft.getInstance().getTextureManager().release(id);
        id = null;
        texture = null;
    }

    static V3 dir(double latDeg, double lonDeg) {
        double la = Math.toRadians(latDeg), lo = Math.toRadians(lonDeg);
        return new V3(Math.cos(la) * Math.cos(lo), Math.sin(la), Math.cos(la) * Math.sin(lo));
    }

    private void paint(WeatherClient.Snap s) {
        if (texture == null) {
            texture = new DynamicTexture(new NativeImage(W, H, false));
            id = SpaceMod.id("weather_map");
            Minecraft.getInstance().getTextureManager().register(id, texture);
        }
        NativeImage img = texture.getPixels();
        CubeGrid g = s.g;
        int[] c = new int[9];
        double[] w = new double[9];
        double[] pres = new double[W * H];
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                V3 d = dir(90 - (y + 0.5), -180 + (x + 0.5));
                int cnt = g.weights(d, c, w);
                double rain = 0, cloud = 0, thunder = 0, t = 0, p = 0, sea = 0, snow = 0, wx = 0, wy = 0, wz = 0;
                for (int i = 0; i < cnt; i++) {
                    int k = c[i];
                    rain += w[i] * s.rain[k] / 1.5; cloud += w[i] * s.cloud[k]; thunder += w[i] * s.thunder[k];
                    t += w[i] * s.temp[k]; p += w[i] * s.pres[k]; sea += w[i] * s.sea[k]; snow += w[i] * s.snow[k];
                    wx += w[i] * s.wx[k]; wy += w[i] * s.wy[k]; wz += w[i] * s.wz[k];
                }
                pres[y * W + x] = p;
                int base = sea > 0.5 ? rgb(20, 40, 80) : rgb(40, 70, 35);
                int col = switch (layer) {
                    case 0 -> {
                        if (rain < 0.05) yield base;
                        int r = snow > 0.5 ? ramp(rain, rgb(150, 190, 255), rgb(240, 250, 255))
                                : rain < 0.35 ? ramp(rain / 0.35, rgb(40, 160, 40), rgb(230, 230, 40))
                                : rain < 0.7 ? ramp((rain - 0.35) / 0.35, rgb(230, 230, 40), rgb(240, 120, 20))
                                : ramp((rain - 0.7) / 0.3, rgb(240, 120, 20), rgb(220, 30, 30));
                        if (thunder > 0.5) r = ramp((thunder - 0.5) * 2, r, rgb(230, 40, 230));
                        yield mix(base, r, Math.min(1, 0.4 + rain));
                    }
                    case 1 -> mix(base, rgb(240, 240, 240), cloud);
                    case 2 -> t < 0 ? ramp(Math.min(1, -t / 30), rgb(235, 235, 245), rgb(40, 60, 200)) : ramp(Math.min(1, t / 35), rgb(245, 245, 235), rgb(210, 40, 30));
                    case 3 -> p < 0 ? ramp(Math.min(1, -p / 20), rgb(200, 200, 200), rgb(60, 80, 200)) : ramp(Math.min(1, p / 15), rgb(200, 200, 200), rgb(200, 70, 60));
                    default -> {
                        double sp = Math.sqrt(wx * wx + wy * wy + wz * wz) / Math.max(1e-9, 3 * s.steer);
                        yield mix(base, ramp(Math.min(1, sp), rgb(90, 160, 200), rgb(250, 250, 120)), 0.7);
                    }
                };
                img.setPixelRGBA(x, y, abgr(col));
            }
        }
        if (layer == 3) { // isobars every 4 hPa
            for (int y = 0; y < H - 1; y++) for (int x = 0; x < W - 1; x++) {
                int a = (int) Math.floor(pres[y * W + x] / 4), b = (int) Math.floor(pres[y * W + x + 1] / 4), d = (int) Math.floor(pres[(y + 1) * W + x] / 4);
                if (a != b || a != d) img.setPixelRGBA(x, y, abgr(rgb(30, 30, 30)));
            }
        }
        texture.upload();
    }

    /** No menu blur: vanilla's background blur would otherwise be drawn over the map and text. */
    @Override
    public void renderBackground(GuiGraphics gg, int mouseX, int mouseY, float pt) {
    }

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float pt) {
        gg.fill(0, 0, width, height, 0xFF0A0C10);
        WeatherClient.Snap s = WeatherClient.cur;
        Minecraft mc = Minecraft.getInstance();
        if (s == null || mc.level == null) {
            gg.drawCenteredString(font, "No weather here (not a planet with air, or none received yet).", width / 2, height / 2, 0xFFFFFF);
            super.render(gg, mouseX, mouseY, pt);
            return;
        }
        if (dirty || painted != WeatherClient.received) {
            paint(s);
            dirty = false;
            painted = WeatherClient.received;
        }
        int mw = Math.min(width - 20, (height - 60) * 2), mh = mw / 2;
        int x0 = (width - mw) / 2, y0 = 26;
        gg.blit(id, x0, y0, mw, mh, 0, 0, W, H, W, H);
        // weather systems: H and L
        if (layer == 3 && s.systems != null) {
            for (int i = 0; i + 3 < s.systems.length; i += 4) {
                double amp = s.systems[i + 3];
                if (Math.abs(amp) < 4) continue;
                double lat = Math.toDegrees(Math.asin(s.systems[i + 1])), lon = Math.toDegrees(Math.atan2(s.systems[i + 2], s.systems[i]));
                int px = x0 + (int) ((lon + 180) / 360 * mw), py = y0 + (int) ((90 - lat) / 180 * mh);
                gg.drawCenteredString(font, amp < 0 ? "L" : "H", px, py - 4, amp < 0 ? 0xFFFF5050 : 0xFF5080FF);
            }
        }
        // wind arrows
        if (layer == 4) {
            CubeGrid g = s.g;
            for (int la = -75; la <= 75; la += 15) for (int lo = -170; lo < 180; lo += 20) {
                V3 d = dir(la, lo);
                WeatherLocal l = WeatherClient.sample(s, d);
                double sp = Math.hypot(l.windEast(), l.windNorth());
                if (sp < 1e-6) continue;
                int px = x0 + (int) ((lo + 180) / 360.0 * mw), py = y0 + (int) ((90 - la) / 180.0 * mh);
                double len = 4 + 10 * Math.min(1.2, sp / 12.0); // surface wind (m/s): 12 m/s is a long arrow
                int ex = px + (int) (l.windEast() / sp * len), ey = py - (int) (l.windNorth() / sp * len);
                line(gg, px, py, ex, ey, 0xFFFFFFFF);
                gg.fill(ex - 1, ey - 1, ex + 2, ey + 2, 0xFFFFFFFF);
            }
        }
        // you
        Planet planet = Planets.round(mc.level.dimension());
        if (planet != null && mc.player != null) {
            V3 d = ClientPlanet.direction(planet, mc.player.getX(), mc.player.getZ());
            double lat = Math.toDegrees(Math.asin(d.y())), lon = Math.toDegrees(Math.atan2(d.z(), d.x()));
            int px = x0 + (int) ((lon + 180) / 360 * mw), py = y0 + (int) ((90 - lat) / 180 * mh);
            gg.fill(px - 4, py, px + 5, py + 1, 0xFFFFFFFF);
            gg.fill(px, py - 4, px + 1, py + 5, 0xFFFFFFFF);
            gg.drawString(font, "you", px + 4, py + 3, 0xFFFFFFFF, true);
            WeatherLocal l = WeatherClient.local(mc.level, mc.player.getX(), mc.player.getZ());
            if (l != null) gg.drawString(font, String.format("Here: rain %.0f%%%s, cloud %.0f%%, %.1f C, %+.1f hPa, wind %.1f m/s",
                    l.rain() * 100, l.storm() ? " (storm)" : l.snow() && l.wet() ? " (snow)" : "", l.cloud() * 100, l.temperature(), l.pressure(),
                    Math.hypot(l.windEast(), l.windNorth())), x0, y0 + mh + 6, 0xFFE0E0E0, true);
        }
        gg.drawString(font, "Weather (debug map) - layer: " + LAYERS[layer] + "   Tab / arrows: layer   Esc: close", x0, 8, 0xFFFFFFFF, true);
        gg.drawString(font, String.format("weather hour %.1f (day %.2f)%s, grid %d x %d per face; %s", s.time, s.time / 24, s.frozen ? ", FROZEN" : "", s.n, s.n,
                layer == 3 ? "pressure and H/L are analysis, not observations" : layer == 0 ? "the radar view: rain green-yellow-red, snow blue-white, storms magenta" : ""),
                x0, y0 + mh + 18, 0xFFA0A0A0, true);
        super.render(gg, mouseX, mouseY, pt);
    }

    private static void line(GuiGraphics g, int x0, int y0, int x1, int y1, int c) {
        int n = Math.max(Math.abs(x1 - x0), Math.abs(y1 - y0));
        for (int i = 0; i <= n; i++) {
            int x = x0 + (x1 - x0) * i / Math.max(1, n), y = y0 + (y1 - y0) * i / Math.max(1, n);
            g.fill(x, y, x + 1, y + 1, c);
        }
    }

    private static int rgb(int r, int g, int b) { return (r << 16) | (g << 8) | b; }
    private static int abgr(int rgb) { return 0xFF000000 | ((rgb & 0xFF) << 16) | (rgb & 0xFF00) | ((rgb >> 16) & 0xFF); }
    private static int ramp(double t, int a, int b) { return mix(a, b, t); }
    private static int mix(int a, int b, double t) {
        t = Math.max(0, Math.min(1, t));
        int r = (int) (((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
        int g = (int) (((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
        int bl = (int) ((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
        return (r << 16) | (g << 8) | bl;
    }
}
