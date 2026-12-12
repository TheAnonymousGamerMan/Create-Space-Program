package com.spacemod.client.flight;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.spacemod.SpaceMod;
import com.spacemod.flight.FlightNet;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.Maneuver;
import com.spacemod.orbit.Orbit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

/**
 * The KSP-style flight HUD: a navball (the sky and ground around the ship, seen from outside, with
 * the ship's heading at the centre), the orbit-direction markers on it, a heading readout, the
 * speed box, a throttle gauge, the attitude-hold modes and the maneuver countdown; plus an
 * altitude box at the top of the screen.
 *
 * <p>The navball is drawn per pixel into a small texture at the screen's real resolution: each
 * pixel is a direction (screen right / up / towards you = the ship's right / up / heading), shaded
 * blue above the local horizon and brown below, with pitch lines every 10 deg and heading lines
 * every 30 deg. Everything is from the server's telemetry (heading and up are inertial vectors).
 */
public final class FlightHud {
    private FlightHud() {}

    public static final int RADIUS = 38; // GUI pixels

    private static final ResourceLocation BALL = SpaceMod.id("navball");
    private static DynamicTexture texture;
    private static int texSize;

    static final String[] HOLD_SHORT = {"OFF", "PROGRADE", "RETROGRADE", "NORMAL", "ANTINORMAL", "RADIAL +", "RADIAL -", "MANEUVER"};
    private static final GuidanceMarkers.Shape[] HOLD_SHAPES = {null, GuidanceMarkers.Shape.PROGRADE, GuidanceMarkers.Shape.RETROGRADE,
            GuidanceMarkers.Shape.NORMAL, GuidanceMarkers.Shape.ANTINORMAL, GuidanceMarkers.Shape.RADIAL_OUT, GuidanceMarkers.Shape.RADIAL_IN,
            GuidanceMarkers.Shape.MANEUVER};
    private static final int[] HOLD_COLOURS = {0xFFB0B0B0, GuidanceMarkers.GOLD, GuidanceMarkers.GOLD, GuidanceMarkers.PURPLE,
            GuidanceMarkers.PURPLE, GuidanceMarkers.CYAN, GuidanceMarkers.CYAN, GuidanceMarkers.BLUE};

    // where the last cluster put its hold buttons and panel (GUI px), for clicks in the map
    private static final int[][] holdButtons = new int[8][];
    private static int[] panel;

    /**
     * A click on the cluster (map only): a hold button sets that hold (MANEUVER needs a node). True
     * if the click was on the cluster at all, so the map doesn't pan or place a node under it.
     */
    public static boolean click(double mx, double my, FlightNet.Telemetry t) {
        if (panel == null || mx < panel[0] || mx >= panel[2] || my < panel[1] || my >= panel[3]) return false;
        if (t == null || !t.pilot()) return true;
        for (int k = 0; k < 8; k++) {
            int[] b = holdButtons[k];
            if (b == null || mx < b[0] || mx >= b[2] || my < b[1] || my >= b[3]) continue;
            if (k == 7 && !t.nodeActive()) return true;
            net.neoforged.neoforge.network.PacketDistributor.sendToServer(new FlightNet.HoldSet((byte) k));
            return true;
        }
        return true;
    }

    // ------------------------------------------------------------------ frames

    /** Local horizon at a position: {up, north, east} (inertial unit vectors; the pole is +Y). */
    static D3[] horizon(D3 r) {
        D3 up = r.normalize();
        D3 pole = new D3(0, 1, 0);
        D3 north = pole.sub(up.scale(pole.dot(up)));
        north = north.length() < 1e-9 ? new D3(1, 0, 0) : north.normalize();
        D3 east = up.cross(north);
        return new D3[]{up, north, east};
    }

    /** The ship's screen basis {right, up, forward}; forward is the heading (thrust axis). */
    static D3[] shipBasis(FlightNet.Telemetry t, Kepler.State s, D3[] hz) {
        D3 f = t.heading();
        if (f == null) f = s.v().length() > 0.5 ? s.v().normalize() : hz[1];
        D3 u0 = t.top();
        if (u0 == null || Math.abs(u0.dot(f)) > 0.99) u0 = Math.abs(hz[0].dot(f)) < 0.99 ? hz[0] : hz[1];
        D3 u = u0.sub(f.scale(u0.dot(f))).normalize();
        D3 right = u.cross(f);
        return new D3[]{right, u, f};
    }

    // ------------------------------------------------------------------ navball

    private static void ensureTexture(int size) {
        if (texture != null && texSize == size) return;
        texture = new DynamicTexture(size, size, true);
        texSize = size;
        Minecraft.getInstance().getTextureManager().register(BALL, texture);
    }

    private static int abgr(int a, int r, int g, int b) {
        return (a << 24) | (b << 16) | (g << 8) | r;
    }

    private static void paint(D3[] ship, D3[] hz) {
        NativeImage img = texture.getPixels();
        if (img == null) return;
        int n = texSize;
        D3 rt = ship[0], up = ship[1], fw = ship[2];
        double px = 2.0 / n;
        for (int j = 0; j < n; j++) {
            double v = 1 - (j + 0.5) * px;
            for (int i = 0; i < n; i++) {
                double u = (i + 0.5) * px - 1;
                double r2 = u * u + v * v;
                if (r2 >= 1.0) {
                    img.setPixelRGBA(i, j, 0);
                    continue;
                }
                double w = Math.sqrt(1 - r2);
                double dx = rt.x() * u + up.x() * v + fw.x() * w;
                double dy = rt.y() * u + up.y() * v + fw.y() * w;
                double dz = rt.z() * u + up.z() * v + fw.z() * w;
                double du = dx * hz[0].x() + dy * hz[0].y() + dz * hz[0].z();
                double dn = dx * hz[1].x() + dy * hz[1].y() + dz * hz[1].z();
                double de = dx * hz[2].x() + dy * hz[2].y() + dz * hz[2].z();
                double el = Math.asin(Math.max(-1, Math.min(1, du)));
                // base: sky / ground, a little lighter towards the zenith / darker towards the nadir
                double cr, cg, cb;
                if (du >= 0) {
                    double k = 0.85 + 0.25 * du;
                    cr = 0.24 * k;
                    cg = 0.53 * k;
                    cb = 0.80 * k;
                } else {
                    double k = 0.85 + 0.2 * du;
                    cr = 0.60 * k;
                    cg = 0.38 * k;
                    cb = 0.20 * k;
                }
                // grid: angular size of one pixel here
                double tol = px / Math.max(w, 0.2) * 0.9;
                double line = 0;
                double eDeg = Math.toDegrees(el);
                double m10 = Math.abs(eDeg - 10 * Math.rint(eDeg / 10));
                double m30 = Math.abs(eDeg - 30 * Math.rint(eDeg / 30));
                double tolDeg = Math.toDegrees(tol);
                if (Math.abs(eDeg) < tolDeg * 1.4) line = 0.9;
                else if (m30 < tolDeg) line = 0.5;
                else if (m10 < tolDeg * 0.8) line = 0.28;
                if (Math.abs(eDeg) < 80) {
                    double az = Math.toDegrees(Math.atan2(de, dn));
                    double m90 = Math.abs(az - 90 * Math.rint(az / 90)) * Math.cos(el);
                    double mh30 = Math.abs(az - 30 * Math.rint(az / 30)) * Math.cos(el);
                    if (m90 < tolDeg) line = Math.max(line, 0.5);
                    else if (mh30 < tolDeg * 0.8) line = Math.max(line, 0.25);
                }
                cr += (1 - cr) * line;
                cg += (1 - cg) * line;
                cb += (1 - cb) * line;
                // limb shading and a soft edge
                double shade = 0.6 + 0.4 * w;
                double edge = Math.max(0, Math.min(1, (1 - Math.sqrt(r2)) * n * 0.5));
                img.setPixelRGBA(i, j, abgr((int) (255 * edge), (int) (255 * cr * shade), (int) (255 * cg * shade), (int) (255 * cb * shade)));
            }
        }
        texture.upload();
    }

    /** Where an inertial direction shows on the ball (GUI px), or null if on the far side. */
    private static int[] onBall(D3 d, D3[] ship, int cx, int cy, int r) {
        double x = d.dot(ship[0]), y = d.dot(ship[1]), z = d.dot(ship[2]);
        if (z < 0.05) return null;
        return new int[]{cx + (int) Math.round(x * r), cy - (int) Math.round(y * r)};
    }

    /** The navball cluster, ball centred at (cx, cy). */
    public static void drawCluster(GuiGraphics g, FlightNet.Telemetry t, float pt, int cx, int cy) {
        Minecraft mc = Minecraft.getInstance();
        Font font = mc.font;
        Kepler.State s = FlightClient.now(t, pt);
        double tNow = t.t() + FlightClient.age(pt);
        D3[] hz = horizon(s.r());
        D3[] ship = shipBasis(t, s, hz);
        int r = RADIUS;

        // panel behind the cluster
        int left = cx - r - 62, right = cx + r + 104, top = cy - r - 30, bottom = cy + r + 6;
        panel = new int[]{left, top, right, bottom};
        g.fill(left, top, right, bottom, 0xA0101418);
        g.fill(left, top, right, top + 1, 0x60FFFFFF);
        if (!t.shipName().isEmpty()) {
            int w = font.width(t.shipName());
            g.fill(cx - w / 2 - 5, top - 13, cx + w / 2 + 5, top, 0xCC101418);
            g.drawCenteredString(font, t.shipName(), cx, top - 10, 0xFF98E9FF);
        }

        // bezel and ball
        disc(g, cx, cy, r + 3, 0xFF1C1F24);
        disc(g, cx, cy, r + 2, 0xFF5A6068);
        int size = (int) Math.max(32, Math.min(384, Math.round(2 * r * mc.getWindow().getGuiScale())));
        ensureTexture(size);
        paint(ship, hz);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        g.blit(BALL, cx - r, cy - r, 2 * r, 2 * r, 0, 0, texSize, texSize, texSize, texSize);
        RenderSystem.disableBlend();

        // compass letters on the horizon
        String[] names = {"N", "E", "S", "W"};
        for (int k = 0; k < 4; k++) {
            double a = Math.toRadians(90 * k);
            D3 d = hz[1].scale(Math.cos(a)).add(hz[2].scale(Math.sin(a)));
            int[] p = onBall(d, ship, cx, cy, r);
            if (p != null) small(g, font, names[k], p[0] - 2, p[1] - 9, 0xFFFFFFFF, 0.75F);
        }

        // orbit markers on the ball
        if (s.v().length() > 0.5) {
            Maneuver.Frame f = Maneuver.frame(s);
            mark(g, f.prograde(), ship, cx, cy, r, GuidanceMarkers.Shape.PROGRADE, GuidanceMarkers.GOLD);
            mark(g, f.prograde().negate(), ship, cx, cy, r, GuidanceMarkers.Shape.RETROGRADE, GuidanceMarkers.GOLD);
            mark(g, f.normal(), ship, cx, cy, r, GuidanceMarkers.Shape.NORMAL, GuidanceMarkers.PURPLE);
            mark(g, f.normal().negate(), ship, cx, cy, r, GuidanceMarkers.Shape.ANTINORMAL, GuidanceMarkers.PURPLE);
            mark(g, f.radial(), ship, cx, cy, r, GuidanceMarkers.Shape.RADIAL_OUT, GuidanceMarkers.CYAN);
            mark(g, f.radial().negate(), ship, cx, cy, r, GuidanceMarkers.Shape.RADIAL_IN, GuidanceMarkers.CYAN);
        }
        D3 rem = t.remaining();
        if (t.nodeActive() && rem.length() > 1e-3) mark(g, rem.normalize(), ship, cx, cy, r, GuidanceMarkers.Shape.MANEUVER, GuidanceMarkers.BLUE);

        // the ship's heading: fixed at the centre (KSP's chevron)
        int o = 0xFFFFA000;
        g.fill(cx - 17, cy - 1, cx - 7, cy + 1, o);
        g.fill(cx + 8, cy - 1, cx + 18, cy + 1, o);
        for (int i = 0; i < 5; i++) {
            g.fill(cx - 7 + i, cy - 1 + i, cx - 5 + i, cy + 1 + i, o);
            g.fill(cx + 6 - i, cy - 1 + i, cx + 8 - i, cy + 1 + i, o);
        }
        g.fill(cx, cy - 1, cx + 1, cy + 1, o);

        // heading and speed
        double hdg = Math.toDegrees(Math.atan2(ship[2].dot(hz[2]), ship[2].dot(hz[1])));
        if (hdg < 0) hdg += 360;
        double pitch = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, ship[2].dot(hz[0])))));
        String hs = String.format("%03.0f°", hdg);
        box(g, font, hs, cx - font.width(hs) / 2 - 3, cy - r - 13, 0xFFFFFFFF);
        boolean orbital = s.r().length() - t.radius() > t.atmosphereTop() - t.datumY();
        double speed = orbital ? s.v().length() : FlightClient.frame(t).surfaceVelocity(s.r(), s.v(), tNow).length();
        String sp = String.format("%s %.1f m/s", orbital ? "Orbit" : "Surface", speed);
        small(g, font, sp, cx - Math.round(font.width(sp) * 0.85F / 2), top + 3, 0xFF7CFF9A, 0.85F);
        small(g, font, String.format("pitch %+.0f°", pitch), cx + r - 20, cy + r - 2, 0xFFB0B0B0, 0.65F);

        // throttle gauge (left of the ball)
        int gx = cx - r - 16, gy0 = cy - r, gy1 = cy + r;
        g.fill(gx - 1, gy0 - 1, gx + 7, gy1 + 1, 0xFF202428);
        int fillTop = gy1 - (int) Math.round((gy1 - gy0) * t.throttle());
        g.fill(gx, fillTop, gx + 6, gy1, 0xFFFF9030);
        for (int k = 1; k < 4; k++) g.fill(gx, gy0 + (gy1 - gy0) * k / 4, gx + 6, gy0 + (gy1 - gy0) * k / 4 + 1, 0x60000000);
        small(g, font, String.format("%.0f%%", t.throttle() * 100), gx - 4, gy1 + 1, 0xFFFFB060, 0.65F);
        small(g, font, "THR", gx - 2, gy0 - 8, 0xFFB0B0B0, 0.65F);

        // attitude hold: KSP-style buttons with the marker symbols (clickable in the map)
        int hx = left + 4, hy = cy - r - 2, bs = 16, gap = 2;
        small(g, font, "HOLD (H)", hx, hy - 9, 0xFFB0B0B0, 0.6F);
        for (int k = 0; k < 8; k++) {
            int bx = hx + (k % 2) * (bs + gap), by = hy + (k / 2) * (bs + gap);
            holdButtons[k] = new int[]{bx, by, bx + bs, by + bs};
            boolean on = t.hold() == k;
            boolean usable = k != 7 || t.nodeActive();
            g.fill(bx, by, bx + bs, by + bs, on ? 0xFF2E7D32 : 0xFF23272D);
            g.fill(bx, by, bx + bs, by + 1, on ? 0xFF7CFF9A : 0x40FFFFFF);
            int c = !usable ? 0xFF505050 : on ? 0xFFFFFFFF : HOLD_COLOURS[k];
            g.pose().pushPose();
            g.pose().translate(bx + bs / 2.0F, by + bs / 2.0F, 0);
            g.pose().scale(0.7F, 0.7F, 1);
            if (k == 0) {
                // OFF: a slashed circle
                for (int i = -5; i <= 5; i++) g.fill(i, -i, i + 1, -i + 1, c);
                for (int i = 0; i < 32; i++) {
                    double ang = i * Math.PI / 16;
                    int px = (int) Math.round(6 * Math.cos(ang)), py = (int) Math.round(6 * Math.sin(ang));
                    g.fill(px, py, px + 1, py + 1, c);
                }
            } else {
                GuidanceMarkers.icon(g, HOLD_SHAPES[k], 0, 0, c);
            }
            g.pose().popPose();
        }
        String name = t.hold() >= 0 && t.hold() < HOLD_SHORT.length ? HOLD_SHORT[t.hold()] : "?";
        small(g, font, name, hx, hy + 4 * (bs + gap) + 1, t.hold() == 0 ? 0xFF808080 : 0xFF7CFF9A, 0.6F);
        if (t.hold() != 0 && Float.isFinite(t.holdError())) {
            small(g, font, String.format("off %.1f°", t.holdError()), hx, hy + 4 * (bs + gap) + 8, t.holdError() < 2 ? 0xFF7CFF9A : 0xFFFFD060, 0.6F);
        }

        // maneuver (right column)
        int mx = cx + r + 12, my = cy - r - 4;
        if (t.nodeActive()) {
            double toNode = t.nodeTime() - tNow;
            double left2 = rem.length();
            double burn = Maneuver.burnTime(left2, t.maxAccel());
            small(g, font, "MANEUVER", mx, my - 10, 0xFF80B0FF, 0.65F);
            small(g, font, toNode >= 0 ? "Node in T-" + FlightClient.time(toNode) : "Node passed", mx, my, 0xFFFFFFFF, 0.75F);
            small(g, font, Double.isFinite(burn) ? String.format("Burn %.1f s", burn) : "No engines", mx, my + 10, 0xFFFFFFFF, 0.75F);
            if (Double.isFinite(burn)) {
                double start = toNode - burn / 2;
                small(g, font, start > 0 ? "Start in " + FlightClient.time(start) : "BURN NOW", mx, my + 20, start > 0 ? 0xFFD0D0D0 : 0xFFFFD060, 0.75F);
            }
            small(g, font, String.format("Δv %.1f m/s", left2), mx, my + 32, 0xFF80B0FF, 0.85F);
            if (t.fuelNeeded() && t.deltaV() < left2) // not enough fuel for the burn (Dec 11)
                small(g, font, String.format("only %.0f m/s of fuel", t.deltaV()), mx, my + 50, 0xFFFF5555, 0.65F);
            double total = t.nodeActive() ? Math.sqrt(t.nodePro() * t.nodePro() + t.nodeNrm() * t.nodeNrm() + t.nodeRad() * t.nodeRad()) : 0;
            int bw = 80;
            g.fill(mx, my + 43, mx + bw, my + 47, 0xFF202428);
            if (total > 1e-6) g.fill(mx, my + 43, mx + (int) Math.round(bw * Math.min(1, left2 / total)), my + 47, 0xFF4090FF);
        } else {
            Orbit orb = Orbit.of(t.mu(), s.r(), s.v());
            small(g, font, "ORBIT", mx, my - 10, 0xFFB0B0B0, 0.65F);
            small(g, font, orb.closed() ? String.format("Ap %,.0f m", orb.ra - t.radius()) : "Ap escape", mx, my, 0xFFFFFFFF, 0.75F);
            small(g, font, String.format("Pe %,.0f m", orb.rp - t.radius()), mx, my + 10, orb.rp < t.radius() ? 0xFFFF5555 : 0xFFFFFFFF, 0.75F);
            if (orb.closed()) small(g, font, "in " + FlightClient.time(orb.timeToApoapsis()) + " / " + FlightClient.time(orb.timeToPeriapsis()), mx, my + 20, 0xFFB0B0B0, 0.65F);
        }
        // fuel (Dec 11, Rocket Fuel): a bar and the delta-v left in the right column, under the orbit /
        // maneuver lines (first drawn left of the throttle, where it ran into the HOLD buttons)
        if (t.fuelNeeded()) {
            int fy = Math.max(my + 62, cy + r - 26), bw = 80;
            double frac = t.fuelCapacity() > 0 ? Math.max(0, Math.min(1, t.fuel() / t.fuelCapacity())) : 0;
            int fc = frac > 0.25 ? 0xFFE0B040 : frac > 0.1 ? 0xFFFF9030 : 0xFFFF5555;
            small(g, font, "FUEL", mx, fy - 10, 0xFFB0B0B0, 0.65F);
            g.fill(mx - 1, fy - 1, mx + bw + 1, fy + 5, 0xFF202428);
            g.fill(mx, fy, mx + (int) Math.round(bw * frac), fy + 4, fc);
            for (int k = 1; k < 4; k++) g.fill(mx + bw * k / 4, fy, mx + bw * k / 4 + 1, fy + 4, 0x60000000);
            String dv = t.fuelCapacity() <= 0 ? "no tank" : t.fuel() <= 0 ? "EMPTY" : String.format("Δv %.0f m/s  ·  %,.0f mB", t.deltaV(), t.fuel());
            small(g, font, dv, mx, fy + 7, t.fuel() <= 0 ? 0xFFFF5555 : 0xFFE0C060, 0.65F);
        }
        small(g, font, "Z full · X cut · R/F", right - 62, bottom - 8, 0xFF707070, 0.6F);
    }

    /** Altitude box at the top centre (flight view). */
    public static void drawTop(GuiGraphics g, FlightNet.Telemetry t, float pt, int width) {
        Minecraft mc = Minecraft.getInstance();
        Font font = mc.font;
        Kepler.State s = FlightClient.now(t, pt);
        Orbit o = Orbit.of(t.mu(), s.r(), s.v());
        double alt = s.r().length() - t.radius();
        String a = String.format("%,.0f m", alt);
        int w = Math.max(90, font.width(a) + 40);
        int x0 = width / 2 - w / 2;
        g.fill(x0, 2, x0 + w, 24, 0xA0101418);
        small(g, font, "ALTITUDE", width / 2 - 16, 4, 0xFFB0B0B0, 0.6F);
        g.drawString(font, a, width / 2 - font.width(a) / 2, 12, 0xFFFFFFFF, false);
        Orbit.Impact hit = o.impact(t.radius());
        String sub = t.mode() == 1 ? "coasting · on rails" : "";
        if (hit != null && alt > 1) {
            String txt = "IMPACT in " + FlightClient.time(hit.time());
            g.drawString(font, txt, width / 2 - font.width(txt) / 2, 27, 0xFFFF5555, true);
        } else if (!sub.isEmpty()) {
            small(g, font, sub, width / 2 - Math.round(font.width(sub) * 0.6F / 2), 26, 0xFF7CFF9A, 0.6F);
        }
    }

    // ------------------------------------------------------------------ helpers

    private static void mark(GuiGraphics g, D3 d, D3[] ship, int cx, int cy, int r, GuidanceMarkers.Shape shape, int color) {
        int[] p = onBall(d, ship, cx, cy, r);
        if (p != null) GuidanceMarkers.icon(g, shape, p[0], p[1], color);
    }

    public static void small(GuiGraphics g, Font font, String s, int x, int y, int color, float scale) {
        g.pose().pushPose();
        g.pose().translate(x, y, 0);
        g.pose().scale(scale, scale, 1);
        g.drawString(font, s, 0, 0, color, false);
        g.pose().popPose();
    }

    private static void box(GuiGraphics g, Font font, String s, int x, int y, int color) {
        int w = font.width(s) + 6;
        g.fill(x, y, x + w, y + 11, 0xE0101418);
        g.fill(x, y, x + w, y + 1, 0x80FFFFFF);
        g.drawString(font, s, x + 3, y + 2, color, false);
    }

    private static void disc(GuiGraphics g, int cx, int cy, int r, int color) {
        for (int dy = -r; dy <= r; dy++) {
            int half = (int) Math.round(Math.sqrt((double) r * r - (double) dy * dy));
            g.fill(cx - half, cy + dy, cx + half + 1, cy + dy + 1, color);
        }
    }
}
