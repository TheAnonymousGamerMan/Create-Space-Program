package com.spacemod.space;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.spacemod.SpaceMod;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.orbit.SpaceBubble;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.util.List;

/**
 * Test commands for the space dimension and its bubbles (feasibility tests F2-F4).
 *
 *   /spacemod space enter <body> <altitude> [inclination] [phase]   your ship into a circular orbit
 *   /spacemod space near <bubble> <dx> <dy> <dz> <dvx> <dvy> <dvz>   your ship next to a bubble's anchor
 *   /spacemod space approach <bubble> <distance> <speed> [ahead|behind|above|below]
 *                                                     your ship that far from a bubble's anchor along its
 *                                                     orbit (or above/below it), closing in at speed
 *   /spacemod space exit [x y z]                                     your ship back to the Overworld, at rest
 *   /spacemod space status                                           bubbles, members, recent events
 *
 * "Your ship" = the one you sit in, stand on, or stand within 32 blocks of. Offsets and velocities
 * for "near" are canonical (ecliptic axes, m and m/s) relative to the bubble's anchor.
 */
public final class SpaceCommand {
    private SpaceCommand() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        var phase = Commands.argument("phase", DoubleArgumentType.doubleArg(-360, 360))
                .executes(c -> enter(c, DoubleArgumentType.getDouble(c, "inclination"), DoubleArgumentType.getDouble(c, "phase")));
        var inclination = Commands.argument("inclination", DoubleArgumentType.doubleArg(-180, 180))
                .executes(c -> enter(c, DoubleArgumentType.getDouble(c, "inclination"), 0)).then(phase);
        var altitude = Commands.argument("altitude", DoubleArgumentType.doubleArg(10)).executes(c -> enter(c, 0, 0)).then(inclination);
        var body = Commands.argument("body", StringArgumentType.word())
                .suggests((c, b) -> { for (SolarSystem.Body x : Celestial.system().bodies()) b.suggest(x.name.toLowerCase()); return b.buildFuture(); })
                .then(altitude);
        var near = Commands.argument("bubble", IntegerArgumentType.integer(1))
                .then(vec("dx", vec("dy", vec("dz", vec("dvx", vec("dvy", vec("dvz", null)))))));
        var exitAt = Commands.argument("x", DoubleArgumentType.doubleArg()).then(Commands.argument("y", DoubleArgumentType.doubleArg()).then(Commands.argument("z", DoubleArgumentType.doubleArg())
                .executes(c -> exit(c, new D3(DoubleArgumentType.getDouble(c, "x"), DoubleArgumentType.getDouble(c, "y"), DoubleArgumentType.getDouble(c, "z"))))));
        var dir = Commands.argument("direction", StringArgumentType.word())
                .suggests((c, b) -> { for (String d : new String[]{"ahead", "behind", "above", "below"}) b.suggest(d); return b.buildFuture(); })
                .executes(c -> approach(c, StringArgumentType.getString(c, "direction")));
        var approach = Commands.argument("bubble", IntegerArgumentType.integer(1))
                .then(Commands.argument("distance", DoubleArgumentType.doubleArg(1))
                        .then(Commands.argument("speed", DoubleArgumentType.doubleArg(-1000, 1000))
                                .executes(c -> approach(c, "ahead")).then(dir)));
        var space = Commands.literal("space").requires(s -> s.hasPermission(2))
                .then(Commands.literal("approach").then(approach))
                .then(Commands.literal("enter").then(body))
                .then(Commands.literal("near").then(near))
                .then(Commands.literal("exit").executes(c -> exit(c, null)).then(exitAt))
                .then(Commands.literal("status").executes(SpaceCommand::status));
        event.getDispatcher().register(Commands.literal("spacemod").then(space));
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("test").requires(s -> s.hasPermission(2))
                .then(Commands.literal("docking").executes(c -> dockingTest(c, 100, 2, "ahead", false))
                        .then(Commands.argument("distance", DoubleArgumentType.doubleArg(5, 5000)).executes(c -> dockingTest(c, DoubleArgumentType.getDouble(c, "distance"), 2, "ahead", false))
                                .then(Commands.argument("speed", DoubleArgumentType.doubleArg(0.1, 100)).executes(c -> dockingTest(c, DoubleArgumentType.getDouble(c, "distance"), DoubleArgumentType.getDouble(c, "speed"), "ahead", false))
                                        .then(Commands.argument("direction", StringArgumentType.word())
                                                .suggests((c, b) -> { for (String d : new String[]{"ahead", "behind", "above", "below"}) b.suggest(d); return b.buildFuture(); })
                                                .executes(c -> dockingTest(c, DoubleArgumentType.getDouble(c, "distance"), DoubleArgumentType.getDouble(c, "speed"), StringArgumentType.getString(c, "direction"), false))
                                                .then(Commands.literal("moved").executes(c -> dockingTest(c, DoubleArgumentType.getDouble(c, "distance"), DoubleArgumentType.getDouble(c, "speed"), StringArgumentType.getString(c, "direction"), true)))))))));
    }

    private static RequiredArgumentBuilder<CommandSourceStack, Double> vec(String name, RequiredArgumentBuilder<CommandSourceStack, Double> next) {
        RequiredArgumentBuilder<CommandSourceStack, Double> a = Commands.argument(name, DoubleArgumentType.doubleArg());
        if (next != null) return a.then(next);
        return a.executes(SpaceCommand::near);
    }

    private static ServerLevel space(CommandSourceStack src) {
        ServerLevel s = src.getServer().getLevel(SpaceBubbles.SPACE);
        if (s == null) src.sendFailure(Component.literal("The space dimension (spacemod:space) is missing: is the mod's datapack loaded?"));
        return s;
    }

    private static int enter(CommandContext<CommandSourceStack> c, double incDeg, double phaseDeg) {
        CommandSourceStack src = c.getSource();
        ServerLevel space = space(src);
        if (space == null) return 0;
        SolarSystem sys = Celestial.system();
        SolarSystem.Body body = sys.byName(StringArgumentType.getString(c, "body"));
        if (body == null) { src.sendFailure(Component.literal("Unknown body. Bodies: sun, overworld, moon, mars")); return 0; }
        double alt = DoubleArgumentType.getDouble(c, "altitude");
        double t = com.spacemod.flight.Flight.time(space, 0);
        double r = body.radius + alt, v = Math.sqrt(body.mu / r), u = Math.toRadians(phaseDeg);
        SolarSystem.Rot plane = SolarSystem.Rot.orbitPlane(Math.toRadians(incDeg), 0);
        D3 pos = body.fromLocal(plane.apply(new D3(r * Math.cos(u), 0, r * Math.sin(u))));
        D3 vel = body.fromLocal(plane.apply(new D3(-v * Math.sin(u), 0, v * Math.cos(u))));
        SolarSystem.State st = SolarSystem.State.fromRelative(t, body, pos, vel);
        if (body.soi < Double.POSITIVE_INFINITY && r > body.soi) { src.sendFailure(Component.literal(String.format("Altitude is outside %s's sphere of influence (%.0f m)", body.name, body.soi - body.radius))); return 0; }
        int n = place(src, space, st, String.format("circular orbit %.0f m above %s, inclination %.1f deg, phase %.0f deg (%.1f m/s, period %.0f s)",
                alt, body.name, incDeg, phaseDeg, v, 2 * Math.PI * r / v));
        return n;
    }

    private static int near(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        ServerLevel space = space(src);
        if (space == null) return 0;
        BubbleData data = BubbleData.get(space);
        BubbleData.Bubble b = data.bubbles.get(IntegerArgumentType.getInteger(c, "bubble"));
        if (b == null) { src.sendFailure(Component.literal("No such bubble (see /spacemod space status)")); return 0; }
        double t = com.spacemod.flight.Flight.time(space, 0);
        SolarSystem.State a = b.frame.anchorAt(t);
        D3 dr = new D3(DoubleArgumentType.getDouble(c, "dx"), DoubleArgumentType.getDouble(c, "dy"), DoubleArgumentType.getDouble(c, "dz"));
        D3 dv = new D3(DoubleArgumentType.getDouble(c, "dvx"), DoubleArgumentType.getDouble(c, "dvy"), DoubleArgumentType.getDouble(c, "dvz"));
        SolarSystem.State st = new SolarSystem.State(t, a.r().add(dr), a.v().add(dv), a.ref());
        return place(src, space, st, String.format("%.0f m from bubble %d's anchor, moving %.1f m/s relative to it", dr.length(), b.id, dv.length()));
    }

    private static int approach(CommandContext<CommandSourceStack> c, String direction) {
        CommandSourceStack src = c.getSource();
        ServerLevel space = space(src);
        if (space == null) return 0;
        BubbleData.Bubble b = BubbleData.get(space).bubbles.get(IntegerArgumentType.getInteger(c, "bubble"));
        if (b == null) { src.sendFailure(Component.literal("No such bubble (see /spacemod space status)")); return 0; }
        double dist = DoubleArgumentType.getDouble(c, "distance"), speed = DoubleArgumentType.getDouble(c, "speed");
        Approach ap = approachState(space, b, dist, speed, direction);
        return place(src, space, ap.state(), ap.what());
    }

    record Approach(SolarSystem.State state, String what, double seconds) {}

    // ------------------------------------------------------------------ docking test

    /** Altitude of the docking test's orbit (equatorial, circular, around the Overworld). */
    static final double DOCK_ALTITUDE = 500;

    private record Dock(java.util.UUID a, java.util.UUID b, java.util.UUID player, long start, long until,
                        double[] minGap, long[] contactAt, double[] contactSpeed, Vector3d lastB, int[] nudges) {}

    private static Dock dock;

    /**
     * All in one: your ship into a circular 500 m orbit (or 100 m above the up hand-off, if that is higher: 700 m at the Overworld) in a new bubble, a fresh test rocket built in
     * space and sent at it on the aimed approach, then the gap and relative speed between the two
     * logged every second until contact plus 20 s (or the meeting time plus 30 s without contact).
     */
    private static int dockingTest(CommandContext<CommandSourceStack> c, double dist, double speed, String direction, boolean moved) {
        CommandSourceStack src = c.getSource();
        ServerLevel space = space(src);
        if (space == null) return 0;
        ServerSubLevel shipA = TransferTest.findShip(src);
        if (shipA == null) { src.sendFailure(Component.literal("Sit in (or stand on) the ship that should be the target first.")); return 0; }
        SolarSystem.Body body = Celestial.system().overworld;
        double t = com.spacemod.flight.Flight.time(space, 0);
        // above the down hand-off (Dec 11: the Overworld's moved to 560 m, so a 500 m test orbit handed
        // both ships straight back to the planet and the test never saw them in space)
        double alt = Math.max(DOCK_ALTITUDE, HandOff.hUp(body) + 100);
        double r = body.radius + alt, v = Math.sqrt(body.mu / r);
        SolarSystem.State circ = SolarSystem.State.fromRelative(t, body, body.fromLocal(new D3(r, 0, 0)), body.fromLocal(new D3(0, 0, v)));
        BubbleData.Bubble ba = placeShip(src, space, shipA, circ, String.format("docking test target: circular orbit %.0f m above %s", alt, body.name));
        if (ba == null) return 0;
        Approach ap = approachState(space, ba, dist, speed, direction);
        ServerSubLevel shipB;
        if (moved) {
            // the old way: built at the next free slot, then moved (teleported) onto the approach
            BubbleData data = BubbleData.get(space);
            D3 slot = SpaceBubbles.freeSlot(data);
            net.minecraft.core.BlockPos base = new net.minecraft.core.BlockPos((int) Math.floor(slot.x()), 0, (int) Math.floor(slot.z()));
            space.getChunk(base.getX() >> 4, base.getZ() >> 4);
            shipB = com.spacemod.command.FlightCommand.buildTestShip(space, base, net.minecraft.core.Direction.NORTH);
            if (shipB == null) { src.sendFailure(Component.literal("Sable couldn't assemble the chaser rocket.")); return 0; }
            if (placeShip(src, space, shipB, ap.state(), "docking test chaser (moved): " + ap.what()) == null) return 0;
        } else {
            // built right where it starts, in the target's bubble, then given its velocity: no
            // teleport at all (the moved chaser froze for 27 s, Nov 27)
            D3[] mc = ba.frame.toMC(ap.state());
            net.minecraft.core.BlockPos base = net.minecraft.core.BlockPos.containing(mc[0].x(), mc[0].y() - 1, mc[0].z());
            space.getChunk(base.getX() >> 4, base.getZ() >> 4);
            net.minecraft.world.level.ChunkPos cp = new net.minecraft.world.level.ChunkPos(base);
            space.getChunkSource().addRegionTicket(SpaceBubbles.TICKET, cp, 2, cp, true);
            shipB = com.spacemod.command.FlightCommand.buildTestShip(space, base, net.minecraft.core.Direction.NORTH);
            if (shipB == null) { src.sendFailure(Component.literal("Sable couldn't assemble the chaser rocket.")); return 0; }
            SpaceBubbles.kick(shipB, new Vector3d(mc[1].x(), mc[1].y(), mc[1].z()));
            ba.ships.add(shipB.getUniqueId());
            BubbleData.get(space).setDirty();
            Vector3d at = shipB.logicalPose().position();
            SpaceBubbles.event(String.format("command: chaser %s built in bubble %d at %.1f %.1f %.1f (wanted %.1f %.1f %.1f), velocity %.2f m/s, %s",
                    shipB.getUniqueId().toString().substring(0, 8), ba.id, at.x, at.y, at.z, mc[0].x(), mc[0].y(), mc[0].z(), mc[1].length(), ap.what()));
        }
        long now = space.getGameTime();
        long ticks = Math.round(ap.seconds() * 20);
        java.util.UUID player = src.getPlayer() == null ? null : src.getPlayer().getUUID();
        dock = new Dock(shipA.getUniqueId(), shipB.getUniqueId(), player, now, now + ticks + 600,
                new double[]{Double.MAX_VALUE}, new long[]{-1}, new double[]{0}, new Vector3d(Double.NaN, 0, 0), new int[]{0});
        src.sendSystemMessage(Component.literal(String.format(
                "Docking test: your ship is the target (bubble %d, %.0f m orbit). A test rocket starts %.0f m %s, meeting you in about %.0f s. Gap and relative speed go to the log every second.",
                ba.id, alt, dist, direction, ap.seconds())));
        SpaceMod.LOGGER.info("[docking test] start: target {} in bubble {}, chaser {} {}", shipA.getUniqueId().toString().substring(0, 8), ba.id,
                shipB.getUniqueId().toString().substring(0, 8), ap.what());
        // every body in the space physics scene with its engine id (two bodies sharing an id would
        // explain velocity going to one body while another moves)
        SubLevelContainer all = SubLevelContainer.getContainer(space);
        if (all != null) for (SubLevel s2 : all.getAllSubLevels()) {
            if (!(s2 instanceof ServerSubLevel ss2)) continue;
            Vector3d p2 = ss2.logicalPose().position();
            SpaceMod.LOGGER.info("[docking test]   body {} engine id {} removed {} at {} {} {}", ss2.getUniqueId().toString().substring(0, 8),
                    ss2.getRuntimeId(), ss2.isRemoved(), Math.round(p2.x), Math.round(p2.y), Math.round(p2.z));
        }
        return 1;
    }

    @SubscribeEvent
    public static void onDockTick(net.neoforged.neoforge.event.tick.ServerTickEvent.Post event) {
        Dock d = dock;
        if (d == null) return;
        ServerLevel space = event.getServer().getLevel(SpaceBubbles.SPACE);
        if (space == null) { dock = null; return; }
        long now = space.getGameTime();
        if ((now - d.start()) % 20 != 0 && d.contactAt()[0] < 0) {
            // between the 1 s reports, still watch for the moment of contact
            if ((now - d.start()) % 2 != 0) return;
        }
        ServerSubLevel a = null, b = null;
        SubLevelContainer cont = SubLevelContainer.getContainer(space);
        if (cont != null) for (SubLevel s : cont.getAllSubLevels()) {
            if (!(s instanceof ServerSubLevel ss) || ss.isRemoved()) continue;
            if (ss.getUniqueId().equals(d.a())) a = ss;
            else if (ss.getUniqueId().equals(d.b())) b = ss;
        }
        if (a == null || b == null) {
            if ((now - d.start()) % 20 == 0) SpaceMod.LOGGER.info("[docking test] {}s: {} not loaded in space", (now - d.start()) / 20, a == null ? "target" : "chaser");
            if (now > d.until()) finishDock(event.getServer(), d, "ended (a ship was not loaded)");
            return;
        }
        double[] ba = SpaceBubbles.worldBox(a), bb = SpaceBubbles.worldBox(b);
        double gx = Math.max(0, Math.max(ba[0] - bb[3], bb[0] - ba[3]));
        double gy = Math.max(0, Math.max(ba[1] - bb[4], bb[1] - ba[4]));
        double gz = Math.max(0, Math.max(ba[2] - bb[5], bb[2] - ba[5]));
        double gap = Math.sqrt(gx * gx + gy * gy + gz * gz);
        Vector3d ca = a.logicalPose().position(), cb = b.logicalPose().position();
        double centres = new Vector3d(ca).distance(cb);
        SubLevelPhysicsSystem phys = SubLevelPhysicsSystem.get(space);
        Vector3d va = phys.getPipeline().getLinearVelocity(a, new Vector3d()), vb = phys.getPipeline().getLinearVelocity(b, new Vector3d());
        double rel = new Vector3d(vb).sub(va).length();
        // closing speed: relative velocity along the line between the centres (positive = closing)
        Vector3d dir = new Vector3d(ca).sub(cb);
        double closing = dir.lengthSquared() > 1e-9 ? new Vector3d(vb).sub(va).dot(dir.normalize()) : 0;
        d.minGap()[0] = Math.min(d.minGap()[0], gap);
        if (gap < 0.3 && d.contactAt()[0] < 0) {
            d.contactAt()[0] = now;
            d.contactSpeed()[0] = rel;
            SpaceMod.LOGGER.info("[docking test] CONTACT at {}s: relative speed {} m/s", String.format("%.1f", (now - d.start()) / 20.0), String.format("%.2f", rel));
            tell(event.getServer(), d, String.format("Docking test: contact after %.1f s at %.2f m/s relative.", (now - d.start()) / 20.0, rel));
        }
        if ((now - d.start()) % 20 == 0) {
            SpaceMod.LOGGER.info("[docking test] {}s: gap {} m (centres {} m), relative speed {} m/s, closing {} m/s, target {} m/s, chaser {} m/s in the frame",
                    (now - d.start()) / 20, String.format("%.2f", gap), String.format("%.1f", centres), String.format("%.2f", rel),
                    String.format("%.2f", closing), String.format("%.2f", va.length()), String.format("%.2f", vb.length()));
            SpaceMod.LOGGER.info("[docking test]   velocity vectors: target {} {} {}, chaser {} {} {}",
                    String.format("%.2f", va.x), String.format("%.2f", va.y), String.format("%.2f", va.z),
                    String.format("%.2f", vb.x), String.format("%.2f", vb.y), String.format("%.2f", vb.z));
            // Nov 27: twice the chaser's pose stood still for 27 s while its velocity changed. Say
            // what the world thinks of its chunk, and if it hasn't moved for a second although it
            // should have, re-place it (Flight.place's way) to see whether that wakes it.
            double moved = Double.isNaN(d.lastB().x) ? -1 : new Vector3d(cb).distance(d.lastB());
            d.lastB().set(cb);
            long chunk = net.minecraft.world.level.ChunkPos.asLong((int) Math.floor(cb.x) >> 4, (int) Math.floor(cb.z) >> 4);
            boolean blockTicking = space.shouldTickBlocksAt(chunk);
            boolean entityTicking = space.isPositionEntityTicking(net.minecraft.core.BlockPos.containing(cb.x, cb.y, cb.z));
            dev.ryanhcode.sable.companion.math.Pose3d rp = phys.getPipeline().readPose(b, new dev.ryanhcode.sable.companion.math.Pose3d());
            var bbx = b.boundingBox();
            SpaceMod.LOGGER.info("[docking test]   chaser moved {} m in the last second (speed {} m/s); its chunk block-ticking {}, entity-ticking {}; Sable latest velocity {} m/s; engine pose {} m from Sable's; Sable bounds {} x {} x {} m",
                    moved < 0 ? "-" : String.format("%.2f", moved), String.format("%.2f", vb.length()), blockTicking, entityTicking,
                    String.format("%.2f", b.latestLinearVelocity.length()), String.format("%.2f", rp.position().distance(cb)),
                    String.format("%.0f", bbx.maxX() - bbx.minX()), String.format("%.0f", bbx.maxY() - bbx.minY()), String.format("%.0f", bbx.maxZ() - bbx.minZ()));
            if (moved >= 0 && moved < 0.01 && vb.length() > 0.1 && d.nudges()[0] < 3) {
                d.nudges()[0]++;
                phys.getPipeline().wakeUp(b);
                SpaceMod.LOGGER.info("[docking test]   chaser stuck: asked the physics engine to wake it (nudge {})", d.nudges()[0]);
            }
        }
        boolean done = d.contactAt()[0] >= 0 ? now > d.contactAt()[0] + 400 : now > d.until();
        if (done) finishDock(event.getServer(), d, d.contactAt()[0] >= 0
                ? String.format("contact after %.1f s at %.2f m/s; gap now %.2f m, relative speed now %.2f m/s", (d.contactAt()[0] - d.start()) / 20.0, d.contactSpeed()[0], gap, rel)
                : String.format("no contact; closest gap %.2f m", d.minGap()[0]));
    }

    private static void finishDock(net.minecraft.server.MinecraftServer server, Dock d, String result) {
        dock = null;
        SpaceMod.LOGGER.info("[docking test] result: {}", result);
        tell(server, d, "Docking test result: " + result);
    }

    private static void tell(net.minecraft.server.MinecraftServer server, Dock d, String msg) {
        if (d.player() == null) return;
        var p = server.getPlayerList().getPlayer(d.player());
        if (p != null) p.sendSystemMessage(Component.literal(msg));
    }

    /** Where and how fast to start so as to meet bubble b's anchor after distance/speed seconds. */
    static Approach approachState(ServerLevel space, BubbleData.Bubble b, double dist, double speed, String direction) {
        double t = com.spacemod.flight.Flight.time(space, 0);
        SolarSystem.State a = b.frame.anchorAt(t);
        SolarSystem.State st;
        if (direction.equals("ahead") || direction.equals("behind")) {
            // on the anchor's own orbit, that far ahead/behind along it (a straight line ahead leaves a
            // small orbit at once: Nov 27, 1 km "ahead" of a 1,152 m orbit hit the planet)
            double dt = (direction.equals("ahead") ? 1 : -1) * dist / a.relV().length();
            SolarSystem.State later = a.coast(dt); // relative to the body, then back to now (the body moves too)
            SolarSystem.State on = SolarSystem.State.fromRelative(t, later.ref(), later.relR(), later.relV());
            D3 los = on.r().sub(a.r()).normalize();
            st = new SolarSystem.State(t, on.r(), a.v().sub(los.scale(speed)), on.ref());
        } else {
            D3 up = a.relR().normalize().scale(direction.equals("above") ? 1 : -1);
            st = new SolarSystem.State(t, a.r().add(up.scale(dist)), a.v().sub(up.scale(speed)), a.ref());
        }
        // Closing straight at the anchor misses on a small orbit: in 100 m / 2 m/s = 50 s the 114 s
        // orbit bends the path so the gap never gets below ~50 m (Nov 27, "it felt like it had a
        // forcefield"). Aim instead: the velocity that coasts onto the anchor's position at
        // t + distance/speed (shooting on the real two-body coast).
        double T = dist / Math.max(speed, 1e-3);
        SolarSystem.State aimed = intercept(st, a, T);
        String how;
        if (aimed != null) {
            SolarSystem.State meet = aimed.coast(T), target = a.coast(T);
            double contact = meet.relV().sub(target.relV()).length();
            double change = aimed.v().sub(st.v()).length();
            st = aimed;
            how = String.format(", aimed to meet it in %.0f s (arrives at %.1f m/s relative; %.1f m/s off a straight approach)", T, contact, change);
        } else {
            how = " (could not aim it: straight approach, it may curve past)";
        }
        return new Approach(st, String.format("%.0f m %s bubble %d's anchor, closing at %.1f m/s%s", dist,
                direction.equals("ahead") || direction.equals("behind") ? direction + " of" : direction, b.id, speed, how), T);
    }

    /**
     * The state at start's position whose two-body coast reaches target's position after T seconds
     * (Newton iteration on the velocity, finite-difference Jacobian), or null if it doesn't converge.
     */
    static SolarSystem.State intercept(SolarSystem.State start, SolarSystem.State target, double T) {
        D3 goal = target.coast(T).relR();
        D3 v = start.v();
        for (int it = 0; it < 20; it++) {
            D3 miss = new SolarSystem.State(start.t(), start.r(), v, start.ref()).coast(T).relR().sub(goal);
            if (miss.length() < 0.05) return new SolarSystem.State(start.t(), start.r(), v, start.ref());
            double h = 1e-3;
            D3[] col = new D3[3];
            for (int k = 0; k < 3; k++) {
                D3 dv = new D3(k == 0 ? h : 0, k == 1 ? h : 0, k == 2 ? h : 0);
                D3 m2 = new SolarSystem.State(start.t(), start.r(), v.add(dv), start.ref()).coast(T).relR().sub(goal);
                col[k] = m2.sub(miss).scale(1 / h);
            }
            // solve J x = -miss (columns col[0..2]) by Cramer's rule
            double det = col[0].dot(col[1].cross(col[2]));
            if (Math.abs(det) < 1e-12) return null;
            D3 b = miss.scale(-1);
            double x0 = b.dot(col[1].cross(col[2])) / det;
            double x1 = col[0].dot(b.cross(col[2])) / det;
            double x2 = col[0].dot(col[1].cross(b)) / det;
            D3 step = new D3(x0, x1, x2);
            if (step.length() > 50) step = step.normalize().scale(50);
            v = v.add(step);
        }
        return null;
    }

    /** Refuse a state inside a body; warn if its orbit hits the body. Returns false to refuse. */
    private static boolean sane(CommandSourceStack src, SolarSystem.State st) {
        SolarSystem.Body ref = Celestial.system().soiAt(st.r(), st.t());
        SolarSystem.State rel = st.rebase(ref);
        double r = rel.relR().length();
        if (r < ref.radius) {
            src.sendFailure(Component.literal(String.format("That spot is %.0f m inside %s: pick another offset (e.g. /spacemod space approach).", ref.radius - r, ref.name)));
            return false;
        }
        com.spacemod.orbit.Orbit o = com.spacemod.orbit.Orbit.of(ref.mu, rel.relR(), rel.relV());
        if (o.rp < ref.radius) src.sendSystemMessage(Component.literal(String.format(
                "Warning: this orbit dips %.0f m below %s's surface; in space nothing stops it yet.", ref.radius - o.rp, ref.name)));
        return true;
    }

    /** Put the source's ship into a new bubble whose anchor is the ship's canonical state, at rest in it. */
    private static int place(CommandSourceStack src, ServerLevel space, SolarSystem.State st, String what) {
        ServerSubLevel ship = TransferTest.findShip(src);
        if (ship == null) { src.sendFailure(Component.literal("No ship found: sit in one, stand on one, or stand within 32 blocks of one.")); return 0; }
        return placeShip(src, space, ship, st, what) != null ? 1 : 0;
    }

    /** Put a ship into a new bubble whose anchor is the given canonical state, at rest in it; the bubble, or null. */
    static BubbleData.Bubble placeShip(CommandSourceStack src, ServerLevel space, ServerSubLevel ship, SolarSystem.State st, String what) {
        if (!sane(src, st)) return null;
        BubbleData data = BubbleData.get(space);
        BubbleData.Bubble b = data.create(SpaceBubbles.freeSlot(data), st);
        Vector3d target = new Vector3d(b.frame.slot.x(), b.frame.slot.y(), b.frame.slot.z());
        List<ServerSubLevel> group = ShipTransfer.group(ship);
        if (ship.getLevel() == space) {
            Vector3d p = ship.logicalPose().position();
            SpaceBubbles.Unit u = new SpaceBubbles.Unit("ship:" + ship.getUniqueId(), group, null);
            Vector3d vNow = SubLevelPhysicsSystem.get(space).getPipeline().getLinearVelocity(ship, new Vector3d());
            SpaceBubbles.move(space, u, new D3(target.x - p.x, target.y - p.y, target.z - p.z), new D3(-vNow.x, -vNow.y, -vNow.z));
        } else {
            ShipTransfer.warp(ship, space, target, new Quaterniond(), lines -> lines.forEach(l -> src.sendSystemMessage(Component.literal("  seats: " + l))));
            ShipTransfer.zeroVelocity(space, group.stream().map(ServerSubLevel::getUniqueId).toList());
        }
        src.sendSystemMessage(Component.literal("Ship (" + group.size() + " bodies) placed in bubble " + b.id + ": " + what));
        SpaceBubbles.event("command: ship " + ship.getUniqueId().toString().substring(0, 8) + " -> bubble " + b.id + ", " + what);
        return b;
    }

    private static int exit(CommandContext<CommandSourceStack> c, D3 at) {
        CommandSourceStack src = c.getSource();
        ServerSubLevel ship = TransferTest.findShip(src);
        if (ship == null || !SpaceBubbles.isSpace(ship.getLevel())) { src.sendFailure(Component.literal("No ship of yours in the space dimension found.")); return 0; }
        ServerLevel ow = src.getServer().getLevel(Level.OVERWORLD);
        if (at == null) {
            var spawn = ow.getSharedSpawnPos();
            at = new D3(spawn.getX() + 0.5, spawn.getY() + 60, spawn.getZ() + 0.5);
        }
        List<ServerSubLevel> group = ShipTransfer.group(ship);
        ShipTransfer.warp(ship, ow, new Vector3d(at.x(), at.y(), at.z()), new Quaterniond(), lines -> lines.forEach(l -> src.sendSystemMessage(Component.literal("  seats: " + l))));
        ShipTransfer.zeroVelocity(ow, group.stream().map(ServerSubLevel::getUniqueId).toList());
        src.sendSystemMessage(Component.literal(String.format("Ship (%d bodies) back in the Overworld at %.0f %.0f %.0f, at rest.", group.size(), at.x(), at.y(), at.z())));
        return 1;
    }

    private static int status(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        ServerLevel space = space(src);
        if (space == null) return 0;
        BubbleData data = BubbleData.get(space);
        double t = com.spacemod.flight.Flight.time(space, 0);
        src.sendSystemMessage(Component.literal(data.bubbles.size() + " bubble(s) at t = " + Math.round(t) + " s:"));
        for (BubbleData.Bubble b : data.bubbles.values()) {
            SolarSystem.State a = b.frame.anchorAt(t);
            src.sendSystemMessage(Component.literal(String.format(" #%d around %s: altitude %.0f m, speed %.1f m/s | slot %.0f %.0f | %d ship bod%s, %d entit%s%s",
                    b.id, a.ref().name, a.relR().length() - a.ref().radius, a.relV().length(), b.frame.slot.x(), b.frame.slot.z(),
                    b.ships.size(), b.ships.size() == 1 ? "y" : "ies", b.entities.size(), b.entities.size() == 1 ? "y" : "ies", b.overCapacity ? " | OVER CAPACITY" : "")));
        }
        SubLevelContainer container = SubLevelContainer.getContainer(space);
        int ships = container == null ? 0 : (int) container.getAllSubLevels().stream().filter(s -> !s.isRemoved()).count();
        src.sendSystemMessage(Component.literal(ships + " loaded ship bod" + (ships == 1 ? "y" : "ies") + " in the space dimension. Recent events:"));
        List<String> ev = SpaceBubbles.EVENTS;
        for (String e : ev.subList(Math.max(0, ev.size() - 8), ev.size())) src.sendSystemMessage(Component.literal("  " + e));
        return 1;
    }
}
