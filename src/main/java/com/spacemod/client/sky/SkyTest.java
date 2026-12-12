package com.spacemod.client.sky;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * /spacemod test sky (client, Dec 6): the sky your game actually uses, not just what the worlds ask
 * for. The Nether and Titan had vanilla's cave sky (no Sun, no stars) while /spacemod test nether
 * passed, because MoonEffects registered vanilla's inherited DimensionSpecialEffects.NetherEffects
 * under our name. For every dimension type of this mod (and the Overworld's) in your game:
 *  - the effects the game picks for it have a NORMAL sky (drawn by LocalSkyRenderer);
 *  - for the mod's own types they are the mod's own effects (com.spacemod...), not vanilla's;
 *  - airless worlds get no sunrise glow (Mars has thin air and no glow either: allowed).
 * And where you are (a round planet or space): the sky was last drawn by the mod.
 * PASSED or the problems.
 */
public final class SkyTest {
    private SkyTest() {}

    public static void register(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("test")
                .then(Commands.literal("sky").executes(c -> run()))));
    }

    private static int run() {
        Minecraft mc = Minecraft.getInstance();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        if (mc.level == null) return say("Sky test: no world.");
        var reg = mc.level.registryAccess().registryOrThrow(Registries.DIMENSION_TYPE);
        int checked = 0;
        for (var entry : reg.entrySet()) {
            var id = entry.getKey().location();
            boolean ours = id.getNamespace().equals(com.spacemod.SpaceMod.MODID);
            if (!ours && !id.toString().equals("minecraft:overworld")) continue;
            var type = entry.getValue();
            DimensionSpecialEffects fx = DimensionSpecialEffects.forType(type);
            String cls = fx.getClass().getName();
            checked++;
            String row = String.format("%s: effects %s -> %s (%s)", id, type.effectsLocation(), cls.replace("net.minecraft.client.renderer.", ""), fx.skyType());
            if (fx.skyType() != DimensionSpecialEffects.SkyType.NORMAL) problems.add(id + " gets a " + fx.skyType() + " sky (" + cls + "): no Sun, stars or space");
            if (ours && !cls.startsWith("com.spacemod.")) problems.add(id + " gets vanilla's effects " + cls + " instead of the mod's");
            // airless: no sunrise glow (MoonEffects); with air: one (NetherEffects, the Overworld's)
            ResourceKeyHelper k = ResourceKeyHelper.of(id);
            if (k.planetWithAir != null) {
                boolean glows = fx.getSunriseColor(0.75F, 0F) != null || fx.getSunriseColor(0.25F, 0F) != null;
                if (!k.planetWithAir && glows) problems.add(id + ": an airless world has a sky with sunrise glow");
                row += k.planetWithAir ? ", air" : ", airless";
            }
            lines.add(row);
        }
        if (checked == 0) problems.add("no dimension types of the mod found in your game");
        var planet = com.spacemod.planet.Planets.round(mc.level.dimension());
        if (planet != null) {
            var seams = com.spacemod.planet.SeamChecks.run(com.spacemod.planet.Atlas.of(planet.circumference()));
            lines.add(String.format("Seams: max sky turn %.4f deg over 0.02 blocks, %d chunk samples, %d missing, %d remapped at face switches",
                    seams.maxTurn(), seams.samples(), seams.missing(), seams.remapped()));
            if (!seams.passed()) problems.add("seam orientation or chunk placement changed unexpectedly");
            if (mc.player != null) {
                int cx = mc.player.getBlockX() >> 4, cz = mc.player.getBlockZ() >> 4;
                int radius = Math.min(3, Math.max(1, mc.options.getEffectiveRenderDistance() - 1));
                int loaded = 0, total = 0;
                for (int x = cx - radius; x <= cx + radius; x++) {
                    for (int z = cz - radius; z <= cz + radius; z++) {
                        total++;
                        if (com.spacemod.client.map.MapColours.loaded(mc.level, x, z)) loaded++;
                    }
                }
                var pos = com.spacemod.client.SpaceModClient.mapPosition();
                var sky = LocalSky.get(mc.getTimer().getGameTimeDeltaPartialTick(true));
                lines.add(String.format("Live client chunks around [%d,%d]: %d/%d loaded", cx, cz, loaded, total));
                var coverage = com.spacemod.client.ChunkWatchClient.coverage(mc);
                lines.add(String.format("Live render distance %d: %d/%d loaded, %d missing",
                        coverage.radius(), coverage.loaded(), coverage.total(), coverage.total() - coverage.loaded()));
                if (loaded < total) problems.add("nearby chunks missing, retry after terrain finishes loading");
                if (pos == null) problems.add("no fresh player position");
                else if (sky != null) {
                    double nx = sky.axes().x().y(), nz = sky.axes().z().y();
                    double diff = Math.toDegrees(Math.atan2(nx * pos.northZ() - nz * pos.northX(),
                            nx * pos.northX() + nz * pos.northZ()));
                    lines.add(String.format("Live face %s, map %.4f / %.4f deg, camera vs map north %.3f deg",
                            pos.face(), pos.lat(), pos.lon(), diff));
                }
            }
        }
        // where you are
        var here = mc.level.dimension();
        boolean round = com.spacemod.planet.Planets.round(here) != null || here.location().equals(com.spacemod.SpaceMod.id("space"));
        String note = LocalSkyRenderer.lastNote;
        lines.add("Here (" + here.location() + "): sky " + note);
        if (round && !note.startsWith("drawn here") && !note.startsWith("fog only") && !note.startsWith("none (in"))
            problems.add("the sky here isn't drawn by the mod: " + note);
        // the Nether's sky (Dec 8): dark red or black, never blue
        if (here.equals(net.minecraft.world.level.Level.NETHER) && mc.player != null) {
            net.minecraft.world.phys.Vec3 c = mc.level.getSkyColor(mc.player.position(), 0);
            lines.add(String.format("Nether sky colour now: %.2f %.2f %.2f", c.x, c.y, c.z));
            if (c.z > c.x + 1e-6 || c.y > c.x + 1e-6) problems.add(String.format("the Nether's sky isn't red or black (%.2f %.2f %.2f)", c.x, c.y, c.z));
        }
        // a moon partly behind a giant (Dec 10): the giant's near side goes into the depth buffer
        // first (GlobeRenderer.drawDepthCap); its points must lie on the giant and end at its limb
        {
            double[] d = {0.36, 0.48, 0.8};
            double dist = 50, r = 20;
            double[][] ac = com.spacemod.client.globe.GlobeRenderer.across(d);
            double limb = com.spacemod.client.globe.GlobeRenderer.limbAngle(dist, r), worst = 0, tangent = 0;
            for (int i = 0; i <= 8; i++) for (int j = 0; j < 16; j++) {
                double[] p = com.spacemod.client.globe.GlobeRenderer.capPoint(d, ac, dist, r, limb * i / 8, 2 * Math.PI * j / 16);
                double[] q = {p[0] - d[0] * dist, p[1] - d[1] * dist, p[2] - d[2] * dist};
                worst = Math.max(worst, Math.abs(Math.sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2]) - r));
                if (i == 8) tangent = Math.max(tangent, Math.abs((p[0] * q[0] + p[1] * q[1] + p[2] * q[2]) / (r * Math.sqrt(p[0] * p[0] + p[1] * p[1] + p[2] * p[2]))));
            }
            double[] near = com.spacemod.client.globe.GlobeRenderer.capPoint(d, ac, dist, r, 0, 0);
            double nearD = Math.sqrt(near[0] * near[0] + near[1] * near[1] + near[2] * near[2]);
            lines.add(String.format("Giant in front of a moon: cap off the sphere by %.1e, limb off tangent by %.1e, nearest point %.3f (want %.3f); now: %s",
                    worst, tangent, nearD, dist - r, com.spacemod.client.globe.GlobeRenderer.lastOcclusion));
            if (worst > 1e-9 * r || tangent > 1e-9 || Math.abs(nearD - (dist - r)) > 1e-9 * dist) problems.add("the giant's depth cap is off its sphere or limb");
        }
        // every body in the sky (Dec 10: Mars, the Nether, Pluto and the giants' moons were missing):
        // the look rules, then how many this frame drew
        {
            com.spacemod.orbit.D3 sun = new com.spacemod.orbit.D3(1, 0, 0);
            double minR = LocalSkyRenderer.MIN_PX * LocalSkyRenderer.pixelAngle;
            LocalSkyRenderer.Look full = LocalSkyRenderer.look(new com.spacemod.orbit.D3(-1000, 0, 0), 1, sun, minR); // Sun behind the camera
            LocalSkyRenderer.Look fresh = LocalSkyRenderer.look(new com.spacemod.orbit.D3(1000, 0, 0), 1, sun, minR); // Sun behind the body
            LocalSkyRenderer.Look tiny = LocalSkyRenderer.look(new com.spacemod.orbit.D3(0, 0, 1e6), 1, sun, minR);
            LocalSkyRenderer.Look big = LocalSkyRenderer.look(new com.spacemod.orbit.D3(0, 0, 50), 1, sun, minR);
            if (Math.abs(full.lit() - 1) > 1e-9 || Math.abs(fresh.lit()) > 1e-9) problems.add("a body's phase is wrong");
            if (!tiny.scaledUp() || Math.abs(tiny.drawn() - minR) > 1e-12) problems.add("a tiny body isn't drawn " + LocalSkyRenderer.MIN_PX + " pixels wide");
            if (big.scaledUp() || Math.abs(big.drawn() - big.alpha()) > 1e-12) problems.add("a near body isn't drawn at its true size");
            int n = LocalSkyRenderer.lastBodies;
            var sys = com.spacemod.orbit.Celestial.system();
            lines.add(String.format("Other bodies drawn last frame: %d (of %d besides the Sun, home, the paired body and the giants), each with its map, at least %.1f px across (%.3f deg at this zoom)",
                    n, sys.bodies().size() - 7, 2 * LocalSkyRenderer.MIN_PX, 2 * Math.toDegrees(minR)));
            if (here.location().equals(com.spacemod.SpaceMod.id("space")) && n == 0) problems.add("in space, but no planets or moons besides the giants were drawn");
        }
        // the ground's curve (Dec 10): at least groundCurve of the true curve on a round planet
        if (com.spacemod.planet.Planets.round(here) != null) {
            double want;
            try { want = com.spacemod.client.globe.GlobeConfig.CURVATURE.get() ? com.spacemod.client.globe.GlobeConfig.GROUND_CURVE.get() : 0; }
            catch (IllegalStateException e) { want = 0; }
            float amt = com.spacemod.client.globe.Curvature.amount, R = com.spacemod.client.globe.Curvature.radius;
            double[] at64 = com.spacemod.client.globe.Curvature.bend(64, 0, 0);
            lines.add(String.format("Ground curve: %.2f of the true curve (radius %.0f): the ground 64 blocks away is drawn %.1f blocks lower, horizon from 3 blocks up %.0f blocks",
                    amt, R, -at64[1], Math.sqrt(2 * R * 3)));
            if (amt + 1e-6 < want) problems.add(String.format("the ground curve is %.2f, the setting asks for %.2f", amt, want));
        }
        say("Sky test:");
        for (String l : lines) say("  " + l);
        String end = problems.isEmpty() ? "Sky test PASSED" : "Sky test found problems: " + String.join("; ", problems);
        say(end);
        com.spacemod.SpaceMod.LOGGER.info("[sky test] {} | {}", end, String.join(" | ", lines));
        return problems.isEmpty() ? 1 : 0;
    }

    /** Whether a dimension type's planet has air (null: not a planet, e.g. space). */
    private record ResourceKeyHelper(Boolean planetWithAir) {
        static ResourceKeyHelper of(net.minecraft.resources.ResourceLocation typeId) {
            if (typeId.toString().equals("minecraft:overworld")) return new ResourceKeyHelper(true);
            if (typeId.getPath().equals("space")) return new ResourceKeyHelper(null);
            // the mod's types are named after their worlds; the Nether's world is minecraft:the_nether
            var dim = typeId.getPath().equals("nether") ? net.minecraft.world.level.Level.NETHER
                    : net.minecraft.resources.ResourceKey.create(Registries.DIMENSION, typeId);
            if (com.spacemod.planet.Planets.get(dim) == null) return new ResourceKeyHelper(null);
            return new ResourceKeyHelper(com.spacemod.planet.Planets.hasAir(dim));
        }
    }

    private static int say(String s) {
        var p = Minecraft.getInstance().player;
        if (p != null) p.displayClientMessage(Component.literal(s), false);
        return 1;
    }
}
