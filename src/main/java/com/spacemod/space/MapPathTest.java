package com.spacemod.space;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.SpaceMod;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.Maneuver;
import com.spacemod.orbit.Orbit;
import com.spacemod.orbit.PatchedConics;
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
 * /spacemod test mappath (Dec 10): the orbit map follows your planned path across every sphere of
 * influence as far as it goes (it stopped 12 h after the node, so trips to the giants or Pluto ended
 * half way). For a few trips: plan, then predict the path after the burn as the map does
 * (PatchedConics, 400 h once it leaves home, 6 legs); the path must reach the target's sphere of
 * influence, with a periapsis there close to the plan's, run on unbroken into each body it meets,
 * and be quick enough to redo several times a second. PASSED or the problems.
 */
public final class MapPathTest {
    private MapPathTest() {}

    private static final String[][] TRIPS = {{"overworld", "mars"}, {"overworld", "jupiter"}, {"saturn", "uranus"}, {"pluto", "overworld"}, {"io", "jupiter"}};

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("mappath").executes(MapPathTest::run))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            SolarSystem s = Celestial.system();
            double t0 = src.getServer().overworld().getGameTime() / 20.0;
            for (String[] tr : TRIPS) trip(s, s.byName(tr[0]), s.byName(tr[1]), t0, lines, problems);
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            SpaceMod.LOGGER.error("[mappath] test crashed", e);
        }
        for (String l : lines) {
            src.sendSuccess(() -> Component.literal(l), false);
            SpaceMod.LOGGER.info("[mappath] {}", l);
        }
        String end = problems.isEmpty() ? "Map path test PASSED" : "Map path test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        SpaceMod.LOGGER.info("[mappath] {}", end);
        return problems.isEmpty() ? 1 : 0;
    }

    private static void trip(SolarSystem s, SolarSystem.Body home, SolarSystem.Body target, double t0, List<String> lines, List<String> problems) {
        String name = home.name + " -> " + target.name;
        double aim = TimeWarp.defaultAim(target);
        double park = home.radius + Math.min(TimeWarp.defaultAim(home), 0.6 * (home.soi - home.radius));
        D3 rL = new D3(park, 0, 0), vL = new D3(0, 0, Math.sqrt(home.mu / park));
        TransferPlanner.Plan p = TransferPlanner.plan(s, home, target, t0, rL, vL, aim);
        if (!p.ok()) { problems.add(name + ": no plan (" + p.note() + ")"); return; }
        Kepler.State at = Maneuver.atNode(home.mu, new Kepler.State(rL, vL), p.nodeTime() - t0);
        D3 v2 = at.v().add(Maneuver.dvInertial(at, p.pro(), p.nrm(), p.rad()));
        Orbit post = Orbit.of(home.mu, at.r(), v2);
        boolean leaves = home.parent == null || !post.closed() || post.ra > home.soi;
        double horizon = leaves ? PatchedConics.OUTER_MAX : Math.min(43200.0, Math.max(60.0, 6 * post.period()));
        long w = System.nanoTime();
        List<PatchedConics.Patch> legs = PatchedConics.predict(s, home, p.nodeTime(), at.r(), v2, horizon, 6);
        double ms = (System.nanoTime() - w) / 1e6;
        StringBuilder sb = new StringBuilder();
        PatchedConics.Patch there = null;
        int pts = 0;
        for (PatchedConics.Patch l : legs) {
            pts += l.points().size();
            sb.append(sb.length() == 0 ? "" : " -> ").append(l.ref().name);
            if (there == null && l.ref() == target) there = l;
        }
        // the periapsis there (when the leg has one; a planet reached from its moon comes straight down)
        String pe = there == null ? "-" : Double.isNaN(there.pe()) ? "n/a" : String.format("%.0f m", there.pe());
        lines.add(String.format("%s: %s (%d points, %.1f ms); periapsis at %s %s, plan %.0f m, %s after the node",
                name, sb, pts, ms, target.name, pe, p.peAlt(), TransferPlanner.duration(p.arrive() - p.nodeTime())));
        // the line runs on unbroken into each body it meets (Dec 10: after the leg round the Sun the
        // leg round Saturn was drawn off its end by how far Jupiter moves in 10 h)
        for (int i = 1; i < legs.size(); i++) {
            if (legs.get(i - 1).end() != PatchedConics.End.ENCOUNTER) continue;
            List<D3> pa = legs.get(i - 1).points(), pb = legs.get(i).points();
            if (pa.isEmpty() || pb.isEmpty()) continue;
            double gap = pa.get(pa.size() - 1).sub(pb.get(0)).length();
            if (gap > 0.01 * legs.get(i).ref().soi + 1)
                problems.add(String.format("%s: the path jumps %.0f m going into %s", name, gap, legs.get(i).ref().name));
        }
        if (there == null) problems.add(name + ": the map's path doesn't reach " + target.name);
        else if (!Double.isNaN(there.pe()) && Math.abs(there.pe() - p.peAlt()) > Math.max(300, 0.5 * p.peAlt()))
            problems.add(String.format("%s: the map's periapsis %.0f m, the plan's %.0f m", name, there.pe(), p.peAlt()));
        if (ms > 100) problems.add(String.format("%s: the path took %.0f ms to work out", name, ms));
    }
}
