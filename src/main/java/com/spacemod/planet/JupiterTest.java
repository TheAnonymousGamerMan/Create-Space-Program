package com.spacemod.planet;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.orbit.TransferPlanner;
import com.spacemod.space.HandOff;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * /spacemod test jupiter (Dec 6): the gas giant you orbit but can't land on. Checks its size and
 * mass (a tenth of the Sun's, 2.5 times the Overworld's size), its orbit (no sphere of influence
 * overlapping another planet's, its year, a transfer window whose Hohmann coast reaches it, and the
 * planner from a low Overworld orbit), that it has no dimension to come down to, its air (thick
 * at the cloud tops, gone below where time warp stops), the pressure that pushes ships back out
 * (the rule, and a ship diving straight in never reaching the cloud tops), its cloud colours (pale
 * zones, darker belts, the red spot, grey poles) and how big it looks from the other planets.
 * PASSED or the problems.
 */
public final class JupiterTest {
    private JupiterTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("jupiter").executes(JupiterTest::run))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            check(Celestial.system(), src.getServer().overworld().getGameTime() / 20.0, lines, problems);
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            com.spacemod.SpaceMod.LOGGER.error("[jupiter] test crashed", e);
        }
        for (String l : lines) {
            src.sendSuccess(() -> Component.literal(l), false);
            com.spacemod.SpaceMod.LOGGER.info("[jupiter] {}", l);
        }
        String end = problems.isEmpty() ? "Jupiter test PASSED" : "Jupiter test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        com.spacemod.SpaceMod.LOGGER.info("[jupiter] {}", end);
        return problems.isEmpty() ? 1 : 0;
    }

    static void check(SolarSystem s, double t0, List<String> lines, List<String> problems) {
        SolarSystem.Body j = s.jupiter, e = s.overworld;
        if (j == null) { problems.add("no Jupiter in the solar system"); return; }

        // ---- size and mass
        double g = j.mu / (j.radius * j.radius);
        if (j.mu > 0.1 * s.sun.mu * (1 + 1e-9)) problems.add("Jupiter is heavier than a tenth of the Sun (the Sun must stay the fixed centre)");
        if (Math.abs(j.radius / e.radius - SolarSystem.JUPITER_RADIUS_RATIO) > 1e-9) problems.add("Jupiter isn't 2.5 times the Overworld's size");
        if (j.parent != s.sun) problems.add("Jupiter doesn't go round the Sun");
        lines.add(String.format("Jupiter: radius %.0f m (Overworld %.0f), GM %.3g (%.0f%% of the Sun's), %.2f m/s² at the cloud tops (%.2f g)",
                j.radius, e.radius, j.mu, 100 * j.mu / s.sun.mu, g, g / SolarSystem.OVERWORLD_GRAVITY));

        // ---- orbit
        for (SolarSystem.Body o : s.bodies()) {
            if (o == j || o.parent != s.sun) continue;
            if (j.soi + o.soi >= Math.abs(j.orbit.a() - o.orbit.a())) problems.add("Jupiter's and " + o.name + "'s spheres of influence overlap");
        }
        if (s.soiAt(j.position(t0), t0) != j) problems.add("Jupiter's centre isn't in its own sphere of influence");
        double[] w = s.nextHohmann(e, j, t0);
        double mu = s.sun.mu, r1 = e.orbit.a(), r2 = j.orbit.a();
        double vT = Math.sqrt(mu * (2 / r1 - 2 / (r1 + r2)));
        Kepler.State arr = Kepler.propagate(mu, e.position(w[0]), e.velocity(w[0]).normalize().scale(vT), w[1]);
        double miss = arr.r().sub(j.position(w[0] + w[1])).length();
        if (miss > 0.5 * j.soi) problems.add(String.format("a transfer from the window misses Jupiter by %.0f km", miss / 1000));
        lines.add(String.format("Orbit: %.0f km from the Sun (%.0f× the Overworld's), year %.1f h (%.1f Overworld years), sphere of influence %.0f km; next window in %.0f min, Hohmann %.1f h",
                j.orbit.a() / 1000, j.orbit.a() / e.orbit.a(), j.orbit.period() / 3600, j.orbit.period() / e.orbit.period(), j.soi / 1000,
                (w[0] - t0) / 60, w[1] / 3600));
        double park = e.radius + HandOff.hUp(e) + 100, aim = HandOff.hUp(j) + 100;
        TransferPlanner.Plan plan = TransferPlanner.plan(s, e, j, t0, new D3(park, 0, 0), new D3(0, 0, Math.sqrt(e.mu / park)), aim);
        if (!plan.ok()) problems.add("the planner can't get from a low Overworld orbit to Jupiter: " + plan.note());
        else lines.add(String.format("Planner from a %.0f m Overworld orbit: %.1f m/s, there in %.1f h, aimed %.0f m above the cloud tops",
                park - e.radius, plan.dv(), (plan.arrive() - t0) / 3600, aim));

        // ---- no dimension
        if (HandOff.dimensionOf(j) != null || Planets.dimensionNamed(j.name) != null) problems.add("Jupiter has a dimension to come down to (it shouldn't)");

        // ---- air and the warp floor
        Atmosphere.Air air = Atmosphere.of(j.name), ow = Atmosphere.of("Overworld");
        if (!air.any()) problems.add("Jupiter has no air");
        if (!(air.density(0) > ow.density(0))) problems.add("Jupiter's air isn't thicker than the Overworld's at the bottom");
        double warpFloor = HandOff.hDown(j) + 20;
        if (!(warpFloor > air.ceiling())) problems.add("time warp would run inside Jupiter's air");
        if (!(GasGiant.PUSH_ALT < 0.5 * air.ceiling())) problems.add("the push-back height isn't well inside the air");
        lines.add(String.format("Air: %.3f at the cloud tops (Overworld %.3f), %.4f at 300 m, none above %.0f m; warp stops at %.0f m; pushed back below %.0f m",
                air.density(0), ow.density(0), air.density(300), air.ceiling(), warpFloor, GasGiant.PUSH_ALT));

        // ---- the push-back rule
        if (GasGiant.pushedRadialSpeed(200, -30) != -30) problems.add("a ship above the push-back height was pushed");
        if (!(GasGiant.pushedRadialSpeed(30, -20) >= 7 - 1e-9)) problems.add("a diving ship wasn't turned round");
        if (!(GasGiant.pushedRadialSpeed(-10, -5) >= 5 - 1e-9)) problems.add("a ship under the cloud tops wasn't pushed out hard enough");
        if (!(GasGiant.pushedRadialSpeed(59, 2) >= 1)) problems.add("a ship leaving slowly was slowed");
        // a dive straight down from 1000 m at 40 m/s, 20 ticks a second, with gravity, drag and the push
        double h = 1000, vr = -40, lowest = h, mass = 2000, area = 30;
        for (int k = 0; k < 20 * 300; k++) {
            double dt = 0.05, r = j.radius + h;
            vr -= j.mu / (r * r) * dt;
            double f = Atmosphere.fraction(air.density(h), area, mass, Math.abs(vr), dt);
            vr -= f * vr;
            vr = GasGiant.pushedRadialSpeed(h, vr);
            h += vr * dt;
            lowest = Math.min(lowest, h);
        }
        if (lowest < 0) problems.add(String.format("a dive reached %.0f m under the cloud tops", -lowest));
        lines.add(String.format("A dive from 1000 m at 40 m/s: lowest %.0f m above the cloud tops", lowest));

        // ---- the clouds
        int zone = GasGiant.colour(0, 0.3), belt = GasGiant.colour(Math.toRadians(10.5), 0.3), pole = GasGiant.colour(Math.toRadians(80), 1.0);
        int spot = GasGiant.colour(Math.toRadians(-22), Math.toRadians(-60));
        if (!(lum(zone) > lum(belt) + 20)) problems.add("the equatorial zone isn't paler than the belt beside it");
        if (!((spot >> 16 & 0xFF) > (spot >> 8 & 0xFF) + 60)) problems.add("the Great Red Spot isn't red");
        int pr = pole >> 16 & 0xFF, pg = pole >> 8 & 0xFF, pb = pole & 0xFF;
        if (Math.max(pr, Math.max(pg, pb)) - Math.min(pr, Math.min(pg, pb)) > 30) problems.add("the poles aren't greyish");
        lines.add(String.format("Clouds: zone %06X, belt %06X, red spot %06X, pole %06X", zone, belt, spot, pole));

        // ---- how big it looks
        StringBuilder sizes = new StringBuilder("Seen from:");
        for (SolarSystem.Body o : s.bodies()) {
            if (o == j || o == s.sun || o.parent == null) continue;
            double near = Math.abs(j.orbit.a() - (o.parent == s.sun ? o.orbit.a() : o.parent.orbit.a()));
            double far = j.orbit.a() + (o.parent == s.sun ? o.orbit.a() : o.parent.orbit.a());
            sizes.append(String.format(" %s %.2f–%.2f°", o.name, Math.toDegrees(2 * Math.asin(j.radius / far)), Math.toDegrees(2 * Math.asin(j.radius / near))));
        }
        lines.add(sizes.toString());
    }

    private static double lum(int c) {
        return 0.3 * (c >> 16 & 0xFF) + 0.59 * (c >> 8 & 0xFF) + 0.11 * (c & 0xFF);
    }
}
