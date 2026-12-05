package com.spacemod.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.Set;

/**
 * /planet info              - size of the planet you're on
 * /planet where             - your latitude / longitude
 * /planet tp <lat> <lon>    - teleport to the surface at a latitude/longitude (ops)
 */
public final class PlanetCommand {
    private PlanetCommand() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        register(event.getDispatcher());
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("spacemod").then(Commands.literal("planet")
                .then(Commands.literal("info").executes(PlanetCommand::info))
                .then(Commands.literal("where").executes(PlanetCommand::where))
                .then(Commands.literal("tp")
                        .requires(source -> source.hasPermission(2))
                        .then(Commands.argument("latitude", DoubleArgumentType.doubleArg(-90.0, 90.0))
                                .then(Commands.argument("longitude", DoubleArgumentType.doubleArg(-180.0, 180.0))
                                        .executes(PlanetCommand::teleport))))));
    }

    private static Planet roundPlanetOrFail(CommandSourceStack source) {
        Planet planet = Planets.round(source.getLevel().dimension());
        if (planet == null) {
            source.sendFailure(Component.literal("This dimension isn't a round planet."));
        }
        return planet;
    }

    private static int info(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        Planet planet = roundPlanetOrFail(source);
        if (planet == null) return 0;
        int s = planet.sphere().faceSize();
        source.sendSuccess(() -> Component.literal(String.format(
                "%s: cube sphere, equator %,d blocks, radius %,.0f blocks, faces %,d x %,d. "
                        + "Band Z = ±%,d wraps at X = ±%,.0f; north cap Z %,d..%,d and south cap Z %,d..%,d at X = ±%,d.",
                planet.name(), planet.circumference(), planet.radius(), s, s,
                s / 2, planet.halfCircumference(), -3 * s / 2, -s / 2, s / 2, 3 * s / 2, s / 2)), false);
        return 1;
    }

    private static int where(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        Planet planet = roundPlanetOrFail(source);
        if (planet == null) return 0;
        Vec3 pos = source.getPosition();
        com.spacemod.planet.CubeSphere.Face face = planet.sphere().faceAt(pos.x, pos.z);
        source.sendSuccess(() -> Component.literal(planet.name() + ": " + planet.formatLatLon(pos.x, pos.z)
                + " (face " + (face == null ? "-" : face.name()) + ")"), false);
        return 1;
    }

    private static int teleport(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        Planet planet = roundPlanetOrFail(source);
        if (planet == null) return 0;
        ServerPlayer player = source.getPlayerOrException();
        ServerLevel level = source.getLevel();

        double lat = DoubleArgumentType.getDouble(ctx, "latitude");
        double lon = DoubleArgumentType.getDouble(ctx, "longitude");
        double[] pos = planet.position(lat, lon);
        double x = Math.floor(pos[0]) + 0.5;
        double z = Math.floor(pos[1]) + 0.5;

        // Generates the chunk if needed so we land on the surface
        level.getChunk((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4);
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(x), (int) Math.floor(z));

        player.teleportTo(level, x, y + 1, z, Set.of(), player.getYRot(), player.getXRot());
        source.sendSuccess(() -> Component.literal("Teleported to " + Planet.formatLatLonDegrees(lat, lon)), true);
        return 1;
    }
}
