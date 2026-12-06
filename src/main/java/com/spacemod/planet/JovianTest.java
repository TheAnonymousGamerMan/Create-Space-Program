package com.spacemod.planet;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.flight.Flight;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.PlanetFrame;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.orbit.TransferPlanner;
import com.spacemod.space.HandOff;
import com.spacemod.worldgen.JovianTerrain;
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
 * /spacemod test jovian (Dec 6): Jupiter's moons Io, Europa, Ganymede and Callisto as worlds of
 * their own. For each: its dimension (round, half the Overworld's circumference), gravity (ships,
 * players, orbits), its orbit round Jupiter (inside Jupiter's sphere of influence, clear of its
 * neighbours), the tidal lock (Jupiter stays put in its sky), its solar day, airless, a hand-off
 * above its highest ground, the planner from a low Jupiter orbit, its terrain and biomes over the
 * sphere and that the world's biome source agrees; that a plan from another planet goes to Jupiter
 * first; on a moon, the ground where you stand.
 * PASSED or the problems.
 */
public final class JovianTest {
    private JovianTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("jovian").executes(JovianTest::run))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            check(src, lines, problems);
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            com.spacemod.SpaceMod.LOGGER.error("[jovian] test crashed", e);
        }
        for (String l : lines) {
            src.sendSuccess(() -> Component.literal(l), false);
            com.spacemod.SpaceMod.LOGGER.info("[jovian] {}", l);
        }
        String end = problems.isEmpty() ? "Jovian moons test PASSED" : "Jovian moons test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        com.spacemod.SpaceMod.LOGGER.info("[jovian] {}", end);
        return problems.isEmpty() ? 1 : 0;
    }

    /**
     * The all-in-one plan (Dec 6), as the server does it: Mars -> Jupiter, coast into Jupiter's
     * sphere of influence, the capture at periapsis (Onward.choose), then the plan on to Io.
     */
    static void allInOne(SolarSystem s, SolarSystem.Body home, SolarSystem.Body j, SolarSystem.Body io, double t0, List<String> lines, List<String> problems) {
        String route = home.name + " -> " + io.name;
        double park = home.radius + (HandOff.dimensionOf(home) != null ? HandOff.hUp(home) + 100 : 350);
        D3 rL = new D3(park, 0, 0), vL = new D3(0, 0, Math.sqrt(home.mu / park));
        TransferPlanner.Plan p1 = TransferPlanner.plan(s, home, j, t0, rL, vL, HandOff.hUp(j) + 100);
        if (!p1.ok()) { problems.add("all in one " + route + ": " + home.name + " -> " + j.name + " didn't plan: " + p1.note()); return; }
        com.spacemod.orbit.Kepler.State at = com.spacemod.orbit.Maneuver.atNode(home.mu, new com.spacemod.orbit.Kepler.State(rL, vL), p1.nodeTime() - t0);
        D3 dv = com.spacemod.orbit.Maneuver.dvInertial(at, p1.pro(), p1.nrm(), p1.rad());
        SolarSystem.State st = SolarSystem.State.fromRelative(p1.nodeTime(), home, home.fromLocal(at.r()), home.fromLocal(at.v().add(dv)));
        double end = st.t() + 2_000_000;
        while (st.ref() != j && st.t() < end && st.relR().length() > st.ref().radius) st = s.coast(st, 2000, 50, 0.01, null);
        if (st.ref() != j) { problems.add("all in one " + route + ": the path never reached " + j.name + "'s sphere of influence"); return; }
        D3 r = j.toLocal(st.relR()), v = j.toLocal(st.relV());
        com.spacemod.orbit.Onward.Choice ch = com.spacemod.orbit.Onward.choose(s, j, io, st.t(), r, v, HandOff.hUp(io) + 100);
        if (ch == null || !Double.isFinite(ch.burn().dt())) { problems.add("all in one " + route + ": no capture at " + j.name); return; }
        com.spacemod.orbit.Kepler.State pe = com.spacemod.orbit.Maneuver.atNode(j.mu, new com.spacemod.orbit.Kepler.State(r, v), ch.burn().dt());
        D3 v2 = pe.v().add(com.spacemod.orbit.Maneuver.dvInertial(pe, ch.burn().pro(), 0, 0));
        com.spacemod.orbit.Orbit caught = com.spacemod.orbit.Orbit.of(j.mu, pe.r(), v2);
        if (!caught.closed() || caught.ra > 0.8 * j.soi) problems.add("all in one " + route + ": the capture burn leaves an open orbit round " + j.name);
        TransferPlanner.Plan p2 = TransferPlanner.plan(s, j, io, st.t() + ch.burn().dt(), pe.r(), v2, HandOff.hUp(io) + 100);
        if (!p2.ok()) problems.add("all in one " + route + ": " + io.name + " didn't plan after the capture: " + p2.note());
        lines.add(String.format("All in one %s: %.1f m/s to %s, capture %.1f m/s (%s, %.0f s after entering), %.1f m/s on to %s: %s",
                route, p1.dv(), j.name, -ch.burn().pro(), ch.toNext() ? "out to " + io.name + "'s orbit" : "circle", ch.burn().dt(), p2.dv(), io.name, p2.ok() ? "OK" : "FAILED"));
    }

    private static void check(CommandSourceStack src, List<String> lines, List<String> problems) {
        SolarSystem s = Celestial.system();
        SolarSystem.Body j = s.jupiter;
        double t0 = src.getServer().overworld().getGameTime() / 20.0;
        Planet ow = Planets.get(net.minecraft.world.level.Level.OVERWORLD);
        SolarSystem.Body[] bodies = {s.io, s.europa, s.ganymede, s.callisto};
        JovianTerrain.Style[] styles = JovianTerrain.Style.values();
        // planning to a moon from another planet goes to Jupiter first
        if (com.spacemod.space.TimeWarp.firstStop(s.mars, s.io) != j || com.spacemod.space.TimeWarp.firstStop(s.overworld, s.callisto) != j)
            problems.add("a plan from another planet to one of Jupiter's moons doesn't go to Jupiter first");
        if (com.spacemod.space.TimeWarp.firstStop(j, s.io) != s.io || com.spacemod.space.TimeWarp.firstStop(s.io, s.europa) != s.europa || com.spacemod.space.TimeWarp.firstStop(s.overworld, s.moon) != s.moon)
            problems.add("a plan round Jupiter (or to our Moon) is sent somewhere else first");
        if (com.spacemod.space.TimeWarp.firstStop(s.sun, s.io) != j)
            problems.add("a plan from round the Sun to Io doesn't go to Jupiter first");
        allInOne(s, s.mars, s.jupiter, s.io, t0, lines, problems);
        SolarSystem.Body prev = null;
        for (int k = 0; k < 4; k++) {
            SolarSystem.Body b = bodies[k];
            JovianTerrain.Style st = styles[k];
            Planet planet = Planets.round(st.planet().dimension());
            ServerLevel level = src.getServer().getLevel(st.planet().dimension());
            String n = b.name;
            if (level == null || planet == null) { problems.add(n + " has no world (dimension) in this world"); continue; }
            // size and gravity
            if (ow != null && ow.isRound() && planet.circumference() * 2 != ow.circumference()) problems.add(n + " isn't half the Overworld's circumference");
            if (Math.abs(b.radius - planet.radius()) > 1) problems.add(String.format("%s: orbit radius %.0f vs world %.0f", n, b.radius, planet.radius()));
            double g = Flight.gravity(level), want = b.surfaceGravity;
            if (Math.abs(g - want) > 0.02) problems.add(String.format("%s: ship gravity %.2f, wanted %.2f", n, g, want));
            if (Math.abs(planet.gravity() * SolarSystem.OVERWORLD_GRAVITY - want) > 0.01) problems.add(n + ": players' gravity doesn't match");
            PlanetFrame pf = Flight.frame(level);
            if (pf != null && Math.abs(pf.mu - b.mu) > 1e-3 * b.mu) problems.add(n + ": the world pulls with another GM than the orbit");
            // orbit
            if (b.parent != j) problems.add(n + " doesn't go round Jupiter");
            if (b.orbit.a() + b.soi >= j.soi) problems.add(n + "'s sphere of influence reaches out of Jupiter's");
            if (prev != null && prev.soi + b.soi >= b.orbit.a() - prev.orbit.a()) problems.add(prev.name + "'s and " + n + "'s spheres of influence overlap");
            prev = b;
            // tidal lock: Jupiter holds still in its sky
            var dim = st.planet().dimension();
            D3 j1 = Celestial.canonicalToBody(dim, j.position(t0).sub(b.position(t0)), t0).normalize();
            double later = t0 + b.orbit.period() / 3;
            D3 j2 = Celestial.canonicalToBody(dim, j.position(later).sub(b.position(later)), later).normalize();
            double drift = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, j1.dot(j2)))));
            if (drift > 1.0) problems.add(String.format("%s: Jupiter wandered %.1f° in its sky (not tidally locked)", n, drift));
            double day = s.solarDay(b);
            D3 a1 = Celestial.sunBody(dim, t0), a2 = Celestial.sunBody(dim, t0 + day);
            if (Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, a1.normalize().dot(a2.normalize()))))) > 1.0) problems.add(n + ": the Sun isn't back after one solar day");
            // air, hand-off
            if (Planets.hasAir(dim) || Atmosphere.of(dim).any()) problems.add(n + " has air (it shouldn't)");
            if (!dim.equals(HandOff.dimensionOf(b))) problems.add("ships can't come down to " + n);
            // terrain over the sphere
            double R = planet.radius();
            int samples = 6000;
            double lo = 1e9, hi = -1e9;
            java.util.Map<String, Integer> share = new java.util.TreeMap<>();
            double golden = Math.PI * (3 - Math.sqrt(5));
            for (int i = 0; i < samples; i++) {
                double y = 1 - 2 * (i + 0.5) / samples, r = Math.sqrt(1 - y * y), th = golden * i;
                double px = r * Math.cos(th), pz = r * Math.sin(th);
                double h = JovianTerrain.relief(st, px, y, pz, R);
                lo = Math.min(lo, h);
                hi = Math.max(hi, h);
                share.merge(JovianTerrain.biomeName(st, JovianTerrain.climate(st, px, y, pz, R)), 1, Integer::sum);
            }
            if (lo < -60 || hi > 90) problems.add(String.format("%s: terrain %.0f..%.0f leaves -60..90", n, lo, hi));
            if (HandOff.hDown(b) <= hi + 30) problems.add(n + ": the hand-off is too close to its highest ground");
            StringBuilder mix = new StringBuilder();
            for (var e : share.entrySet()) mix.append(String.format(" %s %.1f%%", e.getKey(), 100.0 * e.getValue() / samples));
            int expect = st == JovianTerrain.Style.CALLISTO ? 2 : 3;
            if (share.size() < expect) problems.add(n + " is missing a biome:" + mix);
            // the world's biome source agrees
            var gen = level.getChunkSource().getGenerator();
            var sampler = level.getChunkSource().randomState().sampler();
            int wrong = 0, checked = 0;
            java.util.Random rnd = new java.util.Random(k * 31 + 7);
            for (int i = 0; i < 200; i++) {
                int bx = (rnd.nextInt(planet.circumference()) - planet.circumference() / 2) & ~3, bz = (rnd.nextInt(planet.circumference()) - planet.circumference() / 2) & ~3;
                String got = gen.getBiomeSource().getNoiseBiome(QuartPos.fromBlock(bx), QuartPos.fromBlock(64), QuartPos.fromBlock(bz), sampler)
                        .unwrapKey().map(x -> x.location().getPath()).orElse("?");
                String w = JovianTerrain.biomeName(st, st.climate.compute(new DensityFunction.SinglePointContext(bx, 64, bz)));
                checked++;
                if (!got.equals(w)) wrong++;
            }
            if (wrong > checked * 0.03) problems.add(String.format("%s: the biome source disagrees with the terrain at %d of %d places", n, wrong, checked));
            // the planner from a low Jupiter orbit
            double park = j.radius + HandOff.hUp(j) + 100;
            TransferPlanner.Plan plan = TransferPlanner.plan(s, j, b, t0, new D3(park, 0, 0), new D3(0, 0, Math.sqrt(j.mu / park)), HandOff.hUp(b) + 100);
            if (!plan.ok()) problems.add("the planner can't get from a low Jupiter orbit to " + n + ": " + plan.note());
            lines.add(String.format("%s: radius %.0f, %.2f m/s², %.0f km from Jupiter (sphere of influence %.1f km), round in %.1f h, day %.1f h; terrain %.0f..%.0f;%s; planner %s",
                    n, R, g, b.orbit.a() / 1000, b.soi / 1000, b.orbit.period() / 3600, day / 3600, lo, hi, mix,
                    plan.ok() ? String.format("%.1f m/s", plan.dv()) : "failed"));
            // where you stand
            ServerPlayer p = src.getPlayer();
            if (p != null && p.level() == level && level.hasChunkAt(p.blockPosition())) {
                int x = p.getBlockX(), z = p.getBlockZ();
                int ground = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
                double wantY = JovianTerrain.height(st, x, z);
                if (Math.abs(ground - wantY) > 3) problems.add(String.format("%s: ground under you at Y %d, the terrain says %.1f", n, ground, wantY));
                lines.add(String.format("  here: ground Y %d (terrain %.1f), %s, block %s", ground, wantY,
                        level.getBiome(p.blockPosition()).unwrapKey().map(x2 -> x2.location().getPath()).orElse("?"),
                        level.getBlockState(new BlockPos(x, ground, z)).getBlock().getName().getString()));
            }
        }
    }
}
