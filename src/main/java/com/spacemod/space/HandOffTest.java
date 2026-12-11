package com.spacemod.space;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.spacemod.SpaceMod;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.planet.Planets;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3ic;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * In-game tests for the planet <-> space hand-off, with simulated players (TestBots) for the
 * multiplayer cases. Results go to chat and to the log ("[hand-off test]").
 *
 *   /spacemod test handoff [bots] [speed] [silent]
 *       Stand on a round planet (best near a face's middle, where "up" is straight up). Builds a
 *       test rocket 150 m up with a seat for you and one for each bot, seats everyone, and drives
 *       it straight up at [speed] m/s (default: 40, or 70% of escape speed if less) through the
 *       hand-off into space. There it coasts up and falls back; it comes down through the hand-off
 *       into the planet, where it is held still. After each crossing every rider is checked: in the
 *       ship's dimension the whole time, seated on the ship, not at a ship-storage position. "silent"
 *       bots never answer the handshake (a client that hangs: the move must still happen).
 *   /spacemod test bots add [n] [silent] | remove     bots standing next to you, for trying things by hand
 *   /spacemod test handoff all [bots] [speed]         the same with every real player in your dimension
 *                                                     on board (real multiplayer): each one's view return
 *                                                     time and their game's ship-position drift are reported
 *   /spacemod test tickets                            players each dimension still lists though they left
 *   /spacemod test stop                               stop a running test, release the ship, remove bots
 */
public final class HandOffTest {
    private HandOffTest() {}

    private static final double START_H = 150;
    private static final int CHECK_AFTER = 20, WATCH = 40, TICKETS_AFTER = 140;
    private static final int CLIMB_LIMIT = 60 * 20, SPACE_LIMIT = 180 * 20, HOLD_LIMIT = 120 * 20;

    private static final class Leg {
        final String from, to;
        final long tick;
        final Map<UUID, Integer> behind = new LinkedHashMap<>();
        final Map<UUID, String> result = new LinkedHashMap<>();
        final Map<UUID, Integer> shown = new LinkedHashMap<>(); // real players' view return, ms
        final Map<UUID, Integer> leftEarly = new LinkedHashMap<>(); // entries in the old dimension 1 s after
        boolean checked, ticketsChecked;
        Leg(String from, String to, long tick) { this.from = from; this.to = to; this.tick = tick; }
    }

    private static final class Run {
        final CommandSourceStack src;
        final UUID ship;
        final Map<UUID, String> riders = new LinkedHashMap<>(); // id -> name
        final List<Leg> legs = new ArrayList<>();
        final List<String> problems = new ArrayList<>();
        final double speed;
        final long started;
        String dim;
        int stage; // 0 climbing, 1 in space, 2 back and held
        long stageSince, holdSince = -1;
        boolean finished;
        com.spacemod.flight.Craft held;
        final Map<UUID, Float> drift = new LinkedHashMap<>(); // largest client/server offset each game reported
        Run(CommandSourceStack src, UUID ship, double speed, long now) { this.src = src; this.ship = ship; this.speed = speed; this.started = now; this.stageSince = now; }
    }

    private static Run run;

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("test").requires(s -> s.hasPermission(2))
                .then(Commands.literal("handoff").executes(c -> start(c, 0, 0, false))
                        .then(Commands.literal("all").executes(c -> start(c, 0, 0, false, true))
                                .then(Commands.argument("bots", IntegerArgumentType.integer(0, 7)).executes(c -> start(c, IntegerArgumentType.getInteger(c, "bots"), 0, false, true))
                                        .then(Commands.argument("speed", DoubleArgumentType.doubleArg(2, 500))
                                                .executes(c -> start(c, IntegerArgumentType.getInteger(c, "bots"), DoubleArgumentType.getDouble(c, "speed"), false, true)))))
                        .then(Commands.argument("bots", IntegerArgumentType.integer(0, 7)).executes(c -> start(c, IntegerArgumentType.getInteger(c, "bots"), 0, false))
                                .then(Commands.literal("silent").executes(c -> start(c, IntegerArgumentType.getInteger(c, "bots"), 0, true)))
                                .then(Commands.argument("speed", DoubleArgumentType.doubleArg(2, 500))
                                        .executes(c -> start(c, IntegerArgumentType.getInteger(c, "bots"), DoubleArgumentType.getDouble(c, "speed"), false))
                                        .then(Commands.literal("silent").executes(c -> start(c, IntegerArgumentType.getInteger(c, "bots"), DoubleArgumentType.getDouble(c, "speed"), true))))))
                .then(Commands.literal("bots")
                        .then(Commands.literal("add").executes(c -> addBots(c, 1, false))
                                .then(Commands.argument("n", IntegerArgumentType.integer(1, 8)).executes(c -> addBots(c, IntegerArgumentType.getInteger(c, "n"), false))
                                        .then(Commands.literal("silent").executes(c -> addBots(c, IntegerArgumentType.getInteger(c, "n"), true)))))
                        .then(Commands.literal("remove").executes(c -> {
                            int n = TestBots.removeAll();
                            c.getSource().sendSystemMessage(Component.literal(n + " bot(s) removed."));
                            return n;
                        })))
                .then(Commands.literal("tickets").executes(HandOffTest::tickets))
                .then(Commands.literal("stop").executes(c -> {
                    boolean had = run != null | ChunkTest.stop();
                    if (run != null) finish(run, "stopped by command");
                    run = null;
                    int n = TestBots.removeAll();
                    c.getSource().sendSystemMessage(Component.literal((had ? "Test stopped, ship released. " : "No test running. ") + n + " bot(s) removed."));
                    return 1;
                }))));
    }

    /** Each dimension: players it still lists (chunk entries) though they aren't in it, and its chunks loaded. */
    private static int tickets(CommandContext<CommandSourceStack> c) {
        MinecraftServer server = c.getSource().getServer();
        int stale = 0;
        for (ServerLevel l : server.getAllLevels()) {
            List<String> parts = new ArrayList<>();
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                int n = ChunkBoost.entriesFor(l, p.getUUID());
                if (n > 0 && p.level() != l) { parts.add(p.getScoreboardName() + " " + n + " (not there!)"); stale++; }
                else if (n > 0) parts.add(p.getScoreboardName() + " " + n);
            }
            String line = String.format("%s: %d chunks loaded%s", l.dimension().location(), l.getChunkSource().getLoadedChunksCount(),
                    parts.isEmpty() ? "" : ", players listed: " + parts);
            c.getSource().sendSystemMessage(Component.literal(line));
            SpaceMod.LOGGER.info("[test tickets] {}", line);
        }
        int s = stale;
        c.getSource().sendSystemMessage(Component.literal(s == 0 ? "No leftover player entries." : s + " leftover entr" + (s == 1 ? "y" : "ies") + " (the 5 s cleanup should remove them; run again in 5 s)."));
        return s;
    }

    // ------------------------------------------------------------------ bots by hand

    private static int addBots(CommandContext<CommandSourceStack> c, int n, boolean silent) {
        ServerPlayer p = c.getSource().getPlayer();
        if (p == null) { c.getSource().sendFailure(Component.literal("Run this as a player.")); return 0; }
        int made = 0;
        for (int i = 1; made < n && i <= 20; i++) {
            String name = "Bot" + i;
            if (p.getServer().getPlayerList().getPlayer(net.minecraft.core.UUIDUtil.createOfflinePlayerUUID(name)) != null) continue;
            double a = 2 * Math.PI * made / n;
            if (TestBots.spawn(p.serverLevel(), name, p.position().add(2 * Math.cos(a), 0, 2 * Math.sin(a)), silent) != null) made++;
        }
        int m = made;
        c.getSource().sendSystemMessage(Component.literal(m + " bot(s) added next to you" + (silent ? " (silent)" : "") + ". /spacemod test bots remove takes them away."));
        return m;
    }

    // ------------------------------------------------------------------ the hand-off test

    private static int start(CommandContext<CommandSourceStack> c, int bots, double speed, boolean silent) {
        return start(c, bots, speed, silent, false);
    }

    /** all: every real player in your dimension rides too (real multiplayer), each on their own seat. */
    private static int start(CommandContext<CommandSourceStack> c, int bots, double speed, boolean silent, boolean all) {
        CommandSourceStack src = c.getSource();
        if (run != null) { src.sendFailure(Component.literal("A hand-off test is already running (/spacemod test stop).")); return 0; }
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player standing on a round planet.")); return 0; }
        ServerLevel level = p.serverLevel();
        SolarSystem.Body body = Celestial.bodyOf(level.dimension());
        if (Planets.round(level.dimension()) == null || body == null) { src.sendFailure(Component.literal("Stand on a round planet (Overworld or Moon) first.")); return 0; }

        double r1 = body.radius + HandOff.hUp(body);
        double escape = Math.sqrt(2 * body.mu / r1);
        double v = speed > 0 ? speed : Math.min(40, 0.7 * escape);
        String note = v >= escape ? String.format(" (above escape speed %.0f m/s there: it won't come back down)", escape) : "";

        int x = p.blockPosition().getX(), z = p.blockPosition().getZ();
        level.getChunk(x >> 4, z >> 4);
        int ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
        int y = (int) Math.max(ground + 12, 63 + START_H);
        BlockPos base = new BlockPos(x, y, z);
        List<ServerPlayer> others = new ArrayList<>();
        if (all) for (ServerPlayer o : level.players()) if (o != p && !TestBots.isBot(o) && !o.isSpectator()) others.add(o);
        if (others.size() + bots + 1 > 8) { src.sendFailure(Component.literal("The test rocket has 8 seats: " + (others.size() + 1) + " players and " + bots + " bots don't fit.")); return 0; }
        ServerSubLevel ship = build(level, base, bots + 1 + others.size());
        if (ship == null) { src.sendFailure(Component.literal("Sable couldn't assemble the test rocket.")); return 0; }
        List<BlockPos> seats = seats(level, ship);
        if (seats.size() < bots + 1 + others.size()) { src.sendFailure(Component.literal("The test rocket has " + seats.size() + " seats, " + (bots + 1 + others.size()) + " needed (is Create's seat missing?).")); return 0; }

        Run r = new Run(src, ship.getUniqueId(), v, level.getServer().getTickCount());
        r.dim = level.dimension().location().toString();
        if (!sit(level, ship, seats.get(0), p)) r.problems.add("couldn't seat " + p.getScoreboardName() + " at the start");
        r.riders.put(p.getUUID(), p.getScoreboardName());
        for (int i = 0; i < others.size(); i++) {
            ServerPlayer o = others.get(i);
            if (!sit(level, ship, seats.get(i + 1), o)) r.problems.add("couldn't seat " + o.getScoreboardName() + " at the start");
            r.riders.put(o.getUUID(), o.getScoreboardName());
            o.sendSystemMessage(Component.literal("Hand-off test by " + p.getScoreboardName() + ": you're riding along. Stay seated."));
        }
        for (int i = 0; i < bots; i++) {
            BlockPos seat = seats.get(i + 1 + others.size());
            Vec3 at = ship.logicalPose().transformPosition(Vec3.atCenterOf(seat));
            String name = "Bot" + (i + 1);
            ServerPlayer old = level.getServer().getPlayerList().getPlayer(net.minecraft.core.UUIDUtil.createOfflinePlayerUUID(name));
            if (old != null && TestBots.isBot(old)) TestBots.remove(old);
            ServerPlayer bot = TestBots.spawn(level, name, at, silent);
            if (bot == null) { r.problems.add("couldn't make bot " + name + " (see log)"); continue; }
            if (!sit(level, ship, seat, bot)) r.problems.add("couldn't seat " + name + " at the start");
            r.riders.put(bot.getUUID(), name);
        }
        run = r;
        say(r, String.format("Hand-off test: rocket at %d m above %s with %d rider(s) (%d other player(s), %d bot(s)%s). Climbing at %.0f m/s to the hand-off at %.0f m%s.",
                y - 63, body.name, r.riders.size(), others.size(), bots, silent ? ", silent" : "", v, HandOff.hUp(body), note));
        log(r, "start: ship " + r.ship.toString().substring(0, 8) + " at " + base.toShortString() + " in " + r.dim + ", riders " + r.riders.values());
        return 1;
    }

    /** Test rocket: an iron Thruster (Top at base, Base below), 3 x 3 deck, flight computer, and up to 8 seats on the deck. */
    private static ServerSubLevel build(ServerLevel level, BlockPos base, int seatCount) {
        List<BlockPos> blocks = new ArrayList<>();
        set(level, blocks, base.below(), com.spacemod.content.SpaceBlocks.THRUSTER_BASE.get().defaultBlockState());
        set(level, blocks, base, com.spacemod.content.SpaceBlocks.THRUSTER_TOP.get().defaultBlockState());
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) set(level, blocks, base.offset(dx, 1, dz), Blocks.IRON_BLOCK.defaultBlockState());
        set(level, blocks, base.relative(Direction.NORTH).above(2), com.spacemod.content.SpaceBlocks.FLIGHT_COMPUTER.get().defaultBlockState()
                .setValue(com.spacemod.content.FlightComputerBlock.FACING, Direction.UP)
                .setValue(com.spacemod.content.FlightComputerBlock.TOP, Direction.NORTH));
        Block seat = net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("create", "white_seat"));
        int[][] spots = {{0, 0}, {-1, -1}, {1, -1}, {-1, 1}, {1, 1}, {-1, 0}, {1, 0}, {0, 1}}; // (0,-1) is the computer
        if (seat != Blocks.AIR) for (int i = 0; i < Math.min(seatCount, spots.length); i++) set(level, blocks, base.offset(spots[i][0], 2, spots[i][1]), seat.defaultBlockState());
        BlockPos min = base.offset(-1, -1, -1), max = base.offset(1, 2, 1);
        return dev.ryanhcode.sable.api.SubLevelAssemblyHelper.assembleBlocks(level, base.above(), blocks,
                new dev.ryanhcode.sable.companion.math.BoundingBox3i(min.getX(), min.getY(), min.getZ(), max.getX(), max.getY(), max.getZ()));
    }

    private static void set(ServerLevel level, List<BlockPos> list, BlockPos pos, BlockState state) {
        level.setBlock(pos, state, 3);
        list.add(pos);
    }

    /** The seat blocks in the ship's storage (plot) coordinates, the middle one first. */
    private static List<BlockPos> seats(ServerLevel level, ServerSubLevel ship) {
        List<BlockPos> out = new ArrayList<>();
        BoundingBox3ic box = ship.getPlot().getBoundingBox();
        for (int x = box.minX(); x <= box.maxX(); x++) for (int y = box.minY(); y <= box.maxY(); y++) for (int z = box.minZ(); z <= box.maxZ(); z++) {
            BlockPos bp = new BlockPos(x, y, z);
            if (level.getBlockState(bp).getBlock().getClass().getName().endsWith("SeatBlock")) out.add(bp);
        }
        double cx = (box.minX() + box.maxX()) / 2.0, cz = (box.minZ() + box.maxZ()) / 2.0;
        out.sort((a, b) -> Double.compare(Math.hypot(a.getX() - cx, a.getZ() - cz), Math.hypot(b.getX() - cx, b.getZ() - cz)));
        return out;
    }

    private static boolean sit(ServerLevel level, ServerSubLevel ship, BlockPos seat, ServerPlayer p) {
        Vec3 at = ship.logicalPose().transformPosition(Vec3.atCenterOf(seat));
        if (p.getVehicle() != null) p.stopRiding();
        p.teleportTo(level, at.x, at.y + 0.5, at.z, Set.of(), p.getYRot(), p.getXRot());
        return ShipTransfer.remakeSeat(level, seat, p) != null;
    }

    // ------------------------------------------------------------------ watching

    /** HandOff tells us when a game reports its new view (real players; bots answer 200 ms). */
    static void onShown(ServerPlayer p, int millis, String how) {
        Run r = run;
        if (r == null || !r.riders.containsKey(p.getUUID()) || r.legs.isEmpty()) return;
        Leg leg = r.legs.get(r.legs.size() - 1);
        if (!TestBots.isBot(p)) leg.shown.put(p.getUUID(), millis);
    }

    /** A real game's report of how far its copy of you was from the server's (HandOffNet.ViewReport). */
    static void onViewReport(ServerPlayer p, float maxOffset) {
        if (maxOffset > 30) SpaceMod.LOGGER.info("[space view] {}'s game had them {} m from the server's position in the last second", p.getScoreboardName(), Math.round(maxOffset));
        Run r = run;
        if (r == null || !r.riders.containsKey(p.getUUID()) || r.finished) return;
        r.drift.merge(p.getUUID(), maxOffset, Math::max);
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        Run r = run;
        if (r == null) return;
        MinecraftServer server = event.getServer();
        long now = server.getTickCount();
        try {
            ServerSubLevel ship = find(server, r.ship);
            if (ship == null) { finish(r, "the test rocket is gone"); return; }
            ServerLevel level = (ServerLevel) ship.getLevel();
            String dim = level.dimension().location().toString();
            if (!dim.equals(r.dim)) {
                r.legs.add(new Leg(r.dim, dim, now));
                log(r, "crossing " + r.legs.size() + ": " + r.dim + " -> " + dim + " at +" + (now - r.started) + " ticks");
                r.dim = dim;
                r.stage++;
                r.stageSince = now;
            }
            // riders left behind, in the first ticks after each crossing
            for (Leg leg : r.legs) {
                long age = now - leg.tick;
                if (age >= TICKETS_AFTER && !leg.ticketsChecked) checkTickets(r, leg, server);
                if (age > WATCH) continue;
                for (Map.Entry<UUID, String> e : r.riders.entrySet()) {
                    ServerPlayer p = server.getPlayerList().getPlayer(e.getKey());
                    if (p == null || p.level() != level) leg.behind.merge(e.getKey(), 1, Integer::sum);
                }
                if (age >= CHECK_AFTER && !leg.checked) check(r, leg, level, ship);
            }

            SubLevelPhysicsSystem sys = SubLevelPhysicsSystem.get(level);
            Vector3d vel = sys == null ? new Vector3d() : sys.getPipeline().getLinearVelocity(ship, new Vector3d());
            switch (r.stage) {
                case 0 -> { // drive straight up (a steady climb: the handshake's 3 s prediction sees a steady rate)
                    // in physics mode: on rails (above the atmosphere, no pilot) the craft coasts its
                    // orbit and ignores the push (Nov 29: Ap 450 m, so it never reached the 600 m hand-off)
                    com.spacemod.flight.Craft craft = com.spacemod.flight.Flight.craft(ship);
                    if (craft != null) { craft.forcePhysics = true; r.held = craft; }
                    SpaceBubbles.kick(ship, new Vector3d(0, r.speed, 0).sub(vel));
                    if (now - r.stageSince > CLIMB_LIMIT) finish(r, String.format("no hand-off up within %d s (ship at y %.0f)", CLIMB_LIMIT / 20, ship.logicalPose().position().y()));
                }
                case 1 -> {
                    if (r.held != null) { r.held.forcePhysics = false; r.held = null; } // coasting in space as usual
                    if (now - r.stageSince > SPACE_LIMIT) finish(r, "no hand-off back down within " + SPACE_LIMIT / 20 + " s");
                }
                default -> { // back on the planet: hold still, then sum up
                    // physics mode: on rails the craft coasts its orbit and ignores our kicks (Nov 28:
                    // a held ship went on rails and sank 43 m before the atmosphere took it off)
                    com.spacemod.flight.Craft craft = com.spacemod.flight.Flight.craft(ship);
                    if (craft != null) { craft.forcePhysics = true; r.held = craft; }
                    SpaceBubbles.kick(ship, new Vector3d(vel).negate());
                    if (r.legs.stream().allMatch(l -> l.checked && l.ticketsChecked) && !r.finished) {
                        finish(r, null);
                        r.holdSince = now;
                    }
                    ServerPlayer first = server.getPlayerList().getPlayer(r.riders.keySet().iterator().next());
                    boolean seated = first != null && first.getVehicle() != null && Sable.HELPER.getContaining(first.getVehicle()) == ship;
                    if (r.finished && (!seated || now - r.holdSince > HOLD_LIMIT)) {
                        if (r.held != null) r.held.forcePhysics = false;
                        say(r, "Hand-off test: ship released.");
                        run = null;
                    }
                }
            }
        } catch (RuntimeException e) {
            SpaceMod.LOGGER.error("[hand-off test] failed", e);
            finish(r, "exception: " + e);
            run = null;
        }
    }

    private static void check(Run r, Leg leg, ServerLevel level, ServerSubLevel ship) {
        leg.checked = true;
        MinecraftServer server = level.getServer();
        java.util.Set<SubLevel> group = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        group.addAll(ShipTransfer.group(ship));
        SubLevelContainer container = SubLevelContainer.getContainer(level);
        for (Map.Entry<UUID, String> e : r.riders.entrySet()) {
            ServerPlayer p = server.getPlayerList().getPlayer(e.getKey());
            String name = e.getValue();
            int behind = leg.behind.getOrDefault(e.getKey(), 0);
            String res;
            if (p == null) res = "gone (logged out)";
            else if (p.level() != level) res = "LEFT BEHIND in " + p.level().dimension().location();
            else {
                Entity v = p.getVehicle();
                if (v == null) res = "NOT SEATED at " + ShipTransfer.fmt(p.position());
                else if (!group.contains(Sable.HELPER.getContaining(v))) res = "seated on something else";
                else if (container != null && container.inBounds(p.chunkPosition())) res = "AT A SHIP-STORAGE POSITION " + ShipTransfer.fmt(p.position());
                else res = "seated";
            }
            if (behind > 0 && res.equals("seated")) res = "seated, but in the other dimension for " + behind + " tick(s) first";
            leg.result.put(e.getKey(), res);
            if (!res.equals("seated")) r.problems.add("crossing " + (r.legs.indexOf(leg) + 1) + " (" + leg.from + " -> " + leg.to + "): " + name + " " + res);
        }
        int copies = 0;
        for (ServerLevel l : server.getAllLevels()) {
            SubLevelContainer c = SubLevelContainer.getContainer(l);
            if (c == null) continue;
            for (SubLevel s : c.getAllSubLevels()) if (!s.isRemoved() && s.getUniqueId().equals(r.ship)) copies++;
        }
        if (copies != 1) r.problems.add("crossing " + (r.legs.indexOf(leg) + 1) + ": " + copies + " copies of the ship");
        ServerLevel old = levelOf(server, leg.from);
        if (old != null) for (UUID id : r.riders.keySet()) leg.leftEarly.put(id, ChunkBoost.entriesFor(old, id));
        String line = String.format("crossing %d %s -> %s: %s%s", r.legs.indexOf(leg) + 1, leg.from, leg.to,
                leg.result.entrySet().stream().map(x -> r.riders.get(x.getKey()) + " " + x.getValue()).toList(),
                leg.shown.isEmpty() ? "" : ", view back after " + leg.shown.entrySet().stream().map(x -> r.riders.get(x.getKey()) + " " + x.getValue() + " ms").toList());
        say(r, line);
    }

    /**
     * 7 s after a crossing: does the dimension left still list any rider (vanilla's playersPerChunk:
     * what player tickets grow from)? Nov 28: entries left behind kept thousands of chunks loaded.
     * The count 1 s after shows whether vanilla dropped them itself; ChunkBoost's 5 s cleanup must
     * have them gone by now.
     */
    private static void checkTickets(Run r, Leg leg, MinecraftServer server) {
        leg.ticketsChecked = true;
        ServerLevel old = levelOf(server, leg.from);
        if (old == null) return;
        List<String> parts = new ArrayList<>();
        for (UUID id : r.riders.keySet()) {
            int early = leg.leftEarly.getOrDefault(id, -1), late = ChunkBoost.entriesFor(old, id);
            parts.add(r.riders.get(id) + " " + early + " -> " + late);
            if (late > 0) r.problems.add("crossing " + (r.legs.indexOf(leg) + 1) + ": " + r.riders.get(id) + " still listed in " + leg.from + " 7 s later (" + late + " chunk(s)): their tickets keep chunks loaded");
        }
        log(r, "crossing " + (r.legs.indexOf(leg) + 1) + ": riders still listed in " + leg.from + " at 1 s -> 7 s: " + parts
                + " (chunks loaded there now " + old.getChunkSource().getLoadedChunksCount() + ")");
    }

    private static ServerLevel levelOf(MinecraftServer server, String dim) {
        for (ServerLevel l : server.getAllLevels()) if (l.dimension().location().toString().equals(dim)) return l;
        return null;
    }

    private static void finish(Run r, String error) {
        if (r.finished) return;
        r.finished = true;
        if (error != null) r.problems.add(error);
        for (Map.Entry<UUID, Float> d : r.drift.entrySet()) {
            String name = r.riders.get(d.getKey());
            log(r, String.format("%s's game: largest gap to the server's position %.1f m", name, d.getValue()));
            if (d.getValue() > 30) r.problems.add(String.format("%s's game had their ship %.0f m from where the server had it (the sky would be drawn wrong without the correction)", name, d.getValue()));
        }
        if (!r.drift.isEmpty()) say(r, "Games' copy of the ship vs the server's, largest gap: " + r.drift.entrySet().stream()
                .map(d -> r.riders.get(d.getKey()) + String.format(" %.1f m", d.getValue())).toList());
        if (r.problems.isEmpty()) say(r, String.format("Hand-off test PASSED: %d crossing(s), every rider stayed with the ship and was seated after each.", r.legs.size()));
        else {
            say(r, "Hand-off test: " + r.problems.size() + " problem(s):");
            for (String p : r.problems.subList(0, Math.min(8, r.problems.size()))) say(r, "  - " + p);
        }
        log(r, "result: " + (r.problems.isEmpty() ? "PASSED" : r.problems));
        if (error != null && run == r) { // stopped or failed: stop driving or holding the ship
            run = null;
            if (r.held != null) r.held.forcePhysics = false;
        }
        int n = TestBots.removeAll();
        if (n > 0) log(r, n + " bot(s) removed");
        if (error == null && run == r) say(r, "Holding the ship still: get off, or /spacemod test stop, to release it.");
    }

    private static ServerSubLevel find(MinecraftServer server, UUID id) {
        for (ServerLevel l : server.getAllLevels()) {
            SubLevelContainer c = SubLevelContainer.getContainer(l);
            if (c == null) continue;
            for (SubLevel s : c.getAllSubLevels()) if (s instanceof ServerSubLevel ss && !ss.isRemoved() && ss.getUniqueId().equals(id)) return ss;
        }
        return null;
    }

    private static void say(Run r, String s) {
        r.src.sendSystemMessage(Component.literal(s));
        SpaceMod.LOGGER.info("[hand-off test] {}", s);
    }

    private static void log(Run r, String s) {
        SpaceMod.LOGGER.info("[hand-off test] {}", s);
    }
}
