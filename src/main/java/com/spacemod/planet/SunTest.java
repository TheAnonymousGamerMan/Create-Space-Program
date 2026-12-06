package com.spacemod.planet;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.flight.Flight;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Orbit;
import com.spacemod.orbit.PlanetFrame;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.space.HandOff;
import com.spacemod.worldgen.SunTerrain;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * /spacemod test sunsurface (Nov 30; "test sun" is the life test's sunlight check): the Sun's surface is there and works as designed. Checks its size
 * (twice the Overworld's circumference) and dimension; one gravity (Dec 5): twice the Overworld's
 * in space round the Sun and on its surface, for ships and players, the same at the hand-off
 * height from both sides, no speed scaling, and no two planets' spheres of influence overlapping
 * round the lighter Sun; that transfers can be planned from a low orbit round the Sun (to Mars
 * and the Overworld); that it is noon everywhere on it; nether rules (ultrawarm: water can't be
 * placed), no air, no weather, no heat damage rule; its terrain over the whole sphere (lava lanes,
 * crust, sunspots); and, if you stand on the Sun, the ground under you. PASSED or the problems.
 */
public final class SunTest {
    private SunTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("sunsurface").executes(SunTest::run))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            check(src, lines, problems);
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            com.spacemod.SpaceMod.LOGGER.error("[sun] test crashed", e);
        }
        for (String l : lines) {
            src.sendSuccess(() -> Component.literal(l), false);
            com.spacemod.SpaceMod.LOGGER.info("[sun] {}", l);
        }
        String end = problems.isEmpty() ? "Sun test PASSED" : "Sun test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        com.spacemod.SpaceMod.LOGGER.info("[sun] {}", end);
        return problems.isEmpty() ? 1 : 0;
    }

    private static void check(CommandSourceStack src, List<String> lines, List<String> problems) {
        // ---- the planet and its dimension
        Planet sun = Planets.round(Planets.SUN.dimension());
        Planet ow = Planets.get(Level.OVERWORLD);
        ServerLevel level = src.getServer().getLevel(Planets.SUN.dimension());
        if (level == null) problems.add("no Sun dimension (spacemod:sun) in this world");
        if (sun == null) { problems.add("the Sun isn't a round planet here"); return; }
        if (ow != null && ow.isRound() && sun.circumference() != 2 * ow.circumference())
            problems.add("the Sun's circumference " + sun.circumference() + " isn't twice the Overworld's " + ow.circumference());
        lines.add(String.format("Sun: equator %d blocks (radius %.0f), %s", sun.circumference(), sun.radius(),
                level == null ? "no dimension" : "dimension loaded"));

        // ---- one gravity (Dec 5): the same in space round the Sun as on its surface
        SolarSystem s = Celestial.system();
        SolarSystem.Body b = s.sun;
        if (Math.abs(b.radius - sun.radius()) > 1) problems.add(String.format("the solar system's Sun radius %.1f vs its surface %.1f", b.radius, sun.radius()));
        if (Math.abs(b.mu - SolarSystem.SUN_GM_RATIO * s.overworld.mu) > 1e-6 * b.mu) problems.add("the Sun's GM isn't " + SolarSystem.SUN_GM_RATIO + " times the Overworld's");
        double spaceG = b.mu / (b.radius * b.radius); // what a ship in space feels just above the surface
        PlanetFrame pf = level == null ? null : Flight.frame(level);
        double g = level == null ? Double.NaN : Flight.gravity(level), gOw = SolarSystem.OVERWORLD_GRAVITY;
        double want = SolarSystem.SUN_SURFACE_GRAVITY_RATIO * gOw;
        if (Math.abs(spaceG - want) > 0.01 * want) problems.add(String.format("gravity in space at the Sun's surface is %.1f m/s² (wanted %.1f)", spaceG, want));
        if (level != null && Math.abs(g - spaceG) > 0.01 * spaceG) problems.add(String.format("ship gravity on the Sun %.2f m/s² isn't the %.2f m/s² of space just above it", g, spaceG));
        if (Math.abs(Planets.SUN.gravity() - SolarSystem.SUN_SURFACE_GRAVITY_RATIO) > 1e-9) problems.add("players' gravity on the Sun isn't the same multiple of the Overworld's");
        if (pf != null && Math.abs(pf.mu - b.mu) > 1e-3 * b.mu) problems.add(String.format("the Sun's dimension pulls with GM %.4g, space with %.4g", pf.mu, b.mu));
        // and at the hand-off height, from both sides
        if (pf != null) {
            double h = pf.radius + HandOff.hUp(b);
            double gSpace = b.mu / (h * h), gDim = pf.mu / (h * h);
            if (Math.abs(gSpace - gDim) > 1e-3 * gSpace) problems.add(String.format("at the hand-off height gravity is %.2f in space, %.2f in the dimension", gSpace, gDim));
            lines.add(String.format("Gravity: %.1f m/s² at the surface, in space and on it (ships %.1f, players %.1fx); %.2f m/s² at the hand-off height both sides",
                    spaceG, g, Planets.SUN.gravity(), gSpace, gDim));
        } else lines.add(String.format("Gravity: %.1f m/s² at the surface in space", spaceG));
        // the planets round the lighter Sun: no two spheres of influence overlap
        for (SolarSystem.Body x : s.bodies()) for (SolarSystem.Body y : s.bodies()) {
            if (x.parent != b || y.parent != b || x.name.compareTo(y.name) >= 0) continue;
            double gap = Math.abs(x.orbit.a() - y.orbit.a());
            if (x.soi + y.soi >= gap) problems.add(String.format("%s's and %s's spheres of influence overlap", x.name, y.name));
        }
        lines.add(String.format("Year %.0f s; the Overworld %.0f km from the Sun (SOI %.1f km), Mars %.0f km (SOI %.1f km); the Sun %.2f° across from the Overworld",
                s.overworld.orbit.period(), s.overworld.orbit.a() / 1000, s.overworld.soi / 1000, s.mars.orbit.a() / 1000, s.mars.soi / 1000,
                Math.toDegrees(2 * Math.asin(b.radius / s.overworld.orbit.a()))));

        // ---- the hand-off: no speed scaling now, an orbit is the same on both sides
        if (pf != null) {
            double k = HandOff.speedScale(b, pf);
            if (k != 1.0) problems.add(String.format("speeds are still scaled by %.3f at the Sun's hand-off", k));
            double r0 = pf.radius + HandOff.hDown(b) + 50;
            D3 r = new D3(r0, 0, 0), v = new D3(0, 0.3, 1).normalize().scale(1.1 * Math.sqrt(b.mu / r0));
            Orbit space = Orbit.of(b.mu, r, v), here = Orbit.of(pf.mu, r, v.scale(k));
            double dp = Math.abs(space.rp - here.rp), da = Math.abs(space.ra - here.ra);
            double di = 1 - space.hHat.dot(here.hHat);
            if (dp > 1e-3 * r0 || da > 1e-3 * Math.abs(space.ra) || di > 1e-9) problems.add(String.format(
                    "an orbit changes shape at the hand-off (periapsis %.0f -> %.0f, apoapsis %.0f -> %.0f)", space.rp, here.rp, space.ra, here.ra));
            double vc = Math.sqrt(b.mu / (pf.radius + HandOff.hUp(b)));
            lines.add(String.format("Hand-off: up at %.0f m, down at %.0f m; speed scale %.3f; a low orbit is %.0f m/s on both sides (periapsis within %.2f m)",
                    HandOff.hUp(b), HandOff.hDown(b), k, vc, dp));
            if (HandOff.hDown(b) <= Flight.atmosphereTop(level) - level.getSeaLevel()) problems.add("the hand-off is below the Sun's \"atmosphere\" top");
        }
        // ---- pregeneration (Dec 6): the Sun is pregenerated automatically too, after every planet
        if (com.spacemod.flight.FlightConfig.AUTO_PREGEN.get()) {
            var order = Pregen.autoOrder(src.getServer());
            if (order.isEmpty() || !Planets.isSun(order.get(order.size() - 1).dimension()))
                problems.add("the Sun isn't in the automatic pregeneration (or isn't last)");
        }
        if (level != null) {
            int[] pg = Pregen.progress(level);
            lines.add(String.format("Pregeneration: %d of %d chunks (%.0f%%)%s", pg[0], pg[1], pg[1] > 0 ? 100.0 * pg[0] / pg[1] : 0,
                    com.spacemod.flight.FlightConfig.AUTO_PREGEN.get() ? "; automatic, after the planets" : "; automatic pregeneration is off in the config"));
        }

        // ---- planning from round the Sun (Dec 5): a low orbit there, as you have it in the Sun's dimension
        for (SolarSystem.Body tg : new SolarSystem.Body[]{s.mars, s.overworld}) {
            double r1 = b.radius + HandOff.hUp(b) + 100, t0 = src.getServer().overworld().getGameTime() / 20.0;
            var plan = com.spacemod.orbit.TransferPlanner.plan(s, b, tg, t0, new D3(r1, 0, 0), new D3(0, 0, Math.sqrt(b.mu / r1)), 700);
            if (!plan.ok()) problems.add("planning from a low orbit round the Sun to " + tg.name + " fails: " + plan.note());
            else lines.add(String.format("Plan from a low Sun orbit to %s: %.1f m/s, node in %.0f s, there in %.1f h",
                    tg.name, plan.dv(), plan.nodeTime() - t0, (plan.arrive() - t0) / 3600));
        }
        if (!Planets.SUN.dimension().equals(HandOff.dimensionOf(b))) problems.add("ships coming down to the Sun have no dimension to go to");

        // ---- sky and light: noon everywhere
        if (Celestial.bodyOf(Planets.SUN.dimension()) != b) problems.add("the sky doesn't know the Sun's dimension is the Sun");
        D3 sb = Celestial.sunBody(Planets.SUN.dimension(), 0);
        if (!Double.isFinite(sb.x()) || !Double.isFinite(sb.y()) || !Double.isFinite(sb.z())) problems.add("the direction to the Sun from the Sun is not a number");
        if (level != null) {
            int dark = 0;
            int half = sun.circumference() / 8;
            for (int i = 0; i < 16; i++) {
                int x = (i * 7919) % (4 * half) - 2 * half, z = (i * 104729) % (3 * half) - half;
                if (LocalSun.elevationSin(level, x, z) < 0.99 || LocalSun.dayTime(level, x, z) % 24000 != 6000) dark++;
            }
            if (dark > 0) problems.add(dark + " of 16 places on the Sun aren't at noon");
            lines.add("Light: noon at " + (16 - dark) + " of 16 places");
        }

        // ---- rules
        if (level != null && !level.dimensionType().ultraWarm()) problems.add("water could be placed on the Sun (its dimension isn't ultrawarm)");
        if (com.spacemod.planet.Atmosphere.of(Planets.SUN.dimension()).any()) problems.add("the Sun has air (drag)");
        if (level != null && com.spacemod.weather.Weather.of(level) != null) problems.add("a weather simulation is running on the Sun");
        if (Planets.hasWeather(Planets.SUN.dimension())) problems.add("the water weather would run on the Sun");
        lines.add(String.format("Rules: %s, no air, no weather, no heat damage (by design)",
                level != null && level.dimensionType().ultraWarm() ? "ultrawarm (water boils away, as in the Nether)" : "NOT ultrawarm"));

        // ---- terrain over the whole sphere (equal-area points)
        double R = sun.radius();
        int n = 6000;
        double lo = 1e9, hi = -1e9, lava = 0, spot = 0, fac = 0;
        double golden = Math.PI * (3 - Math.sqrt(5));
        for (int i = 0; i < n; i++) {
            double y = 1 - 2 * (i + 0.5) / n, rr = Math.sqrt(1 - y * y), th = golden * i;
            double px = rr * Math.cos(th), pz = rr * Math.sin(th);
            double z = SunTerrain.relief(px, y, pz, R);
            lo = Math.min(lo, z); hi = Math.max(hi, z);
            if (z < 0) lava++;
            double cl = SunTerrain.climate(px, y, pz, R);
            if (cl < -0.5) spot++;
            if (cl > 0.5) fac++;
        }
        lava /= n; spot /= n; fac /= n;
        if (lo < -14 || hi > 20) problems.add(String.format("terrain from %.1f to %.1f leaves -14..20 round the lava", lo, hi));
        // more lava than land (user, Dec 2)
        if (lava < 0.55 || lava > 0.85) problems.add(String.format("lava covers %.0f%% (wanted 55-85%%: more lava than land)", lava * 100));
        if (spot <= 0 || spot > 0.1) problems.add(String.format("sunspots cover %.2f%% (wanted some, under 10%%)", spot * 100));
        // a spot's umbra is solid ground above the lava
        double[] probe = SunTerrainProbe.firstSpot();
        double umbra = SunTerrain.relief(probe[0], probe[1], probe[2], R);
        if (umbra < 1) problems.add(String.format("the first sunspot's centre is %.1f above the lava (wanted solid ground)", umbra));
        lines.add(String.format("Terrain: %.1f to %.1f round the lava; lava %.0f%%, sunspots %.1f%%, faculae %.1f%%; a sunspot's centre %.1f up",
                lo, hi, lava * 100, spot * 100, fac * 100, umbra));

        // ---- where you stand, if on the Sun
        ServerPlayer p = src.getPlayer();
        if (p != null && level != null && p.level() == level) {
            int x = p.getBlockX(), z = p.getBlockZ();
            if (level.hasChunkAt(new BlockPos(x, 0, z))) {
                int ground = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
                double wantY = Math.max(level.getSeaLevel() - 1, SunTerrain.height(x, z)); // lava fills up to sea level - 1
                if (Math.abs(ground - wantY) > 6)
                    problems.add(String.format("ground under you at Y %d, the terrain function says %.1f", ground, wantY));
                int water = 0, lavaHere = 0;
                BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
                for (int dx = -16; dx <= 16; dx += 2) for (int dz = -16; dz <= 16; dz += 2) {
                    if (!level.hasChunkAt(q.set(x + dx, 0, z + dz))) continue;
                    int top2 = level.getHeight(Heightmap.Types.WORLD_SURFACE, x + dx, z + dz);
                    for (int y = top2 - 3; y < top2; y++) {
                        if (level.getFluidState(q.set(x + dx, y, z + dz)).is(FluidTags.WATER)) water++;
                        if (level.getFluidState(q.set(x + dx, y, z + dz)).is(FluidTags.LAVA)) lavaHere++;
                    }
                }
                if (water > 0) problems.add(water + " water blocks near you");
                var biome = level.getBiome(p.blockPosition()).unwrapKey().map(k -> k.location().toString()).orElse("?");
                lines.add(String.format("Here: ground Y %d (terrain function %.1f), biome %s, block %s, %d lava and %d water blocks near, gravity on you %.1fx",
                        ground, wantY, biome, level.getBlockState(new BlockPos(x, ground, z)).getBlock().getName().getString(),
                        lavaHere, water, p.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.GRAVITY) / 0.08));
            }
        } else {
            lines.add("(Stand on the Sun and run this again to check the ground there too: /execute in spacemod:sun run tp @s 0 90 0)");
        }
    }

    private static final class SunTerrainProbe {
        static double[] firstSpot() {
            return SunTerrain.firstSpotCentre();
        }
    }
}
