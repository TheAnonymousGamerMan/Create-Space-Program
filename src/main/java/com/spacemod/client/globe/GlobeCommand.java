package com.spacemod.client.globe;

import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;

/**
 * Client commands (the client answers these itself; everything else under /spacemod goes to the server):
 * /spacemod globe [stats]  texture sizes and memory, explored vs approximate share, draw time
 * /spacemod globe mark     tint terrain that comes from the world generator survey (not yet seen) magenta, or back
 * /spacemod globe reload   forget the face textures and ask the server again
 * /spacemod test globe     is the planet drawn at full sharpness
 */
public final class GlobeCommand {
    private GlobeCommand() {}

    public static void register(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("test").then(Commands.literal("globe").executes(c -> test()))));
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("globe")
                .executes(c -> say(GlobeClient.stats() + " | " + GlobeRenderer.stats()))
                .then(Commands.literal("stats").executes(c -> say(GlobeClient.stats() + " | " + GlobeRenderer.stats())))
                .then(Commands.literal("mark").executes(c -> {
                    GlobeClient.mark = !GlobeClient.mark;
                    GlobeClient.repaintAll();
                    return say(GlobeClient.mark ? "Approximate terrain (from the world generator, not seen yet) is tinted magenta."
                            : "Approximate terrain is drawn normally (slightly desaturated).");
                }))
                .then(Commands.literal("curve").executes(c -> {
                    boolean on = !GlobeConfig.CURVATURE.get();
                    GlobeConfig.CURVATURE.set(on);
                    return say("Planet curve on the real world: " + (on ? "on" : "off (flat, as vanilla)") + ". Run again to switch back.");
                }))
                .then(Commands.literal("corners").executes(c -> {
                    boolean on = !com.spacemod.client.corner.CornerConfig.SEAMLESS.get();
                    com.spacemod.client.corner.CornerConfig.SEAMLESS.set(on);
                    return say("Seamless cube corners (the corner fan): " + (on ? "on" : "off") + ". Run again to switch back.");
                }))
                .then(Commands.literal("reload").executes(c -> {
                    GlobeClient.reload();
                    return say("Globe textures dropped; asking the server again.");
                }))));
    }

    /** /spacemod test globe: is the planet drawn at full sharpness (survey, textures, mipmaps, relief)? */
    private static int test() {
        java.util.List<String> lines = new java.util.ArrayList<>(), problems = new java.util.ArrayList<>();
        GlobeClient.test(lines, problems);
        GlobeRenderer.test(lines, problems);
        var mc = Minecraft.getInstance();
        com.spacemod.planet.Planet here = mc.level == null ? null : com.spacemod.planet.Planets.round(mc.level.dimension());
        if (here == null) here = com.spacemod.client.space.OrbitView.planet();
        if (here != null) {
            var other = com.spacemod.orbit.Celestial.otherDimension(here.dimension());
            if (other != null) lines.add(other.location().getPath() + " in the sky: " + com.spacemod.client.sky.SkyTextures.describe(other));
        }
        say("Globe test:");
        for (String l : lines) say("  " + l);
        if (problems.isEmpty()) say("Globe test PASSED.");
        else {
            say("Globe test: " + problems.size() + " problem(s):");
            for (String p : problems) say("  - " + p);
        }
        return problems.isEmpty() ? 1 : 0;
    }

    private static int say(String s) {
        com.spacemod.SpaceMod.LOGGER.info("[globe test] {}", s);
        var p = Minecraft.getInstance().player;
        if (p != null) p.displayClientMessage(Component.literal(s), false);
        return 1;
    }
}
