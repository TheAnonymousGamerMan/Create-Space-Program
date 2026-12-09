package com.spacemod.space;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.SpaceMod;
import com.spacemod.flight.Flight;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.Maneuver;
import com.spacemod.orbit.Orbit;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.orbit.TransferPlanner;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * /spacemod test warp: ship clocks (TimeWarp) on your own ship in space. Warps it at 100x for 5
 * seconds and checks that its clock gained what it should, that the ship coasted exactly on its
 * orbit (its canonical state against a patched-conic coast from before), that it stayed at rest
 * on its anchor, and that warp can be switched off; plus the rules in plain maths (the stop before
 * coming down, rejoining the world's time over the same ground).
 *
 * /spacemod test transfer: the automatic planner (TransferPlanner) from parking orbits round the
 * Overworld (equatorial, just above the hand-off height) to Mars and the Moon, each plan checked by
 * an independent patched-conic coast; and, if you fly a ship, a plan from your own orbit.
 *
 * Each ends with PASSED or the problems.
 */
public final class WarpTest {
    private WarpTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("warp").executes(WarpTest::warp))
                        .then(Commands.literal("transfer").executes(WarpTest::transfer))));
    }

    private static void say(CommandSourceStack s, String line) {
        s.sendSuccess(() -> Component.literal(line), false);
        SpaceMod.LOGGER.info("[warp test] {}", line);
    }

    // ------------------------------------------------------------------ warp

    private static final class Run {
        CommandSourceStack src;
        ServerPlayer p;
        ServerLevel level;
        BubbleData.Bubble b;
        ServerSubLevel ship;
        double clock0, world0;
        SolarSystem.State s0;
        int ticks;
        final List<String> problems = new ArrayList<>();
    }

    private static Run run;

    private static int warp(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        if (run != null) { src.sendFailure(Component.literal("A warp test is already running.")); return 0; }
        List<String> problems = new ArrayList<>();
        rules(src, problems);
        ServerLevel level = p.serverLevel();
        ServerSubLevel ship = Flight.shipOf(p);
        if (!SpaceBubbles.isSpace(level) || ship == null) {
            say(src, "(Sit in your ship in space, above the hand-off height and alone, to test warping it too.)");
            say(src, problems.isEmpty() ? "Warp test (rules only) PASSED" : "Warp test found problems: " + String.join("; ", problems));
            return problems.isEmpty() ? 1 : 0;
        }
        BubbleData data = BubbleData.get(level);
        Vector3d sp = ship.logicalPose().position();
        BubbleData.Bubble b = SpaceBubbles.bubbleAt(data, new D3(sp.x, sp.y, sp.z));
        if (b == null) { src.sendFailure(Component.literal("Your ship isn't in a bubble yet.")); return 0; }
        String answer = TimeWarp.request(p, 100, "", 0);
        say(src, "Warp test: " + answer);
        if (!b.warping()) {
            problems.add("warp didn't start (" + answer + ")");
            say(src, "Warp test found problems: " + String.join("; ", problems));
            return 0;
        }
        Run r = new Run();
        r.src = src; r.p = p; r.level = level; r.b = b; r.ship = ship;
        r.problems.addAll(problems);
        r.clock0 = b.clock;
        r.world0 = Flight.time(level, 0);
        r.s0 = shipState(r);
        run = r;
        return 1;
    }

    private static SolarSystem.State shipState(Run r) {
        Vector3d p = r.ship.logicalPose().position();
        var phys = dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem.get(r.level);
        Vector3d v = phys != null ? phys.getPipeline().getLinearVelocity(r.ship, new Vector3d()) : new Vector3d();
        return r.b.frame.fromMC(new D3(p.x, p.y, p.z), new D3(v.x, v.y, v.z), r.b.time(Flight.time(r.level, 0)));
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        Run r = run;
        if (r == null) return;
        r.ticks++;
        if (r.ticks < 100 && r.b.warping()) return;
        run = null;
        try {
            finish(r);
        } catch (RuntimeException e) {
            SpaceMod.LOGGER.error("[warp test] crashed", e);
            say(r.src, "Warp test crashed: " + e);
        }
    }

    private static void finish(Run r) {
        boolean stoppedEarly = !r.b.warping();
        double world1 = Flight.time(r.level, 0);
        double gained = r.b.clock - r.clock0, expect = 99 * (world1 - r.world0);
        SolarSystem.State s1 = shipState(r);
        TimeWarp.request(r.p, 1, "", 0);
        if (r.b.warping()) r.problems.add("warp didn't switch off");
        if (!stoppedEarly && Math.abs(gained - expect) > 0.02 * expect + 0.2)
            r.problems.add(String.format("the clock gained %.1f s in %.2f s of world time (100x: %.1f expected)", gained, world1 - r.world0, expect));
        say(r.src, String.format("Warped %d ticks (%.2f s of world time): the ship's clock gained %.1f s%s; now %s",
                r.ticks, world1 - r.world0, gained, stoppedEarly ? " (warp stopped by itself: see the message above)" : String.format(" (expected %.1f)", expect),
                TimeWarp.clockText(r.b.clock)));
        // the coast: from the state before, patched conics to the same bubble time
        SolarSystem sys = Celestial.system();
        SolarSystem.State want = sys.coast(r.s0, s1.t() - r.s0.t(), 5, 1e-3, null);
        double dr = want.r().sub(s1.r()).length(), dv = want.v().sub(s1.v()).length();
        if (dr > 5 || dv > 0.2) r.problems.add(String.format("the ship drifted off its orbit by %.1f m, %.2f m/s over the warp", dr, dv));
        Vector3d vmc = dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem.get(r.level).getPipeline().getLinearVelocity(r.ship, new Vector3d());
        if (vmc.length() > 1.0) r.problems.add(String.format("the ship moves %.2f m/s against its anchor (it should rest on it while warping)", vmc.length()));
        say(r.src, String.format("Orbit kept over the warp: %.2f m and %.3f m/s from a patched-conic coast; %.2f m/s against the anchor; about %s",
                dr, dv, vmc.length(), s1.ref().name));
        say(r.src, r.problems.isEmpty() ? "Warp test PASSED" : "Warp test found problems: " + String.join("; ", r.problems));
    }

    /** The rules in plain maths. */
    private static void rules(CommandSourceStack src, List<String> problems) {
        SolarSystem sys = Celestial.system();
        SolarSystem.Body e = sys.overworld;
        // the map's point menu (Dec 8): "Warp here" sends "time:<seconds>"; the time to each point of
        // the orbit (as the map works it out from where you click) runs forward round the orbit,
        // from 0 to one period
        Object[] g1 = TimeWarp.goalSeconds("time:90.5"), g2 = TimeWarp.goalSeconds("time:oops"), g3 = TimeWarp.goalSeconds("node");
        if (!"time".equals(g1[0]) || Math.abs((Double) g1[1] - 90.5) > 1e-9) problems.add("\"Warp here\" request read wrong: " + g1[0] + " " + g1[1]);
        if (!"time".equals(g2[0]) || (Double) g2[1] != 0) problems.add("a bad \"Warp here\" time wasn't turned into 0 (refused)");
        if (!"node".equals(g3[0]) || (Double) g3[1] != 0) problems.add("other warp goals changed by the point-menu reading");
        {
            double rp0 = e.radius + 400, ra0 = e.radius + 2400, a0 = 0.5 * (rp0 + ra0);
            double vp = Math.sqrt(e.mu * (2 / rp0 - 1 / a0));
            // start a little past periapsis
            Orbit o0 = Orbit.of(e.mu, new D3(rp0, 0, 0), new D3(0, 0, vp));
            double P = o0.period(), prev = -1;
            int back = 0;
            for (int i = 1; i < 72; i++) {
                double f = 2 * Math.PI * i / 72;
                D3 r = o0.positionAt(f);
                double ff = Math.atan2(r.dot(o0.qHat), r.dot(o0.pHat)); // as the map does from a clicked point
                double dt = o0.timeToTrueAnomaly(ff);
                if (!(dt >= 0 && dt <= P * 1.0001)) { problems.add(String.format("time to a point of the orbit out of 0..period: %.1f s of %.1f", dt, P)); break; }
                if (dt < prev) back++;
                prev = dt;
            }
            if (back > 0) problems.add("times to points round the orbit don't run forward (" + back + " steps back)");
            else say(src, String.format("Point menu: \"Warp here\" request read right; times round a %.0f s orbit run forward 0..period", P));
        }
        // stopping before coming down: the time to a radius on the way down, against a fine search
        double rp = e.radius + 200, ra = e.radius + 3000, a = 0.5 * (rp + ra);
        double vA = Math.sqrt(e.mu * (2 / ra - 1 / a));
        SolarSystem.State s = SolarSystem.State.fromRelative(0, e, new D3(ra, 0, 0), new D3(0, 0, vA));
        double floor = e.radius + 800;
        double dt = TimeWarp.timeDownTo(s, floor), brute = Double.NaN;
        for (double tt = 0; tt < 20000; tt += 0.05) {
            if (s.coast(tt).relR().length() <= floor) { brute = tt; break; }
        }
        if (!(Math.abs(dt - brute) < 0.2)) problems.add(String.format("time down to %.0f m: %.2f s computed, %.2f s found by stepping", floor - e.radius, dt, brute));
        // rejoining the world's time: the same ground under the ship
        double ahead = 3600 * 2.5, t = 1000;
        D3 rL = new D3(1500, 300, -700);
        double spin = Celestial.spinRate(Level.OVERWORLD);
        D3 rJoin = rL.turnY(-spin * ahead);
        D3 groundAhead = Celestial.toBody(Level.OVERWORLD, rL, t + ahead), groundNow = Celestial.toBody(Level.OVERWORLD, rJoin, t);
        if (groundAhead.sub(groundNow).length() > 1e-6) problems.add("rejoining the world's time moves the ship over the ground");
        // nodes: the planner's node frame matches Flight's (Maneuver) for a plain prograde burn
        Kepler.State k = new Kepler.State(new D3(e.radius + 700, 0, 0), new D3(0, 0, 50));
        D3 dvv = Maneuver.dvInertial(k, 10, 0, 0);
        if (dvv.sub(new D3(0, 0, 10)).length() > 1e-9) problems.add("prograde isn't along the velocity");
        say(src, String.format("Rules: time down to %.0f m %.2f s (stepping %.2f s); rejoining 2.5 h behind keeps the ground (%.1e m); %s",
                floor - e.radius, dt, brute, groundAhead.sub(groundNow).length(), problems.isEmpty() ? "all as they should be" : "problems below"));
    }

    // ------------------------------------------------------------------ transfer

    private static CompletableFuture<List<String>[]> plans;
    private static CommandSourceStack plansSrc;

    private static int transfer(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        if (plans != null) { src.sendFailure(Component.literal("A transfer test is already running.")); return 0; }
        SolarSystem sys = Celestial.system();
        double t0 = src.getServer().overworld().getGameTime() / 20.0;
        say(src, "Transfer test: planning from parking orbits round the Overworld to Mars and the Moon in the background...");
        plansSrc = src;
        plans = CompletableFuture.supplyAsync(() -> {
            List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
            SolarSystem.Body e = sys.overworld;
            double alt = HandOff.hUp(e) + 100, r = e.radius + alt, v = Math.sqrt(e.mu / r);
            for (SolarSystem.Body target : new SolarSystem.Body[]{sys.mars, sys.moon}) {
                for (double phase : new double[]{0, 2.1}) {
                    D3 rL = new D3(r * Math.cos(phase), 0, r * Math.sin(phase)), vL = new D3(-v * Math.sin(phase), 0, v * Math.cos(phase));
                    double aim = HandOff.dimensionOf(target) != null ? HandOff.hUp(target) + 100 : 300;
                    long st = System.nanoTime();
                    TransferPlanner.Plan p = TransferPlanner.plan(sys, e, target, t0, rL, vL, aim);
                    double ms = (System.nanoTime() - st) / 1e6;
                    // check independently: the node applied, then a fine patched coast
                    Kepler.State at = Kepler.propagate(e.mu, e.fromLocal(rL), e.fromLocal(vL), p.nodeTime() - t0);
                    D3 dv = Maneuver.dvInertial(at, p.pro(), p.nrm(), p.rad());
                    SolarSystem.State s = SolarSystem.State.fromRelative(p.nodeTime(), e, at.r(), at.v().add(dv));
                    List<SolarSystem.State> sw = new ArrayList<>();
                    sys.coast(s, (p.arrive() - p.nodeTime()) + 120, 2, 1e-3, sw);
                    SolarSystem.State entry = null;
                    for (SolarSystem.State w : sw) if (w.ref() == target) { entry = w; break; }
                    double pe = entry == null ? Double.NaN : Orbit.of(target.mu, entry.relR(), entry.relV()).rp - target.radius;
                    lines.add(String.format("  %s from phase %.1f: %s; node in %s, %.1f m/s, arrives after %s, periapsis %.0f m (checked: %s); %d tries, %.0f ms",
                            target.name, phase, p.ok() ? "ok" : "NOT ok", TimeWarp.duration(p.nodeTime() - t0), p.dv(),
                            TimeWarp.duration(p.arrive() - p.nodeTime()), p.peAlt(), entry == null ? "no encounter" : String.format("%.0f m", pe), p.evaluations(), ms));
                    if (!p.ok()) problems.add(target.name + " from phase " + phase + ": " + p.note());
                    else if (entry == null) problems.add(target.name + " from phase " + phase + ": the independent coast doesn't reach " + target.name);
                    else if (Math.abs(pe - aim) > 0.25 * aim + 50) problems.add(String.format("%s from phase %.1f: periapsis %.0f m, aimed at %.0f m", target.name, phase, pe, aim));
                    double plain = Math.abs(vInfBurn(sys, e, target, r)) + 1;
                    if (p.ok() && p.dv() > 2.0 * plain) problems.add(String.format("%s from phase %.1f: %.1f m/s is over twice a plain burn (%.1f m/s)", target.name, phase, p.dv(), plain));
                }
            }
            @SuppressWarnings("unchecked") List<String>[] out = new List[]{lines, problems};
            return out;
        }, cmd -> { Thread th = new Thread(cmd, "spacemod transfer test"); th.setDaemon(true); th.start(); });
        // and from your own orbit, if you fly a ship
        if (src.getPlayer() != null && Flight.shipOf(src.getPlayer()) != null) say(src, TimeWarp.plan(src.getPlayer(), "mars", Double.NaN) + " (from your ship; it sets your node)");
        return 1;
    }

    /** The plain prograde burn from a circular orbit at r to the target (vis-viva). */
    private static double vInfBurn(SolarSystem sys, SolarSystem.Body e, SolarSystem.Body target, double r) {
        double v = Math.sqrt(e.mu / r);
        if (target.parent == e) {
            double ra = target.orbit.a();
            return Math.sqrt(e.mu * (2 / r - 2 / (r + ra))) - v;
        }
        double vh = Math.abs(TransferPlanner.hohmannExcess(sys, e, target));
        double vInf2 = Math.max(vh * vh - 2 * e.mu / e.soi, 0.05 * 2 * e.mu / e.soi);
        return Math.sqrt(vInf2 + 2 * e.mu / r) - v;
    }

    @SubscribeEvent
    public static void onPlansDone(ServerTickEvent.Post event) {
        CompletableFuture<List<String>[]> j = plans;
        if (j == null || !j.isDone()) return;
        plans = null;
        try {
            List<String>[] out = j.get();
            for (String l : out[0]) say(plansSrc, l);
            say(plansSrc, out[1].isEmpty() ? "Transfer test PASSED" : "Transfer test found problems: " + String.join("; ", out[1]));
        } catch (Exception e) {
            SpaceMod.LOGGER.error("[warp test] transfer test crashed", e);
            say(plansSrc, "Transfer test crashed: " + e);
        }
    }
}
