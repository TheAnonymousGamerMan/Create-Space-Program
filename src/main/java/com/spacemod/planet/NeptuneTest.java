package com.spacemod.planet;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.flight.Flight;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.PlanetFrame;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.orbit.TransferPlanner;
import com.spacemod.space.HandOff;
import com.spacemod.worldgen.TritonTerrain;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * /spacemod test neptune (Dec 6): Neptune, its rings and Triton.
 *  - Neptune: a little smaller than Uranus (0.39 of Jupiter's radius) and a little heavier, beyond
 *    Uranus with the spheres of influence apart, its axis tilted 28.3 degrees, no dimension (orbit
 *    only) with the gas giants' air and push-back, deep blue clouds with a darker Great Dark Spot
 *    and white clouds, the planner to it from the Overworld.
 *  - Rings: faint, in its equator, between 1.64 and 2.58 radii, the Adams ring's arcs bright and the
 *    rest of it faint, every ring caught by the drawing samples.
 *  - Triton as a world: round, half the Overworld's circumference, its gravity, round Neptune
 *    backwards (157 degrees from its equator) inside its sphere of influence and clear of the rings,
 *    tidally locked, the solar day, airless and dry, a hand-off above the ground, terrain and three
 *    biomes, geyser vents on the cap, the biome source agreeing, the planner from a low Neptune
 *    orbit, the ground where you stand.
 *  - All in one: Overworld -> Neptune -> capture -> Triton; plans to Triton go to Neptune first.
 * PASSED or the problems.
 */
public final class NeptuneTest {
    private NeptuneTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("neptune").executes(NeptuneTest::run))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            check(src, lines, problems);
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            com.spacemod.SpaceMod.LOGGER.error("[neptune] test crashed", e);
        }
        for (String l : lines) {
            src.sendSuccess(() -> Component.literal(l), false);
            com.spacemod.SpaceMod.LOGGER.info("[neptune] {}", l);
        }
        String end = problems.isEmpty() ? "Neptune test PASSED" : "Neptune test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        com.spacemod.SpaceMod.LOGGER.info("[neptune] {}", end);
        return problems.isEmpty() ? 1 : 0;
    }

    private static void check(CommandSourceStack src, List<String> lines, List<String> problems) {
        SolarSystem s = Celestial.system();
        SolarSystem.Body ne = s.neptune, u = s.uranus, j = s.jupiter, tr = s.triton;
        double t0 = src.getServer().overworld().getGameTime() / 20.0;

        // ---- Neptune
        if (ne == null || tr == null) { problems.add("there is no Neptune or Triton"); return; }
        if (!(ne.radius < u.radius && Math.abs(ne.radius / j.radius - 0.39) < 0.01))
            problems.add(String.format("Neptune's radius %.0f isn't 0.39 of Jupiter's %.0f (and under Uranus's %.0f)", ne.radius, j.radius, u.radius));
        if (!(ne.mu > u.mu)) problems.add("Neptune isn't heavier than Uranus");
        if (ne.parent != s.sun) problems.add("Neptune doesn't go round the Sun");
        if (!(ne.orbit.a() > u.orbit.a())) problems.add("Neptune isn't beyond Uranus");
        double gap = ne.orbit.a() - u.orbit.a();
        if (ne.soi + u.soi >= gap) problems.add(String.format("Neptune's and Uranus's spheres of influence overlap (%.0f + %.0f vs %.0f km)", ne.soi / 1000, u.soi / 1000, gap / 1000));
        D3 pole = ne.fromLocal(new D3(0, 1, 0));
        double tilt = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, pole.dot(new D3(0, 1, 0))))));
        if (Math.abs(tilt - SolarSystem.NEPTUNE_TILT_DEG) > 0.5) problems.add(String.format("Neptune's axis is tilted %.1f°, wanted %.1f°", tilt, SolarSystem.NEPTUNE_TILT_DEG));
        if (HandOff.dimensionOf(ne) != null) problems.add("Neptune has a dimension (it should be orbit only)");
        if (!GasGiant.is(ne) || !GasGiant.ringed(ne)) problems.add("Neptune isn't treated as a ringed gas giant");
        Atmosphere.Air air = Atmosphere.of(ne.name);
        if (!air.any() || air.ceiling() >= HandOff.hUp(ne)) problems.add("Neptune's air is missing or reaches past its warp floor");
        int eq = GasGiant.colour(ne.name, 0, 0.5), spot = GasGiant.colour(ne.name, Math.toRadians(-22), 0.9);
        if (!((eq & 0xFF) > (eq >> 16 & 0xFF) + 80)) problems.add(String.format("Neptune's clouds aren't deep blue (#%06X)", eq));
        if (!(lum(spot) < lum(eq) - 20)) problems.add("the Great Dark Spot isn't darker than the clouds round it");
        if (eq == GasGiant.colour(u.name, 0, 0.5)) problems.add("Neptune's and Uranus's textures are the same");
        // ---- rings
        double ri = GasGiant.ringInner(ne), ro = GasGiant.ringOuter(ne);
        float[] arc = GasGiant.ring(ne.name, 2.541, Math.toRadians(33)), adams = GasGiant.ring(ne.name, 2.541, Math.toRadians(180)),
                leVerrier = GasGiant.ring(ne.name, 2.148), galle = GasGiant.ring(ne.name, 1.72), gapR = GasGiant.ring(ne.name, 1.95),
                inside = GasGiant.ring(ne.name, 1.5), outside = GasGiant.ring(ne.name, 2.7);
        if (!(arc[3] > 0.6 && adams[3] > 0.15 && adams[3] < 0.4 && leVerrier[3] > 0.15 && galle[3] < 0.1 && galle[3] > 0.02
                && gapR[3] == 0 && inside[3] == 0 && outside[3] == 0))
            problems.add(String.format("Neptune's ring opacities wrong: arc %.2f, Adams %.2f, Le Verrier %.2f, Galle %.2f, gap %.2f, inside %.2f, outside %.2f",
                    arc[3], adams[3], leVerrier[3], galle[3], gapR[3], inside[3], outside[3]));
        double[] rows = GasGiant.ringSamples(ne, 72);
        int seen = 0;
        for (double c : new double[]{1.72, 2.148, 2.25, 2.31, 2.541}) {
            for (double r : rows) if (Math.abs(r - c) < 0.01 && GasGiant.ring(ne.name, r)[3] > 0.02) { seen++; break; }
        }
        if (seen != 5) problems.add("only " + seen + " of Neptune's 5 rings are drawn");
        for (int i = 1; i < rows.length; i++) if (!(rows[i] > rows[i - 1])) { problems.add("Neptune's ring rows aren't in order"); break; }
        D3[] rp = GasGiant.ringPlane(ne);
        if (Math.abs(rp[0].dot(pole)) > 1e-9 || Math.abs(rp[1].dot(pole)) > 1e-9) problems.add("the rings aren't in Neptune's equator");
        // ---- routing and the planner to Neptune
        if (com.spacemod.space.TimeWarp.firstStop(s.overworld, tr) != ne || com.spacemod.space.TimeWarp.firstStop(u, tr) != ne || com.spacemod.space.TimeWarp.firstStop(s.sun, tr) != ne)
            problems.add("a plan to Triton from elsewhere doesn't go to Neptune first");
        if (com.spacemod.space.TimeWarp.firstStop(ne, tr) != tr) problems.add("a plan from round Neptune to Triton is sent somewhere else first");
        SolarSystem.Body ow = s.overworld;
        double park = ow.radius + HandOff.hUp(ow) + 100;
        TransferPlanner.Plan toN = TransferPlanner.plan(s, ow, ne, t0, new D3(park, 0, 0), new D3(0, 0, Math.sqrt(ow.mu / park)), HandOff.hUp(ne) + 100);
        if (!toN.ok()) problems.add("the planner can't get from the Overworld to Neptune: " + toN.note());
        lines.add(String.format("Neptune: radius %.0f (Uranus %.0f, Jupiter %.0f), %.2f m/s² at the cloud tops, %.0f km from the Sun (sphere of influence %.0f km, %.0f km clear of Uranus's), year %.0f h, tilt %.1f°; Overworld -> Neptune %s",
                ne.radius, u.radius, j.radius, ne.surfaceGravity, ne.orbit.a() / 1000, ne.soi / 1000, (gap - ne.soi - u.soi) / 1000, ne.orbit.period() / 3600, tilt,
                toN.ok() ? String.format("%.1f m/s, %.1f h", toN.dv(), (toN.arrive() - t0) / 3600) : "failed"));
        lines.add(String.format("Rings: %.0f..%.0f m from Neptune's centre; opacity Adams arcs %.2f, Adams %.2f, Le Verrier %.2f, Galle %.2f", ri * ne.radius, ro * ne.radius,
                arc[3], adams[3], leVerrier[3], galle[3]));
        com.spacemod.planet.JovianTest.allInOne(s, ow, ne, tr, t0, lines, problems);

        // ---- Triton as a world
        Planet owp = Planets.get(net.minecraft.world.level.Level.OVERWORLD);
        var dim = Planets.TRITON.dimension();
        Planet planet = Planets.round(dim);
        ServerLevel level = src.getServer().getLevel(dim);
        String n = tr.name;
        if (level == null || planet == null) { problems.add("Triton has no world (dimension) in this world"); return; }
        int wantC = owp.circumference() / 2;
        if (planet.circumference() != wantC) problems.add(String.format("Triton: circumference %d, wanted %d", planet.circumference(), wantC));
        if (Math.abs(tr.radius - planet.radius()) > 1) problems.add(String.format("Triton: orbit radius %.0f vs world %.0f", tr.radius, planet.radius()));
        double g = Flight.gravity(level), want = tr.surfaceGravity;
        if (Math.abs(want - SolarSystem.TRITON_GRAVITY) > 1e-9) problems.add("Triton's orbit gravity isn't its real 0.78 m/s²");
        if (Math.abs(g - want) > 0.02) problems.add(String.format("Triton: ship gravity %.2f, wanted %.2f", g, want));
        if (Math.abs(planet.gravity() * SolarSystem.OVERWORLD_GRAVITY - want) > 0.01) problems.add("Triton: players' gravity doesn't match");
        PlanetFrame pf = Flight.frame(level);
        if (pf != null && Math.abs(pf.mu - tr.mu) > 1e-3 * tr.mu) problems.add("Triton: the world pulls with another GM than the orbit");
        if (tr.parent != ne) problems.add("Triton doesn't go round Neptune");
        if (tr.orbit.a() + tr.soi >= ne.soi) problems.add("Triton's sphere of influence reaches out of Neptune's");
        if (tr.orbit.a() - tr.soi < ro * ne.radius) problems.add("Triton's sphere of influence reaches into the rings");
        double inc = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, tr.orbit.pole().dot(pole.negate())))));
        if (Math.abs(inc - SolarSystem.TRITON_INCLINATION_DEG) > 0.5) problems.add(String.format("Triton's orbit is tipped %.1f° from Neptune's equator, wanted %.1f° (backwards)", inc, SolarSystem.TRITON_INCLINATION_DEG));
        // backwards: its orbit turns against Neptune's spin
        if (!(tr.orbit.pole().dot(pole.negate()) < 0)) problems.add("Triton doesn't go round backwards");
        D3 s1 = Celestial.canonicalToBody(dim, ne.position(t0).sub(tr.position(t0)), t0).normalize();
        double later = t0 + tr.orbit.period() / 3;
        D3 s2 = Celestial.canonicalToBody(dim, ne.position(later).sub(tr.position(later)), later).normalize();
        double drift = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, s1.dot(s2)))));
        if (drift > 1.0) problems.add(String.format("Triton: Neptune wandered %.1f° in its sky (not tidally locked)", drift));
        double day = s.solarDay(tr);
        D3 a1 = Celestial.sunBody(dim, t0), a2 = Celestial.sunBody(dim, t0 + day);
        double sunLat = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, a1.normalize().y()))));
        String dayNote;
        if (Math.abs(sunLat) < 55) {
            double hour = Math.toDegrees(Math.atan2(a2.z(), a2.x()) - Math.atan2(a1.z(), a1.x()));
            hour = ((hour % 360) + 540) % 360 - 180;
            double axisTilt = Math.acos(Math.min(1, Math.abs(tr.fromLocal(new D3(0, 1, 0)).y())));
            double eot = Math.toDegrees(2.5 * Math.pow(Math.tan(axisTilt / 2), 2) * ne.orbit.n() * day / Math.max(0.2, Math.cos(Math.toRadians(sunLat)))) + 0.3;
            if (Math.abs(hour) > eot) problems.add(String.format("Triton: the Sun is %.1f° off its hour angle after one solar day (allowed %.1f°)", hour, eot));
            dayNote = String.format("hour angle back within %.2f°", Math.abs(hour));
        } else dayNote = String.format("not checked (the Sun %.0f° from the equator)", sunLat);
        Atmosphere.Air mair = Atmosphere.of(dim);
        if (Planets.hasAir(dim) || mair.any()) problems.add("Triton has air (it shouldn't)");
        if (!Planets.dry(dim)) problems.add("Triton has seas on its globe (it should be dry)");
        if (!dim.equals(HandOff.dimensionOf(tr))) problems.add("ships can't come down to Triton");
        double R = planet.radius();
        int samples = 6000;
        double lo = 1e9, hi = -1e9;
        java.util.Map<String, Integer> share = new java.util.TreeMap<>();
        double golden = Math.PI * (3 - Math.sqrt(5));
        for (int i = 0; i < samples; i++) {
            double y = 1 - 2 * (i + 0.5) / samples, r = Math.sqrt(1 - y * y), th = golden * i;
            double px = r * Math.cos(th), pz = r * Math.sin(th);
            double h = TritonTerrain.relief(px, y, pz, R);
            lo = Math.min(lo, h);
            hi = Math.max(hi, h);
            share.merge(TritonTerrain.biomeName(TritonTerrain.climate(px, y, pz, R)), 1, Integer::sum);
        }
        if (lo < -60 || hi > 160) problems.add(String.format("Triton: terrain %.0f..%.0f leaves -60..160", lo, hi));
        if (HandOff.hDown(tr) <= hi + 30) problems.add("Triton: the hand-off is too close to its highest ground");
        StringBuilder mix = new StringBuilder();
        for (var e : share.entrySet()) mix.append(String.format(" %s %.1f%%", e.getKey(), 100.0 * e.getValue() / samples));
        if (share.size() < 3) problems.add("Triton is missing a biome:" + mix);
        int offCap = 0;
        List<double[]> vents = TritonTerrain.vents();
        for (double[] v : vents) if (TritonTerrain.cap(v[0], v[1], v[2], R) < 0.9) offCap++;
        if (vents.isEmpty() || offCap > 0) problems.add(String.format("Triton: %d geyser vents, %d off the polar cap", vents.size(), offCap));
        var gen = level.getChunkSource().getGenerator();
        var sampler = level.getChunkSource().randomState().sampler();
        int wrong = 0, checked = 0;
        java.util.Random rnd = new java.util.Random(91);
        for (int i = 0; i < 200; i++) {
            int bx = (rnd.nextInt(planet.circumference()) - planet.circumference() / 2) & ~3, bz = (rnd.nextInt(planet.circumference()) - planet.circumference() / 2) & ~3;
            String got = gen.getBiomeSource().getNoiseBiome(QuartPos.fromBlock(bx), QuartPos.fromBlock(64), QuartPos.fromBlock(bz), sampler)
                    .unwrapKey().map(x -> x.location().getPath()).orElse("?");
            String w = TritonTerrain.biomeName(TritonTerrain.CLIMATE.compute(new DensityFunction.SinglePointContext(bx, 64, bz)));
            checked++;
            if (!got.equals(w)) wrong++;
        }
        if (wrong > checked * 0.03) problems.add(String.format("Triton: the biome source disagrees with the terrain at %d of %d places", wrong, checked));
        double sp = ne.radius + HandOff.hUp(ne) + 100;
        TransferPlanner.Plan plan = TransferPlanner.plan(s, ne, tr, t0, new D3(sp, 0, 0), new D3(0, 0, Math.sqrt(ne.mu / sp)), HandOff.hUp(tr) + 100);
        if (!plan.ok()) problems.add("the planner can't get from a low Neptune orbit to Triton: " + plan.note());
        lines.add(String.format("Triton: radius %.0f, %.2f m/s², %.0f km from Neptune (sphere of influence %.1f km), tipped %.1f° (backwards), round in %.1f h, day %.1f h (%s); terrain %.0f..%.0f;%s; %d geyser vents; planner %s",
                R, g, tr.orbit.a() / 1000, tr.soi / 1000, inc, tr.orbit.period() / 3600, day / 3600, dayNote, lo, hi, mix, vents.size(),
                plan.ok() ? String.format("%.1f m/s", plan.dv()) : "failed"));
        ServerPlayer p = src.getPlayer();
        if (p != null && p.level() == level && level.hasChunkAt(p.blockPosition())) {
            int x = p.getBlockX(), z = p.getBlockZ();
            int ground = level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) - 1;
            double wantY = TritonTerrain.height(x, z);
            if (Math.abs(ground - wantY) > 3) problems.add(String.format("Triton: ground under you at Y %d, the terrain says %.1f", ground, wantY));
            lines.add(String.format("  here: ground Y %d (terrain %.1f), %s, block %s", ground, wantY,
                    level.getBiome(p.blockPosition()).unwrapKey().map(x2 -> x2.location().getPath()).orElse("?"),
                    level.getBlockState(new BlockPos(x, ground, z)).getBlock().getName().getString()));
        }
    }

    private static double lum(int rgb) {
        return 0.3 * (rgb >> 16 & 0xFF) + 0.59 * (rgb >> 8 & 0xFF) + 0.11 * (rgb & 0xFF);
    }
}
