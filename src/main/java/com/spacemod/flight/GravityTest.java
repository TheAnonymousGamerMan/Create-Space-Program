package com.spacemod.flight;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.SpaceMod;
import com.spacemod.content.GravityBoots;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ArmorItem;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * /spacemod test gravity (Dec 8): walking gravity and the gravity boots.
 *  - Near the ground every round world gives its full surface gravity (no orbital lightening from
 *    running on a small moon), fading to the orbital value from 48 to 144 blocks up; and a plain
 *    jump (vanilla's jump speed, no air drag) on the lightest world never reaches the fade.
 *  - Gravity boots: the Overworld's gravity on every world, the world's own without them; the item
 *    and its recipe exist.
 *  - Where you stand: your gravity now against what it should be (boots or not), if you're within
 *    48 blocks of the ground on a round world.
 * Also shows, for the small airless worlds, how much of their pull the old rule took away from a
 * player running at sprint speed. PASSED or the problems.
 */
public final class GravityTest {
    private GravityTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("gravity").executes(GravityTest::run))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            check(src, lines, problems);
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            SpaceMod.LOGGER.error("[gravity] test crashed", e);
        }
        for (String l : lines) {
            src.sendSuccess(() -> Component.literal(l), false);
            SpaceMod.LOGGER.info("[gravity] {}", l);
        }
        String end = problems.isEmpty() ? "Gravity test PASSED" : "Gravity test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        SpaceMod.LOGGER.info("[gravity] {}", end);
        return problems.isEmpty() ? 1 : 0;
    }

    private static void check(CommandSourceStack src, List<String> lines, List<String> problems) {
        // the blend near the ground
        double[][] cases = {{0, 0}, {OrbitalGravity.NEAR_GROUND, 0}, {OrbitalGravity.NEAR_GROUND + OrbitalGravity.FADE / 2, 0.5},
                {OrbitalGravity.NEAR_GROUND + OrbitalGravity.FADE, 1}, {500, 1}, {-3, 0}};
        for (double[] k : cases) {
            double b = OrbitalGravity.groundBlend(100 + k[0], 100);
            if (Math.abs(b - k[1]) > 1e-9) problems.add(String.format("ground blend %.2f at %.0f blocks up, wanted %.2f", b, k[0], k[1]));
        }
        // jumps stay in the full-gravity zone (Dec 8: on Charon every jump went into the fade)
        double worstJump = 0;
        String worstName = "";
        for (Planet p : Planets.ALL) {
            if (Planets.round(p.dimension()) == null || p.gravity() <= 0) continue;
            double peak = 0.42 * 0.42 / (2 * 0.08 * p.gravity()); // blocks, vanilla jump 0.42 b/tick, no drag
            if (peak > worstJump) { worstJump = peak; worstName = p.name(); }
        }
        if (worstJump >= OrbitalGravity.NEAR_GROUND) problems.add(String.format("a jump on %s rises %.0f blocks, into the orbital fade (from %.0f)", worstName, worstJump, OrbitalGravity.NEAR_GROUND));
        lines.add(String.format("Highest plain jump: %.0f blocks on %s (full gravity up to %.0f)", worstJump, worstName, OrbitalGravity.NEAR_GROUND));
        // boots on every world
        StringBuilder before = new StringBuilder();
        SolarSystem sys = Celestial.system();
        for (Planet p : Planets.ALL) {
            double g = p.gravity();
            if (Math.abs(GravityBoots.surfaceScale(false, g) - g) > 1e-12) problems.add(p.name() + ": without boots the gravity isn't the world's");
            if (Math.abs(GravityBoots.surfaceScale(true, g) - 1.0) > 1e-12) problems.add(p.name() + ": with boots the gravity isn't the Overworld's");
            // what the old rule took from a sprinting player on the airless worlds (surface in the blend)
            Planet round = Planets.round(p.dimension());
            SolarSystem.Body b = Celestial.bodyOf(p.dimension());
            if (round != null && b != null && !Planets.hasAir(p.dimension()) && !Planets.isSun(p.dimension())) {
                double r = round.radius(), u = 5.6;
                double lost = Math.min(1, u * u / r / b.surfaceGravity);
                if (lost > 0.05) before.append(String.format(" %s %.0f%%", p.name(), 100 * lost));
            }
        }
        if (before.length() > 0) lines.add("Before: sprinting took this much of the pull away on the small airless worlds (now none near the ground):" + before);
        // the item, its armour and its recipe
        ArmorItem boots = GravityBoots.ITEM.get();
        if (boots == null || boots.getType() != ArmorItem.Type.BOOTS) problems.add("the gravity boots item is missing or not boots");
        var recipe = src.getServer().getRecipeManager().byKey(SpaceMod.id("gravity_boots"));
        if (recipe.isEmpty()) problems.add("no recipe for the gravity boots");
        // you, now
        ServerPlayer pl = src.getPlayer();
        if (pl != null && pl.level() instanceof ServerLevel level) {
            Planet planet = Planets.round(level.dimension());
            boolean on = GravityBoots.wearing(pl);
            if (planet == null) {
                lines.add("You're not on a round world: stand on one (with or without the boots) to check your own gravity.");
            } else {
                double blend = OrbitalGravity.groundBlend(level, pl);
                double have = pl.getAttributeValue(Attributes.GRAVITY) / 0.08, want = GravityBoots.surfaceScale(on, planet.gravity());
                if (blend > 0 || pl.getVehicle() != null) {
                    double gb = OrbitalGravity.groundBelow(level, pl);
                    lines.add(String.format("You: %s over the ground on %s (boots %s), gravity %.3f of the Overworld's: high up or seated, not checked",
                            Double.isNaN(gb) ? "far" : String.format("%.1f blocks", pl.getY() - gb), planet.name(), on ? "on" : "off", have));
                } else {
                    if (Math.abs(have - want) > 0.02 * Math.max(want, 0.05)) problems.add(String.format("your gravity on %s is %.3f of the Overworld's, wanted %.3f (boots %s)", planet.name(), have, want, on ? "on" : "off"));
                    lines.add(String.format("You on %s, boots %s: gravity %.3f of the Overworld's (%.2f m/s²), wanted %.3f", planet.name(), on ? "on" : "off",
                            have, have * SolarSystem.OVERWORLD_GRAVITY, want));
                }
            }
        }
        lines.add(String.format("Near the ground: full surface gravity up to %.0f blocks, orbital from %.0f; gravity boots: the Overworld's gravity on every world",
                OrbitalGravity.NEAR_GROUND, OrbitalGravity.NEAR_GROUND + OrbitalGravity.FADE));
    }
}
