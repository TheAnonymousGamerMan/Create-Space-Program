package com.spacemod.planet;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.flight.Flight;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.PlanetFrame;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.orbit.TransferPlanner;
import com.spacemod.space.HandOff;
import com.spacemod.worldgen.PlutoTerrain;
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
 * /spacemod test pluto (Dec 6): Pluto and Charon.
 *  - Pluto: round the Sun beyond Neptune with the spheres of influence apart, its orbit tilted 17.1
 *    degrees out of the planets' plane, its axis 119.6 degrees from its orbit's pole, landable (a
 *    quarter of the Overworld's circumference, 0.62 m/s^2, airless), spinning once per Charon orbit
 *    so Charon hangs still in its sky; the planner to it from the Overworld and from Mars (tilted
 *    orbits need a way out tipped out of the plane).
 *  - Charon: an eighth of the Overworld's circumference, its gravity, in Pluto's equator inside its
 *    sphere of influence, tidally locked; each is the other's big body in the sky.
 *  - Both: the solar day, a hand-off above the ground, terrain and three biomes each (Sputnik
 *    Planitia on the side away from Charon), the biome source agreeing, the ground where you stand.
 *  - All in one: Overworld -> Pluto -> capture -> Charon; plans to Charon go to Pluto first.
 * PASSED or the problems.
 */
public final class PlutoTest {
    private PlutoTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("pluto").executes(PlutoTest::run))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            check(src, lines, problems);
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            com.spacemod.SpaceMod.LOGGER.error("[pluto] test crashed", e);
        }
        for (String l : lines) {
            src.sendSuccess(() -> Component.literal(l), false);
            com.spacemod.SpaceMod.LOGGER.info("[pluto] {}", l);
        }
        String end = problems.isEmpty() ? "Pluto test PASSED" : "Pluto test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        com.spacemod.SpaceMod.LOGGER.info("[pluto] {}", end);
        return problems.isEmpty() ? 1 : 0;
    }

    private static void check(CommandSourceStack src, List<String> lines, List<String> problems) {
        SolarSystem s = Celestial.system();
        SolarSystem.Body p = s.pluto, c = s.charon, ne = s.neptune, ow = s.overworld;
        double t0 = src.getServer().overworld().getGameTime() / 20.0;
        if (p == null || c == null) { problems.add("there is no Pluto or Charon"); return; }

        // ---- Pluto's orbit and spin
        if (p.parent != s.sun) problems.add("Pluto doesn't go round the Sun");
        if (!(p.orbit.a() > ne.orbit.a())) problems.add("Pluto isn't beyond Neptune");
        double gap = p.orbit.a() - ne.orbit.a();
        if (p.soi + ne.soi >= gap) problems.add(String.format("Pluto's and Neptune's spheres of influence overlap (%.0f + %.0f vs %.0f km)", p.soi / 1000, ne.soi / 1000, gap / 1000));
        double inc = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, p.orbit.pole().dot(ow.orbit.pole())))));
        if (Math.abs(inc - SolarSystem.PLUTO_INCLINATION_DEG) > 0.3) problems.add(String.format("Pluto's orbit is tilted %.1f°, wanted %.1f°", inc, SolarSystem.PLUTO_INCLINATION_DEG));
        D3 axis = p.fromLocal(new D3(0, 1, 0));
        double obl = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, axis.dot(p.orbit.pole().negate())))));
        if (Math.abs(obl - SolarSystem.PLUTO_OBLIQUITY_DEG) > 0.5) problems.add(String.format("Pluto's axis is %.1f° from its orbit's pole, wanted %.1f°", obl, SolarSystem.PLUTO_OBLIQUITY_DEG));
        if (Math.abs(p.spinRate - c.orbit.n()) > 1e-12) problems.add("Pluto doesn't spin once per Charon orbit");
        var pd = Planets.PLUTO.dimension();
        var cd = Planets.CHARON.dimension();
        D3 c1 = Celestial.canonicalToBody(pd, c.position(t0).sub(p.position(t0)), t0).normalize();
        double later = t0 + c.orbit.period() / 3;
        D3 c2 = Celestial.canonicalToBody(pd, c.position(later).sub(p.position(later)), later).normalize();
        double still = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, c1.dot(c2)))));
        if (still > 1.0) problems.add(String.format("Charon moved %.1f° in Pluto's sky (they should face each other for ever)", still));
        if (!(c1.x() > 0.99)) problems.add("Pluto's longitude 0 doesn't face Charon");
        if (!cd.equals(Celestial.otherDimension(pd)) || !pd.equals(Celestial.otherDimension(cd))) problems.add("Pluto and Charon aren't each other's body in the sky");
        // ---- Charon's orbit
        if (c.parent != p) problems.add("Charon doesn't go round Pluto");
        if (c.orbit.a() + c.soi >= p.soi) problems.add("Charon's sphere of influence reaches out of Pluto's");
        double cinc = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, c.orbit.pole().dot(axis.negate())))));
        if (cinc > 0.5) problems.add(String.format("Charon's orbit is %.1f° out of Pluto's equator", cinc));
        D3 p1 = Celestial.canonicalToBody(cd, p.position(t0).sub(c.position(t0)), t0).normalize();
        D3 p2 = Celestial.canonicalToBody(cd, p.position(later).sub(c.position(later)), later).normalize();
        double drift = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, p1.dot(p2)))));
        if (drift > 1.0) problems.add(String.format("Charon: Pluto wandered %.1f° in its sky (not tidally locked)", drift));
        // ---- routing and the planner
        if (com.spacemod.space.TimeWarp.firstStop(ow, c) != p || com.spacemod.space.TimeWarp.firstStop(ne, c) != p || com.spacemod.space.TimeWarp.firstStop(s.sun, c) != p)
            problems.add("a plan to Charon from elsewhere doesn't go to Pluto first");
        if (com.spacemod.space.TimeWarp.firstStop(p, c) != c) problems.add("a plan from round Pluto to Charon is sent somewhere else first");
        String[] fromNames = {"Overworld", "Mars"};
        StringBuilder plans = new StringBuilder();
        for (String fn : fromNames) {
            SolarSystem.Body h = s.byName(fn);
            double park = h.radius + HandOff.hUp(h) + 100;
            TransferPlanner.Plan q = TransferPlanner.plan(s, h, p, t0, new D3(park, 0, 0), new D3(0, 0, Math.sqrt(h.mu / park)), HandOff.hUp(p) + 100);
            if (!q.ok()) problems.add("the planner can't get from " + fn + " to Pluto: " + q.note());
            plans.append(String.format("; %s -> Pluto %s", fn, q.ok() ? String.format("%.1f m/s, %.1f h", q.dv(), (q.arrive() - t0) / 3600) : "failed"));
        }
        double sp = p.radius + HandOff.hUp(p) + 100;
        TransferPlanner.Plan toC = TransferPlanner.plan(s, p, c, t0, new D3(sp, 0, 0), new D3(0, 0, Math.sqrt(p.mu / sp)), HandOff.hUp(c) + 100);
        if (!toC.ok()) problems.add("the planner can't get from a low Pluto orbit to Charon: " + toC.note());
        lines.add(String.format("Pluto: %.0f km from the Sun (sphere of influence %.1f km, %.0f km clear of Neptune's), year %.0f h, orbit tilted %.1f°, axis %.1f° from its orbit's pole, day %.2f h = Charon's orbit%s; low orbit -> Charon %s",
                p.orbit.a() / 1000, p.soi / 1000, (gap - p.soi - ne.soi) / 1000, p.orbit.period() / 3600, inc, obl, s.solarDay(p) / 3600, plans,
                toC.ok() ? String.format("%.1f m/s", toC.dv()) : "failed"));
        com.spacemod.planet.JovianTest.allInOne(s, ow, p, c, t0, lines, problems);

        // ---- the two worlds
        Planet owp = Planets.get(net.minecraft.world.level.Level.OVERWORLD);
        SolarSystem.Body[] bodies = {p, c};
        PlutoTerrain.Style[] styles = PlutoTerrain.Style.values();
        for (int k = 0; k < 2; k++) {
            SolarSystem.Body m = bodies[k];
            PlutoTerrain.Style st = styles[k];
            var dim = st.planet().dimension();
            Planet planet = Planets.round(dim);
            ServerLevel level = src.getServer().getLevel(dim);
            String n = m.name;
            if (level == null || planet == null) { problems.add(n + " has no world (dimension) in this world"); continue; }
            int wantC = owp.circumference() / (k == 0 ? 4 : 8);
            if (planet.circumference() != wantC) problems.add(String.format("%s: circumference %d, wanted %d", n, planet.circumference(), wantC));
            if (Math.abs(m.radius - planet.radius()) > 1) problems.add(String.format("%s: orbit radius %.0f vs world %.0f", n, m.radius, planet.radius()));
            double g = Flight.gravity(level), want = m.surfaceGravity;
            if (Math.abs(g - want) > 0.02) problems.add(String.format("%s: ship gravity %.2f, wanted %.2f", n, g, want));
            if (Math.abs(planet.gravity() * SolarSystem.OVERWORLD_GRAVITY - want) > 0.01) problems.add(n + ": players' gravity doesn't match");
            PlanetFrame pf = Flight.frame(level);
            if (pf != null && Math.abs(pf.mu - m.mu) > 1e-3 * m.mu) problems.add(n + ": the world pulls with another GM than the orbit");
            // the solar day: the Sun back at the same hour angle (the axes are turned over: the Sun goes
            // round the other way; skipped while the Sun stands near a pole)
            double day = s.solarDay(m);
            D3 a1 = Celestial.sunBody(dim, t0), a2 = Celestial.sunBody(dim, t0 + day);
            double sunLat = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, a1.normalize().y()))));
            String dayNote;
            if (Math.abs(sunLat) < 55) {
                double hour = Math.toDegrees(Math.atan2(a2.z(), a2.x()) - Math.atan2(a1.z(), a1.x()));
                hour = ((hour % 360) + 540) % 360 - 180;
                double axisTilt = Math.acos(Math.min(1, Math.abs(m.fromLocal(new D3(0, 1, 0)).y())));
                double eot = Math.toDegrees(2.5 * Math.pow(Math.tan(axisTilt / 2), 2) * p.orbit.n() * day / Math.max(0.2, Math.cos(Math.toRadians(sunLat)))) + 0.3;
                if (Math.abs(hour) > eot) problems.add(String.format("%s: the Sun is %.1f° off its hour angle after one solar day (allowed %.1f°)", n, hour, eot));
                dayNote = String.format("hour angle back within %.2f°", Math.abs(hour));
            } else dayNote = String.format("not checked (the Sun %.0f° from the equator)", sunLat);
            Atmosphere.Air mair = Atmosphere.of(dim);
            if (Planets.hasAir(dim) || mair.any()) problems.add(n + " has air (it shouldn't)");
            if (!Planets.dry(dim)) problems.add(n + " has seas on its globe (it should be dry)");
            if (!dim.equals(HandOff.dimensionOf(m))) problems.add("ships can't come down to " + n);
            double R = planet.radius();
            int samples = 6000;
            double lo = 1e9, hi = -1e9;
            java.util.Map<String, Integer> share = new java.util.TreeMap<>();
            double golden = Math.PI * (3 - Math.sqrt(5));
            for (int i = 0; i < samples; i++) {
                double y = 1 - 2 * (i + 0.5) / samples, r = Math.sqrt(1 - y * y), th = golden * i;
                double px = r * Math.cos(th), pz = r * Math.sin(th);
                double h = PlutoTerrain.relief(st, px, y, pz, R);
                lo = Math.min(lo, h);
                hi = Math.max(hi, h);
                share.merge(PlutoTerrain.biomeName(st, PlutoTerrain.climate(st, px, y, pz, R)), 1, Integer::sum);
            }
            if (lo < -60 || hi > 160) problems.add(String.format("%s: terrain %.0f..%.0f leaves -60..160", n, lo, hi));
            if (HandOff.hDown(m) <= hi + 30) problems.add(n + ": the hand-off is too close to its highest ground");
            StringBuilder mix = new StringBuilder();
            for (var e : share.entrySet()) mix.append(String.format(" %s %.1f%%", e.getKey(), 100.0 * e.getValue() / samples));
            if (share.size() < 3) problems.add(n + " is missing a biome:" + mix);
            if (k == 0) {
                double[] sc = PlutoTerrain.SPUTNIK;
                if (PlutoTerrain.climate(st, sc[0], sc[1], sc[2], R) < 0.5) problems.add("Sputnik Planitia's middle isn't Sputnik");
                if (!(sc[0] < -0.8)) problems.add("Sputnik Planitia isn't on the side away from Charon");
            }
            var gen = level.getChunkSource().getGenerator();
            var sampler = level.getChunkSource().randomState().sampler();
            int wrong = 0, checked = 0;
            java.util.Random rnd = new java.util.Random(k * 41 + 3);
            for (int i = 0; i < 200; i++) {
                int bx = (rnd.nextInt(planet.circumference()) - planet.circumference() / 2) & ~3, bz = (rnd.nextInt(planet.circumference()) - planet.circumference() / 2) & ~3;
                String got = gen.getBiomeSource().getNoiseBiome(QuartPos.fromBlock(bx), QuartPos.fromBlock(64), QuartPos.fromBlock(bz), sampler)
                        .unwrapKey().map(x -> x.location().getPath()).orElse("?");
                String w = PlutoTerrain.biomeName(st, st.climate.compute(new DensityFunction.SinglePointContext(bx, 64, bz)));
                checked++;
                if (!got.equals(w)) wrong++;
            }
            if (wrong > checked * 0.03) problems.add(String.format("%s: the biome source disagrees with the terrain at %d of %d places", n, wrong, checked));
            lines.add(String.format("%s: radius %.0f, %.2f m/s², %s, day %.2f h (%s); terrain %.0f..%.0f;%s",
                    n, R, g, k == 0 ? "round the Sun" : String.format("%.1f km from Pluto (sphere of influence %.2f km), round in %.2f h", c.orbit.a() / 1000, c.soi / 1000, c.orbit.period() / 3600),
                    day / 3600, dayNote, lo, hi, mix));
            ServerPlayer pl = src.getPlayer();
            if (pl != null && pl.level() == level && level.hasChunkAt(pl.blockPosition())) {
                int x = pl.getBlockX(), z = pl.getBlockZ();
                int ground = level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) - 1;
                double wantY = PlutoTerrain.height(st, x, z);
                if (Math.abs(ground - wantY) > 3) problems.add(String.format("%s: ground under you at Y %d, the terrain says %.1f", n, ground, wantY));
                lines.add(String.format("  here: ground Y %d (terrain %.1f), %s, block %s", ground, wantY,
                        level.getBiome(pl.blockPosition()).unwrapKey().map(x2 -> x2.location().getPath()).orElse("?"),
                        level.getBlockState(new BlockPos(x, ground, z)).getBlock().getName().getString()));
            }
        }
    }
}
