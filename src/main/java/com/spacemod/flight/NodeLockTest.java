package com.spacemod.flight;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.NodeLock;
import com.spacemod.orbit.SolarSystem;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * /spacemod test nodelock (Dec 5): a maneuver node far ahead stays where it was planned on the
 * orbit. A low orbit round the Overworld with a node 8.5 hours (hundreds of orbits) ahead, the
 * craft's state re-measured once a second for 10 minutes with a little noise that stays in it (as
 * the orbit is worked out again from the craft's real motion every tick). Without the lock the node
 * slides round the orbit; with it (NodeLock, used by Flight every tick) it must stay within a
 * degree of the planned place and never jump more than half an orbit in one step (its time follows the
 * orbit's drift). Also: a node close ahead, and one on an escape path, are left alone, and a node
 * isn't moved round another body with the same GM (the Nether and the Overworld). PASSED or the problems.
 */
public final class NodeLockTest {
    private NodeLockTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("nodelock").executes(NodeLockTest::run))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            check(Celestial.system(), lines, problems);
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            com.spacemod.SpaceMod.LOGGER.error("[nodelock] test crashed", e);
        }
        for (String l : lines) {
            src.sendSuccess(() -> Component.literal(l), false);
            com.spacemod.SpaceMod.LOGGER.info("[nodelock] {}", l);
        }
        String end = problems.isEmpty() ? "Node lock test PASSED" : "Node lock test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        com.spacemod.SpaceMod.LOGGER.info("[nodelock] {}", end);
        return problems.isEmpty() ? 1 : 0;
    }

    static void check(SolarSystem sys, List<String> lines, List<String> problems) {
        SolarSystem.Body b = sys.overworld;
        double mu = b.mu, r0 = b.radius + 575;
        double vc = Math.sqrt(mu / r0);
        D3 inc = new D3(0, Math.sin(Math.toRadians(20)), Math.cos(Math.toRadians(20)));
        Kepler.State s0 = new Kepler.State(new D3(r0, 0, 0), inc.scale(vc * 1.01));
        double P = com.spacemod.orbit.Orbit.of(mu, s0.r(), s0.v()).period();
        double t0 = 0, node0 = 8.5 * 3600;
        D3 dir = Kepler.propagate(mu, s0.r(), s0.v(), node0 - t0).r().normalize();

        double worstFree = 0, worstLocked = 0, worstJump = 0, maxShift = 0;
        Random rnd = new Random(42);
        Kepler.State s = s0;
        double t = t0, nodeLocked = node0;
        for (int i = 0; i < 600; i++) {
            s = Kepler.propagate(mu, s.r(), s.v(), 1.0);
            t += 1.0;
            // a little measurement noise that stays in the state (5 cm, 0.5 mm/s)
            s = new Kepler.State(s.r().add(new D3(rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian()).scale(0.05)),
                    s.v().add(new D3(rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian()).scale(0.0005)));
            double free = angle(Kepler.propagate(mu, s.r(), s.v(), node0 - t).r(), dir);
            double prev = nodeLocked;
            nodeLocked = NodeLock.relock(mu, s, t, nodeLocked, dir);
            double locked = angle(Kepler.propagate(mu, s.r(), s.v(), nodeLocked - t).r(), dir);
            worstFree = Math.max(worstFree, free);
            worstLocked = Math.max(worstLocked, locked);
            worstJump = Math.max(worstJump, Math.abs(nodeLocked - prev));
            maxShift = Math.max(maxShift, Math.abs(nodeLocked - node0));
        }
        lines.add(String.format("Orbit %.0f s round, node %.1f h (%.0f orbits) ahead, 10 min of noisy re-measuring:", P, node0 / 3600, node0 / P));
        lines.add(String.format("  without the lock the node slid up to %.1f° round the orbit; with it %.3f° (time moved %.1f s, at most %.2f s in one step)",
                worstFree, worstLocked, maxShift, worstJump));
        if (worstLocked > 1.0) problems.add(String.format("the locked node strayed %.2f° from its place", worstLocked));
        if (worstJump > 0.5 * P) problems.add(String.format("the locked node jumped %.1f s in one step", worstJump));
        if (worstFree < 2 * worstLocked) lines.add("  (the noise was too small to show the slide; the lock still held)");

        // another body with the same GM (Dec 5: the Nether and the Overworld): a node set round one is
        // not moved once the craft is round the other
        Craft cr = new Craft();
        cr.latest = s0;
        cr.latestTime = t0;
        Flight.setNode(mu, cr, true, node0, 5, 0, 0);
        Flight.keepNodeInPlace(mu, b.name, cr); // takes the body it was set round
        Kepler.State drifted = new Kepler.State(s0.r(), s0.v().scale(1.0005));
        cr.latest = drifted;
        Flight.keepNodeInPlace(mu, "Nether", cr);
        if (cr.nodeTime != node0) problems.add("a node set round the Overworld moved when the craft was round the Nether (same GM)");
        Flight.keepNodeInPlace(mu, b.name, cr);
        if (cr.nodeTime == node0) problems.add("a node round its own body wasn't kept in place after the orbit drifted");
        lines.add(String.format("  same-GM bodies: a node round the Overworld stays put round the Nether; round the Overworld it moved %.1f s with the drift", cr.nodeTime - node0));

        // near the node: left alone
        double near = t0 + 10;
        if (NodeLock.relock(mu, s0, t0, near, Kepler.propagate(mu, s0.r(), s0.v(), 10).r().normalize().add(new D3(0, 0.1, 0)).normalize()) != near)
            problems.add("a node 10 s ahead was moved");
        // an escape path: left alone
        Kepler.State esc = new Kepler.State(new D3(r0, 0, 0), new D3(0, 0, 1.6 * vc));
        if (NodeLock.relock(mu, esc, t0, node0, dir) != node0) problems.add("a node on an escape path was moved");
        // a planned direction off the orbit's plane: the nearest pass, still within half an orbit
        D3 off = dir.add(new D3(0, 0.3, 0)).normalize();
        double moved = NodeLock.relock(mu, s0, t0, node0, off);
        if (Math.abs(moved - node0) > 0.5 * P) problems.add("a node off the plane moved more than half an orbit");
    }

    private static double angle(D3 a, D3 b) {
        return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, a.normalize().dot(b.normalize())))));
    }
}
