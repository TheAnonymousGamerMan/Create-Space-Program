package com.spacemod.command;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * /csp and /csp help: every command of the mod, by group. /csp test: the tests.
 * Click a line to put the command in the chat box. (The globe, sky and corner commands are answered
 * by the client itself; they are listed here too.)
 */
public final class HelpCommand {
    private HelpCommand() {}

    private record Line(String command, String what) {}

    private static final Object[][] GROUPS = {
            {"Planet", new Line[]{
                    new Line("/csp planet info", "this planet's size and faces"),
                    new Line("/csp planet where", "your latitude and longitude"),
                    new Line("/csp planet tp <latitude> <longitude>", "teleport on this planet"),
                    new Line("/csp pregen start|restart|stop|status", "generate the whole planet ahead of time")}},
            {"Ships and orbits", new Line[]{
                    new Line("/csp ship list", "every spacecraft and where it is"),
                    new Line("/csp ship locate <id>", "where one spacecraft is"),
                    new Line("/csp ship recover <id>", "bring a lost spacecraft to you"),
                    new Line("/csp ship build", "build a test rocket with a Thruster, a seat, a Flight Computer and a Creative Fluid Tank supplying unlimited Rocket Fuel"),
                    new Line("/csp ship fuel", "fill every tank on the ship you're on with Rocket Fuel"),
                    new Line("/csp orbit", "the orbit of the ship you're on"),
                    new Line("/csp orbit circular <altitude> [heading]", "put your ship in a circular orbit"),
                    new Line("/csp orbit cycle <ticks> <count>", "switch rails on and off (debug)")}},
            {"Space", new Line[]{
                    new Line("/csp space status", "space bubbles and recent events"),
                    new Line("/csp space enter <body> <altitude> [inclination] [phase]", "put your ship in orbit in space"),
                    new Line("/csp warp <rate> | stop | status | to node|soi|periapsis|<minutes>", "time warp your ship's own clock (in space; keys [ ] \\ )"),
                    new Line("/csp plan <body> [periapsis]", "plan a transfer (Mars, Nether, Jupiter, Saturn, their moons, Moon, Overworld): sets a maneuver node; to another planet's moon it goes there in one: capture at the planet, then on; also the map's Plan buttons"),
                    new Line("/csp space near <bubble> <dx> <dy> <dz> <dvx> <dvy> <dvz>", "put your ship next to a bubble"),
                    new Line("/csp space approach <bubble> <distance> <speed> [direction]", "put your ship on an approach"),
                    new Line("/csp space exit [x y z]", "bring your ship back to the Overworld")}},
            {"Weather", new Line[]{
                    new Line("/csp weather", "the weather where you are, and the simulation's state"),
                    new Line("/csp weather map", "the planet's weather map (your game)"),
                    new Line("/csp weather here <rain|storm|snow|clear|fog_radiation|fog_advection|fog_frontal> [radius] [minutes]", "force weather or fog around you (it drifts with the wind)"),
                    new Line("/csp weather unforce", "end all forced weather"),
                    new Line("/csp weather front <cold|warm|stationary> [contrast] [hours]", "a front through you (hours: weather hours, 50 s each)"),
                    new Line("/csp weather front occluded [contrast]", "a mature occluded low whose occluded front runs past you"),
                    new Line("/csp weather low|high [hPa]", "a low or high centred on you"),
                    new Line("/csp weather squall", "a squall line through you"),
                    new Line("/csp weather fronts [clear]", "list the systems, fronts and squall lines nearest first, or remove every front"),
                    new Line("/csp weather freeze|resume|step [n]", "stop, restart or step the simulation"),
                    new Line("/csp weather reset", "start the weather afresh")}},
            {"View (your game only)", new Line[]{
                    new Line("/csp globe", "the distant planet's textures and draw time"),
                    new Line("/csp globe mark", "tint land you haven't seen yet"),
                    new Line("/csp globe reload", "repaint the distant planet"),
                    new Line("/csp globe curve", "switch the planet curve on the real world off/on"),
                    new Line("/csp globe corners", "switch the seamless cube corners off/on"),
                    new Line("/csp sky", "the Sun and Moon where you stand"),
                    new Line("/csp sky offset <hours>", "shift the sky's clock (visual only)")}},
    };

    private static final Line[] TESTS = {
            new Line("/csp test handoff [bots] [speed] [silent]", "planet to space and back, seated, with simulated players"),
            new Line("/csp test handoff all [bots] [speed]", "the same with every real player here"),
            new Line("/csp test docking [distance] [speed] [direction] [moved]", "a rocket approaches your ship in orbit"),
            new Line("/csp test transfer <dimension> [holdTicks]", "your ship to another dimension and back"),
            new Line("/csp test life [seconds]", "crops and mob spawns, also across a cube edge"),
            new Line("/csp test sun", "undead burn under the local Sun"),
            new Line("/csp test clock", "light, beds, phantoms and villagers on the local clock"),
            new Line("/csp test bed", "sleeping, with and without a monster near"),
            new Line("/csp test phantom [tries]", "phantoms only under the local night"),
            new Line("/csp test sky", "the sky your game actually uses for each world (the mod's own, a normal sky with Sun and stars), and that it is drawn where you are (your game)"),
            new Line("/csp test globe", "the distant planet at full sharpness (your game)"),
            new Line("/csp test corners [corner]", "a screenshot tour of the cube corners (your game)"),
            new Line("/csp test weather", "weather grid, transport, saving, and two places at once"),
            new Line("/csp test weather multiplayer [teleport]", "you and another real player: what each game actually shows"),
            new Line("/csp test weather fronts", "each front kind forced, 5 free days on a copy, squall rules, circulation, cube edges, and a live front"),
            new Line("/csp test metar", "METAR lines written and read back, and the observation where you stand (your game)"),
            new Line("/csp test weather thunderstorms", "storms need lift, an unstable column and moisture: each missing one stops them; a day on a copy"),
            new Line("/csp test warp", "ship clocks: your ship (in space) warped at 100x for 5 s, its clock, orbit and anchor checked; the stop and rejoin rules"),
            new Line("/csp test transfer", "the automatic planner: parking orbit -> Mars and Moon, each plan checked by a separate coast; and from your ship"),
            new Line("/csp test mars", "Mars: size, gravity, orbit, day, next transfer window, air, no water weather, terrain; the ground where you stand"),
            new Line("/csp test sunsurface", "the Sun's surface: size, real vs capped gravity, hand-off speed scaling, noon everywhere, nether rules, terrain; the ground where you stand"),
            new Line("/csp test weather pressurizers", "Low and High Pressurizers: strength by speed, adding up and cancelling, in the simulation, and live on creative motors"),
            new Line("/csp test weather warnings", "radar redstone warnings: hazards, radius, forecast strengths, no flicker, and a live radar with a lamp"),
            new Line("/csp test weather forecast", "forecasts leave the live weather alone, their labels and skill, your game's copy, and a live forecast checked when it comes due"),
            new Line("/csp test weather chart", "storm tracking, the chart against the weather, live storms up- and downwind, and your game's chart"),
            new Line("/csp test weather troughs", "pressure troughs (yellow dashes on the chart): made-up lows with and without a trough, a front cutting one, and the live weather"),
            new Line("/csp test weather fog", "each fog rule through controlled nights and days, and forced fog where you stand"),
            new Line("/csp test radar", "a Weather Radar on a creative motor: turning, stress and its comparator signal (with or without rotation)"),
            new Line("/csp test drag", "air drag on a spacecraft against the model, at several heights"),
            new Line("/csp test thruster", "the Thruster (Thruster Top on a Thruster Base): one engine pushing up with its thrust; a lone top does nothing; each base tier better than the last"),
            new Line("/csp test wheels", "Reaction Wheels: a plain test rocket and one with 2 wheels roll from rest; each turns at its torque over its moment of inertia, the wheels faster"),
            new Line("/csp test fuel", "Rocket Fuel: fluid, bucket and Mixer recipe; the test rocket's tank fills, delta-v adds up, burning takes the right amount, an empty tank stops the engine"),
            new Line("/csp test autoburn", "the auto burn (B, or the map's Auto burn button) flies a node: starts half the burn early, ends within 0.02 m/s"),
            new Line("/csp test sunview", "the Sun from space: true size in the sky, glowing globe on the map; the map follows your SOI body (the Sun between planets) and glides its zoom"),
            new Line("/csp test nodelock", "a maneuver node hours ahead stays at its planned place on the orbit while the orbit is re-measured (no sliding round)"),
            new Line("/csp test nether", "the Nether planet (Venus's place): round, open sky, gravity, orbit and transfer window, air, no portals (lights a test frame), terrain and biomes; the ground where you stand"),
            new Line("/csp test jupiter", "the gas giant: size and mass, orbit and transfer window, planner, no dimension, its air and the pressure that pushes ships back out, cloud colours, how big it looks"),
            new Line("/csp test relief", "the maps' relief shading (ridges on the planets in the orbit map): the height grid against a known pattern and the real world generator, slopes lit the right way"),
            new Line("/csp test saturn", "Saturn and its rings, Titan (thick air, lakes) and Enceladus (tiger stripes, geysers): sizes, orbits, tilt, worlds, gravity, air, terrain and biomes, planner, all in one Overworld -> Titan; the ground where you stand"),
            new Line("/csp test uranus", "Uranus on its side (98°) with its narrow dark rings, and its five moons Miranda, Ariel, Umbriel, Titania and Oberon: sizes, orbits, tilt, worlds, gravity, terrain and biomes, planner, all in one Overworld -> Titania"),
            new Line("/csp test neptune", "Neptune (deep blue, Great Dark Spot, faint rings with the Adams arcs) and Triton (backwards orbit, pink polar cap with geysers, cantaloupe terrain): sizes, orbits, worlds, gravity, terrain and biomes, planner, all in one Overworld -> Triton"),
            new Line("/csp test pluto", "Pluto (tilted orbit, Sputnik Planitia, Cthulhu) and Charon (red pole, canyons), locked face to face: orbits, spin, worlds, gravity, terrain and biomes, planner from the Overworld and Mars, all in one Overworld -> Charon"),
            new Line("/csp test gravity", "walking gravity: full surface gravity near the ground on every world; gravity boots give the Overworld's; your own gravity where you stand"),
            new Line("/csp test glowstone", "the Nether's glowstone: spires and veins in every Nether biome, and the glowstone round you there (the red Nether sky: test sky, in the Nether)"),
            new Line("/csp test correction", "course corrections on the way to another planet: a 1% off burn, then the automatic correction from round the Sun brings the periapsis back (Overworld -> Mars, Nether -> Overworld)"),
            new Line("/csp test chain", "all in one from Saturn to Miranda, Ariel and Triton: plan, course correction, capture at the giant, then the plan on to the moon must be found; and Pluto -> Overworld, with how long it took"),
            new Line("/csp test mappath", "the orbit map's path across planets: after a plan's burn it reaches the target (Mars, Jupiter, Uranus from Saturn, the Overworld from Pluto, Jupiter from Io), with the plan's periapsis, quickly"),
            new Line("/csp test moonreturn", "plans from every moon down to its planet (Moon -> Overworld, Io -> Jupiter, Charon -> Pluto...): found, and an independent coast comes down to the aimed periapsis"),
            new Line("/csp test jovian", "Jupiter's moons Io, Europa, Ganymede, Callisto: worlds, gravity, orbits round Jupiter, tidal lock, planner, terrain and biomes; the ground where you stand"),
            new Line("/csp test chunks [speed] [altitude]", "chunks ready under a craft at orbital speed"),
            new Line("/csp test tickets", "chunks loaded per dimension, leftover players"),
            new Line("/csp test bots add [n] [silent] | remove", "simulated players next to you"),
            new Line("/csp test stop", "stop the running test, remove bots"),
    };

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("csp")
                .executes(c -> help(c.getSource()))
                .then(Commands.literal("help").executes(c -> help(c.getSource())))
                .then(Commands.literal("test").requires(s -> s.hasPermission(2)).executes(c -> tests(c.getSource()))));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void registerLegacyRoot(RegisterCommandsEvent event) {
        registerLegacyAlias(event.getDispatcher());
    }

    // Run after the separate command groups have registered on each side.
    // Share the children so permissions and suggestions match, including
    // client-only subcommands merged into the server tree by NeoForge.
    public static void registerLegacyAlias(CommandDispatcher<CommandSourceStack> dispatcher) {
        var root = dispatcher.getRoot().getChild("csp");
        if (root == null) return;
        var alias = Commands.literal("spacemod").requires(root.getRequirement());
        if (root.getCommand() != null) alias.executes(root.getCommand());
        root.getChildren().forEach(alias::then);
        dispatcher.register(alias);
    }

    private static int help(CommandSourceStack src) {
        src.sendSystemMessage(Component.literal("Create Space Program commands (click to use)").withStyle(ChatFormatting.GOLD));
        for (Object[] g : GROUPS) {
            src.sendSystemMessage(Component.literal((String) g[0]).withStyle(ChatFormatting.YELLOW));
            for (Line l : (Line[]) g[1]) src.sendSystemMessage(line(l));
        }
        src.sendSystemMessage(Component.literal("Tests: /csp test").withStyle(ChatFormatting.YELLOW)
                .withStyle(s -> s.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/csp test"))));
        return 1;
    }

    private static int tests(CommandSourceStack src) {
        src.sendSystemMessage(Component.literal("Tests (each sets itself up and reports PASSED or the problems; click one to use it):").withStyle(ChatFormatting.GOLD));
        for (Line l : TESTS) src.sendSystemMessage(line(l));
        return 1;
    }

    private static MutableComponent line(Line l) {
        // up to the first argument or choice, so a click leaves those to type
        StringBuilder fill = new StringBuilder();
        for (String w : l.command().split(" ")) {
            if (w.startsWith("<") || w.startsWith("[") || w.contains("|") || w.equals("...")) break;
            fill.append(w).append(' ');
        }
        String cmd = l.command();
        String suggest = fill.toString();
        return Component.literal("  " + cmd).withStyle(ChatFormatting.AQUA)
                .append(Component.literal("  " + l.what()).withStyle(ChatFormatting.GRAY))
                .withStyle(s -> s.withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, suggest))
                        .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Click to put " + suggest.trim() + " in the chat box"))));
    }
}
