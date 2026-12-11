package com.spacemod.space;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.SpaceMod;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.Maneuver;
import com.spacemod.orbit.Onward;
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
 * /spacemod test chain (Dec 10): all-in-one plans from Saturn to Miranda, Ariel and Triton, which
 * used to fail after the capture. Each goes as in the game: the plan to the giant, flown exactly;
 * out round the Sun the automatic course correction (TimeWarp.Cruise), flown; the arrival at the
 * giant; the capture chosen there (Onward.choose); and the plan on to the moon, which must be found.
 * Also a plan from Pluto to the Overworld (its time shown: its searches run side by side now, and
 * a near miss that the course correction fixes counts). PASSED or the problems.
 */
public final class ChainTest {
    private ChainTest() {}

    private static final String[][] ROUTES = {{"saturn", "uranus", "miranda"}, {"saturn", "uranus", "ariel"}, {"saturn", "neptune", "triton"}};

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("chain").executes(ChainTest::run))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            SolarSystem s = Celestial.system();
            double t0 = src.getServer().overworld().getGameTime() / 20.0;
            for (String[] r : ROUTES) route(s, s.byName(r[0]), s.byName(r[1]), s.byName(r[2]), t0, lines, problems);
            pluto(s, t0, lines, problems);
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            SpaceMod.LOGGER.error("[chain] test crashed", e);
        }
        for (String l : lines) {
            src.sendSuccess(() -> Component.literal(l), false);
            SpaceMod.LOGGER.info("[chain] {}", l);
        }
        String end = problems.isEmpty() ? "Chain test PASSED" : "Chain test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        SpaceMod.LOGGER.info("[chain] {}", end);
        return problems.isEmpty() ? 1 : 0;
    }

    private static void pluto(SolarSystem s, double t0, List<String> lines, List<String> problems) {
        SolarSystem.Body p = s.byName("pluto");
        double park = p.radius + TimeWarp.defaultAim(p), aim = TimeWarp.defaultAim(s.overworld);
        long w = System.currentTimeMillis();
        TransferPlanner.Plan q = TransferPlanner.plan(s, p, s.overworld, t0, new D3(park, 0, 0), new D3(0, 0, Math.sqrt(p.mu / park)), aim);
        double secs = (System.currentTimeMillis() - w) / 1000.0;
        lines.add(String.format("Pluto -> Overworld: %s (planned in %.1f s on %d cores)", q.ok() ? q.note() : "FAILED " + q.note(),
                secs, Runtime.getRuntime().availableProcessors()));
        if (!q.ok()) problems.add("Pluto -> Overworld: " + q.note());
    }

    private static SolarSystem.State fly(SolarSystem.Body b, D3 rL, D3 vL, double t, TransferPlanner.Plan p) {
        Kepler.State at = Maneuver.atNode(b.mu, new Kepler.State(rL, vL), p.nodeTime() - t);
        D3 dv = Maneuver.dvInertial(at, p.pro(), p.nrm(), p.rad());
        return SolarSystem.State.fromRelative(p.nodeTime(), b, b.fromLocal(at.r()), b.fromLocal(at.v().add(dv)));
    }

    private static void route(SolarSystem s, SolarSystem.Body home, SolarSystem.Body giant, SolarSystem.Body moon, double t0,
                              List<String> lines, List<String> problems) {
        String name = home.name + " -> " + moon.name;
        double aim1 = TimeWarp.defaultAim(giant), aim2 = TimeWarp.defaultAim(moon);
        if (TimeWarp.firstStop(home, moon) != giant) { problems.add(name + ": first stop is not " + giant.name); return; }
        double park = home.radius + aim1;
        D3 rL = new D3(park, 0, 0), vL = new D3(0, 0, Math.sqrt(home.mu / park));
        TransferPlanner.Plan p1 = TransferPlanner.plan(s, home, giant, t0, rL, vL, aim1);
        if (!p1.ok()) { problems.add(name + ": no plan to " + giant.name + " (" + p1.note() + ")"); return; }
        SolarSystem.State st = fly(home, rL, vL, t0, p1);
        double end = st.t() + 4 * (p1.arrive() - p1.nodeTime()) + 3600;
        while (st.ref() != s.sun && st.t() < end) st = s.coast(st, 20, 20, 0.05, null);
        if (st.ref() != s.sun) { problems.add(name + ": never out round the Sun"); return; }
        // the automatic correction, as TimeWarp.Cruise plans it
        D3 rs = s.sun.toLocal(st.relR()), vs = s.sun.toLocal(st.relV());
        TransferPlanner.Plan corr = TransferPlanner.plan(s, s.sun, giant, st.t(), rs, vs, aim1);
        double corrDv = 0;
        if (corr.ok() && corr.dv() >= 0.05) { st = fly(s.sun, rs, vs, st.t(), corr); corrDv = corr.dv(); }
        while (st.ref() != giant && st.t() < end && st.relR().length() > st.ref().radius) st = s.coast(st, 200, 20, 0.05, null);
        if (st.ref() != giant) { problems.add(name + ": never reached " + giant.name); return; }
        double peArr = Orbit.of(giant.mu, st.relR(), st.relV()).rp - giant.radius;
        // the capture there, and the plan on
        D3 r = giant.toLocal(st.relR()), v = giant.toLocal(st.relV());
        Onward.Choice ch = Onward.choose(s, giant, moon, st.t(), r, v, aim2);
        if (ch == null) { problems.add(name + ": no capture at " + giant.name); return; }
        TransferPlanner.Plan p2 = ch.preview();
        if (!ch.toNext()) {
            Kepler.State pe = Maneuver.atNode(giant.mu, new Kepler.State(r, v), ch.burn().dt());
            D3 v2 = pe.v().add(Maneuver.dvInertial(pe, ch.burn().pro(), 0, 0));
            p2 = TransferPlanner.plan(s, giant, moon, st.t() + ch.burn().dt(), pe.r(), v2, aim2);
        }
        lines.add(String.format("%s: %.1f m/s, correction %.2f, arrive %.0f m over %s, capture %.1f (%s), on %.1f m/s %s",
                name, p1.dv(), corrDv, peArr, giant.name, Math.abs(ch.burn().pro()), ch.toNext() ? "ellipse" : "circle",
                p2.dv(), p2.ok() ? String.format("(periapsis %.0f m)", p2.peAlt()) : "FAILED"));
        if (!p2.ok()) problems.add(name + ": " + p2.note());
    }
}
