package com.spacemod.planet;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.flight.Flight;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.PlanetFrame;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.orbit.TransferPlanner;
import com.spacemod.space.HandOff;
import com.spacemod.worldgen.SaturnTerrain;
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
 * /spacemod test saturn (Dec 6): Saturn, its rings, Titan and Enceladus.
 *  - Saturn: smaller and lighter than Jupiter, beyond it with the two spheres of influence apart,
 *    its axis tilted 26.7 degrees, no dimension (orbit only) with the gas giants' air and push-back,
 *    its cloud colours (pale bands, the darker polar hexagon), the planner to it from the Overworld.
 *  - Rings: in its equator, between 1.24 and 2.27 Saturn radii, the B ring bright, the Cassini
 *    Division and the space outside clear, Enceladus outside them.
 *  - Titan and Enceladus as worlds: round and the right size, gravity (ships, players, orbits),
 *    round Saturn inside its sphere of influence and apart, tidally locked, solar day, Titan's air
 *    (thicker than the Overworld's) and Enceladus airless, a hand-off above the ground, terrain and
 *    biomes (Titan's lakes below its sea and nowhere else, Enceladus's stripes and geyser vents),
 *    the biome source agreeing, the planner from a low Saturn orbit, the ground where you stand.
 *  - All in one: Overworld -> Saturn -> capture -> Titan; plans to Saturn's moons go to Saturn first.
 * PASSED or the problems.
 */
public final class SaturnTest {
    private SaturnTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("saturn").executes(SaturnTest::run))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            check(src, lines, problems);
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            com.spacemod.SpaceMod.LOGGER.error("[saturn] test crashed", e);
        }
        for (String l : lines) {
            src.sendSuccess(() -> Component.literal(l), false);
            com.spacemod.SpaceMod.LOGGER.info("[saturn] {}", l);
        }
        String end = problems.isEmpty() ? "Saturn test PASSED" : "Saturn test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        com.spacemod.SpaceMod.LOGGER.info("[saturn] {}", end);
        return problems.isEmpty() ? 1 : 0;
    }

    private static void check(CommandSourceStack src, List<String> lines, List<String> problems) {
        SolarSystem s = Celestial.system();
        SolarSystem.Body sa = s.saturn, j = s.jupiter;
        double t0 = src.getServer().overworld().getGameTime() / 20.0;

        // ---- Saturn
        if (sa == null) { problems.add("there is no Saturn"); return; }
        if (!(sa.radius < j.radius && sa.radius > 0.7 * j.radius)) problems.add(String.format("Saturn's radius %.0f isn't a bit smaller than Jupiter's %.0f", sa.radius, j.radius));
        if (!(sa.mu < 0.5 * j.mu)) problems.add("Saturn isn't much lighter than Jupiter");
        if (sa.parent != s.sun) problems.add("Saturn doesn't go round the Sun");
        if (!(sa.orbit.a() > j.orbit.a())) problems.add("Saturn isn't beyond Jupiter");
        double gapJ = sa.orbit.a() - j.orbit.a();
        if (sa.soi + j.soi >= gapJ) problems.add(String.format("Saturn's and Jupiter's spheres of influence overlap (%.0f + %.0f vs %.0f km)", sa.soi / 1000, j.soi / 1000, gapJ / 1000));
        D3 pole = sa.fromLocal(new D3(0, 1, 0));
        double tilt = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, pole.dot(new D3(0, 1, 0))))));
        if (Math.abs(tilt - SolarSystem.SATURN_TILT_DEG) > 0.5) problems.add(String.format("Saturn's axis is tilted %.1f°, wanted %.1f°", tilt, SolarSystem.SATURN_TILT_DEG));
        if (HandOff.dimensionOf(sa) != null) problems.add("Saturn has a dimension (it should be orbit only)");
        if (!GasGiant.is(sa) || !GasGiant.ringed(sa) || GasGiant.ringed(j)) problems.add("Saturn isn't treated as a ringed gas giant (or Jupiter is ringed)");
        Atmosphere.Air air = Atmosphere.of(sa.name);
        if (!air.any() || air.ceiling() >= HandOff.hUp(sa)) problems.add("Saturn's air is missing or reaches past its warp floor");
        if (GasGiant.pushedRadialSpeed(20, -10) < 1) problems.add("a ship sinking into Saturn isn't pushed back out");
        // clouds: pale zones, a little darker belts, the polar hexagon darker and bluer than the equator
        int eq = GasGiant.saturnColour(0, 0.5), belt = GasGiant.saturnColour(Math.toRadians(14), 0.5), hex = GasGiant.saturnColour(Math.toRadians(77), 0.0);
        if (!(lum(belt) < lum(eq))) problems.add("Saturn's belts aren't darker than its equatorial zone");
        if (!(lum(hex) < lum(eq) && (hex & 0xFF) > (eq & 0xFF) - 40)) problems.add("Saturn's polar hexagon isn't a darker blue-grey");
        if (GasGiant.colour(sa.name, 0, 0.5) != eq || GasGiant.colour(j.name, 0, 0.5) == eq) problems.add("the giants' textures are mixed up");
        // ---- rings
        float[] b = GasGiant.ring(1.75), cassini = GasGiant.ring(1.99), cRing = GasGiant.ring(1.35), aRing = GasGiant.ring(2.12);
        if (!(b[3] > 0.6 && cassini[3] < 0.15 && cRing[3] < b[3] && aRing[3] > cassini[3] && aRing[3] < b[3]))
            problems.add(String.format("ring opacities wrong: C %.2f, B %.2f, Cassini %.2f, A %.2f", cRing[3], b[3], cassini[3], aRing[3]));
        if (GasGiant.ring(1.1)[3] != 0 || GasGiant.ring(2.4)[3] != 0) problems.add("the rings show outside 1.24..2.27 Saturn radii");
        D3[] rp = GasGiant.ringPlane(sa);
        if (Math.abs(rp[0].dot(pole)) > 1e-9 || Math.abs(rp[1].dot(pole)) > 1e-9) problems.add("the rings aren't in Saturn's equator");
        if (s.enceladus.orbit.a() - s.enceladus.soi < SolarSystem.RING_OUTER * sa.radius) problems.add("Enceladus's sphere of influence reaches into the rings");
        // ---- routing and the planner to Saturn
        if (com.spacemod.space.TimeWarp.firstStop(s.mars, s.titan) != sa || com.spacemod.space.TimeWarp.firstStop(s.overworld, s.enceladus) != sa
                || com.spacemod.space.TimeWarp.firstStop(s.sun, s.titan) != sa || com.spacemod.space.TimeWarp.firstStop(j, s.titan) != sa)
            problems.add("a plan to Titan or Enceladus from elsewhere doesn't go to Saturn first");
        if (com.spacemod.space.TimeWarp.firstStop(sa, s.titan) != s.titan || com.spacemod.space.TimeWarp.firstStop(s.titan, s.enceladus) != s.enceladus)
            problems.add("a plan round Saturn is sent somewhere else first");
        SolarSystem.Body ow = s.overworld;
        double park = ow.radius + HandOff.hUp(ow) + 100;
        TransferPlanner.Plan toSat = TransferPlanner.plan(s, ow, sa, t0, new D3(park, 0, 0), new D3(0, 0, Math.sqrt(ow.mu / park)), HandOff.hUp(sa) + 100);
        if (!toSat.ok()) problems.add("the planner can't get from the Overworld to Saturn: " + toSat.note());
        lines.add(String.format("Saturn: radius %.0f (Jupiter %.0f), %.2f m/s² at the cloud tops, %.0f km from the Sun (sphere of influence %.0f km, %.0f km clear of Jupiter's), year %.0f h, tilt %.1f°; Overworld -> Saturn %s",
                sa.radius, j.radius, sa.surfaceGravity, sa.orbit.a() / 1000, sa.soi / 1000, (gapJ - sa.soi - j.soi) / 1000, sa.orbit.period() / 3600, tilt,
                toSat.ok() ? String.format("%.1f m/s, %.1f h", toSat.dv(), (toSat.arrive() - t0) / 3600) : "failed"));
        lines.add(String.format("Rings: %.0f..%.0f m from Saturn's centre; opacity C %.2f, B %.2f, Cassini %.2f, A %.2f", SolarSystem.RING_INNER * sa.radius,
                SolarSystem.RING_OUTER * sa.radius, cRing[3], b[3], cassini[3], aRing[3]));
        JovianTest.allInOne(s, ow, sa, s.titan, t0, lines, problems);

        // ---- the moons as worlds
        SolarSystem.Body[] bodies = {s.titan, s.enceladus};
        SaturnTerrain.Style[] styles = SaturnTerrain.Style.values();
        Planet owp = Planets.get(net.minecraft.world.level.Level.OVERWORLD);
        for (int k = 0; k < 2; k++) {
            SolarSystem.Body m = bodies[k];
            SaturnTerrain.Style st = styles[k];
            boolean titan = st == SaturnTerrain.Style.TITAN;
            Planet planet = Planets.round(st.planet().dimension());
            ServerLevel level = src.getServer().getLevel(st.planet().dimension());
            String n = m.name;
            if (level == null || planet == null) { problems.add(n + " has no world (dimension) in this world"); continue; }
            int wantC = owp.circumference() / (titan ? 2 : 4);
            if (planet.circumference() != wantC) problems.add(String.format("%s: circumference %d, wanted %d", n, planet.circumference(), wantC));
            if (Math.abs(m.radius - planet.radius()) > 1) problems.add(String.format("%s: orbit radius %.0f vs world %.0f", n, m.radius, planet.radius()));
            double g = Flight.gravity(level), want = m.surfaceGravity;
            if (Math.abs(g - want) > 0.02) problems.add(String.format("%s: ship gravity %.2f, wanted %.2f", n, g, want));
            if (Math.abs(planet.gravity() * SolarSystem.OVERWORLD_GRAVITY - want) > 0.01) problems.add(n + ": players' gravity doesn't match");
            PlanetFrame pf = Flight.frame(level);
            if (pf != null && Math.abs(pf.mu - m.mu) > 1e-3 * m.mu) problems.add(n + ": the world pulls with another GM than the orbit");
            if (m.parent != sa) problems.add(n + " doesn't go round Saturn");
            if (m.orbit.a() + m.soi >= sa.soi) problems.add(n + "'s sphere of influence reaches out of Saturn's");
            // its orbit's tip against the rings
            double inc = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, m.orbit.pole().dot(pole.negate())))));
            double wantInc = titan ? SolarSystem.KronianMoon.TITAN.inclinationDeg : 0;
            if (Math.abs(inc - wantInc) > 0.5) problems.add(String.format("%s's orbit is tipped %.1f° from the rings, wanted %.1f°", n, inc, wantInc));
            // tidal lock
            var dim = st.planet().dimension();
            D3 s1 = Celestial.canonicalToBody(dim, sa.position(t0).sub(m.position(t0)), t0).normalize();
            double later = t0 + m.orbit.period() / 3;
            D3 s2 = Celestial.canonicalToBody(dim, sa.position(later).sub(m.position(later)), later).normalize();
            double drift = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, s1.dot(s2)))));
            if (drift > 1.0) problems.add(String.format("%s: Saturn wandered %.1f° in its sky (not tidally locked)", n, drift));
            // the solar day: the Sun back at the same hour angle (round the spin axis, body-fixed +Y).
            // Not the same direction: Titan's axis is 41.7 degrees from the ecliptic's (Saturn's tilt and
            // its own tip), so it has strong seasons (the Sun's height changes up to 9 degrees from one
            // noon to the next) and a big equation of time (about 2 tan^2(tilt / 2) times Saturn's motion
            // in a day)
            double day = s.solarDay(m);
            D3 a1 = Celestial.sunBody(dim, t0), a2 = Celestial.sunBody(dim, t0 + day);
            double hour = Math.toDegrees(Math.atan2(a2.z(), a2.x()) - Math.atan2(a1.z(), a1.x()));
            hour = ((hour % 360) + 540) % 360 - 180;
            double axisTilt = Math.acos(Math.min(1, Math.abs(m.fromLocal(new D3(0, 1, 0)).y())));
            double eot = Math.toDegrees(2.5 * Math.pow(Math.tan(axisTilt / 2), 2) * sa.orbit.n() * day) + 0.3;
            if (Math.abs(hour) > eot) problems.add(String.format("%s: the Sun is %.1f° off its hour angle after one solar day (allowed %.1f°)", n, hour, eot));
            double season = Math.toDegrees(axisTilt);
            // air
            Atmosphere.Air mair = Atmosphere.of(dim);
            if (titan) {
                if (!Planets.hasAir(dim) || !mair.any()) problems.add("Titan has no air");
                else if (!(mair.density(0) > 0.02)) problems.add(String.format("Titan's air (%.3f) isn't thicker than the Overworld's default 0.02", mair.density(0)));
                if (mair.ceiling() >= HandOff.hDown(m)) problems.add("Titan's air reaches the hand-off");
            } else if (Planets.hasAir(dim) || mair.any()) problems.add(n + " has air (it shouldn't)");
            if (!dim.equals(HandOff.dimensionOf(m))) problems.add("ships can't come down to " + n);
            // terrain over the sphere
            double R = planet.radius();
            int samples = 6000, lakeBelow = 0, dryBelow = 0, lakes = 0;
            double lo = 1e9, hi = -1e9;
            java.util.Map<String, Integer> share = new java.util.TreeMap<>();
            double golden = Math.PI * (3 - Math.sqrt(5));
            for (int i = 0; i < samples; i++) {
                double y = 1 - 2 * (i + 0.5) / samples, r = Math.sqrt(1 - y * y), th = golden * i;
                double px = r * Math.cos(th), pz = r * Math.sin(th);
                double h = SaturnTerrain.relief(st, px, y, pz, R);
                lo = Math.min(lo, h);
                hi = Math.max(hi, h);
                String bn = SaturnTerrain.biomeName(st, SaturnTerrain.climate(st, px, y, pz, R));
                share.merge(bn, 1, Integer::sum);
                if (titan && h < 0) { if (bn.equals("titan_lakes")) lakeBelow++; else dryBelow++; }
                if (titan && bn.equals("titan_lakes")) lakes++;
            }
            if (lo < -60 || hi > 90) problems.add(String.format("%s: terrain %.0f..%.0f leaves -60..90", n, lo, hi));
            if (HandOff.hDown(m) <= hi + 30) problems.add(n + ": the hand-off is too close to its highest ground");
            StringBuilder mix = new StringBuilder();
            for (var e : share.entrySet()) mix.append(String.format(" %s %.1f%%", e.getKey(), 100.0 * e.getValue() / samples));
            if (share.size() < 3) problems.add(n + " is missing a biome:" + mix);
            if (titan) {
                if (lakeBelow < samples / 100) problems.add("Titan has almost no lakes");
                if (dryBelow > 0) problems.add("Titan has ground below its sea outside the lake country (" + dryBelow + " places): it would flood");
                if (level.getSeaLevel() != 63) problems.add("Titan's sea isn't at Y 63");
            } else {
                List<double[]> vents = SaturnTerrain.vents();
                int off = 0;
                for (double[] v : vents) if (SaturnTerrain.stripe(v[0], v[1], v[2], R) < 0.9) off++;
                if (vents.size() != 28 || off > 0) problems.add(String.format("Enceladus: %d geyser vents, %d off the stripes", vents.size(), off));
            }
            // the world's biome source agrees
            var gen = level.getChunkSource().getGenerator();
            var sampler = level.getChunkSource().randomState().sampler();
            int wrong = 0, checked = 0;
            java.util.Random rnd = new java.util.Random(k * 31 + 11);
            for (int i = 0; i < 200; i++) {
                int bx = (rnd.nextInt(planet.circumference()) - planet.circumference() / 2) & ~3, bz = (rnd.nextInt(planet.circumference()) - planet.circumference() / 2) & ~3;
                String got = gen.getBiomeSource().getNoiseBiome(QuartPos.fromBlock(bx), QuartPos.fromBlock(64), QuartPos.fromBlock(bz), sampler)
                        .unwrapKey().map(x -> x.location().getPath()).orElse("?");
                String w = SaturnTerrain.biomeName(st, st.climate.compute(new DensityFunction.SinglePointContext(bx, 64, bz)));
                checked++;
                if (!got.equals(w)) wrong++;
            }
            if (wrong > checked * 0.03) problems.add(String.format("%s: the biome source disagrees with the terrain at %d of %d places", n, wrong, checked));
            // the planner from a low Saturn orbit
            double sp = sa.radius + HandOff.hUp(sa) + 100;
            TransferPlanner.Plan plan = TransferPlanner.plan(s, sa, m, t0, new D3(sp, 0, 0), new D3(0, 0, Math.sqrt(sa.mu / sp)), HandOff.hUp(m) + 100);
            if (!plan.ok()) problems.add("the planner can't get from a low Saturn orbit to " + n + ": " + plan.note());
            lines.add(String.format("%s: radius %.0f, %.2f m/s², %.0f km from Saturn (sphere of influence %.1f km), tipped %.1f°, round in %.1f h, day %.1f h (axis %.1f° from the ecliptic's: the Sun swings that far north and south over Saturn's year); air %s; terrain %.0f..%.0f;%s; planner %s",
                    n, R, g, m.orbit.a() / 1000, m.soi / 1000, inc, m.orbit.period() / 3600, day / 3600, season,
                    mair.any() ? String.format("%.3f at the datum, to %.0f m", mair.density(0), mair.ceiling()) : "none", lo, hi, mix,
                    plan.ok() ? String.format("%.1f m/s", plan.dv()) : "failed"));
            // where you stand
            ServerPlayer p = src.getPlayer();
            if (p != null && p.level() == level && level.hasChunkAt(p.blockPosition())) {
                int x = p.getBlockX(), z = p.getBlockZ();
                int ground = level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) - 1;
                double wantY = SaturnTerrain.height(st, x, z);
                if (Math.abs(ground - wantY) > 3) problems.add(String.format("%s: ground under you at Y %d, the terrain says %.1f", n, ground, wantY));
                lines.add(String.format("  here: ground Y %d (terrain %.1f), %s, block %s", ground, wantY,
                        level.getBiome(p.blockPosition()).unwrapKey().map(x2 -> x2.location().getPath()).orElse("?"),
                        level.getBlockState(new BlockPos(x, ground, z)).getBlock().getName().getString()));
            }
        }
    }

    private static double lum(int rgb) {
        return 0.3 * (rgb >> 16 & 0xFF) + 0.59 * (rgb >> 8 & 0xFF) + 0.11 * (rgb & 0xFF);
    }
}
