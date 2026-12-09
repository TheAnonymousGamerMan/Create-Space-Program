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
