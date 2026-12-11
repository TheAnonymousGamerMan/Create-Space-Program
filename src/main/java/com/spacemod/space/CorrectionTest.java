package com.spacemod.space;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.SpaceMod;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.Maneuver;
import com.spacemod.orbit.Orbit;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.orbit.TransferPlanner;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * /spacemod test correction (Dec 10): course corrections on the way to another planet. For
 * Overworld -> Mars and Nether -> Overworld: plan from a 400 m orbit, fly the burn 1% off (too
 * long, and a little out of plane), coast out round the Sun, then plan again from there as the
 * server's automatic correction does (TimeWarp.Cruise): the correction must be found (round the
 * Sun the path is a hyperbola on these small worlds, which the planner used to refuse), be small,
 * and bring the periapsis back to the one aimed for. PASSED or the problems.
 */
public final class CorrectionTest {
    private CorrectionTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("correction").executes(CorrectionTest::run))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            SolarSystem s = Celestial.system();
            double t0 = src.getServer().overworld().getGameTime() / 20.0;
            route(s, s.overworld, s.mars, t0, lines, problems);
            route(s, s.nether, s.overworld, t0, lines, problems);
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            SpaceMod.LOGGER.error("[correction] test crashed", e);
        }
        for (String l : lines) {
            src.sendSuccess(() -> Component.literal(l), false);
            SpaceMod.LOGGER.info("[correction] {}", l);
        }
        String end = problems.isEmpty() ? "Correction test PASSED" : "Correction test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        SpaceMod.LOGGER.info("[correction] {}", end);
        return problems.isEmpty() ? 1 : 0;
    }

    private static SolarSystem.State coastTo(SolarSystem s, SolarSystem.State st, SolarSystem.Body until, double maxT) {
        double end = st.t() + maxT;
        // short steps: out round the Sun right after leaving home (as the correction starts in the
        // game), and into the target's sphere of influence without stepping over a grazing pass
        // (Dec 10: 2000 s steps jumped the Overworld's 12 km sphere and reported wrong periapses)
        double step = 20;
        while (st.ref() != until && st.t() < end && st.relR().length() > st.ref().radius) st = s.coast(st, step, step, 0.05, null);
        return st;
    }

    private static double peAlt(SolarSystem.Body b, SolarSystem.State st) {
        Orbit o = Orbit.of(b.mu, b.toLocal(st.relR()), b.toLocal(st.relV()));
        return o.rp - b.radius;
    }

    private static void route(SolarSystem s, SolarSystem.Body home, SolarSystem.Body target, double t0, List<String> lines, List<String> problems) {
        // some departures flown 1% off stay round home for many orbits (the burn no longer quite
        // escapes): not what this tests, so another start time then (up to four)
        for (int k = 0; k < 4; k++) {
            List<String> pr = new ArrayList<>();
            Boolean left = attempt(s, home, target, t0 + 2500 * k, lines, pr);
            if (left == null || left) { problems.addAll(pr); return; }
        }
        problems.add(home.name + " -> " + target.name + ": none of four 1%-off departures left " + home.name + " in time");
    }

    /** null: not planned (problem added); false: the off burn didn't leave home in time; true: done. */
    private static Boolean attempt(SolarSystem s, SolarSystem.Body home, SolarSystem.Body target, double t0, List<String> lines, List<String> problems) {
        String name = home.name + " -> " + target.name;
        double aim = HandOff.hUp(target) + 100, park = home.radius + HandOff.hUp(home) + 100;
        D3 rL = new D3(park, 0, 0), vL = new D3(0, 0, Math.sqrt(home.mu / park));
        TransferPlanner.Plan p1 = TransferPlanner.plan(s, home, target, t0, rL, vL, aim);
        if (!p1.ok()) { problems.add(name + " didn't plan: " + p1.note()); return null; }
        // the burn flown 1% long and 1% of it out of plane
        Kepler.State at = Maneuver.atNode(home.mu, new Kepler.State(rL, vL), p1.nodeTime() - t0);
        D3 dv = Maneuver.dvInertial(at, p1.pro() * 1.01, p1.nrm() + 0.01 * p1.dv(), p1.rad());
        SolarSystem.State st = SolarSystem.State.fromRelative(p1.nodeTime(), home, home.fromLocal(at.r()), home.fromLocal(at.v().add(dv)));
        SolarSystem.State out = coastTo(s, st, s.sun, 3 * (p1.arrive() - p1.nodeTime()) + 3600);
        if (out.ref() != s.sun || out.t() > p1.arrive()) return false;
        SolarSystem.State off = coastTo(s, out, target, 3 * (p1.arrive() - out.t()) + 3600);
        String before = off.ref() == target ? String.format("periapsis %.0f m", peAlt(target, off)) : "misses " + target.name;
        // the automatic correction, from round the Sun (the path is open there)
        D3 r = s.sun.toLocal(out.relR()), v = s.sun.toLocal(out.relV());
        TransferPlanner.Plan q = TransferPlanner.plan(s, s.sun, target, out.t(), r, v, aim);
        if (!q.ok()) { problems.add(name + ": no correction found round the Sun: " + q.note()); return true; }
        Kepler.State at2 = Maneuver.atNode(s.sun.mu, new Kepler.State(r, v), q.nodeTime() - out.t());
        D3 dv2 = Maneuver.dvInertial(at2, q.pro(), q.nrm(), q.rad());
        SolarSystem.State st2 = SolarSystem.State.fromRelative(q.nodeTime(), s.sun, s.sun.fromLocal(at2.r()), s.sun.fromLocal(at2.v().add(dv2)));
        SolarSystem.State arr = coastTo(s, st2, target, 3 * (q.arrive() - out.t()) + 3600);
        if (arr.ref() != target) { problems.add(name + ": the corrected path doesn't reach " + target.name); return true; }
        double pe = peAlt(target, arr);
        if (Math.abs(pe - aim) > Math.max(150, 0.3 * aim)) problems.add(String.format("%s: corrected periapsis %.0f m, aimed for %.0f m", name, pe, aim));
        if (q.dv() > 0.5 * p1.dv()) problems.add(String.format("%s: the correction (%.2f m/s) isn't small next to the burn (%.2f m/s)", name, q.dv(), p1.dv()));
        lines.add(String.format("%s: burn %.2f m/s flown 1%% off -> %s; correction %.2f m/s -> periapsis %.0f m (aimed %.0f m)",
                name, p1.dv(), before, q.dv(), pe, aim));
        return true;
    }
}
