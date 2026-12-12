package com.spacemod.flight;

import com.spacemod.orbit.D3;
import com.spacemod.orbit.FlightStep;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.PlanetFrame;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.orbit.SpaceBubble;
import com.spacemod.planet.CubeSphere.Face;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.space.BubbleData;
import com.spacemod.space.SpaceBubbles;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * Flight data for a player floating free (EVA: off any ship, in vacuum above a planet's
 * atmosphere or anywhere in space), sent like a ship's telemetry: the client then shows the
 * heading ball (nose = where they look) and their own orbit on the map. Every tick (a look
 * turns fast: at every 5 ticks the heading ball stepped behind it, Nov 28).
 */
public final class EvaTelemetry {
    private EvaTelemetry() {}

    private static final Map<ServerPlayer, Vec3> LAST = new WeakHashMap<>();

    /**
     * Recent inertial positions per player. Velocity is taken over the last ~0.3 s of these, not
     * from one tick's Minecraft step: players' positions reach the server in movement packets that
     * don't line up with ticks (a tick with no move, then two ticks' worth: the speed read double),
     * and a cube-edge crossing moves them into another face's coordinates. The inertial position is
     * continuous through both (Nov 28: orbit speed shooting up, heading ball flipping on planets).
     */
    private record Sample(double t, D3 r) {}

    private static final Map<ServerPlayer, java.util.ArrayDeque<Sample>> HIST = new WeakHashMap<>();
    private static final double WINDOW = 2.0;

    /**
     * Velocity now from the last 2 s of inertial positions: a straight-line least-squares fit
     * after taking out what gravity alone did, y = r - g(r) (t - now)^2 / 2, so the slope is the
     * velocity at this moment. Nov 29: "EVA orbit can be unstable": the 0.3 s difference this
     * replaced passed packet-timing noise straight through (a low Moon orbit is only ~17 m/s, so
     * 1 m/s of noise moves Ap/Pe a lot) and read the speed of 0.15 s ago. Offline, low Moon orbit
     * (17.5 m/s) with 30% of packets 1-2 ticks late: old mean error 2.2 m/s (worst 7.3); this fit
     * 0.37 (1.6) over 1 s, 0.14 (0.6) over 2 s. A burn by hand shows in about 2 s.
     */
    static D3 velocity(ServerPlayer p, double t, D3 r, double mu) {
        java.util.ArrayDeque<Sample> h = HIST.computeIfAbsent(p, k -> new java.util.ArrayDeque<>());
        if (!h.isEmpty() && (t - h.peekLast().t() > 1.0 || t < h.peekLast().t())) h.clear(); // a gap: a jump, start over
        if (!h.isEmpty() && h.peekLast().t() == t) h.removeLast();
        h.addLast(new Sample(t, r));
        while (h.size() > 2 && t - h.peekFirst().t() > WINDOW) h.removeFirst();
        return fit(h, t, mu);
    }

    /** The fit itself (separate for the offline test): null until 0.25 s and 5 samples are in. */
    static D3 fit(java.util.Collection<Sample> h, double t, double mu) {
        if (h.size() < 5) return null;
        double tMin = Double.POSITIVE_INFINITY;
        for (Sample s : h) tMin = Math.min(tMin, s.t());
        if (t - tMin < 0.25) return null;
        double n = 0, st = 0, stt = 0;
        double sx = 0, sy = 0, sz = 0, stx = 0, sty = 0, stz = 0;
        for (Sample s : h) {
            double u = s.t() - t;
            D3 g = Kepler.gravity(mu, s.r());
            double k = 0.5 * u * u;
            double x = s.r().x() - g.x() * k, y = s.r().y() - g.y() * k, z = s.r().z() - g.z() * k;
            n++;
            st += u;
            stt += u * u;
            sx += x; sy += y; sz += z;
            stx += u * x; sty += u * y; stz += u * z;
        }
        double den = n * stt - st * st;
        if (Math.abs(den) < 1e-12) return null;
        return new D3((n * stx - st * sx) / den, (n * sty - st * sy) / den, (n * stz - st * sz) / den);
    }

    /** MC look and head-up directions of a player. */
    private static D3[] lookAndUp(ServerPlayer p) {
        double y = Math.toRadians(p.getYRot()), x = Math.toRadians(p.getXRot());
        D3 look = new D3(-Math.sin(y) * Math.cos(x), -Math.sin(x), Math.cos(y) * Math.cos(x));
        D3 up = new D3(-Math.sin(y) * Math.sin(x), Math.cos(x), Math.cos(y) * Math.sin(x));
        return new D3[]{look, up};
    }

    /** Inertial position of a Minecraft point (the planet frame's own mapping, as for ships). */
    private static D3 inertial(PlanetFrame pf, double x, double y, double z, double t, Face home) {
        return FlightStep.now(pf, new FlightStep.In(x, y, z, 0, 0, 0, home, null, t, 0)).state().r();
    }

    /** Planet dimension, every tick (from OrbitalGravity's per-entity loop). */
    static void planet(ServerLevel level, PlanetFrame pf, ServerPlayer p, Kepler.State unused, double t, Face home) {
        D3 r = inertial(pf, p.getX(), p.getY(), p.getZ(), t, home);
        D3 v = velocity(p, t, r, pf.mu);
        if (v == null) return;
        Kepler.State s = new Kepler.State(r, v);
        // nose and head-up from the same mapping as the position, so they always agree with it
        D3[] lu = lookAndUp(p);
        D3 head = inertial(pf, p.getX() + 2 * lu[0].x(), p.getY() + 2 * lu[0].y(), p.getZ() + 2 * lu[0].z(), t, home).sub(r).normalize();
        D3 top = inertial(pf, p.getX() + 2 * lu[1].x(), p.getY() + 2 * lu[1].y(), p.getZ() + 2 * lu[1].z(), t, home).sub(r).normalize();
        // creative flight has no gravity: no orbit to show (it was the "unstable" orbit of Nov 29)
        if (!p.getAbilities().flying) send(p, t, s, pf.mu, pf.radius, pf.datumY, pf.omega, Flight.atmosphereTop(level),
                pf.surfaceVelocity(s.r(), s.v(), t).length(), pf.atlas.circumference(), head, top);
        com.spacemod.space.EvaHandOff.checkPlanet(level, pf, p, r, v, head, t);
    }


    /** Space dimension: players off any ship, from their bubble. */
    @SubscribeEvent
    public static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level) || !SpaceBubbles.isSpace(level)) return;
        double t = Flight.time(level, 0);
        BubbleData data = BubbleData.get(level);
        for (ServerPlayer p : level.players()) {
            if (p.getVehicle() != null || Flight.shipOf(p) != null) continue; // seated or on a deck: the ship's data
            BubbleData.Bubble b = SpaceBubbles.bubbleAt(data, new D3(p.getX(), p.getY(), p.getZ()));
            if (b == null) continue;
            double tb = b.time(t); // the bubble's clock
            SolarSystem.State s = b.frame.fromMC(new D3(p.getX(), p.getY(), p.getZ()), D3.ZERO, tb);
            SolarSystem.Body ref = s.ref();
            D3 rl = ref.toLocal(s.relR());
            D3 vl = velocity(p, t, rl, ref.mu); // inertial, so a bubble re-centring doesn't show as motion
            if (vl == null) continue;
            Kepler.State local = new Kepler.State(rl, vl);
            D3[] lu = lookAndUp(p);
            D3 head = ref.toLocal(SpaceBubble.mirror(lu[0])), top = ref.toLocal(SpaceBubble.mirror(lu[1]));
            D3 r = local.r(), vel = local.v();
            D3 surface = vel.sub(new D3(-r.z(), 0, r.x()).scale(ref.spinRate));
            boolean home = ref.name.equals("Overworld");
            Planet ow = Planets.get(Level.OVERWORLD);
            int circumference = home && ow != null && ow.circumference() > 0 ? ow.circumference()
                    : (int) (Math.round(2 * Math.PI * ref.radius / 64.0) * 64);
            double datumY = 63, atmTop = home ? 320 : datumY;
            if (!p.getAbilities().flying) send(p, tb, local, ref.mu, ref.radius, datumY, ref.spinRate, atmTop, surface.length(), circumference, head, top);
            com.spacemod.space.EvaHandOff.checkSpace(p, ref, rl, vl, head, tb);
        }
    }

    private static void send(ServerPlayer p, double t, Kepler.State s, double mu, double radius, double datumY, double omega,
                             double atmTop, double surface, int circumference, D3 head, D3 top) {
        D3 r = s.r(), v = s.v();
        PacketDistributor.sendToPlayer(p, new FlightNet.Telemetry(t, r.x(), r.y(), r.z(), v.x(), v.y(), v.z(),
                mu, radius, datumY, omega, atmTop, surface,
                0.0F, (byte) Craft.Mode.PHYSICS.ordinal(), false, circumference,
                (byte) 0, 0, 0.0, 0.0,
                false, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                0.0F, head.x(), head.y(), head.z(), top.x(), top.y(), top.z(), (byte) 0, -1, 0, -1, ""));
    }
}
