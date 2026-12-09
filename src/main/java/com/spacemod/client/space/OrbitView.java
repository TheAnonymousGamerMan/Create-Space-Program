package com.spacemod.client.space;

import com.spacemod.SpaceMod;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.orbit.SpaceBubble;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.space.BubbleView;
import com.spacemod.space.HandOff;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;

/**
 * Where the camera really is when in the space dimension: the bubble's slot and anchor
 * (BubbleView, sent every tick) give the camera's canonical position, and from that its place
 * over the planet the bubble orbits: the body-fixed direction under it, its height, and how
 * client axes map onto that planet's body-fixed axes. LocalSky and the globe use this in space
 * exactly as they use the chart under the camera on the planet itself, so both sides of a
 * hand-off draw the same planet, horizon, Sun and stars at the same simulation time.
 */
public final class OrbitView {
    private OrbitView() {}

    /** at: where the server has you (your ship's centre if seated, else you), Minecraft coordinates. */
    private record Frame(int id, SpaceBubble bubble, ResourceKey<Level> dim, long receivedMs, D3 at, double clock, double warp) {}

    private static volatile Frame frame;

    public static void init() {
        BubbleView.clientReceiver = OrbitView::accept;
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.client.event.ClientTickEvent.Post.class, e -> {
            Minecraft mc = Minecraft.getInstance();
            Frame f = frame;
            if (f != null && mc.player != null && ready()) corrected(mc.player.getEyePosition(), f); // measure even with no sky drawn
            report();
        });
    }

    private static void accept(BubbleView v) {
        SolarSystem.Body ref = Celestial.system().byName(v.ref());
        if (ref == null) return;
        SolarSystem.State anchor = new SolarSystem.State(v.t(), new D3(v.rx(), v.ry(), v.rz()), new D3(v.vx(), v.vy(), v.vz()), ref);
        Frame old = frame;
        frame = new Frame(v.bubble(), new SpaceBubble(new D3(v.sx(), v.sy(), v.sz()), anchor),
                ref == Celestial.system().sun ? null : HandOff.dimensionOf(ref), System.currentTimeMillis(), // round the Sun: the nearest body
                new D3(v.px(), v.py(), v.pz()), v.clock(), Math.max(1, v.warp()));
        if (old == null || old.id != v.bubble()) SpaceMod.LOGGER.info("[orbit view] in bubble {} about {}", v.bubble(), ref.name);
    }

    private static boolean inSpace() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level != null && mc.level.dimension().location().equals(SpaceMod.id("space"));
    }

    /** True once the client knows its bubble (recently): the space view can be drawn. */
    public static boolean ready() {
        Frame f = frame;
        return inSpace() && f != null && System.currentTimeMillis() - f.receivedMs < 3000;
    }

    /** In space: the planet the bubble orbits (null for the Sun, or not in space). */
    @Nullable
    public static Planet planet() {
        Frame f = frame;
        if (!inSpace() || f == null) return null;
        ResourceKey<Level> d = f.dim != null ? f.dim : nearestDim(f.bubble.anchorAt(time()).r(), time(), f.bubble.ref());
        return d == null ? null : Planets.round(d);
    }

    /**
     * In space: the body whose sphere of influence the bubble is in, as a planet (the Sun's surface
     * planet between planets); null when not in space. The map follows this one (Dec 5): following
     * the nearest body made it jump from planet to planet on the way.
     */
    /** In space: the bubble's reference body (the one whose sphere of influence you are in), or null. */
    @Nullable
    public static SolarSystem.Body refBody() {
        Frame f = frame;
        return !inSpace() || f == null ? null : f.bubble().ref();
    }

    @Nullable
    public static Planet soiPlanet() {
        Frame f = frame;
        if (!inSpace() || f == null) return null;
        return Planets.round(com.spacemod.orbit.SunLook.mapDimension(f.dim));
    }

    /**
     * Round the Sun (between planets, Nov 30: the first trip to Mars) there is no planet the bubble
     * orbits: the view is drawn about the nearest planet or moon instead, from as far away as it
     * really is (small, at its true size), with the Sun and stars as everywhere. Nearest by
     * distance to the surface, the Sun's included (Nov 30: it has a surface to come down to now).
     */
    @Nullable
    static ResourceKey<Level> nearestDim(D3 helio, double t, @Nullable SolarSystem.Body ref) {
        // round a gas giant (Dec 6): only its own moons (from Saturn's edge Ganymede could be nearer
        // than Titan, and the view was drawn about a moon of Jupiter's); the same point (the bubble's
        // anchor) for every caller, and a choice that sticks until another is clearly nearer: the
        // view and the globe disagreed or flipped between moons (the globe kept reloading)
        java.util.List<SolarSystem.Body> pool = ref != null && ref.parent != null && HandOff.dimensionOf(ref) == null && !ref.children().isEmpty()
                ? ref.children() : Celestial.system().bodies();
        ResourceKey<Level> best = null;
        double bd = Double.POSITIVE_INFINITY, held = Double.POSITIVE_INFINITY;
        for (SolarSystem.Body b : pool) {
            ResourceKey<Level> d = HandOff.dimensionOf(b);
            if (d == null || Planets.round(d) == null) continue;
            double dist = helio.sub(b.position(t)).length() - b.radius;
            if (dist < bd) { bd = dist; best = d; }
            if (d.equals(lastNearest)) held = dist;
        }
        if (lastNearest != null && held < 1.25 * bd) return lastNearest;
        lastNearest = best;
        return best;
    }

    @Nullable private static ResourceKey<Level> lastNearest;
    /** Where the camera was last (heliocentric) and when: for what a gas giant hides. */
    @Nullable private static D3 lastHelio;
    private static double lastHelioT = Double.NaN;

    /**
     * Whether a gas giant (Jupiter, Saturn) stands in front of a body seen from the camera in space
     * (Dec 6: the moon's globe, drawn after the sky, showed through the giant's ball): the body
     * farther than the giant's centre and its disc wholly inside the giant's.
     */
    public static boolean hiddenByGiant(@Nullable SolarSystem.Body body) {
        D3 cam = lastHelio;
        if (body == null || cam == null || !Double.isFinite(lastHelioT)) return false;
        double t = lastHelioT;
        SolarSystem sys = Celestial.system();
        D3 db = body.position(t).sub(cam);
        double lb = db.length();
        if (lb < 1e-6) return false;
        for (SolarSystem.Body g : new SolarSystem.Body[]{sys.jupiter, sys.saturn, sys.uranus, sys.neptune}) {
            if (g == null || g == body) continue;
            D3 dg = g.position(t).sub(cam);
            double lg = dg.length();
            if (!(lg > g.radius) || lb <= lg) continue;
            double sep = Math.acos(Math.max(-1, Math.min(1, db.dot(dg) / (lb * lg))));
            double rg = Math.asin(Math.min(1, g.radius / lg)), rb = Math.asin(Math.min(1, body.radius / lb));
            if (sep + rb < rg) return true;
        }
        return false;
    }

    /**
     * The camera over that planet: u = body-fixed unit direction from its centre, height above the
     * datum sphere, and bx, by, bz = body-fixed directions of client +X, +Y, +Z.
     */
    public record Camera(Planet planet, D3 u, double height, D3 bx, D3 by, D3 bz) {}

    /**
     * Simulation time for the space view: the bubble's own time stamp (sent every tick) plus the
     * little real time since, not the client level's clock. Right after a dimension change the new
     * client level's clock starts at 0 until the server's next time packet, and projecting the
     * anchor to that time put the planet at the wrong distance (Nov 28: too small for a while).
     */
    public static double time() {
        Frame f = frame;
        if (f == null) return 0;
        double since = Math.max(0.0, Math.min(0.25, (System.currentTimeMillis() - f.receivedMs) / 1000.0));
        return f.bubble.anchor().t() + since * f.warp; // time warp: the bubble's clock runs warp times as fast
    }

    /** Your bubble's time warp (1 = none) and how far its clock is ahead of the world (s); 1 and 0 outside space. */
    public static double warp() {
        Frame f = frame;
        return ready() && f != null ? f.warp : 1;
    }

    public static double clock() {
        Frame f = frame;
        return ready() && f != null ? f.clock : 0;
    }

    private static boolean clockWarned;
    private static long lastLog;

    private static long lastDesyncLog;
    private static float maxOffset;
    private static long lastReport;

    /** Once a second while in space: the largest offset seen, to the server (tests, log). */
    private static void report() {
        long now = System.currentTimeMillis();
        if (now - lastReport < 1000) return;
        lastReport = now;
        if (!ready()) { maxOffset = 0; return; }
        net.neoforged.neoforge.network.PacketDistributor.sendToServer(new com.spacemod.space.HandOffNet.ViewReport(maxOffset));
        maxOffset = 0;
    }

    /**
     * The camera moved to where the server has you, if this game's copy is far off. Nov 29: for 45 s
     * after a hand-off the game had the ship ~2,100 blocks from the server's (camera at -4013 -367
     * -743, ship at -2048 0 0), so the Moon was drawn as seen from 2,400 m instead of 400 m: tiny and
     * in the wrong place. Small differences (interpolation between ticks) are left alone.
     */
    private static Vec3 corrected(Vec3 cam, Frame f) {
        Minecraft mc = Minecraft.getInstance();
        if (f.at == null || mc.player == null) return cam;
        Vec3 mine;
        net.minecraft.world.entity.Entity seat = mc.player.getVehicle();
        dev.ryanhcode.sable.sublevel.SubLevel ship = seat == null ? null : dev.ryanhcode.sable.Sable.HELPER.getContaining(seat);
        if (ship != null) {
            org.joml.Vector3dc c = ship.logicalPose().position();
            mine = new Vec3(c.x(), c.y(), c.z());
        } else {
            mine = mc.player.position();
        }
        Vec3 d = new Vec3(f.at.x() - mine.x, f.at.y() - mine.y, f.at.z() - mine.z);
        maxOffset = Math.max(maxOffset, (float) d.length());
        if (d.length() < 30) return cam;
        long now = System.currentTimeMillis();
        if (now - lastDesyncLog > 2000) {
            lastDesyncLog = now;
            SpaceMod.LOGGER.info("[orbit view] this game has {} {} at {}, the server at {}: {} m apart; drawing the sky from the server's",
                    ship != null ? "your ship" : "you", ship != null ? "(seated)" : "", String.format("%.0f %.0f %.0f", mine.x, mine.y, mine.z),
                    String.format("%.0f %.0f %.0f", f.at.x(), f.at.y(), f.at.z()), String.format("%.0f", d.length()));
        }
        return cam.add(d);
    }

    @Nullable
    public static Camera camera(Vec3 cam, double clientT) {
        Frame f = frame;
        if (!inSpace() || f == null) return null;
        double t = time();
        // the client's own clock is the world's; the bubble's runs f.clock ahead (time warp): only a
        // difference beyond that is worth a line (Nov 30: logged every frame while ahead)
        double off = clientT + f.clock - t;
        if (Math.abs(off) > 1.0 && !clockWarned) {
            clockWarned = true;
            SpaceMod.LOGGER.info("[orbit view] client clock {} s off the bubble's time ({} + clock {} vs {}): using the bubble's", String.format("%.1f", off),
                    String.format("%.1f", clientT), String.format("%.1f", f.clock), String.format("%.1f", t));
        }
        cam = corrected(cam, f);
        SolarSystem.State s = f.bubble.fromMC(new D3(cam.x, cam.y, cam.z), D3.ZERO, t);
        ResourceKey<Level> dim = f.dim != null ? f.dim : nearestDim(f.bubble.anchorAt(t).r(), t, f.bubble.ref());
        lastHelio = s.r();
        lastHelioT = t;
        Planet planet = dim == null ? null : Planets.round(dim);
        if (planet == null) return null;
        SolarSystem.Body body = Celestial.bodyOf(dim);
        D3 bf = Celestial.toBody(dim, body.toLocal(s.r().sub(body.position(t))), t);
        double r = bf.length();
        D3 bx = axis(dim, body, new D3(1, 0, 0), t), by = axis(dim, body, new D3(0, 1, 0), t), bz = axis(dim, body, new D3(0, 0, 1), t);
        long now = System.currentTimeMillis();
        if (now - lastLog > 5000) { // diagnostics: the planet looked too far away in space (Nov 28)
            lastLog = now;
            SolarSystem.State a = f.bubble.anchorAt(t);
            SpaceMod.LOGGER.info("[orbit view] camera at {} {} {} (slot {} {} {}): {} m above {} (anchor {} m), planet radius {} / body {}",
                    Math.round(cam.x), Math.round(cam.y), Math.round(cam.z), Math.round(f.bubble.slot.x()), Math.round(f.bubble.slot.y()), Math.round(f.bubble.slot.z()),
                    Math.round(r - planet.radius()), body.name, Math.round(a.relR().length() - body.radius), Math.round(planet.radius()), Math.round(body.radius));
        }
        return new Camera(planet, bf.scale(1.0 / r), r - planet.radius(), bx, by, bz);
    }

    /** A client-axis direction in the planet's body-fixed frame: client -> canonical (mirror Z) -> local -> body-fixed. */
    private static D3 axis(ResourceKey<Level> dim, SolarSystem.Body body, D3 client, double t) {
        return Celestial.toBody(dim, body.toLocal(SpaceBubble.mirror(client)), t);
    }
}
