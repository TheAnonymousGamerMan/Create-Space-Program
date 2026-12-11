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
 * /spacemod test moonreturn (Dec 10): plans from a moon down to its planet (Moon -> Overworld,
 * Io -> Jupiter, Charon -> Pluto, Triton -> Neptune...), which used to be refused. For every moon:
 * the plan's first stop must be the planet itself, the plan must be found from a low orbit round
 * the moon, and an independent coast of its burn must leave the moon and come down to the aimed
 * periapsis over the planet. PASSED or the problems.
 */
public final class MoonReturnTest {
    private MoonReturnTest() {}

    private static final String[] MOONS = {"moon", "io", "europa", "ganymede", "callisto", "titan", "enceladus",
            "miranda", "ariel", "umbriel", "titania", "oberon", "triton", "charon"};

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("moonreturn").executes(MoonReturnTest::run))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            SolarSystem s = Celestial.system();
            double t0 = src.getServer().overworld().getGameTime() / 20.0;
            for (String name : MOONS) {
                SolarSystem.Body m = s.byName(name);
                if (m == null || m.parent == null) { problems.add("no body " + name); continue; }
                one(s, m, t0, lines, problems);
            }
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            SpaceMod.LOGGER.error("[moonreturn] test crashed", e);
        }
        for (String l : lines) {
            src.sendSuccess(() -> Component.literal(l), false);
            SpaceMod.LOGGER.info("[moonreturn] {}", l);
        }
        String end = problems.isEmpty() ? "Moon return test PASSED" : "Moon return test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        SpaceMod.LOGGER.info("[moonreturn] {}", end);
        return problems.isEmpty() ? 1 : 0;
    }

    private static void one(SolarSystem s, SolarSystem.Body m, double t0, List<String> lines, List<String> problems) {
        SolarSystem.Body planet = m.parent;
        if (TimeWarp.firstStop(m, planet) != planet) problems.add(m.name + ": first stop is not " + planet.name);
        // a low orbit round the moon, kept well inside its sphere of influence (Miranda's is 650 m on the 4096 world)
        double park = m.radius + Math.min(HandOff.hUp(m) + 100, 0.6 * (m.soi - m.radius));
        double aim = TimeWarp.defaultAim(planet);
        D3 rL = new D3(park, 0, 0), vL = new D3(0, 0, Math.sqrt(m.mu / park));
        long w = System.currentTimeMillis();
        TransferPlanner.Plan p = TransferPlanner.plan(s, m, planet, t0, rL, vL, aim);
        double secs = (System.currentTimeMillis() - w) / 1000.0;
        if (!p.ok()) { problems.add(m.name + " -> " + planet.name + ": " + p.note()); return; }
        // fly the burn exactly and coast independently, in short steps
        Kepler.State at = Maneuver.atNode(m.mu, new Kepler.State(rL, vL), p.nodeTime() - t0);
        D3 dv = Maneuver.dvInertial(at, p.pro(), p.nrm(), p.rad());
        SolarSystem.State st = SolarSystem.State.fromRelative(p.nodeTime(), m, m.fromLocal(at.r()), m.fromLocal(at.v().add(dv)));
        double end = st.t() + Math.max(4 * (p.arrive() - p.nodeTime()), 3600);
        while (st.ref() != planet && st.t() < end && st.relR().length() > st.ref().radius) st = s.coast(st, 20, 20, 0.05, null);
        if (st.ref() != planet) { problems.add(m.name + ": the burn doesn't leave " + m.name); return; }
        Orbit o = Orbit.of(planet.mu, planet.toLocal(st.relR()), planet.toLocal(st.relV()));
        double pe = o.rp - planet.radius;
        lines.add(String.format("%s -> %s: burn %.1f m/s, out in %s, periapsis %.0f m (aimed %.0f, coast %.0f), planned in %.1f s",
                m.name, planet.name, p.dv(), TransferPlanner.duration(p.arrive() - p.nodeTime()), p.peAlt(), aim, pe, secs));
        if (Math.abs(pe - aim) > Math.max(150, 0.3 * aim)) problems.add(String.format("%s: coast periapsis %.0f m, aimed %.0f", m.name, pe, aim));
    }
}
