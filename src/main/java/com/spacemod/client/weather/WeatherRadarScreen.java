package com.spacemod.client.weather;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.spacemod.SpaceMod;
import com.spacemod.content.WeatherRadarBlockEntity;
import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.weather.ChartMaker;
import com.spacemod.weather.FrontDiagnosis;
import com.spacemod.weather.Fronts;
import com.spacemod.weather.StormTracker;
import com.spacemod.weather.Surface;
import com.spacemod.weather.Troughs;
import com.spacemod.weather.WeatherLocal;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * The Weather Radar's scope: the planet as seen from straight above the radar (an orthographic
 * globe, the radar at the centre). Four views (tabs, or keys 1-4):
 * <ul>
 * <li><b>Radar:</b> rain and snow in radar colours and storms in magenta; the sweep turns with the
 *     dish and each new weather step is painted in behind it.</li>
 * <li><b>Chart:</b> the current weather chart (an analysis of now, not a forecast): isobars every
 *     4 hPa, highs and lows, fronts in the standard symbols (cold: blue triangles on the side it
 *     moves toward; warm: red semicircles; stationary: alternating; occluded: purple, both),
 *     squall lines (dash-dot-dot), pressure troughs (yellow dashes), rain and fog shading, and thin dashes for boundaries the
 *     analysis finds that no designed front covers.</li>
 * <li><b>Storms:</b> the storms being tracked, with their motion over the next weather hour and
 *     estimated arrival at the radar (or no predicted impact).</li>
 * <li><b>Fog and visibility:</b> estimated surface visibility, tinted by fog kind.</li>
 * </ul>
 * Drag to turn the planet, scroll to zoom, R to come back over the radar. Rotation is optional
 * (Nov 29): it only spins the dish and the sweep; without it each new step shows at once.
 */
public final class WeatherRadarScreen extends Screen {
    private static final int TEX = 256;
    private static final int GREEN = 0x55FF77;
    private static final double[] RINGS = {50, 100, 250, 500, 1000, 2000, 4000, 8000};
    private static final String[] VIEWS = {"Radar", "Chart", "Storms", "Fog & visibility", "Forecast", "Warnings", "Observation"};
    private static final int RADAR = 0, CHART = 1, STORMS = 2, FOG = 3, FORECAST = 4, WARNINGS = 5, OBS = 6;
    /** Clickable bits of text this frame: x0, x1, y, and what a click does. */
    private record Click(int x0, int x1, int y, Runnable action) {}
    private final List<Click> clicks = new ArrayList<>();
    private static int lastLead = 0;
    private static final int TEXT_ROWS = 9;

    private static int lastView = RADAR;

    private final BlockPos pos;
    /** The view's centre (body-fixed unit vector); null = over the radar. */
    @Nullable private V3 centre;
    private double zoom = 1;
    private boolean viewDirty = true;
    private long lastPaintNanos;
    private int view = lastView;
    private final int[] tabX = new int[8];
    private int lead = lastLead;
    private int paintedForecast = -1;
    private final int[] leadX = new int[com.spacemod.weather.Forecaster.LEADS.length + 1];
    private int leadY = -100;

    private DynamicTexture shownTex, nextTex;
    private ResourceLocation shownId, nextId;
    private int paintedFor = -1, paintedChart = -1;
    private boolean pending;
    private double sweepFrom, revealed, lastAngle = Double.NaN;

    public WeatherRadarScreen(BlockPos pos) {
        super(Component.literal("Weather Radar"));
        this.pos = pos;
    }

    public static void open(BlockPos pos) {
        Minecraft mc = Minecraft.getInstance();
        mc.tell(() -> mc.setScreen(new WeatherRadarScreen(pos)));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /** No menu blur over the scope. */
    @Override
    public void renderBackground(GuiGraphics gg, int mouseX, int mouseY, float pt) {
    }

    @Override
    public void removed() {
        var tm = Minecraft.getInstance().getTextureManager();
        if (shownId != null) tm.release(shownId);
        if (nextId != null) tm.release(nextId);
        shownId = nextId = null;
        shownTex = nextTex = null;
    }

    // ------------------------------------------------------------------ view

    private int discRadius() {
        return Math.max(40, Math.min(width - 20, height - 34 - 11 * TEXT_ROWS) / 2 - 4);
    }

    private int cx() { return width / 2; }

    private int cy() { return 22 + discRadius(); }

    private static V3[] basis(V3 c) {
        V3 east = Math.abs(c.y()) > 0.9999 ? new V3(0, 0, 1) : new V3(-c.z(), 0, c.x()).normalize();
        V3 north = east.cross(c).normalize();
        return new V3[]{east, north};
    }

    private void setView(int v) {
        if (v == view) return;
        view = lastView = v;
        viewDirty = true;
        pending = false;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (button == 0 && my >= 4 && my <= 16) {
            for (int i = 0; i < VIEWS.length; i++) if (mx >= tabX[i] && mx < tabX[i + 1] - 6) { setView(i); return true; }
        }
        if (button == 0) for (Click c : clicks) if (mx >= c.x0 && mx < c.x1 && my >= c.y - 2 && my <= c.y + 10) { c.action.run(); return true; }
        if (button == 0 && view == FORECAST && my >= leadY - 2 && my <= leadY + 10) {
            for (int i = 0; i + 1 < leadX.length; i++) if (mx >= leadX[i] && mx < leadX[i + 1] - 4) { setLead(i); return true; }
        }
        return super.mouseClicked(mx, my, button);
    }

    private void setLead(int i) {
        i = Math.max(0, Math.min(com.spacemod.weather.Forecaster.LEADS.length - 1, i));
        if (i == lead) return;
        lead = lastLead = i;
        viewDirty = true;
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (button != 0) return super.mouseDragged(mx, my, button, dx, dy);
        V3 c = centre != null ? centre : radarDir();
        if (c == null) return true;
        V3[] b = basis(c);
        double k = 1.0 / (discRadius() * zoom);
        centre = c.add(b[0].scale(-dx * k)).add(b[1].scale(dy * k)).normalize();
        viewDirty = true;
        return true;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        zoom = Math.max(1, Math.min(64, zoom * Math.pow(1.25, sy)));
        viewDirty = true;
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (key == GLFW.GLFW_KEY_R) { centre = null; viewDirty = true; return true; }
        if (key >= GLFW.GLFW_KEY_1 && key <= GLFW.GLFW_KEY_7) { setView(key - GLFW.GLFW_KEY_1); return true; }
        if (view == FORECAST && key == GLFW.GLFW_KEY_RIGHT) { setLead(lead + 1); return true; }
        if (view == FORECAST && key == GLFW.GLFW_KEY_LEFT) { setLead(lead - 1); return true; }
        return super.keyPressed(key, scan, mods);
    }

    @Nullable
    private V3 radarDir() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return null;
        Planet planet = Planets.round(mc.level.dimension());
        if (planet == null) return null;
        double[] xz = WeatherRadarBlockEntity.worldXZ(mc.level, pos);
        return ClientPlanet.direction(planet, xz[0], xz[1]);
    }

    // ------------------------------------------------------------------ painting

    private void ensureTextures() {
        if (shownTex != null) return;
        var tm = Minecraft.getInstance().getTextureManager();
        shownTex = new DynamicTexture(new NativeImage(TEX, TEX, true));
        nextTex = new DynamicTexture(new NativeImage(TEX, TEX, true));
        shownId = SpaceMod.id("weather_radar_a");
        nextId = SpaceMod.id("weather_radar_b");
        tm.register(shownId, shownTex);
        tm.register(nextId, nextTex);
    }

    /** Paints a snapshot as seen from the view centre into a texture, in the given view's style. */
    private void paint(DynamicTexture tex, WeatherClient.Snap s, V3 c, int mode) {
        NativeImage img = tex.getPixels();
        if (img == null) return;
        V3[] b = basis(c);
        V3 e = b[0], n = b[1];
        CubeGrid g = s.g;
        int[] cells = new int[9];
        double[] w = new double[9];
        double[] kind = new double[4];
        double[] pres = mode == CHART ? new double[TEX * TEX] : null;
        int[] col = new int[TEX * TEX];
        boolean[] inside = new boolean[TEX * TEX];
        for (int j = 0; j < TEX; j++) {
            for (int i = 0; i < TEX; i++) {
                double u = (i + 0.5) / (TEX / 2.0) - 1, v = 1 - (j + 0.5) / (TEX / 2.0);
                if (u * u + v * v > 1) continue;
                inside[j * TEX + i] = true;
                double a = u / zoom, bb = v / zoom, rr = a * a + bb * bb;
                V3 p = c.scale(Math.sqrt(Math.max(0, 1 - rr))).add(e.scale(a)).add(n.scale(bb));
                int cnt = g.weights(p, cells, w);
                double rain = 0, thunder = 0, sea = 0, snow = 0, fog = 0, pr = 0;
                java.util.Arrays.fill(kind, 0.0);
                for (int t = 0; t < cnt; t++) {
                    int k = cells[t];
                    rain += w[t] * s.rain[k] / 1.5; thunder += w[t] * s.thunder[k]; sea += w[t] * s.sea[k]; snow += w[t] * s.snow[k];
                    fog += w[t] * s.fog[k]; pr += w[t] * s.pres[k];
                    kind[s.fogKind[k]] += w[t] * s.fog[k];
                }
                int fk = kind[1] >= kind[2] && kind[1] >= kind[3] ? 1 : kind[2] >= kind[3] ? 2 : 3;
                col[j * TEX + i] = switch (mode) {
                    case CHART -> chartColour(rain, snow, sea, fog);
                    case FOG -> fogColour(Surface.visibility(fog, rain), fk, sea);
                    case WARNINGS -> mix(colour(rain, thunder, sea, snow), 0, 0.25);
                    default -> colour(rain, thunder, sea, snow);
                };
                if (pres != null) pres[j * TEX + i] = pr;
            }
        }
        // isobars every 4 hPa (around 1012), one pixel wide where the band changes
        if (pres != null) {
            for (int j = 0; j < TEX - 1; j++) for (int i = 0; i < TEX - 1; i++) {
                int k = j * TEX + i;
                if (!inside[k] || !inside[k + 1] || !inside[k + TEX]) continue;
                long b0 = Math.round(Math.floor((pres[k] + 1) / 4)), b1 = Math.round(Math.floor((pres[k + 1] + 1) / 4)), b2 = Math.round(Math.floor((pres[k + TEX] + 1) / 4));
                if (b0 != b1 || b0 != b2) col[k] = mix(col[k], rgb(70, 70, 80), 0.75);
            }
        }
        for (int j = 0; j < TEX; j++) for (int i = 0; i < TEX; i++) img.setPixelRGBA(i, j, inside[j * TEX + i] ? abgr(col[j * TEX + i]) : 0);
        tex.upload();
    }

    /** Radar colours over a dark land/sea base: rain green-yellow-red, snow blue-white, storms magenta. */
    static int colour(double rain, double thunder, double sea, double snow) {
        int base = sea > 0.5 ? rgb(8, 16, 34) : rgb(16, 34, 18);
        if (rain < 0.05) return base;
        int r = snow > 0.5 ? mix(rgb(120, 170, 255), rgb(240, 250, 255), rain)
                : rain < 0.35 ? mix(rgb(30, 150, 40), rgb(230, 230, 40), rain / 0.35)
                : rain < 0.7 ? mix(rgb(230, 230, 40), rgb(240, 120, 20), (rain - 0.35) / 0.35)
                : mix(rgb(240, 120, 20), rgb(220, 30, 30), Math.min(1, (rain - 0.7) / 0.3));
        if (thunder > 0.5) r = mix(r, rgb(230, 40, 230), Math.min(1, (thunder - 0.5) * 2));
        return mix(base, r, Math.min(1, 0.45 + rain));
    }

    /** Chart colours: pale land and sea, rain green, snow blue, fog grey. */
    static int chartColour(double rain, double snow, double sea, double fog) {
        int c = sea > 0.5 ? rgb(200, 216, 232) : rgb(226, 224, 206);
        if (fog > 0.15) c = mix(c, rgb(165, 165, 160), Math.min(0.7, fog * 0.8));
        if (rain > 0.08) c = mix(c, snow > 0.5 ? rgb(150, 170, 245) : rgb(120, 200, 120), Math.min(0.8, 0.3 + rain));
        return c;
    }

    /** Visibility colours over a dark base: the worse the visibility, the brighter; tinted by fog kind (radiation grey, advection blue-grey, frontal green-grey). */
    static int fogColour(double vis, int kind, double sea) {
        int base = sea > 0.5 ? rgb(8, 16, 34) : rgb(16, 34, 18);
        if (vis >= Surface.CLEAR) return base;
        int tint = kind == 2 ? rgb(190, 205, 235) : kind == 3 ? rgb(200, 225, 195) : rgb(225, 225, 225);
        double t = vis < 50 ? 1 : vis < 150 ? 0.75 : vis < 400 ? 0.5 : 0.25;
        return mix(base, tint, t);
    }

    // ------------------------------------------------------------------ render

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float pt) {
        gg.fill(0, 0, width, height, 0xFF05080A);
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !(mc.level.getBlockEntity(pos) instanceof WeatherRadarBlockEntity be)) { onClose(); return; }
        int cx = cx(), cy = cy(), R = discRadius();
        tabs(gg);
        WeatherClient.Snap s = WeatherClient.forLevel(mc.level);
        Planet planet = Planets.round(mc.level.dimension());
        V3 radar = radarDir();
        if (s == null || planet == null || radar == null) {
            gg.drawCenteredString(font, "No weather here (not a planet with air, or nothing received yet).", cx, cy, 0xFFE0E0E0);
            super.render(gg, mouseX, mouseY, pt);
            return;
        }
        if (view == OBS) { // the station report, no scope
            clicks.clear();
            double[] oxz = WeatherRadarBlockEntity.worldXZ(mc.level, pos);
            com.spacemod.weather.Metar.Obs o = WeatherClient.observe(mc.level, oxz[0], oxz[1]);
            int y = 26;
            if (o == null) y = line(gg, "No observation here.", y, 0xFFE0E0E0);
            else {
                double lat = Math.toDegrees(Math.asin(radar.y())), lon = Math.toDegrees(Math.atan2(radar.z(), radar.x()));
                y = line(gg, "Observed now at the radar (not a forecast). The report as a METAR:", y, 0xFFA0A0A0);
                y = line(gg, com.spacemod.weather.Metar.encode(o), y, 0xFFFFD070) + 6;
                y = line(gg, "Decoded:", y, 0xFFA0A0A0);
                for (String w : com.spacemod.weather.Metar.decoded(o, String.format("%.1f%s %.1f%s", Math.abs(lat), lat >= 0 ? "N" : "S", Math.abs(lon), lon >= 0 ? "E" : "W")))
                    y = line(gg, w, y, 0xFFFFFFFF) + 2;
                y = line(gg, "Units: 1 block = 1 metre. Visibility 9999 = 1,000 blocks or more. Cloud heights in tens of blocks above the ground (a real METAR uses hundreds of feet). Times are weather time.", y + 6, 0xFF808080);
                line(gg, "Groups: station, day+time Z, wind (from, speed, gusts in m/s), visibility, weather (- light, + heavy, TS thunderstorm, RA rain, SN snow, BR mist, FG fog), sky (FEW SCT BKN OVC + base, CB storm cloud, VV sky hidden), temperature/dewpoint (M = minus), Q pressure (hPa), RMK: PTND pressure change in the last weather hour, SPRD spread, SFC ground temperature.", y, 0xFF808080);
            }
            String help = "1-7 or click: views   Esc: close";
            line(gg, help, height - 13, 0xFF808080);
            super.render(gg, mouseX, mouseY, pt);
            return;
        }
        ensureTextures();
        ChartMaker.Data chart = WeatherClient.chart(mc.level);
        V3 c = centre != null ? centre : radar;
        boolean running = be.running();
        float speed = be.getSpeed();
        // the sweep: same angle as the dish
        double ang = running ? WeatherRadarRenderer.angle(mc.level, Math.abs(speed), pt) : (Double.isNaN(lastAngle) ? 0 : lastAngle);
        if (running && !Double.isNaN(lastAngle)) {
            double d = ang - lastAngle;
            d -= 360 * Math.floor((d + 180) / 360);
            if (pending) revealed += Math.abs(d);
        }
        lastAngle = ang;
        long now = System.nanoTime();
        if (view == RADAR) {
            // on view changes repaint at once (20 a second at most); a new step is painted behind the sweep
            if (viewDirty && now - lastPaintNanos > 50_000_000L) {
                paint(shownTex, s, c, RADAR);
                lastPaintNanos = now;
                viewDirty = false;
                pending = false;
                paintedFor = WeatherClient.received;
            } else if (!running && paintedFor != WeatherClient.received && !viewDirty) {
                // the dish standing still: the new picture at once (rotation is optional)
                paint(shownTex, s, c, RADAR);
                paintedFor = WeatherClient.received;
                pending = false;
            } else if (running && paintedFor != WeatherClient.received && !viewDirty) {
                if (pending) swap(); // a step came before the sweep finished: show what had come, start again
                paint(nextTex, s, c, RADAR);
                paintedFor = WeatherClient.received;
                pending = true;
                revealed = 0;
                sweepFrom = ang;
            }
            if (pending && revealed >= 360) { swap(); pending = false; }
        } else if (view == FORECAST) {
            WeatherClient.requestForecast(mc.level);
            WeatherClient.ForecastFrame fr = frame(mc.level);
            if (fr != null && ((viewDirty && now - lastPaintNanos > 50_000_000L) || paintedForecast != WeatherClient.forecastsReceived)) {
                paint(shownTex, fr.snap(), c, CHART);
                lastPaintNanos = now;
                viewDirty = false;
                paintedForecast = WeatherClient.forecastsReceived;
            }
        } else if ((viewDirty && now - lastPaintNanos > 50_000_000L) || paintedFor != WeatherClient.received) {
            paint(shownTex, s, c, view);
            lastPaintNanos = now;
            viewDirty = false;
            paintedFor = WeatherClient.received;
            paintedChart = WeatherClient.chartsReceived;
        }
        // the disc
        gg.flush();
        Matrix4f m = gg.pose().last().pose();
        float dim = 1f;
        sector(m, shownId, cx, cy, R, 0, 360, dim);
        if (view == RADAR && pending && running) sector(m, nextId, cx, cy, R, sweepFrom, sweepFrom + revealed, dim);
        V3[] bas = basis(c);
        Proj proj = new Proj(c, bas[0], bas[1], zoom, cx, cy, R);
        double planetR = planet.radius();
        // overlays
        List<Label> labels = new ArrayList<>();
        if (chart != null && view == CHART) chartOverlay(m, proj, s, chart, labels, dim);
        if (chart != null && view == STORMS) stormOverlay(m, proj, chart, labels, dim);
        WeatherClient.ForecastFrame shownFrame = view == FORECAST ? frame(mc.level) : null;
        if (view == WARNINGS && be.hazard() != com.spacemod.weather.Warnings.Hazard.OFF) {
            // the warning's radius round the radar
            Tri t = new Tri(m, 1f);
            double a = be.radius() / planetR;
            V3 a0 = Math.abs(radar.y()) > 0.99 ? new V3(1, 0, 0) : new V3(0, 1, 0);
            V3 e1 = a0.cross(radar).normalize(), e2 = radar.cross(e1);
            float[] prev = null;
            for (int i = 0; i <= 64; i++) {
                double around = 2 * Math.PI * i / 64;
                float[] q = proj.at(radar.scale(Math.cos(a)).add(e1.scale(Math.sin(a) * Math.cos(around))).add(e2.scale(Math.sin(a) * Math.sin(around))).normalize());
                if (prev != null && q != null) t.line(prev[0], prev[1], q[0], q[1], 2f, 0xFFB030, 1f);
                prev = q;
            }
            t.draw();
        }
        if (shownFrame != null) {
            chartOverlay(m, proj, shownFrame.snap(), new ChartMaker.Data(shownFrame.time(), shownFrame.fronts(), shownFrame.squalls(), List.of(), new int[0], new byte[0]), labels, dim);
            labels.add(new Label(cx, cy + R - 16, String.format("FORECAST +%.0f h", shownFrame.lead()), 0xFFB07000, false));
        }
        // range rings and the radar's place
        if (centre == null && view != CHART && view != FORECAST) {
            int drawn = 0;
            for (double d : RINGS) {
                double rr = Math.sin(Math.min(Math.PI / 2, d / planetR)) * zoom;
                if (rr < 0.12 || rr > 0.98 || drawn >= 4) continue;
                ring(gg, cx, cy, rr * R, 0x6055FF77);
                String label = d >= 1000 ? String.format("%.0f km", d / 1000) : String.format("%.0f m", d);
                gg.drawString(font, label, cx + (int) (rr * R * 0.7071) + 3, cy - (int) (rr * R * 0.7071) - 9, 0xA055FF77, false); // up and right, off the centre
                drawn++;
            }
        }
        float[] rp = proj.at(radar);
        if (rp != null) {
            int x = Math.round(rp[0]), y = Math.round(rp[1]);
            int colr = view == CHART || view == FORECAST ? 0xFF000000 : 0xFFFFFFFF;
            gg.fill(x - 3, y, x + 4, y + 1, colr);
            gg.fill(x, y - 3, x + 1, y + 4, colr);
        }
        for (Label l : labels) {
            if (l.big) {
                gg.pose().pushPose();
                gg.pose().translate(l.x, l.y, 0);
                gg.pose().scale(2, 2, 1);
                gg.drawString(font, l.text, -font.width(l.text) / 2, -4, l.colour, false);
                gg.pose().popPose();
            } else gg.drawString(font, l.text, Math.round(l.x - font.width(l.text) / 2f), Math.round(l.y), l.colour, false);
        }
        // the sweep line and its fading trail
        if (running && view == RADAR) {
            gg.flush();
            trail(m, cx, cy, R, ang);
        }
        ring(gg, cx, cy, R, view == FORECAST ? 0xFFFFB030 : 0xFF55FF77); // amber rim: forecast, not observed
        gg.drawString(font, "N", cx - 2, cy - R + 3, 0xFF55FF77, false); // inside the rim, clear of the title
        // text
        double[] xz = WeatherRadarBlockEntity.worldXZ(mc.level, pos);
        WeatherLocal l = WeatherClient.local(mc.level, xz[0], xz[1]);
        Surface sf = WeatherClient.surface(mc.level, xz[0], xz[1]);
        int ty = cy + R + 6, tx = cx - R;
        String state = running ? String.format("dish turning at %.0f RPM", Math.abs(speed)) : "dish still";
        double lat = Math.toDegrees(Math.asin(radar.y())), lon = Math.toDegrees(Math.atan2(radar.z(), radar.x()));
        clicks.clear();
        int row = line(gg, String.format("Radar %.1f%s %.1f%s, %s", Math.abs(lat), lat >= 0 ? "N" : "S", Math.abs(lon), lon >= 0 ? "E" : "W", state),
                ty, 0xFFE0E0E0);
        if (l != null) row = line(gg, String.format("At the radar: %s, rain %.0f%%, cloud %.0f%%, %.1f C, wind %.1f m/s%s",
                l.storm() ? "storm" : l.wet() ? (l.snow() ? "snow" : "rain") : l.cloud() > 0.6 ? "overcast" : l.cloud() > 0.25 ? "cloudy" : "clear",
                l.rain() * 100, l.cloud() * 100, l.temperature(), Math.hypot(l.windEast(), l.windNorth()),
                sf == null ? "" : ", visibility " + (sf.visibility() >= Surface.CLEAR ? "unlimited" : String.format("about %.0f blocks", sf.visibility()))), row, 0xFFC0C0C0);
        switch (view) {
            case CHART -> row = chartText(gg, chart, s, tx, row);
            case STORMS -> row = stormText(gg, chart, radar, planetR, tx, row);
            case FOG -> row = fogText(gg, sf, tx, row);
            case FORECAST -> row = forecastText(gg, mc.level, s, radar, row);
            case WARNINGS -> row = warningText(gg, be, row);
            default -> row = line(gg, "Observed now: rain green to red, snow blue to white, thunderstorms magenta.", row, 0xFF909090);
        }
        String help = String.format("zoom x%.1f   1-7 or click: views   drag: turn   scroll: zoom   R: back over the radar   Esc: close", zoom);
        line(gg, help, Math.max(row, height - 11 * font.split(Component.literal(help), width - 16).size() - 2), 0xFF808080);
        super.render(gg, mouseX, mouseY, pt);
    }

    /** A line of text centred under the scope, wrapped to the screen's width; returns the next row. */
    private int line(GuiGraphics gg, String s, int y, int colour) {
        for (var part : font.split(Component.literal(s), width - 16)) {
            gg.drawString(font, part, (width - font.width(part)) / 2, y, colour, true);
            y += 11;
        }
        return y;
    }

    private void tabs(GuiGraphics gg) {
        int total = 0;
        for (String v : VIEWS) total += font.width(v) + 14;
        int x = width / 2 - total / 2;
        for (int i = 0; i < VIEWS.length; i++) {
            tabX[i] = x;
            String t = (i + 1) + " " + VIEWS[i];
            int w = font.width(t);
            if (i == view) gg.fill(x - 3, 4, x + w + 3, 16, 0xFF1E4A2A);
            gg.drawString(font, t, x, 6, i == view ? 0xFFFFFFFF : 0xFF80A088, false);
            x += w + 14;
        }
        tabX[VIEWS.length] = x;
    }

    // ------------------------------------------------------------------ chart

    private record Label(float x, float y, String text, int colour, boolean big) {}

    /** Orthographic projection of the view: a body-fixed direction to screen pixels, or null when it is behind the planet or outside the disc. */
    private record Proj(V3 c, V3 e, V3 n, double zoom, int cx, int cy, int R) {
        @Nullable
        float[] at(V3 p) {
            if (p.dot(c) <= 0) return null;
            double x = p.dot(e) * zoom, y = p.dot(n) * zoom;
            if (x * x + y * y > 1) return null;
            return new float[]{(float) (cx + x * R), (float) (cy - y * R)};
        }
    }

    private static final int BLUE = 0x2050E0, RED = 0xD02020, PURPLE = 0x9030B0, MAGENTA = 0xC020A0, YELLOW = 0xE8C020;
    /** Troughs of the last snapshot and fronts drawn (worked out again only when either changes). */
    private Object troughKey1, troughKey2;
    private List<List<V3>> troughs = List.of();

    private void chartOverlay(Matrix4f m, Proj proj, WeatherClient.Snap s, ChartMaker.Data chart, List<Label> labels, float dim) {
        Tri t = new Tri(m, dim);
        // boundaries the analysis finds: short thin dashes along the isotherms
        if (chart.diagCells().length > 0) {
            CubeGrid g = s.g;
            double[] tt = new double[g.cells], gx = new double[g.cells], gy = new double[g.cells], gz = new double[g.cells];
            for (int k = 0; k < g.cells; k++) tt[k] = s.temp[k];
            g.gradient(tt, gx, gy, gz);
            for (int i = 0; i < chart.diagCells().length; i++) {
                int k = chart.diagCells()[i];
                if (k < 0 || k >= g.cells) continue;
                V3 x = new V3(g.cx[k], g.cy[k], g.cz[k]);
                V3 grad = new V3(gx[k], gy[k], gz[k]);
                if (grad.length() < 1e-9) continue;
                V3 along = x.cross(grad).normalize();
                double half = 0.4 * g.h;
                float[] a = proj.at(x.scale(Math.cos(half)).add(along.scale(Math.sin(half))).normalize());
                float[] b = proj.at(x.scale(Math.cos(half)).add(along.scale(-Math.sin(half))).normalize());
                if (a == null || b == null) continue;
                int kind = chart.diagKinds()[i];
                int col = kind == FrontDiagnosis.COLD ? BLUE : kind == FrontDiagnosis.WARM ? RED : kind == FrontDiagnosis.OCCLUDED ? PURPLE : 0x806080;
                t.line(a[0], a[1], b[0], b[1], 1f, col, 0.6f);
            }
        }
        // squall lines: dash-dot-dot
        for (Fronts.Squall q : chart.squalls()) {
            Fronts.Front line = new Fronts.Front();
            line.pts = q.pts;
            List<float[]> pts = new ArrayList<>();
            List<V3> sph = new ArrayList<>();
            screenLine(proj, line, pts, sph);
            dashDotDot(t, pts, MAGENTA);
        }
        // pressure troughs: yellow dashes
        if (s.pres != null && s.g != null) {
            if (troughKey1 != s.pres || troughKey2 != chart.fronts()) {
                troughKey1 = s.pres;
                troughKey2 = chart.fronts();
                troughs = Troughs.find(s.g, s.pres, chart.fronts(), chart.squalls());
            }
            for (List<V3> tr : troughs) {
                List<float[]> pts = new ArrayList<>();
                for (V3 v : tr) pts.add(proj.at(v));
                dashed(t, pts, YELLOW);
            }
        }
        // fronts
        for (Fronts.Front f : chart.fronts()) front(t, proj, f);
        t.draw();
        // highs and lows
        float[] sys = s.systems;
        for (int i = 0; sys != null && i + 3 < sys.length; i += 4) {
            if (Math.abs(sys[i + 3]) < 2) continue;
            float[] p = proj.at(new V3(sys[i], sys[i + 1], sys[i + 2]).normalize());
            if (p == null) continue;
            boolean low = sys[i + 3] < 0;
            labels.add(new Label(p[0], p[1], low ? "L" : "H", low ? 0xFF000000 | RED : 0xFF000000 | BLUE, true));
            labels.add(new Label(p[0], p[1] + 10, String.format("%.0f", 1013 + sys[i + 3]), 0xFF303030, false));
        }
    }

    /** A front drawn with its standard symbols. */
    private void front(Tri t, Proj proj, Fronts.Front f) {
        List<float[]> pts = new ArrayList<>();
        List<V3> sph = new ArrayList<>();
        screenLine(proj, f, pts, sph);
        if (pts.size() < 2) return;
        int lineCol = switch (f.kind) { case Fronts.COLD -> BLUE; case Fronts.WARM -> RED; case Fronts.OCCLUDED -> PURPLE; default -> BLUE; };
        double spacing = 18, size = 4.5;
        double run = 0, next = spacing / 2;
        int sym = 0;
        for (int i = 0; i + 1 < pts.size(); i++) {
            float[] a = pts.get(i), b = pts.get(i + 1);
            if (a == null || b == null) continue;
            double dx = b[0] - a[0], dy = b[1] - a[1], len = Math.hypot(dx, dy);
            if (len < 1e-6) continue;
            int col = f.kind == Fronts.STATIONARY ? (((int) ((run + len / 2) / spacing)) % 2 == 0 ? BLUE : RED) : lineCol;
            t.line(a[0], a[1], b[0], b[1], 2f, col, 1f);
            // symbols along this segment
            while (next <= run + len) {
                double tt = (next - run) / len;
                float px = (float) (a[0] + dx * tt), py = (float) (a[1] + dy * tt);
                double ux = dx / len, uy = dy / len;
                // which screen side is the cold side here
                V3 sp = sph.get(i);
                double[] d = Fronts.distance(f, sp);
                V3 cold = sp.scale(Math.cos(0.01)).add(new V3(d[2], d[3], d[4]).scale(Math.sin(0.01))).normalize();
                float[] cp = proj.at(cold), here = proj.at(sp);
                double nx = -uy, ny = ux;
                int coldSide = cp == null || here == null ? 1 : ((cp[0] - here[0]) * nx + (cp[1] - here[1]) * ny) >= 0 ? 1 : -1;
                switch (f.kind) {
                    case Fronts.COLD -> t.triangle(px, py, ux, uy, -coldSide, size, BLUE);
                    case Fronts.WARM -> t.semicircle(px, py, ux, uy, coldSide, size, RED);
                    case Fronts.STATIONARY -> {
                        if (sym % 2 == 0) t.triangle(px, py, ux, uy, -coldSide, size, BLUE);
                        else t.semicircle(px, py, ux, uy, coldSide, size, RED);
                    }
                    default -> {
                        if (sym % 2 == 0) t.triangle(px, py, ux, uy, -coldSide, size, PURPLE);
                        else t.semicircle(px, py, ux, uy, -coldSide, size, PURPLE);
                    }
                }
                sym++;
                next += spacing;
            }
            run += len;
        }
    }

    /** A line's points densified on the sphere and projected (null where hidden), with the sphere point of each. */
    private static void screenLine(Proj proj, Fronts.Front f, List<float[]> pts, List<V3> sph) {
        int n = f.count();
        for (int i = 0; i + 1 < n; i++) {
            V3 a = f.point(i), b = f.point(i + 1);
            for (int j = 0; j < 4; j++) {
                double t = j / 4.0;
                V3 p = a.scale(1 - t).add(b.scale(t)).normalize();
                pts.add(proj.at(p));
                sph.add(p);
            }
        }
        V3 last = f.point(n - 1);
        pts.add(proj.at(last));
        sph.add(last);
    }

    /** A squall line's dash-dot-dot pattern along a projected line. */
    private static void dashDotDot(Tri t, List<float[]> pts, int col) {
        pattern(t, pts, col, new double[]{8, 3, 2, 3, 2, 3}); // on, off, on, off, on, off
    }

    /** A trough's plain dashes along a projected line. */
    private static void dashed(Tri t, List<float[]> pts, int col) {
        pattern(t, pts, col, new double[]{6, 4});
    }

    private static void pattern(Tri t, List<float[]> pts, int col, double[] pattern) {
        int pi = 0;
        double left = pattern[0];
        for (int i = 0; i + 1 < pts.size(); i++) {
            float[] a = pts.get(i), b = pts.get(i + 1);
            if (a == null || b == null) continue;
            double dx = b[0] - a[0], dy = b[1] - a[1], len = Math.hypot(dx, dy), at = 0;
            while (at < len) {
                double step = Math.min(left, len - at);
                if (pi % 2 == 0) t.line((float) (a[0] + dx * at / len), (float) (a[1] + dy * at / len), (float) (a[0] + dx * (at + step) / len), (float) (a[1] + dy * (at + step) / len), 2f, col, 1f);
                at += step;
                left -= step;
                if (left <= 1e-6) { pi = (pi + 1) % pattern.length; left = pattern[pi]; }
            }
        }
    }

    private int chartText(GuiGraphics gg, @Nullable ChartMaker.Data chart, WeatherClient.Snap s, int x, int y) {
        if (chart == null) {
            return line(gg, "No chart received yet.", y, 0xFF909090);
        }
        y = line(gg, String.format("Analysis of now (observed, not a forecast), weather hour %.1f: %d fronts, %d squall lines, %d troughs; isobars every 4 hPa",
                chart.time(), chart.fronts().size(), chart.squalls().size(), troughs.size()), y, 0xFFC0C0C0) + 1;
        // legend with the real symbols, centred
        String[] names = {"cold", "warm", "stationary", "occluded", "squall line", "trough", "analysed"};
        int total = 0;
        for (String nm : names) total += 26 + font.width(nm) + 10;
        x = (width - total + 10) / 2;
        gg.flush();
        Tri t = new Tri(gg.pose().last().pose(), 1f);
        int lx = x;
        int[] xs = new int[names.length];
        for (int i = 0; i < names.length; i++) {
            xs[i] = lx;
            float y0 = y + 4;
            switch (i) {
                case 0 -> { t.line(lx, y0, lx + 22, y0, 2, BLUE, 1); t.triangle(lx + 11, y0, 1, 0, -1, 4, BLUE); }
                case 1 -> { t.line(lx, y0, lx + 22, y0, 2, RED, 1); t.semicircle(lx + 11, y0, 1, 0, -1, 4, RED); }
                case 2 -> { t.line(lx, y0, lx + 11, y0, 2, BLUE, 1); t.line(lx + 11, y0, lx + 22, y0, 2, RED, 1); t.triangle(lx + 5, y0, 1, 0, -1, 4, BLUE); t.semicircle(lx + 17, y0, 1, 0, 1, 4, RED); }
                case 3 -> { t.line(lx, y0, lx + 22, y0, 2, PURPLE, 1); t.triangle(lx + 5, y0, 1, 0, -1, 4, PURPLE); t.semicircle(lx + 17, y0, 1, 0, -1, 4, PURPLE); }
                case 4 -> { List<float[]> p = List.of(new float[]{lx, y0}, new float[]{lx + 22, y0}); dashDotDot(t, p, MAGENTA); }
                case 5 -> { List<float[]> p = List.of(new float[]{lx, y0}, new float[]{lx + 22, y0}); dashed(t, p, YELLOW); }
                default -> { t.line(lx + 2, y0, lx + 8, y0, 1, BLUE, 0.6f); t.line(lx + 14, y0, lx + 20, y0, 1, RED, 0.6f); }
            }
            lx += 26 + font.width(names[i]) + 10;
        }
        t.draw();
        for (int i = 0; i < names.length; i++) gg.drawString(font, names[i], xs[i] + 26, y, 0xFFB0B0B0, true);
        y += 12;
        return line(gg, "Shading: rain green, snow blue, fog grey. Trough: low pressure stretching out from a low. \"Analysed\": temperature boundaries no front covers.", y, 0xFF808080);
    }

    // ------------------------------------------------------------------ storms

    private static int stormColour(StormTracker.Storm s) {
        return s.thunder() >= StormTracker.PEAK_THUNDER ? 0xE040E0 : s.snow() ? 0xA0C0FF : 0xFF9030;
    }

    private void stormOverlay(Matrix4f m, Proj proj, ChartMaker.Data chart, List<Label> labels, float dim) {
        Tri t = new Tri(m, dim);
        for (StormTracker.Storm s : chart.storms()) {
            V3 c = s.centre();
            int col = stormColour(s);
            // its extent
            V3 a0 = Math.abs(c.y()) > 0.99 ? new V3(1, 0, 0) : new V3(0, 1, 0);
            V3 e1 = a0.cross(c).normalize(), e2 = c.cross(e1);
            float[] prev = null;
            for (int i = 0; i <= 32; i++) {
                double ang = 2 * Math.PI * i / 32;
                V3 p = c.scale(Math.cos(s.radius())).add(e1.scale(Math.sin(s.radius()) * Math.cos(ang))).add(e2.scale(Math.sin(s.radius()) * Math.sin(ang))).normalize();
                float[] q = proj.at(p);
                if (prev != null && q != null) t.line(prev[0], prev[1], q[0], q[1], 1.5f, col, 0.9f);
                prev = q;
            }
            // where it would be in a weather hour
            float[] from = proj.at(c), to = proj.at(StormTracker.ahead(c, new V3(s.vx(), s.vy(), s.vz()), 1.0));
            if (from != null && to != null) {
                double dx = to[0] - from[0], dy = to[1] - from[1], len = Math.hypot(dx, dy);
                t.line(from[0], from[1], to[0], to[1], 1.5f, 0xFFFFFF, 0.9f);
                if (len > 4) {
                    double ux = dx / len, uy = dy / len;
                    t.tri(to[0], to[1], (float) (to[0] - ux * 5 - uy * 3), (float) (to[1] - uy * 5 + ux * 3), (float) (to[0] - ux * 5 + uy * 3), (float) (to[1] - uy * 5 - ux * 3), 0xFFFFFF, 0.9f);
                }
            }
            if (from != null) labels.add(new Label(from[0], from[1] - 12, "#" + s.id(), 0xFF000000 | col, false));
        }
        t.draw();
    }

    private int stormText(GuiGraphics gg, @Nullable ChartMaker.Data chart, V3 radar, double planetR, int x, int y) {
        if (chart == null) {
            return line(gg, "No chart received yet.", y, 0xFF909090);
        }
        y = line(gg, String.format("Storms tracked at weather hour %.1f (observed). Arrival times are estimates from each storm's track, not forecasts.", chart.time()),
                y, 0xFFC0C0C0);
        if (chart.storms().isEmpty()) {
            return line(gg, "No storms or heavy rain on the planet.", y, 0xFF909090);
        }
        record Row(double sortKey, String text, int colour) {}
        List<Row> rows = new ArrayList<>();
        for (StormTracker.Storm s : chart.storms()) {
            double[] arr = StormTracker.arrival(s, radar, 12);
            double dist = Math.acos(Math.max(-1, Math.min(1, s.centre().dot(radar))));
            String when = Double.isNaN(arr[0]) ? "no predicted impact" : arr[0] == 0 ? "over the radar now"
                    : String.format("arrival in about %.1f weather h (%.1f real min)", arr[0], arr[0] * 50 / 60);
            String moving = s.speed() * planetR < 5 ? "nearly still" : String.format("moving %s at %.0f blocks/h", heading(s), s.speed() * planetR);
            rows.add(new Row(Double.isNaN(arr[0]) ? 1000 + dist : arr[0], String.format("#%d %s, %.0f blocks %s, %s: %s",
                    s.id(), s.kind(), dist * planetR, compass(radar, s.centre()), moving, when), 0xFF000000 | stormColour(s)));
        }
        rows.sort((a, b) -> Double.compare(a.sortKey, b.sortKey));
        int shown = Math.max(1, Math.min(rows.size(), 3));
        for (int i = 0; i < shown; i++) y = line(gg, rows.get(i).text, y, rows.get(i).colour);
        if (rows.size() > shown) y = line(gg, "... and " + (rows.size() - shown) + " more (soonest and nearest first)", y, 0xFF808080);
        return y;
    }

    private static String heading(StormTracker.Storm s) {
        V3 c = s.centre();
        V3 east = Math.abs(c.y()) > 0.9999 ? new V3(0, 0, 1) : new V3(-c.z(), 0, c.x()).normalize();
        V3 north = east.cross(c).normalize();
        double brg = Math.toDegrees(Math.atan2(s.vx() * east.x() + s.vy() * east.y() + s.vz() * east.z(), s.vx() * north.x() + s.vy() * north.y() + s.vz() * north.z()));
        return POINTS[(int) Math.round(((brg % 360) + 360) % 360 / 45) % 8];
    }

    private static final String[] POINTS = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};

    private static String compass(V3 from, V3 to) {
        V3 east = Math.abs(from.y()) > 0.9999 ? new V3(0, 0, 1) : new V3(-from.z(), 0, from.x()).normalize();
        V3 north = east.cross(from).normalize();
        V3 d = to.add(from.scale(-to.dot(from)));
        if (d.length() < 1e-9) return "here";
        double brg = Math.toDegrees(Math.atan2(d.dot(east), d.dot(north)));
        return POINTS[(int) Math.round(((brg % 360) + 360) % 360 / 45) % 8];
    }

    // ------------------------------------------------------------------ fog

    private int fogText(GuiGraphics gg, @Nullable Surface sf, int x, int y) {
        if (sf != null) {
            y = line(gg, String.format("Surface at the radar (observed): air %.1f C, dewpoint %.1f C (spread %.1f); fog %s; visibility %s",
                    sf.airT(), sf.dewpoint(), sf.spread(),
                    sf.fogKind() == 0 ? "none" : String.format("%.0f%% %s, up to Y %.0f", sf.fog() * 100, sf.kindName(), sf.fogTopY()),
                    sf.visibility() >= Surface.CLEAR ? "unlimited" : String.format("about %.0f blocks", sf.visibility())), y, 0xFFC0C0C0);
        }
        int[][] keys = {{1, 30}, {1, 100}, {1, 250}, {1, 600}, {2, 100}, {3, 100}};
        String[] names = {"under 50 blocks", "50-150", "150-400", "400+", "advection fog", "frontal fog"};
        int total = 0;
        for (String nm : names) total += 11 + font.width(nm) + 10;
        int lx = (width - total + 10) / 2;
        for (int i = 0; i < keys.length; i++) {
            int c = 0xFF000000 | fogColour(keys[i][1], keys[i][0], 0);
            gg.fill(lx, y + 1, lx + 8, y + 8, c);
            gg.drawString(font, names[i], lx + 11, y, 0xFFB0B0B0, true);
            lx += 11 + font.width(names[i]) + 10;
        }
        return y + 11;
    }

    // ------------------------------------------------------------------ forecast (W4)

    @Nullable
    private WeatherClient.ForecastFrame frame(net.minecraft.world.level.Level level) {
        WeatherClient.Forecast f = WeatherClient.forecast(level);
        if (f == null || f.frames().isEmpty()) return null;
        return f.frames().get(Math.min(lead, f.frames().size() - 1));
    }

    /** One word for a place's weather: storm, snow, rain, fog, overcast, cloudy or clear. */
    private static String word(WeatherLocal l, @Nullable Surface sf) {
        if (l.storm()) return "storm";
        if (l.wet()) return l.snow() ? "snow" : "rain";
        if (sf != null && sf.fogKind() != 0 && sf.fog() > 0.3) return "fog";
        return l.cloud() > 0.6 ? "overcast" : l.cloud() > 0.25 ? "cloudy" : "clear";
    }

    private static String windFrom(WeatherLocal l) {
        double sp = Math.hypot(l.windEast(), l.windNorth());
        if (sp < 0.05) return "calm";
        double from = Math.toDegrees(Math.atan2(-l.windEast(), -l.windNorth()));
        return String.format("%.1f m/s from %s", sp, POINTS[(int) Math.round(((from % 360) + 360) % 360 / 45) % 8]);
    }

    private int forecastText(GuiGraphics gg, net.minecraft.world.level.Level level, WeatherClient.Snap now, V3 radar, int y) {
        WeatherClient.Forecast f = WeatherClient.forecast(level);
        WeatherClient.ForecastFrame fr = frame(level);
        if (f == null || fr == null) return line(gg, "FORECAST: waiting for the first forecast from the server...", y, 0xFFFFC060);
        double ago = now.time - f.issueTime(), until = fr.time() - now.time;
        y = line(gg, String.format("FORECAST, not observed: issued at weather hour %.1f (%.1f real min ago); showing +%.0f h, valid at weather hour %.1f (%s)",
                f.issueTime(), ago * 50 / 60, fr.lead(), fr.time(), until > 0 ? String.format("in %.1f real min", until * 50 / 60) : "already passed: a newer forecast is coming"), y, 0xFFFFC060);
        // lead selector
        String[] labels = new String[f.frames().size()];
        int total = 0;
        for (int i = 0; i < labels.length; i++) { labels[i] = String.format("+%.0f h", f.frames().get(i).lead()); total += font.width(labels[i]) + 10; }
        int x = (width - total + 10) / 2;
        leadY = y;
        for (int i = 0; i < labels.length && i < leadX.length - 1; i++) {
            leadX[i] = x;
            int w = font.width(labels[i]);
            if (i == lead) gg.fill(x - 2, y - 1, x + w + 2, y + 9, 0xFF6A4A10);
            gg.drawString(font, labels[i], x, y, i == lead ? 0xFFFFFFFF : 0xFFC0A070, false);
            x += w + 10;
        }
        leadX[Math.min(labels.length, leadX.length - 1)] = x;
        y += 11;
        // at the radar, at the shown lead
        WeatherLocal l = WeatherClient.sample(fr.snap(), radar);
        Surface sf = WeatherClient.surface(fr.snap(), radar, level.getSeaLevel());
        y = line(gg, String.format("At the radar at +%.0f h: %s, rain %.0f%%, cloud %.0f%%, %.1f C, %s, %.0f hPa; fog %s; visibility %s",
                fr.lead(), word(l, sf), l.rain() * 100, l.cloud() * 100, l.temperature(), windFrom(l), 1013 + l.pressure(),
                sf.fogKind() == 0 ? "none" : String.format("%s %.0f%%", sf.kindName(), sf.fog() * 100),
                sf.visibility() >= Surface.CLEAR ? "unlimited" : String.format("about %.0f blocks", sf.visibility())), y, 0xFFE0D0B0);
        // the whole forecast at the radar, one word per lead
        StringBuilder sb = new StringBuilder("At the radar: ");
        for (int i = 0; i < f.frames().size(); i++) {
            WeatherClient.ForecastFrame g = f.frames().get(i);
            WeatherLocal gl = WeatherClient.sample(g.snap(), radar);
            sb.append(i > 0 ? "  " : "").append(String.format("+%.0f %s %.0fC", g.lead(), word(gl, WeatherClient.surface(g.snap(), radar, level.getSeaLevel())), gl.temperature()));
        }
        y = line(gg, sb.toString(), y, 0xFFB0A080);
        return line(gg, "Left/right or click: lead time. Symbols and shading as on the Chart view. Forecasts lose accuracy with lead time.", y, 0xFF808080);
    }

    // ------------------------------------------------------------------ warnings (W5)

    private void sendWarning(WeatherRadarBlockEntity be, com.spacemod.weather.Warnings.Hazard h, int radius, int lead) {
        net.neoforged.neoforge.network.PacketDistributor.sendToServer(new com.spacemod.weather.WeatherNet.WarningConfig(pos, h.ordinal(), radius, lead));
    }

    private static int step(int[] steps, int value, int by) {
        int i = 0;
        for (int j = 0; j < steps.length; j++) if (Math.abs(steps[j] - value) < Math.abs(steps[i] - value)) i = j;
        return steps[Math.max(0, Math.min(steps.length - 1, i + by))];
    }

    /** A row of text pieces, centred; pieces with an action are clickable (and drawn brighter). */
    private int pieces(GuiGraphics gg, int y, List<Object[]> parts) {
        int total = 0;
        for (Object[] p : parts) total += font.width((String) p[0]);
        int x = (width - total) / 2;
        for (Object[] p : parts) {
            String t = (String) p[0];
            int w = font.width(t);
            if (p[1] != null) {
                gg.fill(x - 1, y - 1, x + w + 1, y + 9, 0xFF3A3010);
                clicks.add(new Click(x, x + w, y, (Runnable) p[1]));
            }
            gg.drawString(font, t, x, y, p[1] != null ? 0xFFFFD070 : (Integer) p[2], false);
            x += w;
        }
        return y + 12;
    }

    private int warningText(GuiGraphics gg, WeatherRadarBlockEntity be, int y) {
        com.spacemod.weather.Warnings.Hazard h = be.hazard();
        int radius = be.radius(), lead = be.lead();
        int nh = com.spacemod.weather.Warnings.Hazard.values().length;
        y = line(gg, "Redstone warning from this radar: powers every side but the shaft below. Click < > to change.", y, 0xFFC0C0C0);
        List<Object[]> parts = new ArrayList<>();
        parts.add(new Object[]{"Hazard: ", null, 0xFFB0B0B0});
        parts.add(new Object[]{" < ", (Runnable) () -> sendWarning(be, com.spacemod.weather.Warnings.Hazard.of((h.ordinal() + nh - 1) % nh), radius, lead), 0});
        parts.add(new Object[]{" " + h.label + " ", null, 0xFFFFFFFF});
        parts.add(new Object[]{" > ", (Runnable) () -> sendWarning(be, com.spacemod.weather.Warnings.Hazard.of((h.ordinal() + 1) % nh), radius, lead), 0});
        parts.add(new Object[]{"    Radius: ", null, 0xFFB0B0B0});
        parts.add(new Object[]{" < ", (Runnable) () -> sendWarning(be, h, step(com.spacemod.weather.Warnings.RADII, radius, -1), lead), 0});
        parts.add(new Object[]{radius == 0 ? " at the radar " : String.format(" %d blocks ", radius), null, 0xFFFFFFFF});
        parts.add(new Object[]{" > ", (Runnable) () -> sendWarning(be, h, step(com.spacemod.weather.Warnings.RADII, radius, 1), lead), 0});
        parts.add(new Object[]{"    Lead time: ", null, 0xFFB0B0B0});
        parts.add(new Object[]{" < ", (Runnable) () -> sendWarning(be, h, radius, step(com.spacemod.weather.Warnings.LEADS, lead, -1)), 0});
        parts.add(new Object[]{lead == 0 ? " observed only " : String.format(" observed + forecast to +%d h ", lead), null, 0xFFFFFFFF});
        parts.add(new Object[]{" > ", (Runnable) () -> sendWarning(be, h, radius, step(com.spacemod.weather.Warnings.LEADS, lead, 1)), 0});
        y = pieces(gg, y, parts);
        int out = be.warningOutput(), raw = be.rawWarning();
        String kind = out == 15 ? "OBSERVED" : out > 0 ? "FORECAST" : "none";
        y = line(gg, String.format("Output now: %d (%s): %s%s", out, kind, be.why(),
                raw < out ? String.format("; holding, falls to %d once that has held 10 s", raw) : ""), y, out == 15 ? 0xFFFF7060 : out > 0 ? 0xFFFFC060 : 0xFF90C090);
        y = line(gg, "Outputs: 15 = observed now within the radius. 1-14 = forecast within the lead time: 14 minus the whole weather hours until expected"
                + " (14 within the next hour). 0 = neither. Rises at once; falls only after holding lower for 10 s (no flicker).", y, 0xFF909090);
        return line(gg, "The comparator still reads the weather at the radar: 0 dry, 1-11 rain or snow, 12-15 storm.", y, 0xFF808080);
    }

    // ------------------------------------------------------------------ drawing helpers

    /** Coloured triangles collected and drawn at once (lines as thin quads, front symbols). */
    private static final class Tri {
        final Matrix4f m;
        final float dim;
        BufferBuilder b;
        boolean any;

        Tri(Matrix4f m, float dim) {
            this.m = m;
            this.dim = dim;
            b = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        }

        void tri(float x0, float y0, float x1, float y1, float x2, float y2, int rgb, float a) {
            float r = ((rgb >> 16) & 255) / 255f * dim, g = ((rgb >> 8) & 255) / 255f * dim, bl = (rgb & 255) / 255f * dim;
            b.addVertex(m, x0, y0, 0).setColor(r, g, bl, a);
            b.addVertex(m, x1, y1, 0).setColor(r, g, bl, a);
            b.addVertex(m, x2, y2, 0).setColor(r, g, bl, a);
            any = true;
        }

        void line(float x0, float y0, float x1, float y1, float w, int rgb, float a) {
            double dx = x1 - x0, dy = y1 - y0, len = Math.hypot(dx, dy);
            if (len < 1e-6) return;
            float nx = (float) (-dy / len * w / 2), ny = (float) (dx / len * w / 2);
            tri(x0 + nx, y0 + ny, x1 + nx, y1 + ny, x1 - nx, y1 - ny, rgb, a);
            tri(x0 + nx, y0 + ny, x1 - nx, y1 - ny, x0 - nx, y0 - ny, rgb, a);
        }

        /** A triangle on the line at (x, y) along (ux, uy), pointing to side (+1 left-normal, -1 right). */
        void triangle(float x, float y, double ux, double uy, int side, double s, int rgb) {
            double nx = -uy * side, ny = ux * side;
            tri((float) (x - ux * s), (float) (y - uy * s), (float) (x + ux * s), (float) (y + uy * s), (float) (x + nx * s * 1.5), (float) (y + ny * s * 1.5), rgb, 1f);
        }

        /** A semicircle on the line at (x, y), bulging to side. */
        void semicircle(float x, float y, double ux, double uy, int side, double s, int rgb) {
            double nx = -uy * side, ny = ux * side;
            int n = 8;
            for (int i = 0; i < n; i++) {
                double a0 = Math.PI * i / n, a1 = Math.PI * (i + 1) / n;
                tri(x, y, (float) (x + (ux * Math.cos(a0) + nx * Math.sin(a0)) * s), (float) (y + (uy * Math.cos(a0) + ny * Math.sin(a0)) * s),
                        (float) (x + (ux * Math.cos(a1) + nx * Math.sin(a1)) * s), (float) (y + (uy * Math.cos(a1) + ny * Math.sin(a1)) * s), rgb, 1f);
            }
        }

        void draw() {
            if (!any) { b.build(); return; }
            RenderSystem.setShader(GameRenderer::getPositionColorShader);
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.disableCull();
            BufferUploader.drawWithShader(b.buildOrThrow());
            RenderSystem.enableCull();
        }
    }

    private void swap() {
        DynamicTexture t = shownTex; shownTex = nextTex; nextTex = t;
        ResourceLocation r = shownId; shownId = nextId; nextId = r;
    }

    /** A textured pie slice of the disc, from one screen angle to another (degrees, 0 = up, clockwise). */
    private static void sector(Matrix4f m, ResourceLocation tex, int cx, int cy, int R, double from, double to, float shade) {
        if (to <= from) return;
        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        RenderSystem.setShaderTexture(0, tex);
        RenderSystem.setShaderColor(shade, shade, shade, 1f);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        BufferBuilder b = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_TEX);
        int steps = Math.max(1, (int) Math.ceil((to - from) / 3));
        for (int i = 0; i < steps; i++) {
            double a0 = Math.toRadians(from + (to - from) * i / steps), a1 = Math.toRadians(from + (to - from) * (i + 1) / steps);
            b.addVertex(m, cx, cy, 0).setUv(0.5f, 0.5f);
            b.addVertex(m, (float) (cx + R * Math.sin(a1)), (float) (cy - R * Math.cos(a1)), 0).setUv((float) (0.5 + 0.5 * Math.sin(a1)), (float) (0.5 - 0.5 * Math.cos(a1)));
            b.addVertex(m, (float) (cx + R * Math.sin(a0)), (float) (cy - R * Math.cos(a0)), 0).setUv((float) (0.5 + 0.5 * Math.sin(a0)), (float) (0.5 - 0.5 * Math.cos(a0)));
        }
        BufferUploader.drawWithShader(b.buildOrThrow());
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
    }

    /** The sweep: a bright line with a green glow fading behind it over 40 degrees. */
    private static void trail(Matrix4f m, int cx, int cy, int R, double ang) {
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        BufferBuilder b = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        float gr = ((GREEN >> 16) & 255) / 255f, gg = ((GREEN >> 8) & 255) / 255f, gb = (GREEN & 255) / 255f;
        int n = 20;
        for (int i = 0; i < n; i++) {
            double a0 = Math.toRadians(ang - 40.0 * (i + 1) / n), a1 = Math.toRadians(ang - 40.0 * i / n);
            float al0 = 0.28f * (1 - (i + 1f) / n), al1 = 0.28f * (1 - (float) i / n);
            b.addVertex(m, cx, cy, 0).setColor(gr, gg, gb, al1);
            b.addVertex(m, (float) (cx + R * Math.sin(a1)), (float) (cy - R * Math.cos(a1)), 0).setColor(gr, gg, gb, al1);
            b.addVertex(m, (float) (cx + R * Math.sin(a0)), (float) (cy - R * Math.cos(a0)), 0).setColor(gr, gg, gb, al0);
        }
        // the line itself: a thin wedge
        double a = Math.toRadians(ang), w = 1.2 / R;
        b.addVertex(m, cx, cy, 0).setColor(0.7f, 1f, 0.75f, 0.9f);
        b.addVertex(m, (float) (cx + R * Math.sin(a + w)), (float) (cy - R * Math.cos(a + w)), 0).setColor(0.7f, 1f, 0.75f, 0.9f);
        b.addVertex(m, (float) (cx + R * Math.sin(a - w)), (float) (cy - R * Math.cos(a - w)), 0).setColor(0.7f, 1f, 0.75f, 0.9f);
        BufferUploader.drawWithShader(b.buildOrThrow());
    }

    private static void ring(GuiGraphics g, int cx, int cy, double r, int colour) {
        int n = Math.max(48, (int) (r * 0.8));
        for (int i = 0; i < n; i++) {
            double a = 2 * Math.PI * i / n;
            int x = cx + (int) Math.round(r * Math.sin(a)), y = cy - (int) Math.round(r * Math.cos(a));
            g.fill(x, y, x + 1, y + 1, colour);
        }
    }

    private static int rgb(int r, int g, int b) { return (r << 16) | (g << 8) | b; }

    private static int abgr(int rgb) { return 0xFF000000 | ((rgb & 0xFF) << 16) | (rgb & 0xFF00) | ((rgb >> 16) & 0xFF); }

    private static int mix(int a, int b, double t) {
        t = Math.max(0, Math.min(1, t));
        int r = (int) (((a >> 16) & 255) + (((b >> 16) & 255) - ((a >> 16) & 255)) * t);
        int g = (int) (((a >> 8) & 255) + (((b >> 8) & 255) - ((a >> 8) & 255)) * t);
        int bl = (int) ((a & 255) + ((b & 255) - (a & 255)) * t);
        return rgb(r, g, bl);
    }
}
