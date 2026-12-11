package com.spacemod.flight;

import com.spacemod.SpaceMod;
import com.spacemod.content.FlightComputerBlockEntity;
import com.spacemod.orbit.D3;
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
 * /spacemod test wheels (Dec 11): Reaction Wheels add turning. It builds two test rockets next to you,
 * one plain (the Flight Computer's own wheels) and one with 2 Reaction Wheels, lifts them 40 blocks,
 * and rolls both at full input for 0.3 s from rest. Checks: the ship counts its wheels, its torque is
 * computerTorque (+ 2 x wheelTorque), each turns at its expected angular acceleration (torque over its
 * moment of inertia about the roll axis, at most turnAcceleration; within 25%), and the one with wheels
 * turns faster unless both are at the cap. Then it sets them down where they started. PASSED or the problems.
 */
public final class WheelTest {
    private WheelTest() {}

    private static final int REGISTER = 10, SETTLE = 4, SPIN = 6, WHEELS = 2;

    private static final class Run {
        CommandSourceStack src;
        ServerLevel level;
        ServerSubLevel plain, wheeled;
        BlockPos plainAt, wheeledAt;
        int tick;
        Quaterniond plainQ, wheeledQ;
        final List<String> problems = new ArrayList<>();
    }

    private static Run run;

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("test").requires(s -> s.hasPermission(2))
                .then(Commands.literal("wheels").executes(c -> start(c.getSource())))));
    }

    private static int start(CommandSourceStack src) {
        if (run != null) { src.sendFailure(Component.literal("A wheel test is already running.")); return 0; }
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        ServerLevel level = p.serverLevel();
        if (Flight.frame(level) == null) { src.sendFailure(Component.literal("Stand on a round planet (the Overworld, the Moon, Mars).")); return 0; }
        Run r = new Run();
        r.src = src;
        r.level = level;
        r.plainAt = p.blockPosition().offset(-6, 2, 0);
        r.wheeledAt = p.blockPosition().offset(6, 2, 0);
        r.plain = com.spacemod.command.FlightCommand.buildTestShip(level, r.plainAt, net.minecraft.core.Direction.NORTH, 0);
        r.wheeled = com.spacemod.command.FlightCommand.buildTestShip(level, r.wheeledAt, net.minecraft.core.Direction.NORTH, WHEELS);
        if (r.plain == null || r.wheeled == null) { src.sendFailure(Component.literal("Sable couldn't assemble the test rockets.")); return 0; }
        run = r;
        say(r, "Wheel test: a plain test rocket 6 blocks west of you, one with " + WHEELS + " Reaction Wheels 6 blocks east; lifting and rolling both...");
        return 1;
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        Run r = run;
        if (r == null) return;
        if (r.plain.isRemoved() || r.wheeled.isRemoved()) { finish(r, "a test rocket was removed"); return; }
        Craft a = Flight.craft(r.plain), b = Flight.craft(r.wheeled);
        if (a == null || b == null) {
            if (++r.tick > 200) finish(r, "the test rockets never became spacecraft");
            return;
        }
        r.tick++;
        long now = r.level.getGameTime();
        if (r.tick == REGISTER) {
            for (ServerSubLevel s : new ServerSubLevel[]{r.plain, r.wheeled}) {
                Craft c = Flight.craft(s);
                Vector3d at = s.logicalPose().position();
                c.forcePhysics = true;
                Flight.place(SubLevelPhysicsSystem.get(r.level), s, new Vector3d(at.x, at.y + 40, at.z), new Quaterniond(), new Vector3d());
                c.bias = D3.ZERO;
                c.patch = null;
                c.pendingTurn = D3.ZERO;
                c.lastOmega = D3.ZERO;
                c.throttle = 0;
                c.hold = Craft.Hold.OFF;
            }
        } else if (r.tick == REGISTER + SETTLE) {
            r.plainQ = new Quaterniond(r.plain.logicalPose().orientation());
            r.wheeledQ = new Quaterniond(r.wheeled.logicalPose().orientation());
        }
        if (r.tick >= REGISTER + SETTLE && r.tick < REGISTER + SETTLE + SPIN) {
            // full roll input (about the Flight Computer's forward: up), as a pilot would hold it
            for (Craft c : new Craft[]{a, b}) { c.roll = 1; c.lastInputTick = now; c.throttle = 0; }
        } else if (r.tick == REGISTER + SETTLE + SPIN) {
            double t = SPIN * 0.05;
            double angA = turned(r.plainQ, r.plain), angB = turned(r.wheeledQ, r.wheeled);
            // from rest at alpha: angle = alpha t^2 / 2 while under the turn rate cap
            double measA = 2 * angA / (t * t), measB = 2 * angB / (t * t);
            Vector3d up = new Vector3d(0, 1, 0);
            double torqueA = FlightComputerBlockEntity.torque(a), torqueB = FlightComputerBlockEntity.torque(b);
            double wantA = FlightComputerBlockEntity.alpha(r.plain.getMassTracker(), torqueA, up);
            double wantB = FlightComputerBlockEntity.alpha(r.wheeled.getMassTracker(), torqueB, up);
            double cap = FlightConfig.TURN_ACCELERATION.get();
            double inertiaA = momentUp(r.plain), inertiaB = momentUp(r.wheeled);
            say(r, String.format("  plain: %d wheel(s), torque %.0f, moment of inertia (roll) %.1f, mass %.1f: %.2f rad/s^2 (expected %.2f)",
                    a.wheels, torqueA, inertiaA, r.plain.getMassTracker().getMass(), measA, wantA));
            say(r, String.format("  with wheels: %d wheel(s), torque %.0f, moment of inertia (roll) %.1f, mass %.1f: %.2f rad/s^2 (expected %.2f; cap %.2f)",
                    b.wheels, torqueB, inertiaB, r.wheeled.getMassTracker().getMass(), measB, wantB, cap));
            if (a.wheels != 0) r.problems.add("the plain rocket counts " + a.wheels + " wheel(s)");
            if (b.wheels != WHEELS) r.problems.add("the rocket with " + WHEELS + " wheels counts " + b.wheels);
            double wantTorqueB = FlightConfig.COMPUTER_TORQUE.get() + WHEELS * FlightConfig.WHEEL_TORQUE.get();
            if (Math.abs(torqueB - wantTorqueB) > 1e-6) r.problems.add(String.format("torque with wheels %.1f, expected %.1f", torqueB, wantTorqueB));
            if (!(Math.abs(measA - wantA) <= 0.25 * wantA + 0.02)) r.problems.add(String.format("the plain rocket turned at %.2f rad/s^2, expected %.2f", measA, wantA));
            if (!(Math.abs(measB - wantB) <= 0.25 * wantB + 0.02)) r.problems.add(String.format("the rocket with wheels turned at %.2f rad/s^2, expected %.2f", measB, wantB));
            if (wantA < cap - 1e-6 && !(measB > measA * 1.1)) r.problems.add("the wheels didn't make it turn faster");
            finish(r, null);
        }
    }

    /** Angle (rad) the ship has turned since q0. */
    private static double turned(Quaterniond q0, ServerSubLevel s) {
        Quaterniond d = new Quaterniond(s.logicalPose().orientation()).mul(new Quaterniond(q0).invert());
        return 2 * Math.acos(Math.min(1.0, Math.abs(d.w)));
    }

    private static double momentUp(ServerSubLevel s) {
        var m = s.getMassTracker();
        if (m == null || m.isInvalid()) return Double.NaN;
        Vector3d u = new Vector3d(0, 1, 0);
        return u.dot(m.getInertiaTensor().transform(new Vector3d(u)));
    }

    private static void finish(Run r, String abort) {
        run = null;
        Object[][] ships = {{r.plain, r.plainAt}, {r.wheeled, r.wheeledAt}};
        for (Object[] o : ships) {
            ServerSubLevel s = (ServerSubLevel) o[0];
            BlockPos at = (BlockPos) o[1];
            if (s == null || s.isRemoved()) continue;
            Craft c = Flight.craft(s);
            if (c != null) { c.roll = 0; c.throttle = 0; c.forcePhysics = false; }
            Flight.place(SubLevelPhysicsSystem.get(r.level), s, new Vector3d(at.getX() + 0.5, at.getY() + 1.5, at.getZ() + 0.5), new Quaterniond(), new Vector3d());
        }
        if (abort != null) { say(r, "Wheel test stopped: " + abort); return; }
        if (r.problems.isEmpty()) say(r, "Wheel test PASSED");
        else say(r, "Wheel test found problems: " + String.join("; ", r.problems));
    }

    private static void say(Run r, String s) {
        r.src.sendSystemMessage(Component.literal(s));
        SpaceMod.LOGGER.info("[wheel test] {}", s);
    }
}
