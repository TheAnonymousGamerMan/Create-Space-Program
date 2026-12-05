package com.spacemod.space;

import com.spacemod.SpaceMod;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.PlanetFrame;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.orbit.SpaceBubble;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Hand-off for a player on EVA (floating free, no ship): up into space when they climb past the
 * planet's hand-off altitude, back down when they fall below it in space (Nov 29: "cannot hand off
 * on EVA": only ships with a Flight Computer were handed off). Same altitudes as ships (HandOff.hUp,
 * hDown). The player's inertial state comes from EvaTelemetry's fit; in space they get a bubble of
 * their own anchored on that state, at rest at its centre; on the planet, the matching place and
 * velocity. Where they look is turned with them. The client shows the plain loading screen for
 * these (the seamless handshake is for ships). Players in creative flight are handed off too (they
 * arrive in space at rest, or on the planet with their flight speed).
 */
public final class EvaHandOff {
    private EvaHandOff() {}

    private record Move(ServerPlayer p, boolean up, D3 r, D3 v, D3 look, double t, SolarSystem.Body body) {}

    private static final List<Move> QUEUE = new ArrayList<>();
    private static final Map<UUID, Long> LAST = new HashMap<>();
    private static final int COOLDOWN = 100;

    private static boolean eligible(ServerPlayer p) {
        if (p.isSpectator() || p.getVehicle() != null) return false; // creative flight too: a quick way up
        Long last = LAST.get(p.getUUID());
        return last == null || p.getServer().getTickCount() - last > COOLDOWN;
    }

    /** Planet dimension, from EvaTelemetry: r, v inertial (the planet's local axes); look = nose, same axes. */
    public static void checkPlanet(ServerLevel level, PlanetFrame pf, ServerPlayer p, D3 r, D3 v, D3 look, double t) {
        SolarSystem.Body body = Celestial.bodyOf(level.dimension());
        if (r.length() - pf.radius < HandOff.hUp(body) || !eligible(p)) return;
        queue(new Move(p, true, r, v, look, t, body));
    }

    /** Space, from EvaTelemetry: the state about the bubble's body (its local axes). */
    public static void checkSpace(ServerPlayer p, SolarSystem.Body ref, D3 r, D3 v, D3 look, double t) {
        if (HandOff.dimensionOf(ref) == null || r.length() - ref.radius > HandOff.hDown(ref) || !eligible(p)) return;
        queue(new Move(p, false, r, v, look, t, ref));
    }

    private static void queue(Move m) {
        for (Move q : QUEUE) if (q.p() == m.p()) return;
        QUEUE.add(m);
        LAST.put(m.p().getUUID(), (long) m.p().getServer().getTickCount());
    }

    /** After the tick (not while the levels' player lists are being walked). */
    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (QUEUE.isEmpty()) return;
        List<Move> todo = new ArrayList<>(QUEUE);
        QUEUE.clear();
        for (Move m : todo) {
            try {
                if (m.p().isRemoved() && event.getServer().getPlayerList().getPlayer(m.p().getUUID()) != m.p()) continue;
                if (m.up()) toSpace(event.getServer(), m);
                else toPlanet(event.getServer(), m);
            } catch (RuntimeException e) {
                SpaceMod.LOGGER.error("[hand-off] EVA move of {} failed", m.p().getScoreboardName(), e);
            }
        }
    }

    private static void toSpace(MinecraftServer server, Move m) {
        ServerLevel space = server.getLevel(SpaceBubbles.SPACE);
        if (space == null) return;
        SolarSystem.Body body = m.body();
        // the Sun's capped surface gravity: back to its real gravity's speeds (HandOff.speedScale)
        double k = HandOff.speedScale(body, com.spacemod.flight.Flight.frame(m.p().level()));
        SolarSystem.State st = SolarSystem.State.fromRelative(m.t(), body, body.fromLocal(m.r()), body.fromLocal(m.v().scale(1.0 / k)));
        BubbleData data = BubbleData.get(space);
        D3 slot = SpaceBubbles.freeSlot(data);
        BubbleData.Bubble b = data.create(slot, st);
        b.entities.add(m.p().getUUID());
        data.setDirty();
        D3 lookMC = SpaceBubble.mirror(body.fromLocal(m.look())); // space Minecraft axes = mirrored canonical
        float[] yp = yawPitch(lookMC, m.p());
        ServerPlayer p = m.p();
        String from = p.level().dimension().location().toString();
        p.teleportTo(space, slot.x(), slot.y(), slot.z(), Set.of(), yp[0], yp[1]);
        p.setDeltaMovement(Vec3.ZERO); // at rest in a bubble anchored on its own orbit
        p.hurtMarked = true;
        BubbleView.send(space, data, p);
        SpaceMod.LOGGER.info("[hand-off] {} on EVA climbed to {} m above {}: now in space, bubble {} ({} m/s), from {}",
                p.getScoreboardName(), Math.round(m.r().length() - body.radius), body.name, b.id, String.format("%.1f", m.v().length()), from);
    }

    private static void toPlanet(MinecraftServer server, Move m) {
        ResourceKey<Level> dim = HandOff.dimensionOf(m.body());
        ServerLevel to = dim == null ? null : server.getLevel(dim);
        PlanetFrame pf = to == null ? null : com.spacemod.flight.Flight.frame(to);
        if (pf == null) return;
        D3 v = m.v().scale(HandOff.speedScale(m.body(), pf));
        PlanetFrame.Local l = pf.fromInertial(m.r(), v, m.t(), null);
        PlanetFrame.Local ahead = pf.fromInertial(m.r().add(m.look().scale(2)), v, m.t(), l.face());
        D3 lookMC = new D3(ahead.x() - l.x(), ahead.y() - l.y(), ahead.z() - l.z());
        ServerPlayer p = m.p();
        float[] yp = yawPitch(lookMC, p);
        p.teleportTo(to, l.x(), l.y(), l.z(), Set.of(), yp[0], yp[1]);
        p.setDeltaMovement(l.vx() / 20.0, l.vy() / 20.0, l.vz() / 20.0); // m/s -> blocks/tick
        p.hurtMarked = true;
        ChunkBoost.boost(p, 100);
        SpaceMod.LOGGER.info("[hand-off] {} on EVA came down to {} m above {}: now in {} at {} {} {} (face {}), {} m/s",
                p.getScoreboardName(), Math.round(m.r().length() - m.body().radius), m.body().name, dim.location(),
                Math.round(l.x()), Math.round(l.y()), Math.round(l.z()), l.face(), String.format("%.1f", Math.sqrt(l.vx() * l.vx() + l.vy() * l.vy() + l.vz() * l.vz())));
    }

    /** Minecraft yaw / pitch (degrees) looking along a direction; the current ones if it is degenerate. */
    private static float[] yawPitch(D3 look, ServerPlayer p) {
        double len = look.length();
        if (!(len > 1e-9)) return new float[]{p.getYRot(), p.getXRot()};
        D3 d = look.scale(1 / len);
        float pitch = (float) Math.toDegrees(-Math.asin(Math.max(-1, Math.min(1, d.y()))));
        float yaw = (float) Math.toDegrees(Math.atan2(-d.x(), d.z()));
        return new float[]{yaw, pitch};
    }
}
