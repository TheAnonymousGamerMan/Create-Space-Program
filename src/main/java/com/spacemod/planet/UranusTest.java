package com.spacemod.planet;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.flight.Flight;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.PlanetFrame;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.orbit.TransferPlanner;
import com.spacemod.space.HandOff;
import com.spacemod.worldgen.UranusTerrain;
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
 * /spacemod test uranus (Dec 6): Uranus on its side, its rings and its five big moons.
 *  - Uranus: smaller than Saturn (0.4 of Jupiter's radius), beyond Saturn with the spheres of
 *    influence apart, its axis tipped 98 degrees, no dimension (orbit only) with the gas giants'
 *    air and push-back, pale cyan clouds, the planner to it from the Overworld.
 *  - Rings: in its (sideways) equator, narrow and dark between 1.62 and 2.02 radii, the epsilon
 *    ring the brightest, clear gaps between, every moon's sphere of influence outside them.
 *  - Miranda, Ariel, Umbriel, Titania, Oberon as worlds: round and the right size, gravity,
 *    round Uranus in its equator inside its sphere of influence and apart from each other, tidally
 *    locked, the solar day (where the Sun isn't near a pole: on a world on its side the hour angle
 *    means little there), airless, a hand-off above the ground, terrain and three biomes each, the
 *    biome source agreeing, the planner from a low Uranus orbit, the ground where you stand.
 *  - All in one: Overworld -> Uranus -> capture -> Titania; plans to its moons go to Uranus first.
 * PASSED or the problems.
 */
public final class UranusTest {
    private UranusTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("uranus").executes(UranusTest::run))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            check(src, lines, problems);
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            com.spacemod.SpaceMod.LOGGER.error("[uranus] test crashed", e);
        }
        for (String l : lines) {
            src.sendSuccess(() -> Component.literal(l), false);
            com.spacemod.SpaceMod.LOGGER.info("[uranus] {}", l);
        }
        String end = problems.isEmpty() ? "Uranus test PASSED" : "Uranus test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        com.spacemod.SpaceMod.LOGGER.info("[uranus] {}", end);
        return problems.isEmpty() ? 1 : 0;
    }

    private static void check(CommandSourceStack src, List<String> lines, List<String> problems) {
        SolarSystem s = Celestial.system();
        SolarSystem.Body u = s.uranus, sa = s.saturn, j = s.jupiter;
        double t0 = src.getServer().overworld().getGameTime() / 20.0;

        // ---- Uranus
        if (u == null) { problems.add("there is no Uranus"); return; }
        if (!(u.radius < sa.radius && Math.abs(u.radius / j.radius - 0.4) < 0.01))
            problems.add(String.format("Uranus's radius %.0f isn't 0.4 of Jupiter's %.0f (and under Saturn's %.0f)", u.radius, j.radius, sa.radius));
        if (!(u.mu < sa.mu)) problems.add("Uranus isn't lighter than Saturn");
        if (u.parent != s.sun) problems.add("Uranus doesn't go round the Sun");
        if (!(u.orbit.a() > sa.orbit.a())) problems.add("Uranus isn't beyond Saturn");
        double gap = u.orbit.a() - sa.orbit.a();
        if (u.soi + sa.soi >= gap) problems.add(String.format("Uranus's and Saturn's spheres of influence overlap (%.0f + %.0f vs %.0f km)", u.soi / 1000, sa.soi / 1000, gap / 1000));
        D3 pole = u.fromLocal(new D3(0, 1, 0));
        double tilt = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, pole.dot(new D3(0, 1, 0))))));
        if (Math.abs(tilt - SolarSystem.URANUS_TILT_DEG) > 0.5) problems.add(String.format("Uranus's axis is tipped %.1f°, wanted %.1f° (on its side)", tilt, SolarSystem.URANUS_TILT_DEG));
        if (HandOff.dimensionOf(u) != null) problems.add("Uranus has a dimension (it should be orbit only)");
        if (!GasGiant.is(u) || !GasGiant.ringed(u)) problems.add("Uranus isn't treated as a ringed gas giant");
        Atmosphere.Air air = Atmosphere.of(u.name);
        if (!air.any() || air.ceiling() >= HandOff.hUp(u)) problems.add("Uranus's air is missing or reaches past its warp floor");
        int eq = GasGiant.colour(u.name, 0, 0.5);
        if (!((eq & 0xFF) > (eq >> 16 & 0xFF) + 30 && (eq >> 8 & 0xFF) > (eq >> 16 & 0xFF) + 30)) problems.add(String.format("Uranus's clouds aren't cyan (#%06X)", eq));
        if (eq == GasGiant.colour(sa.name, 0, 0.5) || eq == GasGiant.colour(j.name, 0, 0.5)) problems.add("the giants' textures are mixed up");
        // ---- rings
        double ri = GasGiant.ringInner(u), ro = GasGiant.ringOuter(u);
        float[] eps = GasGiant.ring(u.name, 2.0), alpha = GasGiant.ring(u.name, 1.75), gapR = GasGiant.ring(u.name, 1.95), inside = GasGiant.ring(u.name, 1.5), outside = GasGiant.ring(u.name, 2.2);
        if (!(eps[3] > alpha[3] && alpha[3] > 0.3 && gapR[3] < 0.05 && inside[3] == 0 && outside[3] == 0))
            problems.add(String.format("Uranus's ring opacities wrong: epsilon %.2f, alpha %.2f, gap %.2f, inside %.2f, outside %.2f", eps[3], alpha[3], gapR[3], inside[3], outside[3]));
        if (!(eps[0] < 0.7)) problems.add("Uranus's rings aren't dark");
        // every ring is caught by the drawing samples
        double[] rows = GasGiant.ringSamples(u, 72);
        int seen = 0;
        for (double c : new double[]{1.637, 1.652, 1.666, 1.750, 1.786, 1.834, 1.863, 1.900, 2.000}) {
            for (double r : rows) if (Math.abs(r - c) < 0.002 && GasGiant.ring(u.name, r)[3] > 0.2) { seen++; break; }
        }
        if (seen != 9) problems.add("only " + seen + " of Uranus's 9 rings are drawn");
        D3[] rp = GasGiant.ringPlane(u);
        if (Math.abs(rp[0].dot(pole)) > 1e-9 || Math.abs(rp[1].dot(pole)) > 1e-9) problems.add("the rings aren't in Uranus's equator");
        // ---- routing and the planner to Uranus
        SolarSystem.Body[] bodies = {s.miranda, s.ariel, s.umbriel, s.titania, s.oberon};
        for (SolarSystem.Body m : bodies) {
            if (com.spacemod.space.TimeWarp.firstStop(s.overworld, m) != u || com.spacemod.space.TimeWarp.firstStop(sa, m) != u || com.spacemod.space.TimeWarp.firstStop(s.sun, m) != u)
                problems.add("a plan to " + m.name + " from elsewhere doesn't go to Uranus first");
            if (com.spacemod.space.TimeWarp.firstStop(u, m) != m) problems.add("a plan from round Uranus to " + m.name + " is sent somewhere else first");
        }
        SolarSystem.Body ow = s.overworld;
        double park = ow.radius + HandOff.hUp(ow) + 100;
        TransferPlanner.Plan toU = TransferPlanner.plan(s, ow, u, t0, new D3(park, 0, 0), new D3(0, 0, Math.sqrt(ow.mu / park)), HandOff.hUp(u) + 100);
        if (!toU.ok()) problems.add("the planner can't get from the Overworld to Uranus: " + toU.note());
        lines.add(String.format("Uranus: radius %.0f (Saturn %.0f, Jupiter %.0f), %.2f m/s² at the cloud tops, %.0f km from the Sun (sphere of influence %.0f km, %.0f km clear of Saturn's), year %.0f h, tilt %.1f°; Overworld -> Uranus %s",
                u.radius, sa.radius, j.radius, u.surfaceGravity, u.orbit.a() / 1000, u.soi / 1000, (gap - u.soi - sa.soi) / 1000, u.orbit.period() / 3600, tilt,
                toU.ok() ? String.format("%.1f m/s, %.1f h", toU.dv(), (toU.arrive() - t0) / 3600) : "failed"));
        lines.add(String.format("Rings: %.0f..%.0f m from Uranus's centre, 9 narrow rings; opacity epsilon %.2f, alpha %.2f, gaps %.2f", ri * u.radius, ro * u.radius, eps[3], alpha[3], gapR[3]));
        com.spacemod.planet.JovianTest.allInOne(s, ow, u, s.titania, t0, lines, problems);

        // ---- the moons as worlds
        UranusTerrain.Style[] styles = UranusTerrain.Style.values();
        Planet owp = Planets.get(net.minecraft.world.level.Level.OVERWORLD);
        SolarSystem.Body prev = null;
        for (int k = 0; k < bodies.length; k++) {
            SolarSystem.Body m = bodies[k];
            UranusTerrain.Style st = styles[k];
            boolean big = st == UranusTerrain.Style.TITANIA || st == UranusTerrain.Style.OBERON;
            Planet planet = Planets.round(st.planet().dimension());
            ServerLevel level = src.getServer().getLevel(st.planet().dimension());
            String n = m.name;
            if (!n.equalsIgnoreCase(st.id())) problems.add(n + " is paired with the wrong terrain (" + st.id() + ")");
            if (level == null || planet == null) { problems.add(n + " has no world (dimension) in this world"); continue; }
            int wantC = owp.circumference() / (big ? 2 : 4);
            if (planet.circumference() != wantC) problems.add(String.format("%s: circumference %d, wanted %d", n, planet.circumference(), wantC));
            if (Math.abs(m.radius - planet.radius()) > 1) problems.add(String.format("%s: orbit radius %.0f vs world %.0f", n, m.radius, planet.radius()));
            double g = Flight.gravity(level), want = m.surfaceGravity;
            if (Math.abs(g - want) > 0.02) problems.add(String.format("%s: ship gravity %.2f, wanted %.2f", n, g, want));
            if (Math.abs(planet.gravity() * SolarSystem.OVERWORLD_GRAVITY - want) > 0.01) problems.add(n + ": players' gravity doesn't match");
            PlanetFrame pf = Flight.frame(level);
            if (pf != null && Math.abs(pf.mu - m.mu) > 1e-3 * m.mu) problems.add(n + ": the world pulls with another GM than the orbit");
            if (m.parent != u) problems.add(n + " doesn't go round Uranus");
            if (m.orbit.a() + m.soi >= u.soi) problems.add(n + "'s sphere of influence reaches out of Uranus's");
            if (m.orbit.a() - m.soi < ro * u.radius) problems.add(n + "'s sphere of influence reaches into the rings");
            if (prev != null && m.orbit.a() - prev.orbit.a() <= m.soi + prev.soi)
                problems.add(String.format("%s's and %s's spheres of influence overlap", prev.name, n));
            prev = m;
            double inc = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, m.orbit.pole().dot(pole.negate())))));
            if (inc > 0.5) problems.add(String.format("%s's orbit is tipped %.1f° from Uranus's equator", n, inc));
            // tidal lock
            var dim = st.planet().dimension();
            D3 s1 = Celestial.canonicalToBody(dim, u.position(t0).sub(m.position(t0)), t0).normalize();
            double later = t0 + m.orbit.period() / 3;
            D3 s2 = Celestial.canonicalToBody(dim, u.position(later).sub(m.position(later)), later).normalize();
            double drift = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, s1.dot(s2)))));
            if (drift > 1.0) problems.add(String.format("%s: Uranus wandered %.1f° in its sky (not tidally locked)", n, drift));
            // the solar day: the Sun back at the same hour angle; with the axis 98 degrees from the
            // ecliptic's, the Sun can stand near a pole for years, where the hour angle means little:
            // only checked when the Sun is within 55 degrees of the equator then
            double day = s.solarDay(m);
            D3 a1 = Celestial.sunBody(dim, t0), a2 = Celestial.sunBody(dim, t0 + day);
            double sunLat = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, a1.normalize().y()))));
            String dayNote;
            if (Math.abs(sunLat) < 55) {
                double hour = Math.toDegrees(Math.atan2(a2.z(), a2.x()) - Math.atan2(a1.z(), a1.x()));
                hour = ((hour % 360) + 540) % 360 - 180;
                double axisTilt = Math.acos(Math.min(1, Math.abs(m.fromLocal(new D3(0, 1, 0)).y())));
                double eot = Math.toDegrees(2.5 * Math.pow(Math.tan(axisTilt / 2), 2) * u.orbit.n() * day / Math.max(0.2, Math.cos(Math.toRadians(sunLat)))) + 0.3;
                if (Math.abs(hour) > eot) problems.add(String.format("%s: the Sun is %.1f° off its hour angle after one solar day (allowed %.1f°)", n, hour, eot));
                dayNote = String.format("hour angle back within %.2f°", Math.abs(hour));
            } else dayNote = String.format("not checked (the Sun %.0f° from the equator)", sunLat);
            // air: none
            Atmosphere.Air mair = Atmosphere.of(dim);
            if (Planets.hasAir(dim) || mair.any()) problems.add(n + " has air (it shouldn't)");
            if (!Planets.dry(dim)) problems.add(n + " has seas on its globe (it should be dry)");
            if (!dim.equals(HandOff.dimensionOf(m))) problems.add("ships can't come down to " + n);
            // terrain over the sphere
            double R = planet.radius();
            int samples = 6000;
            double lo = 1e9, hi = -1e9;
            java.util.Map<String, Integer> share = new java.util.TreeMap<>();
            double golden = Math.PI * (3 - Math.sqrt(5));
            for (int i = 0; i < samples; i++) {
                double y = 1 - 2 * (i + 0.5) / samples, r = Math.sqrt(1 - y * y), th = golden * i;
                double px = r * Math.cos(th), pz = r * Math.sin(th);
                double h = UranusTerrain.relief(st, px, y, pz, R);
                lo = Math.min(lo, h);
                hi = Math.max(hi, h);
                share.merge(UranusTerrain.biomeName(st, UranusTerrain.climate(st, px, y, pz, R)), 1, Integer::sum);
            }
            if (lo < -60 || hi > 160) problems.add(String.format("%s: terrain %.0f..%.0f leaves -60..160", n, lo, hi));
            if (HandOff.hDown(m) <= hi + 30) problems.add(n + ": the hand-off is too close to its highest ground");
            StringBuilder mix = new StringBuilder();
            for (var e : share.entrySet()) mix.append(String.format(" %s %.1f%%", e.getKey(), 100.0 * e.getValue() / samples));
            if (share.size() < 3) problems.add(n + " is missing a biome:" + mix);
            // the world's biome source agrees
            var gen = level.getChunkSource().getGenerator();
            var sampler = level.getChunkSource().randomState().sampler();
            int wrong = 0, checked = 0;
            java.util.Random rnd = new java.util.Random(k * 37 + 5);
            for (int i = 0; i < 200; i++) {
                int bx = (rnd.nextInt(planet.circumference()) - planet.circumference() / 2) & ~3, bz = (rnd.nextInt(planet.circumference()) - planet.circumference() / 2) & ~3;
                String got = gen.getBiomeSource().getNoiseBiome(QuartPos.fromBlock(bx), QuartPos.fromBlock(64), QuartPos.fromBlock(bz), sampler)
                        .unwrapKey().map(x -> x.location().getPath()).orElse("?");
                String w = UranusTerrain.biomeName(st, st.climate.compute(new DensityFunction.SinglePointContext(bx, 64, bz)));
                checked++;
                if (!got.equals(w)) wrong++;
            }
            if (wrong > checked * 0.03) problems.add(String.format("%s: the biome source disagrees with the terrain at %d of %d places", n, wrong, checked));
            // the planner from a low Uranus orbit (in its equator, as the moons are)
            double sp = u.radius + HandOff.hUp(u) + 100;
            D3 rr = new D3(sp, 0, 0), vv = new D3(0, 0, Math.sqrt(u.mu / sp));
            TransferPlanner.Plan plan = TransferPlanner.plan(s, u, m, t0, rr, vv, HandOff.hUp(m) + 100);
            if (!plan.ok()) problems.add("the planner can't get from a low Uranus orbit to " + n + ": " + plan.note());
            lines.add(String.format("%s: radius %.0f, %.2f m/s², %.0f km from Uranus (sphere of influence %.1f km), round in %.1f h, day %.1f h (%s); terrain %.0f..%.0f;%s; planner %s",
                    n, R, g, m.orbit.a() / 1000, m.soi / 1000, m.orbit.period() / 3600, day / 3600, dayNote, lo, hi, mix,
                    plan.ok() ? String.format("%.1f m/s", plan.dv()) : "failed"));
            // where you stand
            ServerPlayer p = src.getPlayer();
            if (p != null && p.level() == level && level.hasChunkAt(p.blockPosition())) {
                int x = p.getBlockX(), z = p.getBlockZ();
                int ground = level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) - 1;
                double wantY = UranusTerrain.height(st, x, z);
                if (Math.abs(ground - wantY) > 3) problems.add(String.format("%s: ground under you at Y %d, the terrain says %.1f", n, ground, wantY));
                lines.add(String.format("  here: ground Y %d (terrain %.1f), %s, block %s", ground, wantY,
                        level.getBiome(p.blockPosition()).unwrapKey().map(x2 -> x2.location().getPath()).orElse("?"),
                        level.getBlockState(new BlockPos(x, ground, z)).getBlock().getName().getString()));
            }
        }
    }
}
