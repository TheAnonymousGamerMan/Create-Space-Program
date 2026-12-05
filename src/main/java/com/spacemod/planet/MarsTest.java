package com.spacemod.planet;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.space.HandOff;
import com.spacemod.worldgen.MarsTerrain;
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
 * /spacemod test mars (Nov 30): Mars is there and works as designed. Checks its size, gravity and
 * dimension; its orbit round the Sun, sphere of influence, solar day and the next transfer window
 * from the Overworld (a Hohmann coast from the window really reaches Mars); that the sky, hand-off
 * and maps know it; its thin air and that the water weather doesn't run there; its terrain over
 * the whole sphere (heights, lowlands, polar caps, the great volcano and the canyon); and, if you
 * stand on Mars, that the ground under you is what the terrain function says and that there is no
 * water near you. PASSED or the problems.
 */
public final class MarsTest {
    private MarsTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("mars").executes(MarsTest::run))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            check(src, lines, problems);
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            com.spacemod.SpaceMod.LOGGER.error("[mars] test crashed", e);
        }
        for (String l : lines) src.sendSuccess(() -> Component.literal(l), false);
        String end = problems.isEmpty() ? "Mars test PASSED" : "Mars test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        com.spacemod.SpaceMod.LOGGER.info("[mars] {}", end);
        return problems.isEmpty() ? 1 : 0;
    }

    private static void check(CommandSourceStack src, List<String> lines, List<String> problems) {
        // ---- the planet and its dimension
        Planet mars = Planets.round(Planets.MARS.dimension());
        Planet ow = Planets.get(Level.OVERWORLD);
        ServerLevel level = src.getServer().getLevel(Planets.MARS.dimension());
        if (level == null) problems.add("no Mars dimension (spacemod:mars) in this world");
        if (mars == null) { problems.add("Mars isn't a round planet here"); return; }
        if (ow != null && ow.isRound() && mars.circumference() * 2 != ow.circumference())
            problems.add("Mars's circumference " + mars.circumference() + " isn't half the Overworld's " + ow.circumference());
        lines.add(String.format("Mars: equator %d blocks (radius %.0f), %s", mars.circumference(), mars.radius(),
                level == null ? "no dimension" : "dimension loaded"));

        // ---- the solar system
        SolarSystem s = Celestial.system();
        SolarSystem.Body m = s.mars, e = s.overworld;
        if (m == null) { problems.add("no Mars in the solar system"); return; }
        if (Math.abs(m.radius - mars.radius()) > 1) problems.add(String.format("system radius %.1f vs planet %.1f", m.radius, mars.radius()));
        if (Math.abs(m.surfaceGravity - 4.2) > 1e-9 || Math.abs(m.mu - 4.2 * m.radius * m.radius) > 1e-6 * m.mu)
            problems.add("Mars's gravity isn't 4.2 m/s^2 (GM = g R^2)");
        double yearRatio = m.orbit.period() / e.orbit.period();
        if (Math.abs(m.orbit.a() / e.orbit.a() - SolarSystem.MARS_DISTANCE_RATIO) > 1e-9) problems.add("Mars isn't " + SolarSystem.MARS_DISTANCE_RATIO + " times as far out as the Overworld");
        if (e.orbit.a() * (1 + 1e-9) + e.soi + m.soi > m.orbit.a()) problems.add(String.format("the Overworld's and Mars's spheres of influence overlap (%.0f + %.0f m across a %.0f m gap)", e.soi, m.soi, m.orbit.a() - e.orbit.a()));
        // Kepler, with each planet's own mass (the Overworld is 1/8 of the lighter Sun since Dec 5)
        double kepler = Math.pow(SolarSystem.MARS_DISTANCE_RATIO, 1.5) * Math.sqrt((s.sun.mu + e.mu) / (s.sun.mu + m.mu));
        if (Math.abs(yearRatio - kepler) > 0.01) problems.add(String.format("Mars's year is %.3f Overworld years (Kepler says %.3f)", yearRatio, kepler));
        if (!(m.soi > 10 * m.radius && m.soi < 0.5 * (m.orbit.a() - e.orbit.a()))) problems.add(String.format("odd sphere of influence %.0f m", m.soi));
        if (s.soiAt(m.position(1000), 1000) != m) problems.add("Mars's centre isn't inside its own sphere of influence");
        double day = s.solarDay(m);
        if (Math.abs(day - SolarSystem.MARS_SOLAR_DAY) > 0.5) problems.add(String.format("solar day %.1f s, wanted %.0f", day, SolarSystem.MARS_SOLAR_DAY));
        lines.add(String.format("Orbit: %.0f km from the Sun (Overworld %.0f km), %.0f m/s, year %.0f s = %.2f Overworld years; sphere of influence %.1f km (%.0f radii)",
                m.orbit.a() / 1000, e.orbit.a() / 1000, m.orbit.a() * m.orbit.n(), m.orbit.period(), yearRatio, m.soi / 1000, m.soi / m.radius));

        // the Sun crosses the sky once per solar day: measured from the sky model itself
        double t0 = src.getServer().overworld().getGameTime() / 20.0;
        D3 a = Celestial.sunBody(Planets.MARS.dimension(), t0), b = Celestial.sunBody(Planets.MARS.dimension(), t0 + day),
                h = Celestial.sunBody(Planets.MARS.dimension(), t0 + day / 2);
        double sameAngle = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, a.normalize().dot(b.normalize())))));
        double halfDot = new D3(a.x(), 0, a.z()).normalize().dot(new D3(h.x(), 0, h.z()).normalize());
        if (sameAngle > 1.0) problems.add(String.format("after one solar day the Sun is %.2f degrees off", sameAngle));
        if (halfDot > -0.99) problems.add("half a solar day later the Sun isn't on the other side");
        if (Celestial.bodyOf(Planets.MARS.dimension()) != m) problems.add("the sky doesn't know Mars's dimension is Mars");
        if (Celestial.spinRate(Planets.MARS.dimension()) != m.spinRate) problems.add("Mars turns at the wrong rate in the sky and physics");
        if (!Level.OVERWORLD.equals(Celestial.otherDimension(Planets.MARS.dimension()))) problems.add("from Mars the other body in the sky isn't the Overworld");
        lines.add(String.format("Day: solar %.0f s (sidereal %.0f s); after a day the Sun is back within %.3f degrees", day, 2 * Math.PI / m.spinRate, sameAngle));

        // the next transfer window: a Hohmann coast from the Overworld's orbit at the window reaches Mars
        double[] w = s.nextHohmann(e, m, t0);
        D3 r0 = e.position(w[0]), v0dir = e.velocity(w[0]).normalize();
        double mu = s.sun.mu, r1 = e.orbit.a(), r2 = m.orbit.a();
        double vT = Math.sqrt(mu * (2 / r1 - 2 / (r1 + r2)));
        Kepler.State arr = Kepler.propagate(mu, r0, v0dir.scale(vT), w[1]);
        double miss = arr.r().sub(m.position(w[0] + w[1])).length();
        if (miss > 0.5 * m.soi) problems.add(String.format("a transfer from the window misses Mars by %.1f km (sphere of influence %.1f km)", miss / 1000, m.soi / 1000));
        double dv = vT - e.orbit.a() * e.orbit.n();
        lines.add(String.format("Next window in %.0f min (then every %.0f min): leave the Overworld's orbit %.1f m/s faster, %.0f min to Mars, arriving %.0f m from its centre",
                (w[0] - t0) / 60, s.synodic(e, m) / 60, dv, w[1] / 60, miss));

        // ---- hand-off, air, weather
        if (!Planets.MARS.dimension().equals(HandOff.dimensionOf(m))) problems.add("ships coming down to Mars have no dimension to go to");
        com.spacemod.planet.Atmosphere.Air air = com.spacemod.planet.Atmosphere.of(Planets.MARS.dimension());
        if (!air.any()) problems.add("Mars has no air");
        else if (air.density(0) >= com.spacemod.planet.Atmosphere.of("Overworld").density(0)) problems.add("Mars's air isn't thinner than the Overworld's");
        double top = MarsTerrain.volcanoHeight(mars.radius()) + 30;
        if (HandOff.hDown(m) <= Math.max(top, air.ceiling())) problems.add(String.format("hand-off at %.0f m is below the volcanoes or the air", HandOff.hDown(m)));
        if (level != null && com.spacemod.weather.WeatherLocal.applies(level)) problems.add("the water weather would run on Mars");
        if (level != null && com.spacemod.weather.Weather.of(level) != null) problems.add("a weather simulation is running on Mars");
        if (!Planets.dry(Planets.MARS.dimension())) problems.add("the globe would draw seas on Mars");
        lines.add(String.format("Air: %.4f at the datum (Overworld %.4f), top %.0f m; hand-off %.0f m up, down at %.0f m; no water weather",
                air.density(0), com.spacemod.planet.Atmosphere.of("Overworld").density(0), air.ceiling(), HandOff.hUp(m), HandOff.hDown(m)));

        // ---- terrain over the whole sphere (equal-area points)
        double R = mars.radius();
        int n = 6000;
        double lo = 1e9, hi = -1e9, lowShare = 0, polarShare = 0;
        double golden = Math.PI * (3 - Math.sqrt(5));
        for (int i = 0; i < n; i++) {
            double y = 1 - 2 * (i + 0.5) / n, r = Math.sqrt(1 - y * y), th = golden * i;
            double px = r * Math.cos(th), pz = r * Math.sin(th);
            double z = MarsTerrain.relief(px, y, pz, R);
            lo = Math.min(lo, z); hi = Math.max(hi, z);
            double cl = MarsTerrain.climate(px, y, pz, R);
            if (cl > 0.5) lowShare++;
            if (cl < -0.5) polarShare++;
        }
        lowShare /= n; polarShare /= n;
        if (lo < -110 || hi > 240) problems.add(String.format("terrain from %.0f to %.0f leaves the allowed -110..240", lo, hi));
        if (lowShare < 0.15 || lowShare > 0.45) problems.add(String.format("lowlands cover %.0f%% (wanted 15-45%%)", lowShare * 100));
        if (polarShare < 0.02 || polarShare > 0.12) problems.add(String.format("polar caps cover %.1f%% (wanted 2-12%%)", polarShare * 100));
        double[] v = MarsTerrainProbe.dir(18, -134);
        double peak = 0;
        for (int i = -3; i <= 3; i++) for (int j = -3; j <= 3; j++) {
            double[] q = MarsTerrainProbe.dir(18 + i * 0.3, -134 + j * 0.3);
            peak = Math.max(peak, MarsTerrain.relief(q[0], q[1], q[2], R));
        }
        double want = MarsTerrain.volcanoHeight(R);
        if (peak < 0.8 * want) problems.add(String.format("the great volcano only reaches %.0f (wanted about %.0f)", peak, want));
        double[] cm = MarsTerrainProbe.dir(-8, -55);
        double floor = MarsTerrain.relief(cm[0], cm[1], cm[2], R);
        double[] beside = MarsTerrainProbe.dir(-8 + Math.toDegrees(3 * MarsTerrain.canyonWidth(R) / R), -55);
        double rim = MarsTerrain.relief(beside[0], beside[1], beside[2], R);
        if (rim - floor < 0.5 * MarsTerrain.canyonDepth(R)) problems.add(String.format("the canyon is only %.0f deep (floor %.0f, beside it %.0f)", rim - floor, floor, rim));
        lines.add(String.format("Terrain: %.0f to %.0f above the datum; lowlands %.0f%%, polar caps %.1f%%; great volcano %.0f high, canyon %.0f deep",
                lo, hi, lowShare * 100, polarShare * 100, peak, rim - floor));

        // ---- where you stand, if on Mars
        ServerPlayer p = src.getPlayer();
        if (p != null && level != null && p.level() == level) {
            int x = p.getBlockX(), z = p.getBlockZ();
            if (level.hasChunkAt(new BlockPos(x, 0, z))) {
                int ground = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
                double wantY = MarsTerrain.height(x, z);
                // terrain is interpolated over 8-block cells and the surface rule adds a top layer
                if (Math.abs(ground - wantY) > 6)
                    problems.add(String.format("ground under you at Y %d, the terrain function says %.1f", ground, wantY));
                int water = 0;
                BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
                for (int dx = -16; dx <= 16; dx += 2) for (int dz = -16; dz <= 16; dz += 2) {
                    if (!level.hasChunkAt(q.set(x + dx, 0, z + dz))) continue;
                    int top2 = level.getHeight(Heightmap.Types.WORLD_SURFACE, x + dx, z + dz);
                    for (int y = top2 - 3; y < top2; y++) if (level.getFluidState(q.set(x + dx, y, z + dz)).is(FluidTags.WATER)) water++;
                }
                if (water > 0) problems.add(water + " water blocks near you");
                var biome = level.getBiome(p.blockPosition()).unwrapKey().map(k -> k.location().toString()).orElse("?");
                lines.add(String.format("Here: ground Y %d (terrain function %.1f), biome %s, block %s, %s",
                        ground, wantY, biome, level.getBlockState(new BlockPos(x, ground, z)).getBlock().getName().getString(),
                        water == 0 ? "no water near" : water + " water blocks near"));
            }
        } else {
            lines.add("(Stand on Mars and run this again to check the ground there too: /execute in spacemod:mars run planet tp 0 -55)");
        }
    }

    /** Directions by latitude and longitude, as MarsTerrain places its features. */
    private static final class MarsTerrainProbe {
        static double[] dir(double latDeg, double lonDeg) {
            double la = Math.toRadians(latDeg), lo = Math.toRadians(lonDeg);
            return new double[]{Math.cos(la) * Math.cos(lo), Math.sin(la), Math.cos(la) * Math.sin(lo)};
        }
    }
}
