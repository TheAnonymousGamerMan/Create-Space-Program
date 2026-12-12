package com.spacemod.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.spacemod.flight.Flight;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * /csp orbit                       the orbit of the ship you are on or piloting
 * /csp pregen [start [parallel] | restart | stop | status]  (op) generate every face chunk of this planet ahead of time
 * /csp orbit circular &lt;altitude&gt; [heading]  (op) put that ship into a circular orbit, heading east,
 *     or [heading] degrees from east towards north (90 = over the north pole)
 * /csp testship                    (op) build and assemble a small test rocket in front of you
 * /csp ships                       every spacecraft the server knows (loaded or not)
 * /csp ship locate &lt;id&gt;            where it is now (an unloaded coasting ship: where its orbit has taken it)
 * /csp ship recover &lt;id&gt;           (op) load it from wherever Sable holds it and set it down next to you
 * /csp orbit cycle &lt;ticks&gt; &lt;n&gt;     (op) on the ship you're on: alternately force physics / allow rails, n times
 */
public final class FlightCommand {
    private FlightCommand() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        register(event.getDispatcher());
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("csp")
                .then(Commands.literal("orbit")
                        .executes(FlightCommand::info)
                        .then(Commands.literal("circular").requires(s -> s.hasPermission(2))
                                .then(Commands.argument("altitude", DoubleArgumentType.doubleArg(0, 1.0e6))
                                        .executes(c -> circular(c, 0))
                                        .then(Commands.argument("heading", DoubleArgumentType.doubleArg(-360, 360))
                                                .executes(c -> circular(c, DoubleArgumentType.getDouble(c, "heading")))))))

                .then(Commands.literal("pregen").requires(s -> s.hasPermission(2))
                        .executes(c -> pregenReply(c, com.spacemod.planet.Pregen.status()))
                        .then(Commands.literal("start")
                                .executes(c -> pregenStart(c, 16, false))
                                .then(Commands.argument("parallel", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 256))
                                        .executes(c -> pregenStart(c, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "parallel"), false))))
                        .then(Commands.literal("restart")
                                .executes(c -> pregenStart(c, 16, true)))
                        .then(Commands.literal("stop").executes(c -> pregenReply(c, com.spacemod.planet.Pregen.stop())))
                        .then(Commands.literal("status").executes(c -> pregenReply(c, com.spacemod.planet.Pregen.status()))))
                .then(Commands.literal("ship")
                        .then(Commands.literal("list").executes(FlightCommand::ships))
                        .then(Commands.literal("build").requires(s -> s.hasPermission(2)).executes(FlightCommand::testShip))
                        .then(Commands.literal("fuel").requires(s -> s.hasPermission(2)).executes(FlightCommand::fuel))
                        .then(Commands.literal("locate").then(Commands.argument("id", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .executes(FlightCommand::locate)))
                        .then(Commands.literal("recover").requires(s -> s.hasPermission(2))
                                .then(Commands.argument("id", com.mojang.brigadier.arguments.StringArgumentType.word())
                                        .executes(FlightCommand::recover)))));
        dispatcher.register(Commands.literal("csp").then(Commands.literal("orbit").then(Commands.literal("cycle")
                .requires(s -> s.hasPermission(2))
                .then(Commands.argument("ticks", com.mojang.brigadier.arguments.IntegerArgumentType.integer(25, 72000))
                        .then(Commands.argument("count", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 1000))
                                .executes(FlightCommand::cycle))))));
    }

    /**
     * A small rocket: a Thruster (Thruster Top on a Thruster Base, nozzle down; Dec 10, was a Rocket
     * Engine) under a 3 x 3 iron deck, a Create seat in the middle and a Flight Computer (nose up,
     * top towards you) in front of it, assembled into a Sable ship.
     */
    private static int testShip(CommandContext<CommandSourceStack> ctx) {
        ServerPlayer p = ctx.getSource().getPlayer();
        if (p == null) return 0;
        net.minecraft.server.level.ServerLevel level = p.serverLevel();
        net.minecraft.core.Direction look = p.getDirection();
        net.minecraft.core.BlockPos base = p.blockPosition().relative(look, 4);
        int ground = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, base.getX(), base.getZ());
        base = new net.minecraft.core.BlockPos(base.getX(), ground + 1, base.getZ());
        ServerSubLevel ship = buildTestShip(level, base, look, 0, "creative_fluid_tank");
        if (ship == null) {
            ctx.getSource().sendFailure(Component.literal("Sable couldn't assemble the test ship."));
            return 0;
        }
        boolean noSeat = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                .get(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("create", "white_seat")) == net.minecraft.world.level.block.Blocks.AIR;
        ctx.getSource().sendSuccess(() -> Component.literal("Test rocket built with a Creative Fluid Tank of Rocket Fuel" + (noSeat ? " (no Create seat found: add one)" : "")
                + ". Right-click the Flight Computer to name the ship and set Redstone Links. Sit in the seat to fly. R/F throttle, Z full, X cut, W/S A/D Q/E steer, M orbit map."), true);
        return 1;
    }

    /**
     * Build and assemble the test rocket: an iron Thruster (its Top at base, its Base below,
     * gimballed), a 3 x 3 iron deck, a seat and the Flight Computer towards look; null if Sable refused.
     * Used by ship build and the drag, auto burn and docking tests (the one-block Rocket Engine is gone, Dec 11).
     */
    public static ServerSubLevel buildTestShip(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos base, net.minecraft.core.Direction look) {
        return buildTestShip(level, base, look, 0);
    }

    /** As buildTestShip, with up to 4 Reaction Wheels on the deck's corners (Dec 11, test wheels). */
    public static ServerSubLevel buildTestShip(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos base, net.minecraft.core.Direction look, int wheels) {
        // Automated tests, especially FuelTest, need an exhaustible tank.
        return buildTestShip(level, base, look, wheels, "fluid_tank");
    }

    private static ServerSubLevel buildTestShip(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos base,
                                                net.minecraft.core.Direction look, int wheels, String tankId) {
        java.util.List<net.minecraft.core.BlockPos> blocks = new java.util.ArrayList<>();
        int[][] corners = {{-1, -1}, {1, 1}, {1, -1}, {-1, 1}};
        for (int i = 0; i < Math.min(4, wheels); i++)
            set(level, blocks, base.offset(corners[i][0], 2, corners[i][1]), com.spacemod.content.SpaceBlocks.REACTION_WHEEL.get().defaultBlockState());
        set(level, blocks, base.below(), com.spacemod.content.SpaceBlocks.THRUSTER_BASE.get().defaultBlockState());
        set(level, blocks, base, com.spacemod.content.SpaceBlocks.THRUSTER_TOP.get().defaultBlockState());
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++)
                set(level, blocks, base.offset(dx, 1, dz), net.minecraft.world.level.block.Blocks.IRON_BLOCK.defaultBlockState());
        net.minecraft.world.level.block.Block seat = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                .get(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("create", "white_seat"));
        if (seat != net.minecraft.world.level.block.Blocks.AIR) set(level, blocks, base.offset(0, 2, 0), seat.defaultBlockState());
        net.minecraft.world.level.block.state.BlockState computer = com.spacemod.content.SpaceBlocks.FLIGHT_COMPUTER.get().defaultBlockState()
                .setValue(com.spacemod.content.FlightComputerBlock.FACING, net.minecraft.core.Direction.UP)
                .setValue(com.spacemod.content.FlightComputerBlock.TOP, look);
        set(level, blocks, base.relative(look).above(2), computer);
        // a Create Fluid Tank behind the seat (Dec 11, Rocket Fuel), filled once the ship is flying (Fuel.fillWhenFound)
        net.minecraft.world.level.block.Block tank = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                .get(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("create", tankId));
        if (tank != net.minecraft.world.level.block.Blocks.AIR) set(level, blocks, base.relative(look.getOpposite()).above(2), tank.defaultBlockState());
        net.minecraft.core.BlockPos min = base.offset(-1, -1, -1), max = base.offset(1, 2, 1);
        ServerSubLevel ship = dev.ryanhcode.sable.api.SubLevelAssemblyHelper.assembleBlocks(level, base.above(), blocks,
                new dev.ryanhcode.sable.companion.math.BoundingBox3i(min.getX(), min.getY(), min.getZ(), max.getX(), max.getY(), max.getZ()));
        com.spacemod.flight.Fuel.fillWhenFound(ship);
        return ship;
    }

    private static void set(net.minecraft.server.level.ServerLevel level, java.util.List<net.minecraft.core.BlockPos> list,
                            net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
        level.setBlock(pos, state, 3);
        list.add(pos);
    }

    /** /csp ship fuel (Dec 11): fill every tank on the ship you're on with Rocket Fuel. */
    private static int fuel(CommandContext<CommandSourceStack> ctx) {
        net.minecraft.server.level.ServerPlayer p = ctx.getSource().getPlayer();
        ServerSubLevel ship = p == null ? null : com.spacemod.flight.Flight.shipOf(p);
        if (ship == null) { ctx.getSource().sendFailure(Component.literal("Stand on (or sit in) a ship first.")); return 0; }
        var tanks = com.spacemod.flight.Fuel.tanks(p.serverLevel(), ship);
        if (tanks.isEmpty()) { ctx.getSource().sendFailure(Component.literal("That ship has no tanks: put a Create Fluid Tank on it.")); return 0; }
        int put = com.spacemod.flight.Fuel.fill(tanks);
        long[] ac = com.spacemod.flight.Fuel.amount(tanks);
        ctx.getSource().sendSuccess(() -> Component.literal(String.format("Added %,d mB of Rocket Fuel: %,d / %,d mB in %d tank(s).", put, ac[0], ac[1], tanks.size())), true);
        return 1;
    }

    private static int ships(CommandContext<CommandSourceStack> ctx) {
        var reg = com.spacemod.flight.SpacecraftRegistry.get(ctx.getSource().getServer());
        var all = reg.all();
        if (all.isEmpty()) {
            ctx.getSource().sendSuccess(() -> Component.literal("No spacecraft yet (a spacecraft is a Sable ship with a Flight Computer)."), false);
            return 0;
        }
        for (var e : all) {
            String line = String.format("%s %s| %s, %s | last seen at %.0f %.0f %.0f%s%s", e.shortId(), e.name.isEmpty() ? "" : "\"" + e.name + "\" ",
                    e.status, e.rails ? "coasting" : "physics", e.x, e.y, e.z,
                    e.holdingChunk != null ? " | held in chunk " + e.holdingChunk.x + " " + e.holdingChunk.z : "",
                    " | " + e.dimension);
            ctx.getSource().sendSuccess(() -> Component.literal(line), false);
        }
        return all.size();
    }

    private static com.spacemod.flight.SpacecraftRegistry.Entry entry(CommandContext<CommandSourceStack> ctx) {
        String key = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "id");
        var found = com.spacemod.flight.SpacecraftRegistry.get(ctx.getSource().getServer()).find(key);
        if (found.size() != 1) {
            ctx.getSource().sendFailure(Component.literal(found.isEmpty() ? "No spacecraft matches " + key + " (see /csp ship list)."
                    : found.size() + " spacecraft match " + key + "; give more of the id."));
            return null;
        }
        return found.get(0);
    }

    private static int locate(CommandContext<CommandSourceStack> ctx) {
        var e = entry(ctx);
        if (e == null) return 0;
        var level = ctx.getSource().getServer().getLevel(net.minecraft.resources.ResourceKey.create(
                net.minecraft.core.registries.Registries.DIMENSION, net.minecraft.resources.ResourceLocation.parse(e.dimension)));
        var pf = level == null ? null : Flight.frame(level);
        var planet = level == null ? null : com.spacemod.planet.Planets.round(level.dimension());
        String msg;
        if ("loaded".equals(e.status)) {
            msg = String.format("Ship %s is loaded, at %.0f %.0f %.0f%s.", e.shortId(), e.x, e.y, e.z,
                    planet == null ? "" : " (" + planet.formatLatLon(e.x, e.z) + ")");
        } else if (!e.rails || pf == null) {
            msg = String.format("Ship %s is unloaded and wasn't coasting: it is where it was left, %.0f %.0f %.0f (held in chunk %s).",
                    e.shortId(), e.x, e.y, e.z, e.holdingChunk == null ? "?" : e.holdingChunk.x + " " + e.holdingChunk.z);
        } else {
            double t = Flight.time(level, 1.0), elapsed = t - e.epoch;
            var o = com.spacemod.orbit.Orbit.of(pf.mu, e.orbit());
            var hit = o.impact(pf.radius);
            if (hit != null && hit.time() <= elapsed) {
                var loc = pf.fromInertial(hit.position(), new com.spacemod.orbit.D3(0, 0, 0), e.epoch + hit.time(), null);
                msg = String.format("Ship %s is unloaded; its orbit reached sea level %.0f s after it was saved, near %.0f %.0f (%s). "
                                + "When it next loads it will be set on the ground there (a shortcut: no terrain-aware descent or collision is simulated).",
                        e.shortId(), hit.time(), loc.x(), loc.z(), planet == null ? "" : planet.formatLatLon(loc.x(), loc.z()));
            } else {
                var s = com.spacemod.orbit.Kepler.propagate(pf.mu, e.orbit().r(), e.orbit().v(), elapsed);
                var loc = pf.fromInertial(s.r(), s.v(), t, null);
                msg = String.format("Ship %s is unloaded and coasting: its orbit has it now at %.0f %.0f %.0f (%s), %.0f m up, %.1f m/s "
                                + "(Pe %.0f m, Ap %s). Sable still holds it in chunk %s; /csp ship recover %s brings it to you.",
                        e.shortId(), loc.x(), loc.y(), loc.z(), planet == null ? "" : planet.formatLatLon(loc.x(), loc.z()),
                        s.r().length() - pf.radius, s.v().length(), o.rp - pf.radius,
                        o.closed() ? String.format("%.0f m", o.ra - pf.radius) : "escape",
                        e.holdingChunk == null ? "?" : e.holdingChunk.x + " " + e.holdingChunk.z, e.shortId());
            }
        }
        String m = msg;
        ctx.getSource().sendSuccess(() -> Component.literal(m), false);
        return 1;
    }

    private static int recover(CommandContext<CommandSourceStack> ctx) {
        var e = entry(ctx);
        ServerPlayer p = ctx.getSource().getPlayer();
        if (e == null || p == null) return 0;
        String msg = com.spacemod.flight.Recovery.start(p, e);
        ctx.getSource().sendSuccess(() -> Component.literal(msg), true);
        return 1;
    }

    private static int cycle(CommandContext<CommandSourceStack> ctx) {
        ServerSubLevel ship = ship(ctx);
        var c = ship == null ? null : Flight.craft(ship);
        if (c == null) {
            ctx.getSource().sendFailure(Component.literal("Stand on or sit in a spacecraft first."));
            return 0;
        }
        c.cycleTicks = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "ticks");
        c.cycleLeft = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "count");
        c.cycleCounter = 0;
        c.forcePhysics = false;
        ctx.getSource().sendSuccess(() -> Component.literal("Cycling rails on/off every " + c.cycleTicks + " ticks, " + c.cycleLeft
                + " times; watch the log for [flight probe] and [flight] off rails lines."), true);
        return 1;
    }

    private static ServerSubLevel ship(CommandContext<CommandSourceStack> ctx) {
        ServerPlayer p = ctx.getSource().getPlayer();
        return p == null ? null : Flight.shipOf(p);
    }

    private static int info(CommandContext<CommandSourceStack> ctx) {
        ServerSubLevel ship = ship(ctx);
        if (ship == null) {
            ctx.getSource().sendFailure(Component.literal("Stand on or sit in a ship first."));
            return 0;
        }
        ctx.getSource().sendSuccess(() -> Component.literal(Flight.describe(ship)), false);
        return 1;
    }

    private static int pregenReply(CommandContext<CommandSourceStack> ctx, String msg) {
        ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
        return 1;
    }

    private static int pregenStart(CommandContext<CommandSourceStack> ctx, int parallel, boolean restart) {
        CommandSourceStack src = ctx.getSource();
        java.util.function.Consumer<Component> report = src::sendSystemMessage;
        String msg = restart ? com.spacemod.planet.Pregen.restart(src.getLevel(), parallel, report)
                : com.spacemod.planet.Pregen.start(src.getLevel(), parallel, report);
        src.sendSuccess(() -> Component.literal(msg), true);
        return 1;
    }

    private static int circular(CommandContext<CommandSourceStack> ctx, double heading) {
        ServerSubLevel ship = ship(ctx);
        if (ship == null) {
            ctx.getSource().sendFailure(Component.literal("Stand on or sit in a ship first."));
            return 0;
        }
        SubLevelPhysicsSystem system = SubLevelPhysicsSystem.get(ship.getLevel());
        if (system == null) {
            ctx.getSource().sendFailure(Component.literal("No Sable physics in this dimension."));
            return 0;
        }
        String msg = Flight.setCircular(system, ship, DoubleArgumentType.getDouble(ctx, "altitude"), heading);
        ctx.getSource().sendSuccess(() -> Component.literal(msg), true);
        return 1;
    }
}
