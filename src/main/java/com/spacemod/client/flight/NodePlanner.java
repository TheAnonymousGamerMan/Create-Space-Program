package com.spacemod.client.flight;

import com.spacemod.flight.FlightNet;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.Maneuver;
import com.spacemod.orbit.Orbit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Orbit display and maneuver-node planning shared by the maps (the 3D orbit map and the M world
 * map): each map only says how a point in space lands on its screen ({@link View}). Draws the
 * path, the post-burn path, apsides, impact, the ship, the node and its drag handles, with sharp
 * solid lines; and handles the node's mouse and keyboard editing.
 *
 * <p>Cancelling: the panel's Delete button, the Delete key or N, or a right-click on the node
 * removes it; Revert (or Ctrl+Z) puts the node back as it was when the map was opened.
 */
public final class NodePlanner {
    /** How a map shows points in space. Positions are inertial, in metres from the planet centre. */
    public interface View {
        /** GUI position, or null when it can't be shown (behind the camera). */
        @Nullable
        double[] project(D3 r);

        /** True if the planet hides the point. */
        boolean hidden(D3 r);
    }

    // the node as edited (sent to the server when it changes)
    private boolean node;
    private double nodeTime, pro, nrm, rad;
    private boolean loaded, dirty;

    // shared between map screens, so switching maps keeps the edit (telemetry lags a few ticks)
    private static double[] lastSent; // {active, time, pro, nrm, rad}
    // far in the past, but not Long.MIN_VALUE: "now - lastSentTick" overflowed to a negative number,
    // so until you had sent a node yourself the map never followed the server's (a node from
    // "Plan to ..." only showed after reopening the map, Dec 5)
    private static long lastSentTick = Long.MIN_VALUE / 4;
    private static double[] original; // the node when planning began, for Revert
    private static long closedTick = Long.MIN_VALUE / 4;

    // this frame
    public FlightNet.Telemetry t;
    public Kepler.State s;
    public double now, R, atmosphere;
    public Orbit o, post;
    public Kepler.State atNode, after;
    public Orbit.Impact hit;

    // layout of the last frame, for the mouse
    private final List<double[]> path = new ArrayList<>(); // {x, y, visible, rx, ry, rz}
    private double nodeX = Double.NaN, nodeY;
    private final double[][] handles = new double[6][4]; // {x, y, ux, uy}
    private boolean handlesShown;
    private int[] deleteButton, revertButton;

    private enum Drag { NONE, NODE, HANDLE }
    private Drag drag = Drag.NONE;
    private int dragHandle;

    static final int[] HANDLE_COLOURS = {GuidanceMarkers.GOLD, GuidanceMarkers.GOLD, GuidanceMarkers.PURPLE, GuidanceMarkers.PURPLE,
            GuidanceMarkers.CYAN, GuidanceMarkers.CYAN};

    // ------------------------------------------------------------------ state

    private static long gameTick() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level == null ? 0 : mc.level.getGameTime();
    }

    private void load(FlightNet.Telemetry t) {
        if (loaded) return;
        loaded = true;
        long tick = gameTick();
        double[] n = lastSent != null && tick - lastSentTick < 40 ? lastSent
                : new double[]{t.nodeActive() ? 1 : 0, t.nodeTime(), t.nodePro(), t.nodeNrm(), t.nodeRad()};
        node = n[0] != 0;
        nodeTime = n[1];
        pro = n[2];
        nrm = n[3];
        rad = n[4];
        // a new planning session unless we just came from the other map
        if (original == null || tick - closedTick > 20) original = snapshot();
    }

    private double[] snapshot() {
        return new double[]{node ? 1 : 0, nodeTime, pro, nrm, rad};
    }

    private void send() {
        dirty = false;
        lastSent = snapshot();
        lastSentTick = gameTick();
        PacketDistributor.sendToServer(new FlightNet.NodeSet(node, nodeTime, pro, nrm, rad));
    }

    private boolean changedSinceOpen() {
        if (original == null) return false;
        double[] n = snapshot();
        if (n[0] == 0 && original[0] == 0) return false; // no node then, no node now
        for (int i = 0; i < 5; i++) if (Math.abs(n[i] - original[i]) > 1e-9) return true;
        return false;
    }

    private void delete() {
        node = false;
        pro = nrm = rad = 0;
        send();
    }

    private void revert() {
        if (original == null) return;
        node = original[0] != 0;
        nodeTime = original[1];
        pro = original[2];
        nrm = original[3];
        rad = original[4];
        send();
    }

    public boolean hasNode() {
        return node;
    }

    public boolean dragging() {
        return drag != Drag.NONE;
    }

    /** Call each client tick: drags send at most once a tick. */
    public void tick() {
        if (dirty) send();
    }

    /** Call when the screen closes. */
    public void close() {
        if (dirty) send();
        closedTick = gameTick();
    }

    /** Work out this frame's orbit and node; false without flight data. */
    /**
     * The planet the orbit is about: set by the map (in space it is the bubble's planet, not the
     * level's dimension); null = the level's own dimension.
     */
    @Nullable
    public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dim;

    /**
     * The body the telemetry's orbit is about: the one with its gravitational parameter (round the
     * Sun between planets the map's planet is only the nearest one, Nov 30); else the map's planet.
     */
    /** The body the flight telemetry is about (round the Sun between planets, Nov 30). */
    public com.spacemod.orbit.SolarSystem.Body homeBody() {
        if (t != null) {
            // first the body you are at: on a planet its own, in space your bubble's reference body.
            // Dec 5: the Nether has the Overworld's GM, so the GM alone took the Nether for the
            // Overworld (no ground track, the orbit drawn round the wrong planet)
            com.spacemod.orbit.SolarSystem.Body here = null;
            var cd = com.spacemod.client.ClientDim.get();
            if (cd != null && com.spacemod.planet.Planets.round(cd) != null) here = com.spacemod.orbit.Celestial.bodyOf(cd);
            else here = com.spacemod.client.space.OrbitView.refBody(); // Jupiter too (no dimension, Dec 6)
            if (here != null && Math.abs(here.mu - t.mu()) <= 1e-6 * here.mu) return here;
            for (com.spacemod.orbit.SolarSystem.Body b : com.spacemod.orbit.Celestial.system().bodies())
                if (Math.abs(b.mu - t.mu()) <= 1e-6 * b.mu) return b;
        }
        return com.spacemod.orbit.Celestial.bodyOf(planetDim());
    }

    private net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> planetDim() {
        return dim != null ? dim : com.spacemod.client.ClientDim.get();
    }

    public boolean update(float pt) {
        t = FlightClient.fresh();
        if (t == null) return false;
        load(t);
        s = FlightClient.now(t, pt);
        now = t.t() + FlightClient.age(pt);
        o = Orbit.of(t.mu(), s.r(), s.v());
        R = t.radius();
        atmosphere = R + (t.atmosphereTop() - t.datumY());
        hit = o.impact(R);
        if (hit != null && s.r().length() - R <= 1) hit = null;
        // not editing: follow the server (it removes the node when the burn is done)
        boolean settled = !dirty && drag == Drag.NONE && gameTick() - lastSentTick > 40;
        if (settled) {
            node = t.nodeActive();
            if (node) {
                nodeTime = t.nodeTime();
                pro = t.nodePro();
                nrm = t.nodeNrm();
                rad = t.nodeRad();
            }
        }
        atNode = after = null;
        post = null;
        if (node) {
            atNode = Maneuver.atNode(t.mu(), s, nodeTime - now);
            D3 dv = Maneuver.dvInertial(atNode, pro, nrm, rad);
            double total = Math.sqrt(pro * pro + nrm * nrm + rad * rad);
            boolean burning = settled && t.nodeActive() && t.remaining().length() < total - 0.05;
            String id = nodeTime + "/" + pro + "/" + nrm + "/" + rad;
            if (burning && id.equals(plannedId) && plannedAfter != null) {
                // burning (Dec 5): the planned path stays where it was planned, as in KSP; your own
                // path (blue) moves onto it as you burn. It used to be the path now plus what's left
                // of the burn, which moved as the burn went (thrust isn't instant and turns with you)
                after = plannedAfter;
            } else {
                // the map opened mid-burn (no plan kept from before it): the rest of the burn, as
                // the server counts it
                if (burning) dv = t.remaining();
                after = Maneuver.apply(atNode, dv);
                if (!burning) {
                    plannedId = id;
                    plannedAfter = after;
                }
            }
            post = Orbit.of(t.mu(), after);
        } else {
            plannedId = "";
            plannedAfter = null;
        }
        return true;
    }

    /** The node's planned state just after it, kept from before the burn started (and the node it was for). */
    private static String plannedId = "";
    @Nullable
    private static Kepler.State plannedAfter;

    /** Distance from the centre (m) that the paths reach, for framing. */
    public double extent() {
        double e = Math.max(s.r().length(), atmosphere);
        e = Math.max(e, o.closed() ? o.ra : 3 * Math.max(o.rp, R));
        if (post != null) e = Math.max(e, post.closed() ? post.ra : 3 * Math.max(post.rp, R));
        return Math.min(e, 40 * R);
    }

    // ------------------------------------------------------------------ drawing

    /** Line width in GUI pixels for a line about 2 real pixels wide. */
    public static float thin() {
        double gs = Minecraft.getInstance().getWindow().getGuiScale();
        return (float) Math.max(0.6, 2.2 / gs);
    }

    /** A solid straight line of width w (GUI px) at sub-pixel positions: a thin turned rectangle. */
    public static void line(GuiGraphics g, double x1, double y1, double x2, double y2, float w, int argb) {
        double len = Math.hypot(x2 - x1, y2 - y1);
        if (len < 1e-6 || len > 20000) return;
        g.pose().pushPose();
        g.pose().translate(x1, y1, 0);
        g.pose().mulPose(new org.joml.Quaternionf().rotateZ((float) Math.atan2(y2 - y1, x2 - x1)));
        g.pose().scale((float) (len + w * 0.5) / 64F, w / 64F, 1F);
        g.fill(0, -32, 64, 32, argb);
        g.pose().popPose();
    }

    /** Everything in space: paths, apsides, impact, ship, node and handles. */
    public void drawScene(GuiGraphics g, Font font, View v) {
        float w = thin();
        double ext = extent();
        path.clear();
        drawGroundTrack(g, font, v, w);
        predict();
        // leaving this body's sphere of influence (or meeting the Moon): the path up to there,
        // then each leg after it, instead of the whole ellipse (Nov 29: no prediction at SOI changes)
        if (soiNow != null && soiNow.size() > 1) {
            drawPath(g, v, o.sample(1440, R, ext * 3), 0x2066CCFF, 0x1066CCFF, w * 0.8F, false);
            drawPath(g, v, soiNow.get(0).points(), 0xFF66CCFF, 0x3866CCFF, w * 1.2F, true);
        } else {
            drawPath(g, v, o.sample(1440, R, ext * 3), 0xFF66CCFF, 0x3866CCFF, w * 1.2F, true);
        }
        if (post != null) {
            // the planned path's first leg, unless it goes round more than once before it leaves
            // (a Moon met on the 3rd time round): then the orbit once, smooth (Dec 5: each extra time
            // round was drawn again from coarser points, so the loops didn't line up, "doubled")
            var leg0 = soiPost != null && soiPost.size() > 1 ? soiPost.get(0) : null;
            boolean loops = leg0 != null && post.closed() && leg0.t1() - leg0.t0() > 1.02 * post.period();
            if (leg0 != null && !loops) drawPath(g, v, leg0.points(), 0xFFFF9030, 0x40FF9030, w * 1.2F, false);
            else drawPath(g, v, post.sample(1440, R, ext * 3), 0xFFFF9030, 0x40FF9030, w * 1.2F, false);
        }
        drawLegs(g, font, v, w, soiNow, false);
        drawLegs(g, font, v, w, soiPost, true);
        // apsides as KSP-style pins (any orbit that isn't exactly circular has them), not when the
        // orbit is only a few pixels across (zoomed far out: the pins piled up on the ship)
        boolean bigNow = onScreen(v, o) >= PINS_MIN_PX, bigPost = post != null && onScreen(v, post) >= PINS_MIN_PX;
        if (o.e > APSIS_MIN_E && bigNow) {
            apsis(g, font, v, o.positionAt(0), "Pe", o.rp - R, o.timeToPeriapsis(), PIN_BLUE);
            if (o.closed()) apsis(g, font, v, o.positionAt(Math.PI), "Ap", o.ra - R, o.timeToApoapsis(), PIN_BLUE);
        }
        if (hit != null) point(g, font, v, hit.position(), 0xFFFF4040, "Impact · " + FlightClient.time(hit.time()));
        if (post != null && post.e > APSIS_MIN_E && bigPost) {
            // times measured from now: coast to the node, then along the new orbit
            double toNode = Math.max(0, nodeTime - now);
            apsis(g, font, v, post.positionAt(0), "Pe", post.rp - R, toNode + post.timeToPeriapsis(), PIN_ORANGE);
            if (post.closed()) apsis(g, font, v, post.positionAt(Math.PI), "Ap", post.ra - R, toNode + post.timeToApoapsis(), PIN_ORANGE);
        }
        point(g, font, v, s.r(), 0xFFFFFFFF, t == null || t.shipName().isEmpty() ? "Ship" : t.shipName());
        nodeX = Double.NaN;
        handlesShown = false;
        if (atNode != null) drawNode(g, font, v, w);
        drawHover(g, font, v);
        drawMenu(g, font);
    }

    // ------------------------------------------------------------------ hover and the point menu (Dec 8)

    /**
     * Hovering over your orbit marks the point under the mouse with the time to get there and the
     * altitude; clicking it opens a small menu: put the maneuver node there (or move it there), or
     * time warp to there (the server's "time" warp, stopping at the point; it still stops for a node
     * or a sphere of influence change on the way).
     */
    private double hoverT = Double.NaN, hoverX, hoverY, hoverAlt;
    /** The open menu: {time, x, y, altitude}, or null. */
    @Nullable
    private double[] menu;
    private final int[][] menuButtons = new int[3][]; // node, warp, close: {x0, y0, x1, y1}

    private void drawHover(GuiGraphics g, Font font, View v) {
        hoverT = Double.NaN;
        if (menu != null || drag != Drag.NONE || !Double.isFinite(mouseX) || o == null) return;
        // not over the node or its handles (those are dragged)
        if (node && Double.isFinite(nodeX) && Math.hypot(mouseX - nodeX, mouseY - nodeY) <= 9) return;
        if (node && handlesShown) for (double[] h : handles) if (Math.hypot(mouseX - h[0], mouseY - h[1]) <= 8) return;
        double[] p = nearestPath(mouseX, mouseY, 8);
        if (p == null) return;
        double tt = timeOf(p);
        if (!Double.isFinite(tt)) return;
        hoverT = tt;
        hoverX = p[0];
        hoverY = p[1];
        hoverAlt = Math.sqrt(p[3] * p[3] + p[4] * p[4] + p[5] * p[5]) - R;
        g.pose().pushPose();
        g.pose().translate(p[0], p[1], 0);
        ring(g, 4, 0xFFFFFFFF);
        g.pose().translate(7, -12, 0);
        g.pose().scale(SMALL + 0.1F, SMALL + 0.1F, 1);
        String a = "T-" + FlightClient.time(Math.max(0, tt - now)), b = String.format("%,.0f m · click: node or warp", hoverAlt);
        int tw = Math.max(font.width(a), font.width(b));
        g.fill(-2, -2, tw + 2, 19, 0xA0000000);
        g.drawString(font, a, 0, 0, 0xFFFFFFFF, false);
        g.drawString(font, b, 0, 9, 0xFFC0C0C0, false);
        g.pose().popPose();
    }

    private void drawMenu(GuiGraphics g, Font font) {
        if (menu == null) return;
        double tt = menu[0];
        if (tt < now) { // the point has gone by
            menu = null;
            return;
        }
        int x = (int) menu[1], y = (int) menu[2];
        g.pose().pushPose();
        g.pose().translate(0, 0, 300);
        g.pose().pushPose();
        g.pose().translate(x, y, 0);
        ring(g, 4, 0xFFFFD040);
        g.pose().popPose();
        float sc = SMALL + 0.15F;
        String head = "T-" + FlightClient.time(tt - now) + String.format(" · %,.0f m", menu[3]);
        // time warp only works in space (Dec 8: "Warp here" from a Pluto arc below the 300 m hand-off
        // was refused by the server): say so on the button and don't send it
        boolean canWarp = com.spacemod.client.space.OrbitView.ready();
        String[] labels = {node ? "Move maneuver node here" : "Maneuver node here", canWarp ? "Warp here" : "Warp here (in space only)", "Cancel"};
        int[] colours = {0xFF80B0FF, canWarp ? 0xFFFFC040 : 0xFF707070, 0xFFB0B0B0};
        int lw = font.width(head);
        for (String l : labels) lw = Math.max(lw, font.width(l));
        int bw = Math.round(lw * sc) + 10, bh = Math.round(9 * sc) + 6;
        int x0 = x + 10, y0 = y - 8;
        int h = 4 + bh + 3 * (bh + 2) + 2;
        // keep it on screen
        int sw = net.minecraft.client.Minecraft.getInstance().getWindow().getGuiScaledWidth(), shh = net.minecraft.client.Minecraft.getInstance().getWindow().getGuiScaledHeight();
        if (x0 + bw + 4 > sw) x0 = x - 10 - bw;
        if (y0 + h > shh) y0 = shh - h - 2;
        if (y0 < 2) y0 = 2;
        g.fill(x0 - 2, y0 - 2, x0 + bw + 2, y0 + h, 0xE0101418);
        g.fill(x0 - 2, y0 - 2, x0 + bw + 2, y0 - 1, 0xFF607080);
        g.pose().pushPose();
        g.pose().translate(x0 + 4, y0 + 3, 0);
        g.pose().scale(sc, sc, 1);
        g.drawString(font, head, 0, 0, 0xFFFFFFFF, false);
        g.pose().popPose();
        int by = y0 + 4 + bh;
        for (int i = 0; i < 3; i++) {
            int[] r = {x0, by, x0 + bw, by + bh};
            menuButtons[i] = r;
            boolean over = Double.isFinite(mouseX) && mouseX >= r[0] && mouseX < r[2] && mouseY >= r[1] && mouseY < r[3];
            g.fill(r[0], r[1], r[2], r[3], over ? 0xFF2C3440 : 0xFF1C2028);
            g.fill(r[0], r[1], r[0] + 2, r[3], colours[i]);
            g.pose().pushPose();
            g.pose().translate(r[0] + 6, r[1] + 3, 0);
            g.pose().scale(sc, sc, 1);
            g.drawString(font, labels[i], 0, 0, colours[i], false);
            g.pose().popPose();
            by += bh + 2;
        }
        g.pose().popPose();
    }

    /** A small hollow ring of radius r round the origin. */
    private static void ring(GuiGraphics g, int r, int c) {
        g.fill(-r, -r, r + 1, -r + 1, c);
        g.fill(-r, r, r + 1, r + 1, c);
        g.fill(-r, -r, -r + 1, r + 1, c);
        g.fill(r, -r, r + 1, r + 1, c);
        g.fill(-r - 1, -r - 1, r + 2, -r, 0x80000000);
    }

    /** Whether the point menu is open. */
    public boolean menuOpen() {
        return menu != null;
    }

    /** A click while the menu is open: a button's action, or closing it. True if it was the menu's. */
    private boolean menuClick(double mx, double my, int button) {
        double[] m = menu;
        menu = null;
        for (int i = 0; i < 3; i++) {
            int[] r = menuButtons[i];
            if (r == null || !(mx >= r[0] && mx < r[2] && my >= r[1] && my < r[3])) continue;
            if (button != 0) return true;
            switch (i) {
                case 0 -> { // the node there (moved, keeping its burn, or a new empty one)
                    if (!node) {
                        node = true;
                        pro = nrm = rad = 0;
                    }
                    nodeTime = m[0];
                    send();
                }
                case 1 -> {
                    if (com.spacemod.client.space.OrbitView.ready())
                        PacketDistributor.sendToServer(new com.spacemod.space.TimeWarp.Request(10000, "time:" + Math.max(0, m[0] - now)));
                    else {
                        menu = m; // keep it open: the button is greyed out
                        var mc = net.minecraft.client.Minecraft.getInstance();
                        if (mc.player != null) mc.player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                                "Time warp works in space: climb above the hand-off height first."), true);
                    }
                }
                default -> { }
            }
            return true;
        }
        return false;
    }

    /** The visible path point nearest (mx, my) within maxPx: {x, y, visible, rx, ry, rz}, or null. */
    @Nullable
    private double[] nearestPath(double mx, double my, double maxPx) {
        double best = maxPx * maxPx;
        double[] hit = null;
        for (double[] p : path) {
            if (p[2] == 0) continue;
            double d = (p[0] - mx) * (p[0] - mx) + (p[1] - my) * (p[1] - my);
            if (d < best) {
                best = d;
                hit = p;
            }
        }
        return hit;
    }

    /** Orbital time of a path point (now + time to get there along the orbit now), or NaN. */
    private double timeOf(double[] p) {
        D3 r = new D3(p[3], p[4], p[5]);
        double f = Math.atan2(r.dot(o.qHat), r.dot(o.pHat));
        double dt = o.timeToTrueAnomaly(f);
        return Double.isFinite(dt) ? now + dt : Double.NaN;
    }

    /** Orbits smaller than this on screen (GUI px) get no apsis pins. */
    private static final double PINS_MIN_PX = 60.0;

    /** How big an orbit is on screen: Pe to Ap (an open one: Pe to three times as far). */
    private static double onScreen(View v, Orbit orbit) {
        double[] a = v.project(orbit.positionAt(0));
        D3 far = orbit.closed() ? orbit.positionAt(Math.PI) : orbit.positionAt(0).scale(-3);
        double[] b = v.project(far);
        if (a == null || b == null) return Double.MAX_VALUE;
        return Math.hypot(a[0] - b[0], a[1] - b[1]);
    }

    // ------------------------------------------------------------------ sphere-of-influence changes

    @Nullable
    private List<com.spacemod.orbit.PatchedConics.Patch> soiNow, soiPost;
    private String soiKey = "";
    private long soiAt, soiPostAt;
    private String soiPostKey = "";

    /** The patched-conic paths now and after the node, recomputed 4 times a second (or when the node moves). */
    private void predict() {
        com.spacemod.orbit.SolarSystem.Body home = homeBody();
        if (home == null || s == null) {
            soiNow = soiPost = null;
            return;
        }
        // the state after the burn too (Dec 5): just after a plan arrives the first frames can use a
        // half-updated node (what's left of the burn not yet sent), and that path then stayed up to
        // 2 s; during a burn it follows what is left. Rounded so numerical noise doesn't count.
        String afterKey = after == null ? "-" : Math.round(after.v().x() * 20) + "," + Math.round(after.v().y() * 20) + "," + Math.round(after.v().z() * 20);
        String key = home.name + "/" + node + "/" + nodeTime + "/" + pro + "/" + nrm + "/" + rad + "/" + afterKey;
        long ms = System.currentTimeMillis();
        boolean nodeMoved = !key.equals(soiKey);
        if (!nodeMoved && ms - soiAt < 250) return;
        soiKey = key;
        soiAt = ms;
        com.spacemod.orbit.SolarSystem sys = com.spacemod.orbit.Celestial.system();
        try {
            soiNow = com.spacemod.orbit.PatchedConics.predict(sys, home, now, s.r(), s.v(), horizon(o, home), LEGS);
        } catch (RuntimeException e) {
            soiNow = null;
        }
        // the path after the node looks up to 12 h ahead (about 9 ms): again when the node changes
        // (at most 10 times a second while you drag it), otherwise every 2 s
        boolean postMoved = !key.equals(soiPostKey);
        if (postMoved ? ms - soiPostAt < 100 : ms - soiPostAt < 2000) return;
        soiPostAt = ms;
        soiPostKey = key;
        try {
            soiPost = after == null ? null
                    : com.spacemod.orbit.PatchedConics.predict(sys, home, Math.max(now, nodeTime), after.r(), after.v(), horizonAfter(post, home), LEGS);
        } catch (RuntimeException e) {
            soiPost = null;
        }
    }

    /**
     * After the node, further (Dec 2): the planner's transfers may meet the Moon only on the second
     * or third time round (a 15 min orbit, the Moon reached after 37 min), and Mars takes about
     * two hours from the node (often a little over), so one orbit or two hours showed a path that
     * "missed" a target the plan really reached. Up to six orbits, at most 12 hours.
     */
    private static double horizonAfter(Orbit orbit, com.spacemod.orbit.SolarSystem.Body home) {
        if (leaves(orbit, home)) return com.spacemod.orbit.PatchedConics.OUTER_MAX;
        return orbit.closed() ? Math.min(43200.0, Math.max(60.0, 6 * orbit.period())) : 43200.0;
    }

    /**
     * How far ahead to look: one orbit (a closed one), else up to two hours; but a path that leaves
     * home's sphere of influence, or any path round the Sun, as far as it goes (Dec 10: from Saturn
     * the planned path was cut at 12 h, before it had even left Saturn; between planets the path
     * now showed only 2 h ahead). PatchedConics stops a leg round another body after once round it.
     */
    private static double horizon(Orbit orbit, com.spacemod.orbit.SolarSystem.Body home) {
        if (leaves(orbit, home)) return com.spacemod.orbit.PatchedConics.OUTER_MAX;
        return orbit.closed() ? Math.min(7200.0, Math.max(60.0, orbit.period())) : 7200.0;
    }

    /** An orbit that leaves home's sphere of influence, or any round the Sun. */
    private static boolean leaves(Orbit orbit, com.spacemod.orbit.SolarSystem.Body home) {
        if (home.parent == null) return true;
        return !orbit.closed() || orbit.ra > home.soi;
    }

    /** Legs drawn at most (Dec 10: 6, for chains such as Saturn -> round the Sun -> Uranus -> Miranda). */
    private static final int LEGS = 6;

    private static final int LEG_MOON = 0xFFD070FF, LEG_OUT = 0xFFFFD050, LEG_HOME = 0xFF70E0C0;

    /**
     * The legs after the first: each in its body's colour (faint after the node's), the body drawn
     * as a ring where it will be when you arrive, a marker where each leg starts (encounter,
     * leaving), the closest approach in each, and an impact if there is one.
     */
    private void drawLegs(GuiGraphics g, Font font, View v, float w, @Nullable List<com.spacemod.orbit.PatchedConics.Patch> legs, boolean planned) {
        if (legs == null || legs.size() < 2) return;
        com.spacemod.orbit.SolarSystem.Body home = homeBody();
        for (int i = 0; i < legs.size(); i++) {
            var p = legs.get(i);
            if (i > 0) {
                int c = p.ref().name.equals(home.name) ? LEG_HOME : p.ref().parent == null || isAbove(p.ref(), home) ? LEG_OUT : LEG_MOON;
                int line = planned ? (c & 0x00FFFFFF) | 0xC0000000 : c;
                drawPath(g, v, p.points(), line, (c & 0x00FFFFFF) | 0x30000000, w * 1.2F, false);
                if (p.homeThen() != null) {
                    // leaving home for the body above it: this leg is drawn round that body where it
                    // is now, so home has moved on by the time it starts. A ghost of home there, and
                    // a dashed link from where the leg before ends (as in KSP's patched conics)
                    ring(g, v, p.homeThen(), home.radius, line);
                    double[] gq = v.project(p.homeThen());
                    if (gq != null) g.drawCenteredString(font, home.name + " when you leave · " + FlightClient.time(p.t0() - now), (int) gq[0], (int) gq[1] + 6, (line & 0x00FFFFFF) | 0xC0000000);
                    var prevPts = legs.get(i - 1).points();
                    if (!prevPts.isEmpty() && !p.points().isEmpty()) dashed(g, v, prevPts.get(prevPts.size() - 1), p.points().get(0), w, (line & 0x00FFFFFF) | 0x90000000);
                }
                if (!p.ref().name.equals(home.name) && p.ref().parent != null && !isAbove(p.ref(), home)) ring(g, v, p.refAt(), p.ref().radius, line);
                if (!Double.isNaN(p.pe()) && p.peAt() != null)
                    apsis(g, font, v, p.peAt(), p.ref().name + " Pe", p.pe(), p.peTime() - now, planned ? PIN_ORANGE : 0xFFB050E0);
            }
            D3 endAt = p.points().isEmpty() ? null : p.points().get(p.points().size() - 1);
            if (endAt == null) continue;
            String in = " · " + FlightClient.time(p.t1() - now);
            String label = switch (p.end()) {
                case ENCOUNTER -> i + 1 < legs.size() ? legs.get(i + 1).ref().name + " encounter" + in : null;
                case ESCAPE -> "Leaves " + p.ref().name + " SOI" + in + (i + 1 < legs.size() ? " → " + legs.get(i + 1).ref().name : "");
                case IMPACT -> i > 0 ? p.ref().name + " impact" + in : null; // the first leg's impact is already marked
                case NONE -> null;
            };
            if (label != null) point(g, font, v, endAt, planned ? 0xFFFFB060 : 0xFFFFFFFF, label);
        }
    }

    /** A dashed straight line between two points in space. */
    private static void dashed(GuiGraphics g, View v, D3 a, D3 b, float w, int colour) {
        double[] p = v.project(a), q = v.project(b);
        if (p == null || q == null) return;
        double len = Math.hypot(q[0] - p[0], q[1] - p[1]);
        int n = (int) Math.min(200, len / 6);
        for (int k = 0; k < n; k += 2) {
            double t0 = (double) k / n, t1 = (double) (k + 1) / n;
            line(g, p[0] + (q[0] - p[0]) * t0, p[1] + (q[1] - p[1]) * t0, p[0] + (q[0] - p[0]) * t1, p[1] + (q[1] - p[1]) * t1, w, colour);
        }
    }

    /** True if a is home's parent, grandparent... (leaving home for it). */
    private static boolean isAbove(com.spacemod.orbit.SolarSystem.Body a, com.spacemod.orbit.SolarSystem.Body home) {
        for (var p = home.parent; p != null; p = p.parent) if (p == a) return true;
        return false;
    }

    /** A body outlined where it will be (a ring of its size, facing the screen). */
    private void ring(GuiGraphics g, View v, D3 centre, double radius, int colour) {
        double[] c = v.project(centre);
        if (c == null) return;
        double rs = 0;
        for (D3 axis : new D3[]{new D3(radius, 0, 0), new D3(0, radius, 0), new D3(0, 0, radius)}) {
            double[] q = v.project(centre.add(axis));
            if (q != null) rs = Math.max(rs, Math.hypot(q[0] - c[0], q[1] - c[1]));
        }
        if (rs < 1.5) return;
        int n = 48;
        for (int k = 0; k < n; k++) {
            double a0 = 2 * Math.PI * k / n, a1 = 2 * Math.PI * (k + 1) / n;
            line(g, c[0] + rs * Math.cos(a0), c[1] + rs * Math.sin(a0), c[0] + rs * Math.cos(a1), c[1] + rs * Math.sin(a1), 1.0F, (colour & 0x00FFFFFF) | 0xA0000000);
        }
    }

    // ------------------------------------------------------------------ ground track

    /** Longest prediction for an open (escape) path, and how far out a ground track is still drawn. */
    private static final double ESCAPE_SECONDS = 600.0, MAX_SECONDS = 7200.0, ESCAPE_RADII = 20.0;
    private static final int TRACK_COLOUR = 0xF0E8E070, TRACK_COLOUR_2 = 0x90E8E070;

    /**
     * The predicted ground track: the point under the ship over the next two orbital periods (an
     * open path: at most ESCAPE_SECONDS, or until it is ESCAPE_RADII planet radii out), each sample
     * turned into the planet's frame with the planet's rotation at that sample's own time, so the
     * track shifts west orbit by orbit. Follows the post-burn orbit after the node (instant burn)
     * and ends at an impact. Drawn dashed on the surface (pale yellow; the second orbit fainter),
     * with direction arrows and time ticks, under the solid orbit lines.
     */
    private void drawGroundTrack(GuiGraphics g, Font font, View v, float w) {
        double duration = o.closed() ? Math.min(MAX_SECONDS, 2 * o.period()) : ESCAPE_SECONDS;
        double period = o.closed() ? o.period() : Double.POSITIVE_INFINITY;
        double tNode = atNode != null ? Math.max(0, nodeTime - now) : Double.POSITIVE_INFINITY;
        int n = 720;
        double[][] pts = new double[n + 1][]; // screen x, y, visible, time
        int count = 0;
        boolean impact = false;
        D3 prevR = null;
        double prevTau = 0;
        for (int i = 0; i <= n; i++) {
            double tau = duration * i / n;
            Kepler.State st = tau >= tNode ? Kepler.propagate(t.mu(), after.r(), after.v(), tau - tNode)
                    : Kepler.propagate(t.mu(), s.r(), s.v(), tau);
            D3 r = st.r();
            double len = r.length();
            if (len > ESCAPE_RADII * R) break;
            if (len <= R && prevR != null) {
                // ends at the ground: cut the last step where it crosses the surface
                double a = (prevR.length() - R) / Math.max(1e-9, prevR.length() - len);
                r = prevR.add(r.sub(prevR).scale(a));
                tau = prevTau + (tau - prevTau) * a;
                impact = true;
            }
            // the point under the ship at that time, on the ground, as an inertial point at "now"
            D3 ground = com.spacemod.orbit.Celestial.toBody(planetDim(), r, now + tau).normalize().scale(R);
            D3 here = com.spacemod.orbit.Celestial.toInertial(planetDim(), ground, now);
            double[] q = v.project(here);
            if (q != null) pts[count++] = new double[]{q[0], q[1], v.hidden(here) ? 0 : 1, tau};
            prevR = r;
            prevTau = tau;
            if (impact) break;
        }
        if (count < 2) return;
        // dashes, by screen length
        double dashOn = 4, dashOff = 3, phase = 0;
        for (int i = 1; i < count; i++) {
            double[] a = pts[i - 1], b = pts[i];
            if (a[2] == 0 || b[2] == 0) {
                phase = 0;
                continue;
            }
            int c = a[3] < period ? TRACK_COLOUR : TRACK_COLOUR_2;
            double segLen = Math.hypot(b[0] - a[0], b[1] - a[1]);
            double pos = 0;
            while (pos < segLen) {
                double cycle = phase % (dashOn + dashOff);
                boolean on = cycle < dashOn;
                double run = Math.min(segLen - pos, on ? dashOn - cycle : dashOn + dashOff - cycle);
                if (on && run > 0.05) {
                    double f0 = pos / segLen, f1 = (pos + run) / segLen;
                    line(g, a[0] + (b[0] - a[0]) * f0, a[1] + (b[1] - a[1]) * f0, a[0] + (b[0] - a[0]) * f1, a[1] + (b[1] - a[1]) * f1, w, c);
                }
                pos += run;
                phase += run;
            }
        }
        // direction arrows and time ticks at round intervals
        double total = pts[count - 1][3];
        double step = niceStep(Math.max(total, 1) / 8);
        double arrowStep = step / 2;
        double nextArrow = arrowStep, nextTick = step;
        for (int i = 1; i < count; i++) {
            double[] a = pts[i - 1], b = pts[i];
            double tauB = b[3];
            boolean vis = a[2] != 0 && b[2] != 0;
            double dx = b[0] - a[0], dy = b[1] - a[1], l = Math.hypot(dx, dy);
            if (tauB >= nextArrow) {
                if (vis && l > 1e-6 && Math.abs((tauB / step) - Math.rint(tauB / step)) > 0.25) arrow(g, b[0], b[1], dx / l, dy / l, w, a[3] < period ? TRACK_COLOUR : TRACK_COLOUR_2);
                nextArrow += arrowStep;
            }
            if (tauB >= nextTick) {
                if (vis && l > 1e-6) {
                    double nx = -dy / l, ny = dx / l;
                    line(g, b[0] - nx * 3, b[1] - ny * 3, b[0] + nx * 3, b[1] + ny * 3, w * 1.4F, 0xFFFFF0A0);
                    g.pose().pushPose();
                    g.pose().translate(b[0] + nx * 5, b[1] + ny * 5, 0);
                    g.pose().scale(SMALL - 0.1F, SMALL - 0.1F, 1);
                    g.drawString(font, "+" + FlightClient.time(nextTick), 0, -4, 0xFFFFF0A0, true);
                    g.pose().popPose();
                }
                nextTick += step;
            }
        }
        double[] end = pts[count - 1];
        if (impact && end[2] != 0) {
            int x = (int) Math.round(end[0]), y = (int) Math.round(end[1]);
            line(g, x - 4, y - 4, x + 4, y + 4, w * 1.5F, 0xFFFF4040);
            line(g, x - 4, y + 4, x + 4, y - 4, w * 1.5F, 0xFFFF4040);
            g.pose().pushPose();
            g.pose().translate(x + 6, y - 3, 0);
            g.pose().scale(SMALL, SMALL, 1);
            g.drawString(font, "impact +" + FlightClient.time(end[3]), 0, 0, 0xFFFF6060, true);
            g.pose().popPose();
        }
    }

    /** A round interval (s) near the given one. */
    private static double niceStep(double s) {
        double[] steps = {5, 10, 15, 20, 30, 60, 120, 180, 300, 600, 900, 1200, 1800, 3600};
        for (double d : steps) if (d >= s) return d;
        return 3600;
    }

    /** A small chevron pointing along (ux, uy). */
    private static void arrow(GuiGraphics g, double x, double y, double ux, double uy, float w, int c) {
        double px = -uy, py = ux, back = 4, side = 3;
        line(g, x, y, x - ux * back + px * side, y - uy * back + py * side, w * 1.3F, c);
        line(g, x, y, x - ux * back - px * side, y - uy * back - py * side, w * 1.3F, c);
    }

    /** An orbit's path in a view (bright in front of the globe, faint behind it). */
    public static void drawOrbitPath(GuiGraphics g, View v, List<D3> pts, int color, int faint, float w) {
        double[] prev = null;
        boolean prevVis = false;
        for (D3 p : pts) {
            double[] q = v.project(p);
            boolean vis = !v.hidden(p);
            if (prev != null && q != null) line(g, prev[0], prev[1], q[0], q[1], w, vis && prevVis ? color : faint);
            prev = q;
            prevVis = vis;
        }
    }

    private void drawPath(GuiGraphics g, View v, List<D3> pts, int color, int faint, float w, boolean pickable) {
        double[] prev = null;
        boolean prevVis = false;
        for (D3 p : pts) {
            double[] q = v.project(p);
            boolean vis = !v.hidden(p);
            if (pickable && q != null) path.add(new double[]{q[0], q[1], vis ? 1 : 0, p.x(), p.y(), p.z()});
            if (prev != null && q != null) line(g, prev[0], prev[1], q[0], q[1], w, vis && prevVis ? color : faint);
            prev = q;
            prevVis = vis;
        }
    }

    /** Orbits rounder than this have no meaningful apsides (they'd wander with rounding noise). */
    private static final double APSIS_MIN_E = 2e-5;
    private static final int PIN_BLUE = 0xFF3A86E8, PIN_ORANGE = 0xFFE07A20;
    private double mouseX = Double.NaN, mouseY = Double.NaN;

    /** The mouse position, for hover details (call before drawScene). */
    public void mouse(double x, double y) {
        mouseX = x;
        mouseY = y;
    }

    /**
     * A KSP-style apsis pin: a filled tag with "Ap" / "Pe" above the point, a pointer down to it,
     * the altitude beside it, and the time to get there while the mouse is over it.
     */
    private void apsis(GuiGraphics g, Font font, View v, D3 p, String name, double altitude, double inSeconds, int fill) {
        double[] q = v.project(p);
        if (q == null) return;
        boolean vis = !v.hidden(p);
        int alpha = vis ? 0xFF000000 : 0x60000000;
        int c = (fill & 0x00FFFFFF) | alpha;
        float sc = SMALL + 0.1F;
        int tw = Math.round(font.width(name) * sc);
        int bw = tw + 6, bh = 10, lift = 13; // tag size and how far above the point it sits
        g.pose().pushPose();
        g.pose().translate(q[0], q[1], 0);
        // pointer: a small triangle from the tag down to the point
        for (int i = 0; i <= 3; i++) g.fill(-3 + i, -lift + bh / 2 + i, 4 - i, -lift + bh / 2 + i + 1, c);
        g.fill(0, -lift + bh / 2 + 3, 1, 0, c);
        g.fill(-1, -1, 2, 2, c);
        // tag
        int x0 = -bw / 2, y0 = -lift - bh / 2;
        g.fill(x0, y0, x0 + bw, y0 + bh, c);
        g.fill(x0, y0, x0 + bw, y0 + 1, (0xFFFFFF & 0x00FFFFFF) | (vis ? 0x50000000 : 0x20000000));
        g.pose().pushPose();
        g.pose().translate(x0 + 3, y0 + 2, 0);
        g.pose().scale(sc, sc, 1);
        g.drawString(font, name, 0, 0, vis ? 0xFFFFFFFF : 0x80FFFFFF, false);
        g.pose().popPose();
        if (vis) {
            boolean hover = Double.isFinite(mouseX) && Math.abs(mouseX - q[0]) <= bw / 2.0 + 2 && mouseY >= q[1] - lift - bh / 2.0 - 2 && mouseY <= q[1] + 3;
            String alt = String.format("%,.0f m", altitude);
            g.pose().pushPose();
            g.pose().translate(x0 + bw + 3, y0 + 2, 0);
            g.pose().scale(sc, sc, 1);
            g.drawString(font, alt, 0, 0, 0xFFFFFFFF, true);
            if (hover && Double.isFinite(inSeconds)) {
                g.drawString(font, "in " + FlightClient.time(inSeconds), 0, 10, 0xFFD0D0D0, true);
            }
            g.pose().popPose();
        }
        g.pose().popPose();
    }

    private static void point(GuiGraphics g, Font font, View v, D3 p, int color, String label) {
        double[] q = v.project(p);
        if (q == null) return;
        boolean vis = !v.hidden(p);
        int c = vis ? color : (color & 0x00FFFFFF) | 0x50000000;
        g.pose().pushPose();
        g.pose().translate(q[0], q[1], 0);
        g.fill(-2, -2, 3, 3, 0xA0000000);
        g.fill(-1, -1, 2, 2, c);
        if (vis) {
            g.pose().translate(5, -3, 0);
            g.pose().scale(SMALL + 0.1F, SMALL + 0.1F, 1);
            g.drawString(font, label, 0, 0, color, true);
        }
        g.pose().popPose();
    }

    private void drawNode(GuiGraphics g, Font font, View v, float w) {
        D3 p = atNode.r();
        double[] q = v.project(p);
        if (q == null) return;
        boolean vis = !v.hidden(p);
        nodeX = q[0];
        nodeY = q[1];
        int blue = vis ? 0xFF4090FF : 0x704090FF;
        if (vis) {
            Maneuver.Frame f = Maneuver.frame(atNode);
            D3[] dirs = {f.prograde(), f.prograde().negate(), f.normal(), f.normal().negate(), f.radial(), f.radial().negate()};
            double small = 0.002 * p.length();
            for (int i = 0; i < 6; i++) {
                double[] e = v.project(p.add(dirs[i].scale(small)));
                double ux = 0, uy = -1;
                if (e != null) {
                    double ex = e[0] - q[0], ey = e[1] - q[1], l = Math.hypot(ex, ey);
                    if (l > 1e-9) {
                        ux = ex / l;
                        uy = ey / l;
                    }
                }
                double hx = q[0] + 30 * ux, hy = q[1] + 30 * uy;
                handles[i][0] = hx;
                handles[i][1] = hy;
                handles[i][2] = ux;
                handles[i][3] = uy;
                int c = HANDLE_COLOURS[i];
                line(g, q[0] + 7 * ux, q[1] + 7 * uy, hx - 5 * ux, hy - 5 * uy, w, (c & 0x00FFFFFF) | 0x90000000);
                g.pose().pushPose();
                g.pose().translate(hx, hy, 0);
                g.fill(-5, -5, 6, 6, 0xC0000000);
                if (i % 2 == 1) { // minus: hollow
                    g.fill(-4, -4, 5, -3, c);
                    g.fill(-4, 4, 5, 5, c);
                    g.fill(-4, -4, -3, 5, c);
                    g.fill(4, -4, 5, 5, c);
                } else {
                    g.fill(-4, -4, 5, 5, c);
                }
                if (drag == Drag.HANDLE && dragHandle == i) g.fill(-2, -2, 3, 3, 0xFFFFFFFF);
                g.pose().popPose();
            }
            handlesShown = true;
        }
        g.pose().pushPose();
        g.pose().translate(q[0], q[1], 0);
        for (int i = 0; i <= 5; i++) {
            g.fill(-i, -5 + i, -i + 1, -4 + i, blue);
            g.fill(i, -5 + i, i + 1, -4 + i, blue);
            g.fill(-i, 5 - i, -i + 1, 6 - i, blue);
            g.fill(i, 5 - i, i + 1, 6 - i, blue);
        }
        g.pose().translate(7, 6, 0);
        g.pose().scale(SMALL + 0.1F, SMALL + 0.1F, 1);
        g.drawString(font, "Node · " + (nodeTime >= now ? "T-" + FlightClient.time(nodeTime - now) : "passed"), 0, 0, 0xFF80B0FF, true);
        g.pose().popPose();
    }

    /** Text scale of the panel, hint and in-space labels, so they stay small and out of the way. */
    public static final float SMALL = 0.7F;

    /** The panel drawn at a scale (top-left at x, y); button areas are kept in screen pixels. Returns the bottom. */
    public int drawPanel(GuiGraphics g, Font font, int x, int y, boolean orbitSummary, float sc) {
        g.pose().pushPose();
        g.pose().translate(x, y, 0);
        g.pose().scale(sc, sc, 1);
        int bottom = drawPanel(g, font, 4, 4, orbitSummary);
        g.pose().popPose();
        deleteButton = toScreen(deleteButton, x, y, sc);
        revertButton = toScreen(revertButton, x, y, sc);
        return y + (int) Math.ceil(bottom * sc);
    }

    private static int[] toScreen(int[] b, int x, int y, float sc) {
        if (b == null) return null;
        return new int[]{(int) Math.floor(x + b[0] * sc), (int) Math.floor(y + b[1] * sc), (int) Math.ceil(x + b[2] * sc), (int) Math.ceil(y + b[3] * sc)};
    }

    /** The key help at a scale, its bottom line at y. */
    public static void drawKeys(GuiGraphics g, Font font, int x, int y, int width, float sc) {
        g.pose().pushPose();
        g.pose().translate(x, y, 0);
        g.pose().scale(sc, sc, 1);
        drawKeys(g, font, 4, 0, (int) ((width - x) / sc), null);
        g.pose().popPose();
    }

    /** Orbit summary and the node panel (with Delete / Revert) from (x, y); returns the bottom. */
    public int drawPanel(GuiGraphics g, Font font, int x, int y, boolean orbitSummary) {
        int lh = 10, white = 0xDDDDDD, grey = 0x909090, blue = 0x80B0FF, warn = 0xFFD060, pw = 340;
        deleteButton = revertButton = null;
        if (orbitSummary) {
            g.fill(x - 4, y - 4, x + pw, y + lh * 5 + 2, 0x90000000);
            String kind = hit != null ? "Suborbital: hits the ground"
                    : !o.closed() ? "Escape trajectory" : o.e < 0.01 ? "Circular orbit" : "Elliptical orbit";
            g.drawString(font, kind, x, y, hit != null ? 0xFF5555 : 0x7CFF9A, false);
            y += lh;
            g.drawString(font, String.format("Altitude %,.0f m   Orbital speed %.1f m/s", s.r().length() - R, s.v().length()), x, y, white, false);
            y += lh;
            g.drawString(font, String.format("Pe %,.0f m   Ap %s   e %.4f   incl %.1f deg", o.rp - R,
                    o.closed() ? String.format("%,.0f m", o.ra - R) : "-", o.e, Math.toDegrees(Maneuver.inclination(s))), x, y, white, false);
            y += lh;
            g.drawString(font, (o.closed() ? "Period " + FlightClient.time(o.period()) + " · " : "")
                    + String.format("atmosphere to %,.0f m", atmosphere - R), x, y, grey, false);
            y += lh;
            g.fill(x, y + 3, x + 14, y + 5, 0xFF66CCFF);
            g.drawString(font, "orbit", x + 18, y, 0xFF66CCFF, false);
            for (int k = 0; k < 3; k++) g.fill(x + 52 + k * 5, y + 3, x + 55 + k * 5, y + 5, TRACK_COLOUR);
            g.drawString(font, o.closed() ? "ground track, next 2 orbits" : "ground track, next " + FlightClient.time(ESCAPE_SECONDS),
                    x + 70, y, 0xFFE8E070, false);
            y += lh + 10;
        }
        if (!node) {
            g.fill(x - 4, y - 4, x + pw, y + lh + 2, 0x90000000);
            g.drawString(font, "Click the orbit (or N) to add a maneuver node", x, y, blue, false);
            y += lh;
            if (changedSinceOpen()) {
                y += 6;
                revertButton = button(g, font, x, y, "Revert (Ctrl+Z)", 0xFFD0D0D0);
                y += 14;
            }
            return y;
        }
        g.fill(x - 4, y - 4, x + pw, y + lh * 7 + 22, 0x90000000);
        double dv = Math.sqrt(pro * pro + nrm * nrm + rad * rad);
        double accel = t.maxAccel();
        double burn = Maneuver.burnTime(dv, accel);
        g.drawString(font, "MANEUVER NODE   " + (nodeTime >= now ? "in " + FlightClient.time(nodeTime - now) : "passed " + FlightClient.time(now - nodeTime) + " ago"),
                x, y, blue, false);
        y += lh;
        g.drawString(font, String.format("Prograde %+.1f   Normal %+.1f   Radial %+.1f   = %.1f m/s", pro, nrm, rad, dv), x, y, white, false);
        y += lh;
        String pe = String.format("%,.0f m", post.rp - R), ap = post.closed() ? String.format("%,.0f m", post.ra - R) : "escape";
        g.drawString(font, String.format("After: Pe %s   Ap %s   e %.4f   incl %.1f deg", pe, ap, post.e, Math.toDegrees(Maneuver.inclination(after))),
                x, y, post.rp < R ? 0xFF5555 : 0xFFB070, false);
        y += lh;
        if (Double.isFinite(burn)) {
            g.drawString(font, String.format("Burn %.1f s at full throttle (%.2f m/s^2, %d engine%s, mass %,.0f)", burn, accel, t.engines(),
                    t.engines() == 1 ? "" : "s", t.mass()), x, y, white, false);
            y += lh;
            g.drawString(font, "Start at T-" + FlightClient.time(burn / 2) + (nodeTime - burn / 2 > now ? "  (in " + FlightClient.time(nodeTime - burn / 2 - now) + ")" : ""),
                    x, y, white, false);
        } else {
            g.drawString(font, "No engines: the burn can't be done.", x, y, 0xFF5555, false);
            y += lh;
        }
        y += lh;
        double left = t.nodeActive() ? t.remaining().length() : dv;
        g.drawString(font, String.format("Delta-v left (server): %.1f m/s", left), x, y, white, false);
        y += lh;
        String warning = Maneuver.previewWarning(burn, o.closed() ? o.period() : Double.NaN);
        g.drawString(font, warning != null ? warning : "Instant-burn preview (good for short burns).", x, y, warning != null ? warn : grey, false);
        y += lh + 4;
        deleteButton = button(g, font, x, y, "Delete node (Del)", 0xFFFF7070);
        if (changedSinceOpen()) revertButton = button(g, font, deleteButton[2] + 6, y, "Revert (Ctrl+Z)", 0xFFD0D0D0);
        return y + 14;
    }

    private static int[] button(GuiGraphics g, Font font, int x, int y, String text, int color) {
        int w = font.width(text) + 8;
        g.fill(x, y, x + w, y + 12, 0xC0202020);
        g.fill(x, y, x + w, y + 1, color);
        g.fill(x, y + 11, x + w, y + 12, color);
        g.fill(x, y, x + 1, y + 12, color);
        g.fill(x + w - 1, y, x + w, y + 12, color);
        g.drawString(font, text, x + 4, y + 2, color, false);
        return new int[]{x, y, x + w, y + 12};
    }

    private static boolean inside(int[] b, double mx, double my) {
        return b != null && mx >= b[0] && mx < b[2] && my >= b[1] && my < b[3];
    }

    /** Full key help shown (toggled with ?). */
    private static boolean showHelp;

    /** The key help: one hint line, or all of it after ?. Drawn upwards from the bottom line y. */
    public static void drawKeys(GuiGraphics g, Font font, int x, int y, int width, String extra) {
        int lh = 10, grey = 0x909090;
        String hint = "Click the orbit: node or warp there · ?: controls" + (extra == null || extra.isEmpty() ? "" : " · " + extra);
        String[] lines = !showHelp ? new String[]{hint} : new String[]{
                "Click orbit: menu (node / warp there) · shift-click: node at once · drag diamond: move it · drag handles: delta-v (shift x10, ctrl x0.1)",
                "<- -> node time · 1 Ap · 2 Pe · Backspace zero · right-click node / Del: delete · Ctrl+Z revert",
                "Fly from here: WASD/QE steer · R/F throttle · Z full · X cut · H hold (MANEUVER = burn) · ?: hide",
                extra == null ? "" : extra};
        int n = lines.length;
        while (n > 0 && lines[n - 1].isEmpty()) n--;
        int top = y - (n - 1) * lh, w = 0;
        for (int i = 0; i < n; i++) w = Math.max(w, font.width(lines[i]));
        g.fill(x - 4, top - 3, Math.min(width - 4, x + w + 4), y + lh - 1, 0x90000000);
        for (int i = 0; i < n; i++) g.drawString(font, lines[i], x, top + i * lh, grey, false);
    }

    // ------------------------------------------------------------------ input

    private static double step() {
        return Screen.hasShiftDown() ? 10.0 : Screen.hasControlDown() ? 0.1 : 1.0;
    }

    /** Orbital time at the visible path point nearest the mouse (within maxPx), or NaN. */
    private double pathTimeAt(double mx, double my, double maxPx) {
        if (o == null) return Double.NaN;
        double best = maxPx * maxPx;
        double[] hitP = null;
        for (double[] p : path) {
            if (p[2] == 0) continue;
            double d = (p[0] - mx) * (p[0] - mx) + (p[1] - my) * (p[1] - my);
            if (d < best) {
                best = d;
                hitP = p;
            }
        }
        if (hitP == null) return Double.NaN;
        D3 r = new D3(hitP[3], hitP[4], hitP[5]);
        double f = Math.atan2(r.dot(o.qHat), r.dot(o.pHat));
        double dt = o.timeToTrueAnomaly(f);
        return Double.isFinite(dt) ? now + dt : Double.NaN;
    }

    /** True if the click was the planner's (the map should not pan or turn). */
    public boolean mouseClicked(double mx, double my, int button) {
        if (t == null) return false;
        if (menu != null && menuClick(mx, my, button)) return true; // any other click closes it and goes on
        boolean onNode = node && Double.isFinite(nodeX) && Math.hypot(mx - nodeX, my - nodeY) <= 7;
        if (button == 1) {
            if (onNode) {
                delete();
                return true;
            }
            return false;
        }
        if (button != 0) return false;
        if (inside(deleteButton, mx, my)) {
            delete();
            return true;
        }
        if (inside(revertButton, mx, my)) {
            revert();
            return true;
        }
        if (node && handlesShown) {
            for (int i = 0; i < 6; i++) {
                if (Math.hypot(mx - handles[i][0], my - handles[i][1]) <= 6) {
                    drag = Drag.HANDLE;
                    dragHandle = i;
                    return true;
                }
            }
        }
        if (onNode) {
            drag = Drag.NODE;
            return true;
        }
        // a point on the orbit (Dec 8): the menu (maneuver node or warp there); shift-click puts the
        // node there straight away, as a click did before
        double[] p = nearestPath(mx, my, 8);
        double tt = p == null || o == null ? Double.NaN : timeOf(p);
        if (Double.isFinite(tt)) {
            if (Screen.hasShiftDown()) {
                if (!node) {
                    node = true;
                    pro = nrm = rad = 0;
                }
                nodeTime = tt;
                send();
                drag = Drag.NODE;
                return true;
            }
            menu = new double[]{tt, p[0], p[1], Math.sqrt(p[3] * p[3] + p[4] * p[4] + p[5] * p[5]) - R};
            return true;
        }
        return false;
    }

    public boolean mouseDragged(double mx, double my, double dx, double dy) {
        switch (drag) {
            case NODE -> {
                double tt = pathTimeAt(mx, my, 1e9);
                if (Double.isFinite(tt)) {
                    nodeTime = tt;
                    dirty = true;
                }
                return true;
            }
            case HANDLE -> {
                double[] h = handles[dragHandle];
                double dv = (dx * h[2] + dy * h[3]) * 0.1 * step(); // 0.1 m/s per pixel outwards
                switch (dragHandle) {
                    case 0 -> pro += dv;
                    case 1 -> pro -= dv;
                    case 2 -> nrm += dv;
                    case 3 -> nrm -= dv;
                    case 4 -> rad += dv;
                    case 5 -> rad -= dv;
                }
                dirty = true;
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    public void mouseReleased() {
        if (dirty) send();
        drag = Drag.NONE;
    }

    /** True if the key was the planner's. */
    public boolean keyPressed(int key) {
        if (menu != null && key == GLFW.GLFW_KEY_ESCAPE) { // Esc closes the point menu, not the map
            menu = null;
            return true;
        }
        if (key == GLFW.GLFW_KEY_SLASH) {
            showHelp = !showHelp;
            return true;
        }
        if (t == null || o == null) return false;
        if (key == GLFW.GLFW_KEY_Z && Screen.hasControlDown()) {
            revert();
            return true;
        }
        if (key == GLFW.GLFW_KEY_N) {
            if (node) {
                delete();
            } else {
                node = true;
                double ap = o.closed() ? o.timeToApoapsis() : Double.NaN;
                nodeTime = now + (Double.isFinite(ap) && o.e > 0.01 ? ap : o.closed() ? o.period() / 4 : 60.0);
                pro = nrm = rad = 0;
                send();
            }
            return true;
        }
        if (!node) return false;
        double d = step();
        switch (key) {
            case GLFW.GLFW_KEY_DELETE -> delete();
            case GLFW.GLFW_KEY_RIGHT -> nodeTime += d;
            case GLFW.GLFW_KEY_LEFT -> nodeTime = Math.max(now, nodeTime - d);
            case GLFW.GLFW_KEY_BACKSPACE -> pro = nrm = rad = 0;
            case GLFW.GLFW_KEY_1 -> {
                double ap = o.closed() ? o.timeToApoapsis() : Double.NaN;
                if (!Double.isFinite(ap)) return false;
                nodeTime = now + ap;
            }
            case GLFW.GLFW_KEY_2 -> {
                double pe = o.timeToPeriapsis();
                if (!Double.isFinite(pe)) return false;
                nodeTime = now + pe;
            }
            default -> {
                return false;
            }
        }
        if (key != GLFW.GLFW_KEY_DELETE) send();
        return true;
    }
}
