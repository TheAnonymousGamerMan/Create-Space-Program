package com.spacemod.planet.globe;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.planet.Atlas;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.planet.ReliefGrid;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * /spacemod test relief (Dec 6): the maps' relief shading (ReliefGrid), which lights each planet's
 * ridges in the orbit map from its globe survey. Checks that a grid built from a known pattern
 * gives that pattern back anywhere on the sphere (faces, edges, corners), that flat ground and
 * the sea shade 1, and that a slope facing the light is brighter and one facing away darker; then,
 * for each round planet (Moon first, the smallest), that a small survey of the real world
 * generator matches the generator's heights at random places, and that its ridges really vary
 * the shading. PASSED or the problems.
 */
public final class ReliefTest {
    private ReliefTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("relief").executes(ReliefTest::run))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            synthetic(lines, problems);
            for (Planet p : Planets.ALL) {
                ServerLevel level = src.getServer().getLevel(p.dimension());
                Planet round = Planets.round(p.dimension());
                if (level == null || round == null || Planets.isSun(p.dimension())) continue;
                real(level, round, lines, problems);
            }
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            com.spacemod.SpaceMod.LOGGER.error("[relief] test crashed", e);
        }
        for (String l : lines) {
            src.sendSuccess(() -> Component.literal(l), false);
            com.spacemod.SpaceMod.LOGGER.info("[relief] {}", l);
        }
        String end = problems.isEmpty() ? "Relief test PASSED" : "Relief test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        com.spacemod.SpaceMod.LOGGER.info("[relief] {}", end);
        return problems.isEmpty() ? 1 : 0;
    }

    /** A smooth pattern on the sphere, in blocks above sea level 63. */
    private static double pattern(CubeSphere.V3 p) {
        return 63 + 40 * Math.sin(3 * p.x()) * Math.cos(2 * p.z()) + 25 * p.y();
    }

    static void synthetic(List<String> lines, List<String> problems) {
        int circ = 4096, res = 64;
        Atlas atlas = Atlas.of(circ);
        CubeSphere sph = atlas.sphere();
        ReliefGrid g = new ReliefGrid(res, 0);
        for (CubeSphere.Face f : CubeSphere.Face.values()) {
            short[] h = new short[res * res];
            for (int j = 0; j < res; j++) for (int i = 0; i < res; i++) {
                double hx = atlas.x0(f) + (i + 0.5) * atlas.size() / res, hz = atlas.z0(f) + (j + 0.5) * atlas.size() / res;
                h[j * res + i] = (short) Math.round(pattern(sph.point(f, hx, hz)));
            }
            g.put(f.ordinal(), h);
        }
        Random rnd = new Random(3);
        double worst = 0;
        for (int k = 0; k < 4000; k++) {
            CubeSphere.V3 p = new CubeSphere.V3(rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian()).normalize();
            worst = Math.max(worst, Math.abs(g.height(p) - pattern(p)));
        }
        if (worst > 3.0) problems.add(String.format("the grid gives heights up to %.1f blocks off a known pattern", worst));
        // flat ground: no shading
        ReliefGrid flat = new ReliefGrid(16, 63);
        for (int f = 0; f < 6; f++) { short[] h = new short[256]; java.util.Arrays.fill(h, (short) 63); flat.put(f, h); }
        CubeSphere.V3 p0 = new CubeSphere.V3(0.3, 0.5, 0.81).normalize();
        double sFlat = flat.shade(p0, new CubeSphere.V3(1, 0, 0), 652, 6);
        if (Math.abs(sFlat - 1) > 1e-6) problems.add("flat ground is shaded " + sFlat);
        // slopes: lit from the side they face, darker on the other side
        double lit = 0, dark = 0;
        int n = 0;
        for (int k = 0; k < 400; k++) {
            CubeSphere.V3 p = new CubeSphere.V3(rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian()).normalize();
            double d = 0.01;
            CubeSphere.V3 t1 = p.cross(new CubeSphere.V3(0, 1, 0)).normalize();
            if (!(t1.length() > 0.5)) continue;
            double up = pattern(p.add(t1.scale(d)).normalize()) - pattern(p.add(t1.scale(-d)).normalize());
            if (Math.abs(up) < 2) continue;
            CubeSphere.V3 towardsDown = t1.scale(up > 0 ? -1 : 1); // the slope faces down-hill
            CubeSphere.V3 light = p.add(towardsDown).normalize();
            CubeSphere.V3 against = p.add(towardsDown.scale(-1)).normalize();
            lit += g.shade(p, light, 652, 6);
            dark += g.shade(p, against, 652, 6);
            n++;
        }
        if (n > 0 && !(lit / n > 1.02 && dark / n < 0.98)) problems.add(String.format("slopes aren't lit the right way (facing %.2f, away %.2f)", lit / n, dark / n));
        lines.add(String.format("Grid: a known pattern back within %.1f blocks everywhere; flat shades %.2f; slopes facing the light %.2f, facing away %.2f",
                worst, sFlat, n > 0 ? lit / n : 1, n > 0 ? dark / n : 1));
    }

    static void real(ServerLevel level, Planet planet, List<String> lines, List<String> problems) throws Exception {
        int res = 32;
        GlobeSurvey.Grid grid = GlobeSurvey.sample(level, planet, res);
        ReliefGrid g = new ReliefGrid(res, grid.seaLevel());
        for (int f = 0; f < 6; f++) g.put(f, grid.heights()[f]);
        Atlas atlas = Atlas.of(planet.circumference());
        var gen = level.getChunkSource().getGenerator();
        var rs = level.getChunkSource().randomState();
        Random rnd = new Random(5);
        int off = 0, n = 40;
        double sum = 0;
        for (int k = 0; k < n; k++) {
            CubeSphere.Face f = CubeSphere.Face.values()[rnd.nextInt(6)];
            int i = rnd.nextInt(res), j = rnd.nextInt(res);
            int[] b = GlobeSurvey.texelBlock(atlas, f, res, i, j);
            int want = Math.max(gen.getBaseHeight(b[0], b[1], Heightmap.Types.OCEAN_FLOOR_WG, level, rs), grid.seaLevel());
            double hx = atlas.x0(f) + (i + 0.5) * atlas.size() / res, hz = atlas.z0(f) + (j + 0.5) * atlas.size() / res;
            double got = g.height(atlas.sphere().point(f, hx, hz));
            sum += Math.abs(got - want);
            if (Math.abs(got - want) > 1.5) off++;
        }
        if (off > n / 10) problems.add(String.format("%s: the relief grid disagrees with the world generator at %d of %d texels", planet.name(), off, n));
        // the ridges vary the shading
        double lo = 9, hi = -9;
        CubeSphere.V3 light = new CubeSphere.V3(0.6, 0.6, 0.53).normalize();
        for (int k = 0; k < 600; k++) {
            CubeSphere.V3 p = new CubeSphere.V3(rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian()).normalize();
            double s = g.shade(p, light, planet.radius(), 3);
            lo = Math.min(lo, s);
            hi = Math.max(hi, s);
        }
        if (!(hi - lo > 0.05)) problems.add(String.format("%s: the shading hardly varies (%.2f..%.2f)", planet.name(), lo, hi));
        lines.add(String.format("%s: grid vs generator %.2f blocks off on average; shading %.2f..%.2f", planet.name(), sum / n, lo, hi));
    }
}
