package com.spacemod.space;

import com.spacemod.SpaceMod;
import com.spacemod.compat.SableAdapter;
import com.spacemod.flight.Flight;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.FlightStep;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.PlanetFrame;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.planet.Planets;
import com.spacemod.planet.RigidMap;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Automatic hand-off between a planet's dimension and the shared space dimension (design:
 * solar-system-design.md, "Hand-off between planet dimensions and space"), with hysteresis on the
 * altitude above the body's datum sphere:
 *  - a spacecraft in a planet dimension that climbs to h >= h_up moves to space, into a new
 *    bubble anchored on its own canonical state (it arrives at rest in the bubble);
 *  - a ship in space whose bubble's reference body is a planet and that is down to h <= h_down
 *    moves to that planet's dimension, at the place, velocity and attitude its orbit gives.
 * Canonical state: r = p_body(t) + Q_body r_local (the same for v); attitude A_can = Q A_local.
 * Minecraft axes: planet A_local = B M O M (Flight.inertialAttitude), space A_can = M O M.
 * Moves are queued and done after the server tick, never inside a physics tick.
 */
public final class HandOff {
    private HandOff() {}

    private record Request(UUID ship, ResourceKey<Level> from, boolean toSpace, String why) {}

    private static final Map<UUID, Request> QUEUE = new LinkedHashMap<>();

    /**
     * A hand-off being prepared (seamless view, Nov 28): announced to the riders a few seconds
     * before the crossing, destination chunks loaded meanwhile; it goes ahead once every rider's
     * client has answered Armed (or after a short wait, with the normal loading screen).
     */
    private static final class Transfer {
        final int id;
        final UUID ship;
        final boolean toSpace;
        final ResourceKey<Level> from, to;
        final long preparedAt;
        final java.util.Set<UUID> riders = new java.util.HashSet<>(), armed = new java.util.HashSet<>();
        long lastSeen;
        long committedMs;
        @Nullable D3 slot;                                     // to space: the bubble slot kept for it
        @Nullable net.minecraft.world.level.ChunkPos chunk;    // destination chunk being loaded
        Transfer(int id, UUID ship, boolean toSpace, ResourceKey<Level> from, ResourceKey<Level> to, long now) {
            this.id = id; this.ship = ship; this.toSpace = toSpace; this.from = from; this.to = to; this.preparedAt = now; this.lastSeen = now;
        }
    }

    private static final Map<UUID, Transfer> TRANSFERS = new java.util.HashMap<>();

    /** The bubble slots kept for ships being prepared to come up into space (SpaceBubbles.freeSlot skips them). */
    public static List<D3> reservedSlots() {
        List<D3> out = new java.util.ArrayList<>();
        for (Transfer tr : TRANSFERS.values()) if (tr.toSpace && tr.slot != null) out.add(tr.slot);
        return out;
    }
    private static final Map<Integer, Transfer> BY_ID = new java.util.HashMap<>();
    private static int nextId = 1;
    /** Seconds ahead of the crossing that preparing starts. */
    private static final double LEAD_S = 3.0;
    /** Longest wait for the riders' clients after the crossing before going ahead anyway (ticks). */
    private static final long ARM_WAIT = 20;
    private static final net.minecraft.server.level.TicketType<net.minecraft.world.level.ChunkPos> PREP =
            net.minecraft.server.level.TicketType.create("spacemod_handoff_prep", java.util.Comparator.comparingLong(net.minecraft.world.level.ChunkPos::toLong), 60);
    /** No second hand-off for a ship within this long of its last (ticks). */
    private static final long COOLDOWN = 100;
    private static final Map<UUID, Long> LAST = new java.util.HashMap<>();

    /**
     * Altitude (m above the datum sphere) at which a ship leaves the planet for space. Overworld
     * raised from 350 m (Y ~413) to 600 m (Y ~663) on Nov 29 (user: the space boundary felt too low).
     */
    public static double hUp(SolarSystem.Body b) {
        // Mars: above its air (110 m) and its volcanoes (about 60 m on a 4096 world, 140 m on 16384), Nov 30
        // Jupiter (Dec 6, no dimension): only where time warp stops on the way down, above its air
        // Saturn's airless Enceladus too (Dec 6); Titan has air to the build limit, like the Overworld: 600
        return b.name.equals("Moon") || com.spacemod.planet.Planets.isJovian(Planets.dimensionNamed(b.name)) || b.name.equals("Enceladus")
                || com.spacemod.planet.Planets.isUranian(Planets.dimensionNamed(b.name)) || b.name.equals("Triton")
                || b.name.equals("Pluto") || b.name.equals("Charon") ? 300 : b.name.equals("Mars") ? 250 : com.spacemod.planet.GasGiant.is(b) ? com.spacemod.planet.GasGiant.HUP : 600;
    }

    /** Altitude at which a ship in space comes down into the planet's dimension (40 m under hUp, so it can't flip back and forth). */
    public static double hDown(SolarSystem.Body b) {
        return hUp(b) - 40;
    }

    /**
     * Speeds on the planet over speeds in space for the same orbit: sqrt(GM in the planet's
     * dimension / the body's GM in space). 1 for every planet, the Sun too since Dec 5 (its mass is
     * now what its surface gravity says; from Nov 30 it was 700 GM of the Overworld in space and
     * capped at twice the Overworld's gravity on its surface, k about 0.107). Kept as a safeguard
     * for a dimension whose gravity differs from its body's. Scaling the velocity by this at the hand-off keeps the orbit's shape (same
     * periapsis, apoapsis and inclination, only slower), so a ship coming down still lands where its
     * orbit meets the ground, and one climbing out leaves on the same path.
     */
    public static double speedScale(SolarSystem.Body body, PlanetFrame pf) {
        if (body == null || pf == null || !(body.mu > 0) || !(pf.mu > 0)) return 1.0;
        double k = Math.sqrt(pf.mu / body.mu);
        return Math.abs(k - 1) < 1e-3 ? 1.0 : k;
    }

    @Nullable
    public static ResourceKey<Level> dimensionOf(SolarSystem.Body b) {
        ResourceKey<Level> d = Planets.dimensionNamed(b.name);
        // only a round one (Dec 5: a world made before the Nether became a planet keeps its flat Nether)
        return d != null && Planets.round(d) != null ? d : null;
    }

    /** Planet dimension, every tick for each spacecraft: its inertial state in the planet frame. */
    public static void checkPlanet(ServerLevel level, PlanetFrame pf, ServerSubLevel ship, Kepler.State s) {
        if (s == null) return;
        SolarSystem.Body body = Celestial.bodyOf(level.dimension());
        double r = s.r().length(), h = r - pf.radius, vr = s.r().dot(s.v()) / r;
        if (h >= hUp(body)) {
            request(ship, level, true, String.format("climbed to %.0f m above %s (hand-off at %.0f m)", h, body.name, hUp(body)));
        } else if (vr > 0 && h + vr * LEAD_S >= hUp(body)) {
            prepare(level, ship, true, SpaceBubbles.SPACE);
        }
    }

    /** Space dimension, every tick for each ship unit: its state about its bubble's reference body. */
    public static boolean checkSpace(ServerLevel space, ServerSubLevel lead, SolarSystem.State s) {
        SolarSystem.Body body = s.ref();
        if (dimensionOf(body) == null) return false;
        double r = s.relR().length(), h = r - body.radius, vr = s.relR().dot(s.relV()) / r;
        if (h > hDown(body)) {
            if (vr < 0 && h + vr * LEAD_S <= hDown(body)) {
                prepare(space, lead, false, dimensionOf(body));
                Transfer tr = TRANSFERS.get(lead.getUniqueId());
                if (tr != null && tr.chunk == null) tr.chunk = predictArrival(space.getServer(), s, body, (h - hDown(body)) / -vr);
            }
            return false;
        }
        request(lead, space, false, String.format("came down to %.0f m above %s (hand-off at %.0f m)", h, body.name, hDown(body)));
        return true;
    }

    /** Riders of a ship: players seated on it or standing on it (any part of its group). */
    private static List<ServerPlayer> riders(ServerLevel level, ServerSubLevel ship) {
        java.util.Set<SubLevel> group = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        group.addAll(ShipTransfer.group(ship));
        List<ServerPlayer> out = new ArrayList<>();
        for (ServerPlayer p : level.players()) {
            SubLevel s = p.getVehicle() != null ? Sable.HELPER.getContaining(p.getVehicle()) : Sable.HELPER.getTrackingSubLevel(p);
            if (s != null && group.contains(s)) out.add(p);
        }
        return out;
    }

    private static void prepare(ServerLevel from, ServerSubLevel ship, boolean toSpace, ResourceKey<Level> to) {
        long now = from.getGameTime();
        Transfer tr = TRANSFERS.get(ship.getUniqueId());
        if (tr != null) {
            tr.lastSeen = now;
            for (ServerPlayer p : riders(from, ship)) {
                if (tr.riders.add(p.getUUID())) PacketDistributor.sendToPlayer(p, new HandOffNet.Prepare(tr.id, to.location()));
            }
            return;
        }
        Long last = LAST.get(ship.getUniqueId());
        if (last != null && now - last < COOLDOWN) return;
        tr = new Transfer(nextId++, ship.getUniqueId(), toSpace, from.dimension(), to, now);
        TRANSFERS.put(ship.getUniqueId(), tr);
        BY_ID.put(tr.id, tr);
        if (toSpace) {
            ServerLevel space = from.getServer().getLevel(SpaceBubbles.SPACE);
            if (space != null) {
                tr.slot = SpaceBubbles.freeSlot(BubbleData.get(space));
                tr.chunk = new net.minecraft.world.level.ChunkPos((int) Math.floor(tr.slot.x()) >> 4, (int) Math.floor(tr.slot.z()) >> 4);
            }
        }
        for (ServerPlayer p : riders(from, ship)) {
            tr.riders.add(p.getUUID());
            PacketDistributor.sendToPlayer(p, new HandOffNet.Prepare(tr.id, to.location()));
        }
        SpaceMod.LOGGER.info("[hand-off] #{} preparing: ship {} {} -> {}, {} rider(s)", tr.id, ship.getUniqueId().toString().substring(0, 8),
                from.dimension().location(), to.location(), tr.riders.size());
    }

    /** Where a ship coming down will arrive (destination chunk to load ahead), about dt seconds from now. */
    @Nullable
    private static net.minecraft.world.level.ChunkPos predictArrival(MinecraftServer server, SolarSystem.State s, SolarSystem.Body body, double dt) {
        ResourceKey<Level> dim = dimensionOf(body);
        ServerLevel to = dim == null ? null : server.getLevel(dim);
        PlanetFrame pf = to == null ? null : Flight.frame(to);
        if (pf == null) return null;
        try {
            Kepler.State k = Kepler.propagate(body.mu, body.toLocal(s.relR()), body.toLocal(s.relV()), Math.max(0, dt));
            PlanetFrame.Local l = pf.fromInertial(k.r(), k.v().scale(speedScale(body, pf)), s.t() + Math.max(0, dt), null);
            return new net.minecraft.world.level.ChunkPos((int) Math.floor(l.x()) >> 4, (int) Math.floor(l.z()) >> 4);
        } catch (RuntimeException e) {
            return null;
        }
    }

    static void armed(ServerPlayer p, int id) {
        Transfer tr = BY_ID.get(id);
        if (tr != null) tr.armed.add(p.getUUID());
    }

    static void shown(ServerPlayer p, HandOffNet.Shown s) {
        Transfer tr = BY_ID.get(s.id());
        SpaceMod.LOGGER.info("[hand-off] #{} {}: new view shown {} ms after the move ({})", s.id(), p.getGameProfile().getName(), s.millis(), s.how());
        HandOffTest.onShown(p, s.millis(), s.how());
        if (tr != null) {
            tr.riders.remove(p.getUUID());
            if (tr.riders.isEmpty() && tr.committedMs > 0) BY_ID.remove(s.id());
        }
    }

    /** Keeps destination chunks loaded and forgets transfers that never happened. */
    private static void tickTransfers(MinecraftServer server) {
        var it = TRANSFERS.values().iterator();
        while (it.hasNext()) {
            Transfer tr = it.next();
            ServerLevel from = server.getLevel(tr.from);
            ServerLevel to = server.getLevel(tr.to);
            if (from == null || to == null || from.getGameTime() - tr.lastSeen > 100) { // the ship turned back or went away
                it.remove();
                if (tr.committedMs == 0) BY_ID.remove(tr.id);
                continue;
            }
            if (tr.chunk != null) to.getChunkSource().addRegionTicket(PREP, tr.chunk, 3, tr.chunk, true);
        }
    }

    private static void request(ServerSubLevel ship, ServerLevel from, boolean toSpace, String why) {
        UUID id = ship.getUniqueId();
        if (QUEUE.containsKey(id)) return;
        Long last = LAST.get(id);
        if (last != null && from.getGameTime() - last < COOLDOWN) return;
        QUEUE.put(id, new Request(id, from.dimension(), toSpace, why));
    }

    private static final net.minecraft.server.level.TicketType<net.minecraft.world.level.ChunkPos> WAKE =
            net.minecraft.server.level.TicketType.create("spacemod_handoff_wake", java.util.Comparator.comparingLong(net.minecraft.world.level.ChunkPos::toLong), 200);
    private static final Map<UUID, Integer> WAKES = new java.util.HashMap<>();

    /**
     * Unloaded ships coasting on rails in a planet dimension (spacecraft registry) whose orbit has
     * taken them above the hand-off height: load the chunk Sable holds them in, so they come back
     * (moved along their orbit to now, Flight.restore) and checkPlanet hands them off. Every 5 s;
     * at most 3 tries per ship.
     */
    private static void wakeHigh(MinecraftServer server) {
        com.spacemod.flight.SpacecraftRegistry reg = com.spacemod.flight.SpacecraftRegistry.get(server);
        for (com.spacemod.flight.SpacecraftRegistry.Entry e : reg.all()) {
            if (!e.rails || !"unloaded".equals(e.status) || e.holdingChunk == null) continue;
            ResourceKey<Level> dim = ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, net.minecraft.resources.ResourceLocation.parse(e.dimension));
            ServerLevel level = server.getLevel(dim);
            PlanetFrame pf = level == null ? null : Flight.frame(level);
            if (pf == null) continue;
            int tries = WAKES.getOrDefault(e.id, 0);
            if (tries >= 3) continue;
            double t = Flight.time(level, 0);
            Kepler.State now;
            try {
                now = Kepler.propagate(pf.mu, e.orbit().r(), e.orbit().v(), t - e.epoch);
            } catch (RuntimeException ex) {
                continue;
            }
            SolarSystem.Body body = Celestial.bodyOf(dim);
            double h = now.r().length() - pf.radius;
            if (h < hUp(body)) continue;
            WAKES.put(e.id, tries + 1);
            level.getChunkSource().addRegionTicket(WAKE, e.holdingChunk, 1, e.holdingChunk, true);
            SpaceMod.LOGGER.info("[hand-off] unloaded ship {} is now {} m above {} on its orbit: loading its chunk {} {} to hand it off (try {})",
                    e.shortId(), Math.round(h), body.name, e.holdingChunk.x, e.holdingChunk.z, tries + 1);
        }
    }

    /** The registry entry follows the ship into space (it isn't coasting in the planet dimension any more). */
    private static void registryToSpace(MinecraftServer server, UUID id) {
        com.spacemod.flight.SpacecraftRegistry reg = com.spacemod.flight.SpacecraftRegistry.get(server);
        com.spacemod.flight.SpacecraftRegistry.Entry e = reg.get(id);
        if (e == null) return;
        e.dimension = SpaceBubbles.SPACE.location().toString();
        e.rails = false;
        e.status = "loaded";
        e.holdingChunk = null;
        reg.setDirty();
        WAKES.remove(id);
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (event.getServer().getTickCount() % 100 == 37) wakeHigh(event.getServer());
        tickTransfers(event.getServer());
        if (QUEUE.isEmpty()) return;
        List<Request> todo = new ArrayList<>(QUEUE.values());
        QUEUE.clear();
        MinecraftServer server = event.getServer();
        for (Request r : todo) {
            ServerLevel from = server.getLevel(r.from());
            ServerSubLevel ship = from == null ? null : find(from, r.ship());
            if (ship == null) continue;
            // the handshake: announced (now, if it wasn't predicted), and every rider's client
            // ready to keep its view, or a short wait used up (then the normal loading screen)
            Transfer tr = TRANSFERS.get(r.ship());
            if (tr == null) {
                ResourceKey<Level> dest = r.toSpace() ? SpaceBubbles.SPACE : targetOf(from, ship);
                if (dest != null) prepare(from, ship, r.toSpace(), dest);
                tr = TRANSFERS.get(r.ship());
            }
            if (tr != null) {
                tr.lastSeen = from.getGameTime();
                long waited = from.getGameTime() - tr.preparedAt;
                boolean allArmed = tr.armed.containsAll(tr.riders);
                if (!allArmed && waited < ARM_WAIT + (long) (LEAD_S * 20)) {
                    QUEUE.put(r.ship(), r); // next tick
                    continue;
                }
                if (!allArmed) SpaceMod.LOGGER.info("[hand-off] #{} going ahead without {} of {} rider(s) ready (they get the loading screen)",
                        tr.id, tr.riders.size() - tr.armed.size(), tr.riders.size());
            }
            CURRENT = tr;
            try {
                if (r.toSpace()) toSpace(server, from, ship, r.why());
                else toPlanet(server, from, ship, r.why());
                LAST.put(r.ship(), from.getGameTime());
                if (tr != null) {
                    tr.committedMs = System.currentTimeMillis();
                    TRANSFERS.remove(r.ship());
                }
            } catch (RuntimeException e) {
                SpaceMod.LOGGER.warn("[hand-off] ship {} {} failed: {}", r.ship().toString().substring(0, 8), r.toSpace() ? "to space" : "to the planet", e.toString(), e);
                LAST.put(r.ship(), from.getGameTime()); // don't retry every tick
                if (tr != null) { TRANSFERS.remove(r.ship()); BY_ID.remove(tr.id); }
            } finally {
                CURRENT = null;
            }
        }
    }

    /** The transfer being carried out right now (its id and turn go to the riders in Commit). */
    @Nullable
    private static Transfer CURRENT;

    /** Destination of a ship coming down from space: the planet its bubble orbits. */
    @Nullable
    private static ResourceKey<Level> targetOf(ServerLevel space, ServerSubLevel ship) {
        Vector3dc p = ship.logicalPose().position();
        BubbleData.Bubble b = SpaceBubbles.bubbleAt(BubbleData.get(space), new D3(p.x(), p.y(), p.z()));
        return b == null ? null : dimensionOf(b.frame.ref());
    }

    /** Commit to the riders, just before the move: the transfer id and the ship's turn (for the camera). */
    private static void commit(ServerLevel from, ServerSubLevel ship, ResourceKey<Level> to, Quaterniond turn) {
        Transfer tr = CURRENT;
        if (tr == null) return;
        for (ServerPlayer p : riders(from, ship)) {
            PacketDistributor.sendToPlayer(p, new HandOffNet.Commit(tr.id, to.location(), (float) turn.x, (float) turn.y, (float) turn.z, (float) turn.w));
        }
        SpaceMod.LOGGER.info("[hand-off] #{} commit: {} of {} rider(s) ready, {} ms after preparing", tr.id, tr.armed.size(), tr.riders.size(),
                (from.getGameTime() - tr.preparedAt) * 50);
    }

    @Nullable
    private static ServerSubLevel find(ServerLevel level, UUID id) {
        SubLevelContainer c = SubLevelContainer.getContainer(level);
        if (c == null) return null;
        for (SubLevel s : c.getAllSubLevels()) {
            if (s instanceof ServerSubLevel ss && !ss.isRemoved() && ss.getUniqueId().equals(id)) return ss;
        }
        return null;
    }

    // ------------------------------------------------------------------ planet -> space

    private static void toSpace(MinecraftServer server, ServerLevel from, ServerSubLevel ship, String why) {
        ServerLevel space = server.getLevel(SpaceBubbles.SPACE);
        PlanetFrame pf = Flight.frame(from);
        Flight.Snapshot snap = Flight.snapshot(from, ship);
        if (space == null || pf == null || snap == null) return;
        SolarSystem.Body body = Celestial.bodyOf(from.dimension());
        double t = Flight.time(from, 0);
        Kepler.State loc = Kepler.propagate(pf.mu, snap.state().r(), snap.state().v(), t - snap.t());
        double k = speedScale(body, pf); // the Sun: back to its real gravity's speeds
        SolarSystem.State st = SolarSystem.State.fromRelative(t, body, body.fromLocal(loc.r()), body.fromLocal(loc.v().scale(1.0 / k)));

        // attitude: O_space = M Q A_local M
        Matrix3d m = mirror();
        Matrix3d oSpace = new Matrix3d(m).mul(q(body)).mul(snap.attitude()).mul(m);
        Quaterniond turn = turn(ship.logicalPose().orientation(), oSpace);

        BubbleData data = BubbleData.get(space);
        D3 slot = CURRENT != null && CURRENT.slot != null ? CURRENT.slot : SpaceBubbles.freeSlot(data);
        BubbleData.Bubble b = data.create(slot, st);
        Vector3d target = new Vector3d(b.frame.slot.x(), b.frame.slot.y(), b.frame.slot.z());
        List<Standing> standing = standing(from, ship);
        List<ServerSubLevel> group = ShipTransfer.group(ship);
        List<UUID> ids = group.stream().map(ServerSubLevel::getUniqueId).toList();
        Flight.forgetTag(ship);
        Flight.carryControls(ship);
        commit(from, ship, SpaceBubbles.SPACE, turn);
        ShipTransfer.warp(ship, space, target, turn, lines -> lines.forEach(l -> SpaceMod.LOGGER.info("[hand-off]   seats: {}", l)), true);
        for (ServerPlayer p : space.players()) BubbleView.send(space, data, p); // the space view at once
        ShipTransfer.zeroVelocity(space, ids); // at rest in a bubble anchored on its own orbit
        registryToSpace(server, ship.getUniqueId());
        moveStanding(standing, space, target, oSpace, new Vector3d());
        double h = loc.r().length() - pf.radius;
        String msg = String.format("ship %s (%d bodies) %s: now in space, bubble %d, %.0f m above %s at %.1f m/s, %d standing player(s) moved",
                ship.getUniqueId().toString().substring(0, 8), group.size(), why, b.id, h, body.name, loc.v().length(), standing.size());
        SpaceMod.LOGGER.info("[hand-off] {}", msg);
        SpaceBubbles.event("hand-off: " + msg);
    }

    // ------------------------------------------------------------------ space -> planet

    private static void toPlanet(MinecraftServer server, ServerLevel space, ServerSubLevel ship, String why) {
        Vector3dc p = ship.logicalPose().position();
        BubbleData.Bubble b = SpaceBubbles.bubbleAt(BubbleData.get(space), new D3(p.x(), p.y(), p.z()));
        if (b == null) return;
        // the bubble's clock: a ship whose clock ran ahead (time warp) comes down over the same ground
        // its own clock has it over; positions, the frame basis and attitude all at that time. In
        // the planet's time its orbit is then turned back by the spin over the difference (its node
        // too, Flight.collapseCarried): it rejoins the world's time keeping its place over the ground.
        double t = b.time(Flight.time(space, 0));
        double ahead = b.clock;
        Vector3d vMC = SubLevelPhysicsSystem.get(space).getPipeline().getLinearVelocity(ship, new Vector3d());
        SolarSystem.State s = b.frame.fromMC(new D3(p.x(), p.y(), p.z()), new D3(vMC.x, vMC.y, vMC.z), t);
        SolarSystem.Body body = s.ref();
        ResourceKey<Level> dim = dimensionOf(body);
        ServerLevel to = dim == null ? null : server.getLevel(dim);
        PlanetFrame pf = to == null ? null : Flight.frame(to);
        if (pf == null) return;
        double k = speedScale(body, pf); // the Sun: its capped surface gravity's speeds
        D3 rL = body.toLocal(s.relR()), vL = body.toLocal(s.relV()).scale(k);
        PlanetFrame.Local l = pf.fromInertial(rL, vL, t, null);

        // attitude: A_local = Q^T M O_space M, then O_planet = M B^T A_local M
        Matrix3d m = mirror();
        Matrix3d oSpace = new Matrix3d().set(ship.logicalPose().orientation());
        Matrix3d aLocal = q(body).transpose(new Matrix3d()).mul(m).mul(oSpace).mul(m);
        D3[] bs = FlightStep.frameBasis(pf, l.face(), RigidMap.IDENTITY, l.x(), l.z(), t);
        Matrix3d basis = new Matrix3d(bs[0].x(), bs[0].y(), bs[0].z(), bs[1].x(), bs[1].y(), bs[1].z(), bs[2].x(), bs[2].y(), bs[2].z());
        Matrix3d oPlanet = new Matrix3d(m).mul(basis.transpose(new Matrix3d())).mul(aLocal).mul(m);
        Quaterniond turn = turn(ship.logicalPose().orientation(), oPlanet);

        Vector3d target = new Vector3d(l.x(), l.y(), l.z());
        Vector3d vel = new Vector3d(l.vx(), l.vy(), l.vz());
        List<Standing> standing = standing(space, ship);
        List<ServerSubLevel> group = ShipTransfer.group(ship);
        List<UUID> ids = group.stream().map(ServerSubLevel::getUniqueId).toList();
        Flight.forgetTag(ship);
        Flight.carryControls(ship);
        if (ahead != 0) {
            Flight.collapseCarried(ship.getUniqueId(), ahead, Celestial.spinRate(dim));
            for (ServerPlayer rider : riders(space, ship))
                rider.displayClientMessage(net.minecraft.network.chat.Component.literal(String.format(
                        "Your ship's clock was %s ahead: arriving at %s it rejoins the world's time, over the same ground", TimeWarp.duration(ahead), body.name)), false);
        }
        if (k != 1.0) {
            for (ServerPlayer rider : riders(space, ship))
                rider.displayClientMessage(net.minecraft.network.chat.Component.literal(String.format(
                        "Near %s's surface gravity is capped at %.0f m/s²: speeds here are %.2f of those in space (%.0f -> %.0f m/s), the orbit keeps its shape",
                        body.name, pf.surfaceGravity, k, s.relV().length(), vL.length())), false);
        }
        List<ServerPlayer> riding = riders(space, ship); // before the move: they may arrive a tick later
        commit(space, ship, dim, turn);
        ShipTransfer.warp(ship, to, target, turn, lines -> lines.forEach(line -> SpaceMod.LOGGER.info("[hand-off]   seats: {}", line)), true);
        setVelocity(to, ids, vel);
        ServerSubLevel arrived = find(to, ship.getUniqueId());
        if (arrived != null) SableAdapter.setHome(arrived, l.face());
        moveStanding(standing, to, target, oPlanet, vel);
        // the ground under the arriving ship: send its chunks at full speed for a few seconds
        for (ServerPlayer rider : riding) ChunkBoost.boost(rider, 100);
        // the bubble it left is empty now if it was alone: SpaceBubbles retires empty bubbles itself
        double h = rL.length() - pf.radius;
        String msg = String.format("ship %s (%d bodies) %s: now in %s at %.0f %.0f %.0f (face %s), %.0f m up, %.1f m/s, %d standing player(s) moved",
                ship.getUniqueId().toString().substring(0, 8), group.size(), why, dim.location(), l.x(), l.y(), l.z(), l.face(), h, vel.length(), standing.size());
        SpaceMod.LOGGER.info("[hand-off] {}", msg);
        SpaceBubbles.event("hand-off: " + msg);
    }

    // ------------------------------------------------------------------ helpers

    private static Matrix3d mirror() {
        return new Matrix3d().scaling(1, 1, -1);
    }

    /** Q_body as a matrix: local inertial axes -> canonical (ecliptic) axes. */
    private static Matrix3d q(SolarSystem.Body b) {
        D3 x = b.fromLocal(new D3(1, 0, 0)), y = b.fromLocal(new D3(0, 1, 0)), z = b.fromLocal(new D3(0, 0, 1));
        return new Matrix3d(x.x(), x.y(), x.z(), y.x(), y.y(), y.z(), z.x(), z.y(), z.z()); // columns
    }

    /** The turn that takes the current orientation to the wanted one (wanted = turn * current). */
    private static Quaterniond turn(org.joml.Quaterniondc current, Matrix3d wanted) {
        Quaterniond w = new Quaterniond().setFromNormalized(wanted).normalize();
        return w.mul(new Quaterniond(current).invert(), new Quaterniond()).normalize();
    }

    private static void setVelocity(ServerLevel level, List<UUID> ids, Vector3d v) {
        SubLevelPhysicsSystem sys = SubLevelPhysicsSystem.get(level);
        SubLevelContainer c = SubLevelContainer.getContainer(level);
        if (sys == null || c == null) return;
        for (SubLevel s : c.getAllSubLevels()) {
            if (s instanceof ServerSubLevel ss && !ss.isRemoved() && ids.contains(ss.getUniqueId())) {
                sys.getPipeline().resetVelocity(ss);
                sys.getPipeline().addLinearAndAngularVelocity(ss, new Vector3d(v), new Vector3d());
                ss.latestLinearVelocity.set(v);
            }
        }
    }

    /** A player standing on the ship (not seated: seats go with ShipTransfer), at a ship-local offset. */
    private record Standing(ServerPlayer player, Vector3d local, float yaw, float pitch) {}

    private static List<Standing> standing(ServerLevel level, ServerSubLevel ship) {
        List<Standing> out = new ArrayList<>();
        java.util.Set<SubLevel> group = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        group.addAll(ShipTransfer.group(ship));
        Vector3dc pos = ship.logicalPose().position();
        Quaterniond inv = new Quaterniond(ship.logicalPose().orientation()).invert();
        for (ServerPlayer p : level.players()) {
            if (p.getVehicle() != null) continue;
            SubLevel tracked = Sable.HELPER.getTrackingSubLevel(p);
            if (tracked == null || !group.contains(tracked)) continue;
            Vector3d local = inv.transform(new Vector3d(p.getX() - pos.x(), p.getY() - pos.y(), p.getZ() - pos.z()));
            out.add(new Standing(p, local, p.getYRot(), p.getXRot()));
        }
        return out;
    }

    private static void moveStanding(List<Standing> list, ServerLevel to, Vector3d target, Matrix3d orientation, Vector3d vel) {
        for (Standing s : list) {
            Vector3d at = orientation.transform(new Vector3d(s.local())).add(target);
            s.player().teleportTo(to, at.x, at.y, at.z, s.yaw(), s.pitch());
            s.player().setDeltaMovement(vel.x / 20.0, vel.y / 20.0, vel.z / 20.0);
            s.player().hurtMarked = true;
        }
    }
}
