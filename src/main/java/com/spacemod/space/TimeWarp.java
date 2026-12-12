package com.spacemod.space;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.spacemod.SpaceMod;
import com.spacemod.flight.Craft;
import com.spacemod.flight.Flight;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.Onward;
import com.spacemod.orbit.Orbit;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.orbit.TransferPlanner;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import io.netty.buffer.ByteBuf;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import org.joml.Vector3d;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Time warp by ship clocks (user's choice, Nov 30: "ship clocks", KSP multiplayer style).
 *
 * Each bubble in the space dimension has its own clock (BubbleData.Bubble.clock: seconds ahead of
 * the world). Its anchor, and so everything in it, lives at world time + clock: the planets, the
 * Sun and the stars are drawn at that time for its riders, orbits and nodes run on it. Warping
 * makes a bubble's clock run faster than the world's (1x .. 10,000x); other bubbles and the planet
 * dimensions are not touched.
 *
 * Rules:
 *  - only in the space dimension (above the hand-off height), only for a bubble that holds one ship
 *    (its riders on board, seated or on deck) and nothing else, asked by someone aboard, with the
 *    throttle at zero. Firing the engines, stepping off, or anything else coming into the bubble
 *    stops it;
 *  - when it starts, the bubble's anchor moves onto the ship (re-centre), so the ship rests at the
 *    anchor and coasts exactly on the anchor's orbit (no tidal pull, nothing to integrate);
 *  - it stops by itself before: the maneuver node (30 s plus half the burn ahead of it), a sphere
 *    of influence change (just after it), coming down towards the hand-off height (50 m above
 *    it), or the time asked for;
 *  - a bubble whose clock is ahead plans and merges only with bubbles on the same clock (a ship ahead
 *    in time can't meet one behind). Coming down into a planet's dimension it rejoins the world's
 *    time over the same ground (HandOff.toPlanet).
 */
public final class TimeWarp {
    private TimeWarp() {}

    public static final double[] RATES = {1, 5, 10, 50, 100, 1000, 10000};
    /** Seconds before a node (plus half its burn) at which warp stops. */
    public static final double NODE_MARGIN = 30;

    // ------------------------------------------------------------------ requests

    /**
     * A warp request from someone: rate (1 = stop); goal: "" free, "node", "soi", "pe", "time";
     * seconds: for "time", how far ahead. Returns a sentence for the player.
     */
    public static String request(ServerPlayer p, double rate, String goal, double seconds) {
        ServerLevel level = p.serverLevel();
        if (!SpaceBubbles.isSpace(level)) {
            return Flight.shipOf(p) != null && Flight.frame(level) != null
                    ? "Time warp works in space: climb above the hand-off height (" + Math.round(HandOff.hUp(Celestial.bodyOf(level.dimension()))) + " m) first."
                    : "Time warp works aboard a ship in space.";
        }
        BubbleData data = BubbleData.get(level);
        ServerSubLevel ship = Flight.shipOf(p);
        if (ship == null) return "Time warp works aboard a ship (seated or on deck).";
        Vector3d sp = ship.logicalPose().position();
        BubbleData.Bubble b = SpaceBubbles.bubbleAt(data, new D3(sp.x, sp.y, sp.z));
        if (b == null) return "Your ship isn't in a bubble yet.";
        if (rate <= 1.0001) {
            if (b.warping()) stop(level, b, "stopped");
            return "Time warp off.";
        }
        String why = whyNot(level, data, b, ship, units(level, data, b));
        if (why != null) return "No time warp: " + why;
        Craft c = Flight.craft(ship);
        if (c != null && c.throttle > 0.001) return "No time warp: cut the throttle first (X).";
        double tb = b.time(Flight.time(level, 0));
        double until = Double.NaN;
        String what;
        switch (goal) {
            case "node" -> {
                if (c == null || !c.nodeActive) return "No maneuver node to warp to.";
                until = c.nodeTime - NODE_MARGIN - halfBurn(c);
                if (until <= tb + 1) return "The node is too close to warp to.";
                what = "to the maneuver node";
                rate = RATES[RATES.length - 1];
            }
            case "soi" -> { what = "to the next sphere of influence change"; rate = RATES[RATES.length - 1]; }
            case "pe" -> {
                SolarSystem.State a = b.frame.anchorAt(tb);
                Orbit o = Orbit.of(a.ref().mu, a.relR(), a.relV());
                double tp = o.timeToPeriapsis();
                if (!Double.isFinite(tp) || tp < 60) return "No periapsis ahead to warp to.";
                until = tb + tp - 30;
                what = "to 30 s before periapsis";
                rate = RATES[RATES.length - 1];
            }
            case "time" -> {
                if (!(seconds > 1)) return "Warp ahead by more than a second.";
                until = tb + seconds;
                what = "ahead " + duration(seconds);
                rate = RATES[RATES.length - 1];
            }
            default -> what = "";
        }
        boolean was = b.warping();
        if (!was) startOn(level, data, b);
        b.warp = rate;
        b.warpBy = p.getUUID();
        b.warpUntil = until;
        b.warpGoal = goal;
        data.setDirty();
        String msg = String.format("Time warp %s%s (your ship's clock: %s)", rateName(rate), what.isEmpty() ? "" : " " + what, clockText(b.clock));
        SpaceBubbles.event(String.format("bubble %d: %s by %s", b.id, msg, p.getScoreboardName()));
        return msg;
    }

    /** The bubble's units this tick (as SpaceBubbles gathers them). */
    private static List<SpaceBubbles.Unit> units(ServerLevel level, BubbleData data, BubbleData.Bubble b) {
        List<SpaceBubbles.Unit> mine = new ArrayList<>();
        for (SpaceBubbles.Unit u : SpaceBubbles.lastUnits) if (u.bubble == b) mine.add(u);
        return mine;
    }

    /** Why this bubble can't warp now, or null. */
    @Nullable
    static String whyNot(ServerLevel level, BubbleData data, BubbleData.Bubble b, @Nullable ServerSubLevel ship, List<SpaceBubbles.Unit> mine) {
        int ships = 0, loose = 0;
        java.util.Set<UUID> bodies = new java.util.HashSet<>();
        for (SpaceBubbles.Unit u : mine) {
            if (u.ship()) { ships++; for (ServerSubLevel s : u.bodies) bodies.add(s.getUniqueId()); }
            else loose++;
        }
        if (ships != 1) return ships == 0 ? "no ship here" : "other ships are near you (" + (ships - 1) + ")";
        if (loose > 0) return loose == 1 ? "someone or something is floating near the ship" : loose + " players or things are floating near the ship";
        if (ship != null && !bodies.contains(ship.getUniqueId())) return "you aren't aboard";
        for (UUID id : b.ships) if (!bodies.contains(id)) return "an unloaded ship shares your bubble";
        double tb = b.time(Flight.time(level, 0));
        SolarSystem.State a = b.frame.anchorAt(tb);
        if (HandOff.dimensionOf(a.ref()) != null || com.spacemod.planet.GasGiant.is(a.ref())) { // Jupiter too (Dec 6): over its air
            double h = a.relR().length() - a.ref().radius;
            if (h < floorAlt(a.ref()) + 5) return String.format("too low over %s (%.0f m; warp from %.0f m up)", a.ref().name, h, floorAlt(a.ref()) + 5);
        }
        return null;
    }

    /** Starting: the anchor moves onto the ship, so it rests there and coasts exactly with it. */
    private static void startOn(ServerLevel level, BubbleData data, BubbleData.Bubble b) {
        List<SpaceBubbles.Unit> mine = units(level, data, b);
        if (mine.isEmpty()) return;
        SpaceBubbles.Unit u = mine.get(0);
        double tb = b.time(Flight.time(level, 0));
        ServerSubLevel body = u.bodies.get(0);
        Vector3d p = body.logicalPose().position();
        var phys = dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem.get(level);
        Vector3d v = phys != null ? phys.getPipeline().getLinearVelocity(body, new Vector3d()) : new Vector3d();
        SolarSystem.State s = b.frame.fromMC(new D3(p.x, p.y, p.z), new D3(v.x, v.y, v.z), tb);
        D3[] off = b.frame.reanchor(s);
        if (off[0].length() > 0.01 || off[1].length() > 0.001) SpaceBubbles.move(level, u, off[0], off[1]);
        data.setDirty();
    }

    public static void stop(ServerLevel level, BubbleData.Bubble b, String why) {
        if (!b.warping()) return;
        b.warp = 1;
        b.warpUntil = Double.NaN;
        b.warpGoal = "";
        String msg = String.format("Time warp off: %s (your ship's clock: %s)", why, clockText(b.clock));
        SpaceBubbles.event("bubble " + b.id + ": " + msg);
        for (ServerPlayer p : riders(level, b)) p.displayClientMessage(Component.literal(msg), false);
        BubbleData.get(level).setDirty();
    }

    /** Players aboard the bubble's ships. */
    static List<ServerPlayer> riders(ServerLevel level, BubbleData.Bubble b) {
        List<ServerPlayer> out = new ArrayList<>();
        for (ServerPlayer p : level.players()) {
            ServerSubLevel s = Flight.shipOf(p);
            if (s != null && b.ships.contains(s.getUniqueId())) out.add(p);
        }
        return out;
    }

    // ------------------------------------------------------------------ every tick (SpaceBubbles.tick)

    /** Advances every warping bubble's clock, stopping where it must. */
    static void step(ServerLevel level, BubbleData data, List<SpaceBubbles.Unit> units, double t) {
        for (BubbleData.Bubble b : data.bubbles.values()) {
            if (!b.warping()) continue;
            List<SpaceBubbles.Unit> mine = new ArrayList<>();
            for (SpaceBubbles.Unit u : units) if (u.bubble == b) mine.add(u);
            String why = whyNot(level, data, b, null, mine);
            if (why != null) { stop(level, b, why); continue; }
            ServerSubLevel ship = mine.get(0).bodies.get(0);
            Craft c = Flight.craft(ship);
            if (c != null && c.throttle > 0.001) { stop(level, b, "throttle up"); continue; }
            double tb = b.time(t);
            double h = (b.warp - 1) * 0.05;
            String reason = null;
            // the time asked for
            if (Double.isFinite(b.warpUntil) && tb + h >= b.warpUntil) {
                h = Math.max(0, b.warpUntil - tb);
                reason = "arrived " + goalText(b.warpGoal);
            }
            // the maneuver node
            if (c != null && c.nodeActive) {
                double stopAt = c.nodeTime - NODE_MARGIN - halfBurn(c);
                if (stopAt > tb && tb + h >= stopAt) { h = stopAt - tb; reason = "maneuver node in " + duration(NODE_MARGIN + halfBurn(c)); }
            }
            SolarSystem.State a = b.frame.anchorAt(tb);
            // coming down towards the hand-off height
            if (HandOff.dimensionOf(a.ref()) != null || com.spacemod.planet.GasGiant.is(a.ref())) {
                double floor = a.ref().radius + floorAlt(a.ref());
                double dt = timeDownTo(a, floor);
                if (Double.isFinite(dt) && dt < h) { h = Math.max(0, dt); reason = String.format("coming down to %.0f m over %s", floor - a.ref().radius, a.ref().name); }
            }
            // a sphere of influence change: stop just after it
            SolarSystem sys = Celestial.system();
            SolarSystem.State after = a.coast(h);
            if (sys.soiAt(after.r(), after.t()) != a.ref()) {
                double lo = 0, hi = h;
                for (int k = 0; k < 50 && hi - lo > 0.01; k++) {
                    double m = 0.5 * (lo + hi);
                    SolarSystem.State x = a.coast(m);
                    if (sys.soiAt(x.r(), x.t()) == a.ref()) lo = m; else hi = m;
                }
                h = Math.min(h, hi + 0.5);
                SolarSystem.Body next = sys.soiAt(a.coast(h).r(), tb + h);
                reason = (next.parent == a.ref() ? "entering " : "leaving " + a.ref().name + " for ") + next.name + (next.parent == a.ref() ? "'s sphere of influence" : "");
            }
            b.clock += h;
            if (reason != null) stop(level, b, reason);
        }
    }

    /**
     * Height (m) warp stops at on the way down: 20 m above where a ship comes down into the planet's
     * dimension (hDown). Was 50 m above the way up (hUp): an orbit just above the hand-off band (a
     * polar orbit at 600-700 m, Nov 30) stopped warp on every pass though it never came down.
     */
    static double floorAlt(SolarSystem.Body b) {
        return HandOff.hDown(b) + 20;
    }

    /** Seconds until the coast from a comes down through radius r (about its reference body), or NaN. */
    static double timeDownTo(SolarSystem.State a, double r) {
        Orbit o = Orbit.of(a.ref().mu, a.relR(), a.relV());
        if (o.rp >= r) return Double.NaN;
        // already below it and still coming down: now (climbing back out, the next way down counts)
        if (a.relR().length() <= r && a.relR().dot(a.relV()) < 0) return 0;
        // descending branch: r = p / (1 + e cos f) with f in (-pi, 0)
        double c = (o.p / r - 1) / o.e;
        if (c < -1 || c > 1) return Double.NaN;
        double f = -Math.acos(c);
        double dt = o.timeToTrueAnomaly(f);
        return Double.isFinite(dt) ? dt : Double.NaN;
    }

    static double halfBurn(Craft c) {
        double dv = Math.sqrt(c.nodePro * c.nodePro + c.nodeNrm * c.nodeNrm + c.nodeRad * c.nodeRad);
        return c.maxAccel > 1e-6 ? 0.5 * dv / c.maxAccel : 0;
    }

    // ------------------------------------------------------------------ text

    public static String rateName(double rate) {
        return rate >= 1000 ? String.format("%.0fk×", rate / 1000) : String.format("%.0f×", rate);
    }

    public static String clockText(double ahead) {
        return ahead < 0.5 ? "in step with the world" : duration(ahead) + " ahead of the world";
    }

    public static String duration(double s) {
        if (!Double.isFinite(s)) return "?";
        long n = Math.round(Math.abs(s));
        if (n < 60) return n + " s";
        if (n < 3600) return String.format("%d min %02d s", n / 60, n % 60);
        if (n < 86400) return String.format("%dh %02dm", n / 3600, (n % 3600) / 60);
        return String.format("%dd %dh", n / 86400, (n % 86400) / 3600);
    }

    private static String goalText(String goal) {
        return switch (goal) {
            case "node" -> "at the maneuver node";
            case "pe" -> "near periapsis";
            case "time" -> "at the time asked for";
            default -> "";
        };
    }

    // ------------------------------------------------------------------ planning (TransferPlanner)

    /** onward: the body asked for when this plan goes to a first stop before it (Dec 6), else null. */
    private record PlanJob(ServerPlayer player, UUID ship, CompletableFuture<TransferPlanner.Plan> job, String target,
                           @Nullable String onward, double onwardAim, double aim) {}
    private static final List<PlanJob> PLANS = new ArrayList<>();

    /**
     * A plan that goes on past its first stop (Dec 6, "all in one": Mars -> Io goes to Jupiter, is
     * caught there by a capture node set at periapsis, then plans on to Io by itself). Per player.
     * stage 0: on the way to the first stop; 1: choosing the capture; 2: capture node set.
     */
    static final class OnwardLeg {
        final UUID ship;
        final String via, target;
        final double aim;
        int stage;
        @Nullable CompletableFuture<Onward.Choice> choice;
        OnwardLeg(UUID ship, String via, String target, double aim) { this.ship = ship; this.via = via; this.target = target; this.aim = aim; }
    }
    static final java.util.Map<UUID, OnwardLeg> ONWARD = new java.util.concurrent.ConcurrentHashMap<>();

    /** The body the player's craft goes round now (the space bubble's body, or the dimension's). */
    @Nullable
    static SolarSystem.Body homeOf(ServerPlayer p, Craft c, SolarSystem sys) {
        return SpaceBubbles.isSpace(p.serverLevel()) ? sys.byName(c.spaceRef) : Celestial.bodyOf(p.serverLevel().dimension());
    }

    /**
     * Where a plan from home to the asked body goes first (Dec 6): the asked body itself, or, for a
     * moon of a planet next to home (Mars -> Io), that planet (Jupiter): the planner goes from a
     * planet to its neighbour or its own moons.
     */
    public static SolarSystem.Body firstStop(SolarSystem.Body home, SolarSystem.Body asked) {
        SolarSystem.Body p = asked.parent;
        // (from round the Sun too: Sun -> Io goes to Jupiter first)
        if (p != null && p != home && p != home.parent && p.parent != null && (p.parent == home.parent || p.parent == home)) return p;
        return asked;
    }

    /** Plans a transfer to a body for the player's craft (in the background), then sets the node. */
    public static String plan(ServerPlayer p, String targetName, double aimAlt) {
        ServerSubLevel ship = Flight.shipOf(p);
        if (ship == null) return "Plan from aboard your ship.";
        Craft c = Flight.craft(ship);
        if (c == null || c.latest == null) return "Your ship has no orbit yet (it needs a Flight Computer, and a moment).";
        SolarSystem sys = Celestial.system();
        SolarSystem.Body asked = sys.byName(targetName);
        if (asked == null || asked == sys.sun) return "Unknown destination: " + targetName + " (moon, mars, nether, jupiter, io, europa, ganymede, callisto, saturn, titan, enceladus, uranus, miranda, ariel, umbriel, titania, oberon, neptune, triton, pluto, charon, overworld).";
        SolarSystem.Body home = homeOf(p, c, sys);
        if (home == null) return "Where are you? (no reference body)";
        for (PlanJob j : PLANS) if (j.player() == p) return "Already planning...";
        ONWARD.remove(p.getUUID()); // a new plan replaces one that was going on past its first stop
        // a moon of another planet (Mars -> Io, Dec 6): first to that planet, then plan again from round it
        final SolarSystem.Body target = firstStop(home, asked);
        String via = target == asked ? "" : String.format(" First stop: %s (%s goes round it); there a capture node is set at periapsis, and after it the plan goes on to %s by itself.",
                target.name, asked.name, asked.name);
        // from the Sun's own dimension too (Dec 5): its gravity is the same as in space now, so the
        // ship's state there is already an orbit round the Sun (it was refused while speeds were scaled)
        if (home == sys.sun && target.parent != sys.sun)
            return "From round the Sun, plan to a planet (mars, nether, jupiter, overworld); the " + target.name + " comes after the " + target.parent.name + ".";
        double t = c.latestTime;
        D3 r = c.latest.r(), v = c.latest.v();
        // the periapsis asked for is for the body asked for; a first stop gets its usual one
        double aim = Double.isFinite(aimAlt) && target == asked ? aimAlt : defaultAim(target);
        CompletableFuture<TransferPlanner.Plan> job = CompletableFuture.supplyAsync(() -> TransferPlanner.plan(sys, home, target, t, r, v, aim),
                cmd -> { Thread th = new Thread(cmd, "spacemod transfer planner"); th.setDaemon(true); th.start(); });
        PLANS.add(new PlanJob(p, ship.getUniqueId(), job, target.name, target == asked ? null : asked.name,
                Double.isFinite(aimAlt) ? aimAlt : defaultAim(asked), aim));
        return String.format("Planning %s -> %s (periapsis %.0f m above %s)...%s", home.name, target.name, aim, target.name, via);
    }

    static double defaultAim(SolarSystem.Body b) {
        return HandOff.dimensionOf(b) != null || com.spacemod.planet.GasGiant.is(b) ? HandOff.hUp(b) + 100 : 300;
    }

    /** Last plans (for /csp test transfer): player -> plan. */
    static final java.util.Map<UUID, TransferPlanner.Plan> LAST_PLAN = new java.util.concurrent.ConcurrentHashMap<>();

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (!ONWARD.isEmpty() && event.getServer().getTickCount() % 10 == 0) onwardTick(event.getServer());
        if (!CRUISE.isEmpty() && event.getServer().getTickCount() % 20 == 5) cruiseTick(event.getServer());
        if (PLANS.isEmpty()) return;
        for (PlanJob j : new ArrayList<>(PLANS)) {
            if (!j.job().isDone()) continue;
            PLANS.remove(j);
            TransferPlanner.Plan plan;
            try { plan = j.job().get(); } catch (Exception e) {
                SpaceMod.LOGGER.error("[plan] failed", e);
                j.player().displayClientMessage(Component.literal("Planning failed: " + e), false);
                continue;
            }
            LAST_PLAN.put(j.player().getUUID(), plan);
            ServerSubLevel ship = Flight.shipOf(j.player());
            Craft c = ship == null ? null : Flight.craft(ship);
            boolean set = false;
            // only a plan that gets there replaces your node (Nov 30: a failed re-plan overwrote a good one)
            if (c != null && ship.getUniqueId().equals(j.ship()) && Double.isFinite(plan.nodeTime()) && plan.ok()) {
                double mu = Flight.muFor(j.player().serverLevel(), ship);
                if (Double.isFinite(mu)) {
                    Flight.setNode(mu, c, true, plan.nodeTime(), plan.pro(), plan.nrm(), plan.rad());
                    set = true;
                }
            }
            double wait = plan.nodeTime() - (c != null ? c.latestTime : 0);
            String msg = (plan.ok() ? "Plan to " + j.target() + ": " : "Plan to " + j.target() + " failed, your node is unchanged: ") + plan.note()
                    + (set ? String.format(" Node set in %s%s.", duration(wait),
                    SpaceBubbles.isSpace(j.player().serverLevel()) ? " — warp to it with the > key or /csp warp to node" : "") : "");
            // a trip to another planet (Dec 10): course corrections on the way, by themselves
            SolarSystem.Body tb = Celestial.system().byName(j.target());
            // A successful re-plan replaces the old destination, including while already in solar orbit.
            if (set) CRUISE.remove(j.player().getUUID());
            SolarSystem.Body hb = c == null ? null : homeOf(j.player(), c, Celestial.system());
            if (set && tb != null && tb.parent == Celestial.system().sun && hb != null
                    && (hb == Celestial.system().sun || hb.parent == Celestial.system().sun)) {
                CRUISE.put(j.player().getUUID(), new Cruise(j.ship(), j.target(), j.aim(), plan.dv()));
                msg += hb == Celestial.system().sun ? " Course check after the burn."
                        : " Once you're out round the Sun, a course correction is planned for you.";
            }
            if (set && j.onward() != null) {
                ONWARD.put(j.player().getUUID(), new OnwardLeg(j.ship(), j.target(), j.onward(), j.onwardAim()));
                msg += " Then on to " + j.onward() + " from round " + j.target() + ".";
            }
            j.player().displayClientMessage(Component.literal(msg), false);
            SpaceMod.LOGGER.info("[plan] {}: {} ({} evaluations)", j.player().getScoreboardName(), msg, plan.evaluations());
        }
    }

    /**
     * Plans that go on past their first stop: once round it with no node waiting, a capture node at
     * periapsis (Onward.choose, in the background); once that is done and the orbit closed, the plan on.
     */
    static void onwardTick(net.minecraft.server.MinecraftServer server) {
        SolarSystem sys = Celestial.system();
        for (var e : new ArrayList<>(ONWARD.entrySet())) {
            OnwardLeg leg = e.getValue();
            ServerPlayer p = server.getPlayerList().getPlayer(e.getKey());
            ServerSubLevel ship = p == null ? null : Flight.shipOf(p);
            if (ship == null || !ship.getUniqueId().equals(leg.ship)) continue; // off the ship for now: keep it
            Craft c = Flight.craft(ship);
            if (c == null || c.latest == null) continue;
            SolarSystem.Body home = homeOf(p, c, sys), via = sys.byName(leg.via), target = sys.byName(leg.target);
            if (via == null || target == null) { ONWARD.remove(e.getKey()); continue; }
            if (home != via) {
                if (leg.stage > 0) { // left the first stop again (escaped, or the map moved on)
                    ONWARD.remove(e.getKey());
                    p.displayClientMessage(Component.literal("Left " + via.name + " before the plan on to " + target.name + "; plan again from where you are."), false);
                }
                continue;
            }
            double mu = Flight.muFor(p.serverLevel(), ship);
            if (!Double.isFinite(mu)) continue;
            double t = c.latestTime;
            D3 r = c.latest.r(), v = c.latest.v();
            Orbit o = Orbit.of(mu, r, v);
            boolean caught = o.closed() && o.ra <= 0.8 * via.soi;
            switch (leg.stage) {
                case 0 -> {
                    if (c.nodeActive) continue; // a node of the player's own (a correction) first
                    if (caught) { onwardPlan(p, e.getKey(), leg, via, target); continue; }
                    leg.stage = 1;
                    leg.choice = CompletableFuture.supplyAsync(() -> Onward.choose(sys, via, target, t, r, v, leg.aim),
                            cmd -> { Thread th = new Thread(cmd, "spacemod capture planner"); th.setDaemon(true); th.start(); });
                }
                case 1 -> {
                    if (leg.choice == null || !leg.choice.isDone()) continue;
                    Onward.Choice ch;
                    try { ch = leg.choice.get(); } catch (Exception ex) { ch = null; SpaceMod.LOGGER.error("[plan] capture failed", ex); }
                    double tp = ch == null ? Double.NaN : ch.burn().dt() == 0 ? 1.0 : o.timeToPeriapsis();
                    if (ch == null || !Double.isFinite(ch.burn().dt()) || !Double.isFinite(tp)) {
                        ONWARD.remove(e.getKey());
                        if (caught) onwardPlan(p, e.getKey(), leg, via, target);
                        else p.displayClientMessage(Component.literal("Past periapsis round " + via.name + " without a capture: plan to " + target.name + " again once you're in orbit."), false);
                        continue;
                    }
                    // the choice was worked out from a state a moment ago: the burn's time is the same periapsis
                    double nodeT = c.latestTime + Math.max(1.0, tp);
                    Flight.setNode(mu, c, true, nodeT, ch.burn().pro(), 0, 0);
                    leg.stage = 2;
                    String msg = String.format("Round %s: capture node set at periapsis in %s, %.1f m/s retrograde, into %s. After it the plan goes on to %s.",
                            via.name, duration(nodeT - c.latestTime), -ch.burn().pro(),
                            ch.toNext() ? "an orbit reaching out to " + target.name + "'s" : "a circular orbit", target.name);
                    p.displayClientMessage(Component.literal(msg), false);
                    SpaceMod.LOGGER.info("[plan] {}: {}", p.getScoreboardName(), msg);
                }
                default -> {
                    if (c.nodeActive) continue;
                    if (caught) onwardPlan(p, e.getKey(), leg, via, target);
                    else {
                        ONWARD.remove(e.getKey());
                        p.displayClientMessage(Component.literal("The capture node is gone and you're not in orbit round " + via.name + "; plan to " + target.name + " again once you are."), false);
                    }
                }
            }
        }
    }

    /**
     * Course corrections on a trip to another planet (Dec 10, after a Pluto -> Overworld trip came in
     * with its periapsis 527 m under the ground instead of 700 m up: 103 h of coasting grow small
     * differences between the plan and the flight). Per player, set when a plan to a planet is set.
     * stage 0: still at home; 1: out round the Sun, first correction being planned; 2: waiting for
     * the halfway point; 3: the second being planned; done after that (or on arriving, or a new plan).
     */
    static final class Cruise {
        final UUID ship;
        final String target;
        final double aim;
        int stage;
        double halfway = Double.NaN;
        @Nullable CompletableFuture<TransferPlanner.Plan> job;
        final double burn; // the departure burn (m/s): a correction is a small part of it
        Cruise(UUID ship, String target, double aim, double burn) { this.ship = ship; this.target = target; this.aim = aim; this.burn = burn; }
    }
    static final java.util.Map<UUID, Cruise> CRUISE = new java.util.concurrent.ConcurrentHashMap<>();
    /** A correction smaller than this isn't worth a node (m/s). */
    public static final double CORRECTION_MIN = 0.05;

    static void cruiseTick(net.minecraft.server.MinecraftServer server) {
        SolarSystem sys = Celestial.system();
        for (var e : new ArrayList<>(CRUISE.entrySet())) {
            Cruise cr = e.getValue();
            ServerPlayer p = server.getPlayerList().getPlayer(e.getKey());
            ServerSubLevel ship = p == null ? null : Flight.shipOf(p);
            if (ship == null || !ship.getUniqueId().equals(cr.ship)) continue; // off the ship for now: keep it
            Craft c = Flight.craft(ship);
            if (c == null || c.latest == null) continue;
            SolarSystem.Body home = homeOf(p, c, sys), target = sys.byName(cr.target);
            if (target == null || home == target) { CRUISE.remove(e.getKey()); continue; } // arrived
            if (home != sys.sun) {
                if (cr.stage > 0) CRUISE.remove(e.getKey()); // somewhere else after all
                continue; // still at home: the departure burn first
            }
            double t = c.latestTime;
            switch (cr.stage) {
                case 0, 2 -> {
                    if (c.nodeActive) continue; // a node of the player's own first
                    if (cr.stage == 2 && !(t >= cr.halfway)) continue;
                    D3 r = c.latest.r(), v = c.latest.v();
                    cr.job = CompletableFuture.supplyAsync(() -> TransferPlanner.plan(sys, sys.sun, target, t, r, v, cr.aim),
                            cmd -> { Thread th = new Thread(cmd, "spacemod course correction"); th.setDaemon(true); th.start(); });
                    cr.stage++;
                    p.displayClientMessage(Component.literal("Planning a course correction to " + target.name + "..."), true);
                }
                case 1, 3 -> {
                    if (cr.job == null || !cr.job.isDone()) continue;
                    if (c.nodeActive) { cr.stage--; continue; } // re-evaluate after the intervening maneuver
                    TransferPlanner.Plan q;
                    try { q = cr.job.get(); } catch (Exception ex) { q = null; SpaceMod.LOGGER.error("[plan] correction failed", ex); }
                    boolean second = cr.stage == 3;
                    String msg;
                    if (q == null || !q.ok()) {
                        msg = "Course correction to " + target.name + ": none found" + (q == null ? "" : " (" + q.note() + ")") + "; plan to " + target.name + " again to try.";
                        CRUISE.remove(e.getKey());
                    } else if (q.dv() >= CORRECTION_MIN && q.nodeTime() < c.latestTime + 5) {
                        // time warp ran past the burn while it was being worked out: again, from here
                        cr.stage--;
                        continue;
                    } else {
                        double mu = Flight.muFor(p.serverLevel(), ship);
                        if (q.dv() > Math.max(5.0, 0.5 * cr.burn)) {
                            // far more than a correction: the path has gone somewhere else (Dec 10,
                            // offline a 1% off departure stayed round home and wanted 244 m/s)
                            msg = String.format("Course correction to %s would take %.1f m/s, more than a correction should: plan to %s again from here.", target.name, q.dv(), target.name);
                            CRUISE.remove(e.getKey());
                            p.displayClientMessage(Component.literal(msg), false);
                            SpaceMod.LOGGER.info("[plan] {}: {}", p.getScoreboardName(), msg);
                            continue;
                        }
                        if (q.dv() < CORRECTION_MIN || !Double.isFinite(mu)) {
                            msg = String.format("On course for %s (a correction would be only %.2f m/s): periapsis %.0f m above it.", target.name, q.dv(), q.peAlt());
                        } else {
                            Flight.setNode(mu, c, true, q.nodeTime(), q.pro(), q.nrm(), q.rad());
                            msg = String.format("Course correction to %s set in %s: %.2f m/s, for a periapsis %.0f m above it. Time warp stops before it.",
                                    target.name, duration(q.nodeTime() - c.latestTime), q.dv(), q.peAlt());
                        }
                        if (second) CRUISE.remove(e.getKey());
                        else {
                            cr.halfway = c.latestTime + 0.5 * Math.max(0, q.arrive() - c.latestTime);
                            cr.stage = 2;
                            msg += String.format(" Another check halfway, in %s.", duration(cr.halfway - c.latestTime));
                        }
                    }
                    p.displayClientMessage(Component.literal(msg), false);
                    SpaceMod.LOGGER.info("[plan] {}: {}", p.getScoreboardName(), msg);
                }
                default -> CRUISE.remove(e.getKey());
            }
        }
    }

    private static void onwardPlan(ServerPlayer p, UUID id, OnwardLeg leg, SolarSystem.Body via, SolarSystem.Body target) {
        ONWARD.remove(id);
        String msg = plan(p, target.name, leg.aim);
        p.displayClientMessage(Component.literal("In orbit round " + via.name + ": " + msg), false);
    }

    // ------------------------------------------------------------------ commands and packets

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("csp")
                .then(Commands.literal("warp")
                        .then(Commands.literal("stop").executes(c -> say(c, request(c.getSource().getPlayerOrException(), 1, "", 0))))
                        .then(Commands.literal("status").executes(TimeWarp::status))
                        .then(Commands.literal("to")
                                .then(Commands.literal("node").executes(c -> say(c, request(c.getSource().getPlayerOrException(), 10000, "node", 0))))
                                .then(Commands.literal("soi").executes(c -> say(c, request(c.getSource().getPlayerOrException(), 10000, "soi", 0))))
                                .then(Commands.literal("periapsis").executes(c -> say(c, request(c.getSource().getPlayerOrException(), 10000, "pe", 0))))
                                .then(Commands.argument("minutes", DoubleArgumentType.doubleArg(0.05, 1e6))
                                        .executes(c -> say(c, request(c.getSource().getPlayerOrException(), 10000, "time", 60 * DoubleArgumentType.getDouble(c, "minutes"))))))
                        .then(Commands.argument("rate", DoubleArgumentType.doubleArg(1, 10000))
                                .executes(c -> say(c, request(c.getSource().getPlayerOrException(), snap(DoubleArgumentType.getDouble(c, "rate")), "", 0)))))
                .then(Commands.literal("plan")
                        .then(Commands.argument("body", StringArgumentType.word())
                                .suggests((c, b) -> { b.suggest("mars"); b.suggest("jupiter"); b.suggest("io"); b.suggest("europa"); b.suggest("ganymede"); b.suggest("callisto"); b.suggest("saturn"); b.suggest("titan"); b.suggest("enceladus"); for (String u : new String[]{"uranus", "miranda", "ariel", "umbriel", "titania", "oberon", "neptune", "triton", "pluto", "charon"}) b.suggest(u); b.suggest("nether"); b.suggest("moon"); b.suggest("overworld"); return b.buildFuture(); })
                                .executes(c -> say(c, plan(c.getSource().getPlayerOrException(), StringArgumentType.getString(c, "body"), Double.NaN)))
                                .then(Commands.argument("periapsis", DoubleArgumentType.doubleArg(0, 1e6))
                                        .executes(c -> say(c, plan(c.getSource().getPlayerOrException(), StringArgumentType.getString(c, "body"),
                                                DoubleArgumentType.getDouble(c, "periapsis"))))))));
    }

    /** The nearest offered rate. */
    public static double snap(double rate) {
        double best = 1;
        for (double r : RATES) if (Math.abs(Math.log(r / rate)) < Math.abs(Math.log(best / rate))) best = r;
        return best;
    }

    private static int say(CommandContext<CommandSourceStack> c, String msg) {
        c.getSource().sendSuccess(() -> Component.literal(msg), false);
        return 1;
    }

    private static int status(CommandContext<CommandSourceStack> c) {
        ServerLevel space = c.getSource().getServer().getLevel(SpaceBubbles.SPACE);
        if (space == null) return say(c, "No space dimension.");
        BubbleData data = BubbleData.get(space);
        StringBuilder sb = new StringBuilder("Bubble clocks:");
        boolean any = false;
        for (BubbleData.Bubble b : data.bubbles.values()) {
            if (b.clock < 0.5 && !b.warping()) continue;
            any = true;
            sb.append(String.format("\n  bubble %d about %s: %s%s", b.id, b.frame.ref().name, clockText(b.clock), b.warping() ? ", warping " + rateName(b.warp) : ""));
        }
        if (!any) sb.append(" every bubble is in step with the world");
        return say(c, sb.toString());
    }

    /**
     * A warp request's goal and seconds: "time:<seconds>" (the map's "Warp here", Dec 8) is the
     * "time" goal that many seconds ahead (0 if the number is bad: then refused as too short); any
     * other goal as it is, with 0 seconds.
     */
    public static Object[] goalSeconds(String goal) {
        if (goal != null && goal.startsWith("time:")) {
            double secs;
            try { secs = Double.parseDouble(goal.substring(5)); } catch (NumberFormatException e) { secs = 0; }
            if (!Double.isFinite(secs)) secs = 0;
            return new Object[]{"time", secs};
        }
        return new Object[]{goal == null ? "" : goal, 0.0};
    }

    /** Client -> server: warp at a rate (1 = stop), or to a goal. */
    public record Request(double rate, String goal) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(SpaceMod.id("warp_request"));
        public static final StreamCodec<ByteBuf, Request> CODEC = StreamCodec.composite(
                ByteBufCodecs.DOUBLE, Request::rate, ByteBufCodecs.STRING_UTF8, Request::goal, Request::new);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /** Client -> server: plan a transfer to a body (the map's Plan button). */
    public record PlanRequest(String body) implements CustomPacketPayload {
        public static final Type<PlanRequest> TYPE = new Type<>(SpaceMod.id("plan_request"));
        public static final StreamCodec<ByteBuf, PlanRequest> CODEC = ByteBufCodecs.STRING_UTF8.map(PlanRequest::new, PlanRequest::body);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        var r = event.registrar("1").optional();
        r.playToServer(Request.TYPE, Request.CODEC, (p, ctx) -> {
            if (ctx.player() instanceof ServerPlayer sp) ctx.enqueueWork(() -> {
                // "time:<seconds>": the map's "Warp here" on a point of your orbit (Dec 8)
                Object[] gs = goalSeconds(p.goal());
                String goal = (String) gs[0];
                double secs = (Double) gs[1];
                String answer = request(sp, goal.isEmpty() ? snap(p.rate()) : p.rate(), goal, secs);
                // refusals in the log too (Nov 30: "warp to node" did nothing and the reason was only on screen)
                if (answer.startsWith("No ") || answer.startsWith("Time warp works") || answer.startsWith("The node") || answer.startsWith("Your ship"))
                    SpaceMod.LOGGER.info("[warp] {} asked for {} {}: {}", sp.getScoreboardName(), rateName(p.rate()), p.goal(), answer);
                sp.displayClientMessage(Component.literal(answer), false);
            });
        });
        r.playToServer(PlanRequest.TYPE, PlanRequest.CODEC, (p, ctx) -> {
            if (ctx.player() instanceof ServerPlayer sp) ctx.enqueueWork(() -> sp.displayClientMessage(Component.literal(plan(sp, p.body(), Double.NaN)), false));
        });
    }
}
