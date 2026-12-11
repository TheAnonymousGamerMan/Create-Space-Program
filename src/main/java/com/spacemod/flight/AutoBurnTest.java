package com.spacemod.flight;

import com.spacemod.SpaceMod;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.PlanetFrame;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.List;

/**
 * /spacemod test autoburn (Dec 5): the auto burn flies a maneuver node to its exact delta-v. It
 * builds the test rocket next to you, throws it 60 blocks up (climbing at 12 m/s, rocket
 * pointing up), sets a node 3 s ahead of 6 m/s straight up (along the radius, not "radial", which
 * is square to the velocity: nearly level while climbing; so little turning is needed)
 * and turns the auto burn on. It checks that the burn starts half its length before the node,
 * ends within 0.02 m/s of the node's delta-v, removes the node and leaves the throttle at 0 with
 * the auto burn off. Then it sets the rocket down where it started. PASSED or the problems.
 */
public final class AutoBurnTest {
    private AutoBurnTest() {}

    private static final double DV = 6.0, LEAD = 3.0;
    private static final int REGISTER = 10, TIMEOUT = 20 * 20;

    private static final class Run {
        CommandSourceStack src;
        ServerLevel level;
        ServerSubLevel ship;
        BlockPos at;
        int tick, waitTicks;
        double nodeTime = Double.NaN, accel;
        final List<String> problems = new ArrayList<>();
    }

    private static Run run;

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("test").requires(s -> s.hasPermission(2))
                .then(Commands.literal("autoburn").executes(c -> start(c.getSource())))));
    }

    private static int start(CommandSourceStack src) {
        if (run != null) { src.sendFailure(Component.literal("An auto burn test is already running.")); return 0; }
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        ServerLevel level = p.serverLevel();
        if (Flight.frame(level) == null) { src.sendFailure(Component.literal("Stand on a round planet (the Overworld, the Moon, Mars).")); return 0; }
        Run r = new Run();
        r.src = src;
        r.level = level;
        r.at = p.blockPosition().offset(6, 2, 0);
        r.ship = com.spacemod.command.FlightCommand.buildTestShip(level, r.at, net.minecraft.core.Direction.NORTH);
        if (r.ship == null) { src.sendFailure(Component.literal("Sable couldn't assemble the test rocket.")); return 0; }
        run = r;
        say(r, "Auto burn test: the test rocket 6 blocks east of you, thrown 60 blocks up, a node of " + DV + " m/s straight up " + LEAD + " s ahead...");
        return 1;
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        Run r = run;
        if (r == null) return;
        if (r.ship.isRemoved()) { finish(r, "the rocket was removed"); return; }
        Craft c = Flight.craft(r.ship);
        PlanetFrame pf = Flight.frame(r.level);
        if (c == null || pf == null) {
            if (++r.waitTicks > 200) finish(r, "the rocket never became a spacecraft");
            return;
        }
        r.tick++;
        if (r.tick == REGISTER) {
            Vector3d p = r.ship.logicalPose().position();
            c.forcePhysics = true;
            Flight.place(SubLevelPhysicsSystem.get(r.level), r.ship, new Vector3d(p.x, p.y + 60, p.z), new Quaterniond(), new Vector3d(0, 12, 0));
            c.bias = D3.ZERO;
            c.patch = null;
            c.pendingTurn = D3.ZERO;
            c.lastOmega = D3.ZERO;
            c.throttle = 0;
            c.autoStartT = c.autoDoneDv = c.autoDoneOff = Double.NaN;
            c.freeFuel = true; // the burn's precision, not fuel (test fuel does that)
        } else if (r.tick == REGISTER + 4) {
            if (c.latest == null || !(c.maxAccel > 0)) { finish(r, "no flight data or no engine thrust on the rocket"); return; }
            double t = Flight.time(r.level, 1.0);
            r.nodeTime = t + LEAD;
            r.accel = c.maxAccel;
            // straight up at the node (Dec 11): "radial" is square to the velocity, and climbing at
            // 12 m/s with the planet's turn carrying it sideways that is nearly level (the rocket started
            // about 80 deg off and spent the whole lead turning, so the burn started late); the same
            // numbers along the node's own prograde / normal / radial
            com.spacemod.orbit.Kepler.State at = com.spacemod.orbit.Maneuver.atNode(pf.mu, c.latest, r.nodeTime - c.latestTime);
            com.spacemod.orbit.Maneuver.Frame nf = com.spacemod.orbit.Maneuver.frame(at);
            D3 up = at.r().normalize();
            Flight.setNode(pf.mu, c, true, r.nodeTime, DV * up.dot(nf.prograde()), DV * up.dot(nf.normal()), DV * up.dot(nf.radial()));
            c.autoBurn = true;
            c.autoBurning = false;
            c.hold = Craft.Hold.MANEUVER;
            say(r, String.format("  node set: %.2f m/s straight up, top acceleration %.2f m/s^2 (a %.2f s burn, so it should start %.2f s before the node)",
                    c.nodeDv.length(), r.accel, DV / r.accel, 0.5 * DV / r.accel));
        } else if (r.tick > REGISTER + 4) {
            if (!c.nodeActive && !c.autoBurn) {
                double startedBefore = r.nodeTime - c.autoStartT, want = 0.5 * DV / r.accel;
                say(r, String.format("  burn started %.2f s before the node (wanted %.2f); ended %.3f m/s off %.2f m/s; throttle now %.0f%%, auto burn %s",
                        startedBefore, want, c.autoDoneOff, c.autoDoneDv, c.throttle * 100, c.autoBurn ? "on" : "off"));
                if (!Double.isFinite(c.autoDoneOff)) r.problems.add("the node went away without the auto burn finishing it");
                else if (c.autoDoneOff > 0.02) r.problems.add(String.format("the burn ended %.3f m/s off (wanted within 0.02)", c.autoDoneOff));
                if (!(Math.abs(startedBefore - want) <= 0.15 + 0.1 * want)) r.problems.add(String.format("the burn started %.2f s before the node, not %.2f", startedBefore, want));
                if (c.throttle > 0) r.problems.add("the throttle was left at " + Math.round(c.throttle * 100) + "%");
                finish(r, null);
            } else if (r.tick > REGISTER + 4 + TIMEOUT) {
                r.problems.add(String.format("the burn didn't finish in %d s (state %d, %.2f m/s left)", TIMEOUT / 20, c.autoState,
                        c.nodeActive ? c.nodeDv.sub(c.nodeApplied).length() : 0.0));
                Flight.stopAutoBurn(c);
                finish(r, null);
            }
        }
    }

    private static void finish(Run r, String abort) {
        run = null;
        if (!r.ship.isRemoved()) {
            Craft c = Flight.craft(r.ship);
            if (c != null) {
                Flight.stopAutoBurn(c);
                c.throttle = 0;
                c.forcePhysics = false;
                c.freeFuel = false;
                c.hold = Craft.Hold.OFF;
            }
            Flight.place(SubLevelPhysicsSystem.get(r.level), r.ship, new Vector3d(r.at.getX() + 0.5, r.at.getY() + 1.5, r.at.getZ() + 0.5), new Quaterniond(), new Vector3d());
        }
        if (abort != null) { say(r, "Auto burn test stopped: " + abort); return; }
        if (r.problems.isEmpty()) say(r, "Auto burn test PASSED");
        else say(r, "Auto burn test found problems: " + String.join("; ", r.problems));
    }

    private static void say(Run r, String s) {
        r.src.sendSystemMessage(Component.literal(s));
        SpaceMod.LOGGER.info("[auto burn test] {}", s);
    }
}
