package com.spacemod.space;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacemod.SpaceMod;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.companion.math.BoundingBox3d;
import dev.ryanhcode.sable.companion.math.BoundingBox3ic;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.DimensionArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Feasibility test F1 (claude/solar-system-design.md): a round trip of a ship to another dimension
 * and back, comparing everything that must survive.
 *
 *   /spacemod transfertest <dimension> [holdTicks]
 *
 * Use it while sitting in (or standing on, or next to) a ship. Records the ship's group: blocks,
 * block entities (chest contents etc.), each body's orientation and velocities, who is seated,
 * who/what is aboard. Moves it to the dimension at the same coordinates, waits holdTicks, moves
 * it back to where it started, and compares each step. Results in chat and in the log
 * ("[transfer test]"). Best done with the ship hovering or landed, not on orbital rails.
 */
public final class TransferTest {
    private TransferTest() {}

    /** One body: blocks relative to its plot box, block-entity data, pose and velocity. */
    record Body(UUID id, int blocks, String signature, Map<String, String> blockMap, Map<String, String> beMap,
                Vector3d pos, Quaterniond rot, Vector3d lin, Vector3d ang) {}

    /** The whole group plus who is aboard. */
    record Snap(String dim, List<Body> bodies, Set<UUID> seated, Map<UUID, String> aboard, Map<String, Integer> aboardTypes) {}

    private static final class Run {
        final CommandSourceStack src;
        final ServerLevel home, away;
        final int hold;
        final Vector3d homePos = new Vector3d();
        final Quaterniond homeRot = new Quaterniond();
        final Quaterniond backTurn = new Quaterniond(); // the turn the move back applied
        Snap start, outNow, backBefore;
        long due;
        int stage;
        ServerSubLevel lead;
        Set<UUID> before = new HashSet<>();
        final List<String> problems = new ArrayList<>();
        Run(CommandSourceStack src, ServerLevel home, ServerLevel away, int hold) { this.src = src; this.home = home; this.away = away; this.hold = hold; }
    }

    private static Run run;

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("test").requires(s -> s.hasPermission(2))
                .then(Commands.literal("transfer")
                        .then(Commands.argument("dimension", DimensionArgument.dimension())
                                .executes(c -> start(c, 60))
                                .then(Commands.argument("holdTicks", IntegerArgumentType.integer(1, 2400))
                                        .executes(c -> start(c, IntegerArgumentType.getInteger(c, "holdTicks"))))))));
    }

    private static int start(CommandContext<CommandSourceStack> c, int hold) throws CommandSyntaxException {
        CommandSourceStack src = c.getSource();
        if (run != null) { src.sendFailure(Component.literal("A transfer test is already running.")); return 0; }
        ServerLevel away = DimensionArgument.getDimension(c, "dimension");
        ServerLevel home = src.getLevel();
        if (away == home) { src.sendFailure(Component.literal("Pick a different dimension than the one you are in.")); return 0; }
        ServerSubLevel ship = findShip(src);
        if (ship == null) { src.sendFailure(Component.literal("No ship found: sit in one, stand on one, or stand within 32 blocks of one.")); return 0; }

        Run r = new Run(src, home, away, hold);
        r.lead = ship;
        r.homePos.set(ship.logicalPose().position());
        r.homeRot.set(ship.logicalPose().orientation());
        r.start = snap(home, ShipTransfer.group(ship));
        for (SubLevel s : allNear(away, r.homePos, 512)) r.before.add(s.getUniqueId());
        say(r, String.format("Transfer test: %d bodies, %d blocks, %d seated, %d other aboard. Moving to %s...",
                r.start.bodies.size(), r.start.bodies.stream().mapToInt(Body::blocks).sum(), r.start.seated.size(),
                r.start.aboard.size(), away.dimension().location()));
        log(r, "start " + describe(r.start));

        // arrive clear of the other dimension's ground (Nov 27: arriving at y 1 on the Moon's surface
        // knocked the ship into a 1 rad/s tumble, which the checks then read as transfer errors)
        Vector3d outPos = new Vector3d(r.homePos);
        int bx = (int) Math.floor(outPos.x), bz = (int) Math.floor(outPos.z);
        int top = away.getMinBuildHeight();
        for (int dx = -16; dx <= 16; dx += 8) for (int dz = -16; dz <= 16; dz += 8) {
            away.getChunk((bx + dx) >> 4, (bz + dz) >> 4); // load or generate
            top = Math.max(top, away.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, bx + dx, bz + dz));
        }
        if (top > away.getMinBuildHeight() && outPos.y < top + 16) {
            log(r, String.format("ground at y %d in %s: arriving at y %d instead of %.0f", top, away.dimension().location(), top + 16, outPos.y));
            outPos.y = top + 16;
        }
        ShipTransfer.warp(ship, away, outPos, new Quaterniond(), lines -> lines.forEach(l -> say(r, "  seats (out): " + l)));
        List<ServerSubLevel> arrived = arrived(r, away);
        r.outNow = snap(away, arrived);
        compare(r, "out, same tick", r.start, r.outNow, true, 0.0);
        r.stage = 1;
        r.due = away.getServer().getTickCount() + 2;
        run = r;
        return 1;
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        Run r = run;
        if (r == null) return;
        MinecraftServer server = event.getServer();
        if (server.getTickCount() < r.due) return;
        try {
            switch (r.stage) {
                case 1 -> { // two ticks after arriving (seats settled)
                    List<ServerSubLevel> g = arrived(r, r.away);
                    Snap s = snap(r.away, g);
                    compare(r, "out, two ticks later", r.start, s, false, gravity(r.away) * 0.15 + 0.05);
                    r.stage = 2;
                    r.due = server.getTickCount() + r.hold;
                }
                case 2 -> { // move back
                    List<ServerSubLevel> g = arrived(r, r.away);
                    if (g.isEmpty()) { finish(r, "the ship is gone from " + r.away.dimension().location()); return; }
                    r.backBefore = snap(r.away, g);
                    r.before.clear();
                    for (SubLevel s : allNear(r.home, r.homePos, 512)) r.before.add(s.getUniqueId());
                    say(r, "Moving back to " + r.home.dimension().location() + "...");
                    // back to the starting place and orientation: turn = homeRot * current^-1. Raised
                    // so a ship still moving (it falls while away) doesn't hit the ground it started
                    // on before the velocity check (Nov 27: landed within two ticks -> 0 m/s)
                    Quaterniond cur = new Quaterniond(g.get(0).logicalPose().orientation());
                    Quaterniond turn = new Quaterniond(r.homeRot).mul(cur.invert());
                    double speed = r.backBefore.bodies.get(0).lin.length();
                    Vector3d backPos = new Vector3d(r.homePos).add(0, Math.max(3.0, speed * 0.5 + 2.0), 0);
                    log(r, String.format("moving back %.1f m above the start (speed %.2f m/s)", backPos.y - r.homePos.y, speed));
                    r.backTurn.set(turn);
                    ShipTransfer.warp(g.get(0), r.home, backPos, turn, lines -> lines.forEach(l -> say(r, "  seats (back): " + l)));
                    Snap now = snap(r.home, arrived(r, r.home));
                    compare(r, "back, same tick", r.backBefore, now, true, 0.0, turn);
                    r.stage = 3;
                    r.due = server.getTickCount() + 2;
                }
                case 3 -> {
                    Snap end = snap(r.home, arrived(r, r.home));
                    // with the same turn as the same-tick check (missing before: a ship that had turned
                    // while away read as 110 deg off, Nov 27)
                    compare(r, "back, two ticks later", r.backBefore, end, false, gravity(r.home) * 0.15 + 0.05, r.backTurn);
                    compareBlocks(r, "whole round trip", r.start, end);
                    finish(r, null);
                }
                default -> finish(r, "bad stage");
            }
        } catch (RuntimeException e) {
            SpaceMod.LOGGER.error("[transfer test] failed", e);
            finish(r, "exception: " + e);
        }
    }

    private static void finish(Run r, String error) {
        run = null;
        if (error != null) r.problems.add(error);
        if (r.problems.isEmpty()) say(r, "Transfer test PASSED: everything matched (details in the log).");
        else {
            say(r, "Transfer test: " + r.problems.size() + " problem(s):");
            for (String p : r.problems.subList(0, Math.min(8, r.problems.size()))) say(r, "  - " + p);
        }
        log(r, "result: " + (r.problems.isEmpty() ? "PASSED" : r.problems.size() + " problems: " + r.problems));
    }

    // ------------------------------------------------------------------ finding ships

    static ServerSubLevel findShip(CommandSourceStack src) {
        Entity e = src.getEntity();
        ServerLevel level = src.getLevel();
        if (e != null) {
            if (e.getVehicle() != null && Sable.HELPER.getContaining(e.getVehicle()) instanceof ServerSubLevel s) return s;
            if (Sable.HELPER.getTrackingSubLevel(e) instanceof ServerSubLevel s) return s;
        }
        Vector3d at = new Vector3d(src.getPosition().x, src.getPosition().y, src.getPosition().z);
        ServerSubLevel best = null;
        double bestD = 32;
        for (SubLevel s : allNear(level, at, 32)) {
            double d = s.logicalPose().position().distance(at);
            if (s instanceof ServerSubLevel ss && d < bestD) { best = ss; bestD = d; }
        }
        return best;
    }

    private static List<SubLevel> allNear(ServerLevel level, Vector3d at, double r) {
        List<SubLevel> out = new ArrayList<>();
        for (SubLevel s : Sable.HELPER.getAllIntersecting(level, new BoundingBox3d(at.x - r, at.y - r, at.z - r, at.x + r, at.y + r, at.z + r))) {
            if (!s.isRemoved()) out.add(s);
        }
        return out;
    }

    /** The bodies that appeared near the target since the move: the moved group, lead first. */
    private static List<ServerSubLevel> arrived(Run r, ServerLevel level) {
        Vector3d at = r.homePos;
        List<ServerSubLevel> found = new ArrayList<>();
        for (SubLevel s : allNear(level, at, 512)) {
            if (!r.before.contains(s.getUniqueId()) && s instanceof ServerSubLevel ss) found.add(ss);
        }
        // lead = the body whose signature matches the original lead, else the biggest
        String leadSig = r.start.bodies.get(0).signature;
        found.sort((a, b) -> {
            boolean la = signature(a).equals(leadSig), lb = signature(b).equals(leadSig);
            if (la != lb) return la ? -1 : 1;
            return Integer.compare(blockCount(b), blockCount(a));
        });
        if (found.isEmpty()) return found;
        return ShipTransfer.group(found.get(0));
    }

    // ------------------------------------------------------------------ snapshots

    private static Snap snap(ServerLevel level, List<ServerSubLevel> group) {
        List<Body> bodies = new ArrayList<>();
        SubLevelPhysicsSystem sys = SubLevelPhysicsSystem.get(level);
        Set<SubLevel> members = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        members.addAll(group);
        for (ServerSubLevel s : group) {
            Map<String, String> blocks = new TreeMap<>(), bes = new TreeMap<>();
            BoundingBox3ic box = s.getPlot().getBoundingBox();
            int n = 0;
            for (int x = box.minX(); x <= box.maxX(); x++) for (int y = box.minY(); y <= box.maxY(); y++) for (int z = box.minZ(); z <= box.maxZ(); z++) {
                BlockPos p = new BlockPos(x, y, z);
                BlockState st = level.getBlockState(p);
                if (st.isAir()) continue;
                String key = (x - box.minX()) + "," + (y - box.minY()) + "," + (z - box.minZ());
                blocks.put(key, st.toString());
                n++;
                BlockEntity be = level.getBlockEntity(p);
                if (be != null) {
                    net.minecraft.nbt.CompoundTag tag = be.saveWithoutMetadata(level.registryAccess());
                    stripVolatile(tag); // Create sets NeedsSpeedUpdate when a block entity loads (also nested, e.g. SwivelCog)
                    bes.put(key, tag.toString());
                }
            }
            Vector3d lin = new Vector3d(), ang = new Vector3d();
            if (sys != null) {
                sys.getPipeline().getLinearVelocity(s, lin);
                sys.getPipeline().getAngularVelocity(s, ang);
            }
            bodies.add(new Body(s.getUniqueId(), n, Integer.toHexString(blocks.hashCode()) + "/" + n, blocks, bes,
                    new Vector3d(s.logicalPose().position()), new Quaterniond(s.logicalPose().orientation()), lin, ang));
        }
        Set<UUID> seated = new HashSet<>();
        Map<UUID, String> aboard = new HashMap<>();
        Map<String, Integer> types = new TreeMap<>();
        for (Entity e : level.getAllEntities()) {
            if (e == null) continue;
            if (e.getVehicle() != null && members.contains(Sable.HELPER.getContaining(e.getVehicle()))) {
                if (e instanceof ServerPlayer) seated.add(e.getUUID());
                else { aboard.put(e.getUUID(), e.getType().toShortString() + " (seated)"); types.merge(e.getType().toShortString(), 1, Integer::sum); }
                continue;
            }
            SubLevel t = Sable.HELPER.getTrackingSubLevel(e);
            if (t != null && members.contains(t) && !members.contains(Sable.HELPER.getContaining(e))) {
                aboard.put(e.getUUID(), e.getType().toShortString());
                types.merge(e.getType().toShortString(), 1, Integer::sum);
            }
        }
        return new Snap(level.dimension().location().toString(), bodies, seated, aboard, types);
    }

    /** block-entity keys that change on any load and say nothing about the ship being intact */
    private static final String[] VOLATILE_BE_KEYS = {"NeedsSpeedUpdate"};

    private static void stripVolatile(net.minecraft.nbt.CompoundTag tag) {
        for (String k : VOLATILE_BE_KEYS) tag.remove(k);
        for (String k : tag.getAllKeys()) if (tag.get(k) instanceof net.minecraft.nbt.CompoundTag c) stripVolatile(c);
    }

    /** the same body after the move: by id (the transfer keeps ids), else by block signature */
    private static Body match(Snap b, Body x) {
        for (Body o : b.bodies) if (o.id.equals(x.id)) return o;
        for (Body o : b.bodies) if (o.signature.equals(x.signature)) return o;
        return null;
    }

    private static String signature(ServerSubLevel s) {
        Map<String, String> blocks = new TreeMap<>();
        BoundingBox3ic box = s.getPlot().getBoundingBox();
        int n = 0;
        for (int x = box.minX(); x <= box.maxX(); x++) for (int y = box.minY(); y <= box.maxY(); y++) for (int z = box.minZ(); z <= box.maxZ(); z++) {
            BlockState st = s.getLevel().getBlockState(new BlockPos(x, y, z));
            if (st.isAir()) continue;
            blocks.put((x - box.minX()) + "," + (y - box.minY()) + "," + (z - box.minZ()), st.toString());
            n++;
        }
        return Integer.toHexString(blocks.hashCode()) + "/" + n;
    }

    private static int blockCount(ServerSubLevel s) {
        String sig = signature(s);
        return Integer.parseInt(sig.substring(sig.indexOf('/') + 1));
    }

    // ------------------------------------------------------------------ comparing

    private static void compare(Run r, String step, Snap a, Snap b, boolean exactVelocity, double velTol) {
        compare(r, step, a, b, exactVelocity, velTol, new Quaterniond());
    }

    /** turn: the orientation change the move applied (velocities and orientations turn by it). */
    private static void compare(Run r, String step, Snap a, Snap b, boolean exactVelocity, double velTol, Quaterniond turn) {
        log(r, step + ": " + describe(b));
        if (a.bodies.size() != b.bodies.size()) r.problems.add(step + ": " + a.bodies.size() + " bodies before, " + b.bodies.size() + " after");
        compareBlocks(r, step, a, b);
        boolean sameIds = a.bodies.stream().map(Body::id).toList().equals(b.bodies.stream().map(Body::id).toList());
        log(r, step + ": body ids " + (sameIds ? "kept" : "changed"));
        double tolV = exactVelocity ? 1e-3 : velTol;
        for (Body x : a.bodies) {
            Body y = match(b, x);
            if (y == null) continue;
            Quaterniond want = new Quaterniond(turn).mul(x.rot);
            double angErr = Math.toDegrees(2 * Math.acos(Math.min(1, Math.abs(want.dot(y.rot)))));
            Vector3d wantLin = turn.transform(new Vector3d(x.lin)), wantAng = turn.transform(new Vector3d(x.ang));
            double dl = wantLin.distance(y.lin), da = wantAng.distance(y.ang);
            log(r, String.format("%s: body %s: orientation off %.4f deg; velocity %.3f -> %.3f m/s (off %.4f); spin %.4f -> %.4f rad/s (off %.4f)",
                    step, x.signature, angErr, x.lin.length(), y.lin.length(), dl, x.ang.length(), y.ang.length(), da));
            // two ticks later a spinning or jointed part has really moved on: allow what 0.15 s of its own spin explains
            // the fastest spin of any part: jointed parts pull on each other (Nov 27: a swivel part at
            // 0.135 rad/s turned the still main body 1.0 deg in two ticks)
            double w = 0;
            for (Body o : a.bodies) w = Math.max(w, o.ang.length());
            for (Body o : b.bodies) w = Math.max(w, o.ang.length());
            // a jointed part also sags or swings a little when gravity changes (Nov 27: a swivel part
            // 1.39 deg after arriving back in the Overworld from space)
            double angTol = exactVelocity ? 0.5 : (a.bodies.size() > 1 ? 1.5 : 0.5) + Math.toDegrees(w * 0.15);
            double linTol = exactVelocity ? tolV : tolV + w * 0.5;
            double spinTol = exactVelocity ? Math.max(tolV * 0.2, 1e-3) : Math.max(tolV * 0.2, 1e-3) + w * 1.2;
            if (angErr > angTol) r.problems.add(String.format("%s: orientation off by %.2f deg (allowed %.2f)", step, angErr, angTol));
            if (dl > linTol) r.problems.add(String.format("%s: velocity off by %.3f m/s (allowed %.3f)", step, dl, linTol));
            if (da > spinTol) r.problems.add(String.format("%s: spin off by %.4f rad/s (allowed %.4f)", step, da, spinTol));
        }
        if (!exactVelocity) { // seats and riders are settled a tick after the move
            Set<UUID> lostSeat = new HashSet<>(a.seated);
            lostSeat.removeAll(b.seated);
            if (!lostSeat.isEmpty()) r.problems.add(step + ": " + lostSeat.size() + " player(s) no longer seated");
            if (!a.aboardTypes.equals(b.aboardTypes)) r.problems.add(step + ": aboard before " + a.aboardTypes + ", after " + b.aboardTypes);
        }
    }

    private static void compareBlocks(Run r, String step, Snap a, Snap b) {
        for (Body x : a.bodies) {
            Body y = match(b, x);
            if (y == null) {
                // find the closest by block count to say what differs
                Body near = b.bodies.stream().min((p, q) -> Integer.compare(Math.abs(p.blocks - x.blocks), Math.abs(q.blocks - x.blocks))).orElse(null);
                if (near == null) { r.problems.add(step + ": body " + x.signature + " missing"); continue; }
                int diff = 0;
                String first = null;
                Set<String> keys = new HashSet<>(x.blockMap.keySet());
                keys.addAll(near.blockMap.keySet());
                for (String k : keys) if (!java.util.Objects.equals(x.blockMap.get(k), near.blockMap.get(k))) { diff++; if (first == null) first = k + ": " + x.blockMap.get(k) + " -> " + near.blockMap.get(k); }
                r.problems.add(step + ": body " + x.signature + " blocks changed (" + diff + " differ, e.g. " + first + ")");
                continue;
            }
            int beDiff = 0;
            String first = null;
            for (Map.Entry<String, String> e : x.beMap.entrySet()) {
                String other = y.beMap.get(e.getKey());
                if (!e.getValue().equals(other)) { beDiff++; if (first == null) first = e.getKey() + " " + shorten(e.getValue()) + " -> " + shorten(other); }
            }
            if (beDiff > 0) {
                r.problems.add(step + ": " + beDiff + " block entities differ in body " + x.signature);
                log(r, step + ": first block-entity difference: " + first);
            }
        }
    }

    private static String shorten(String s) {
        if (s == null) return "null";
        return s.length() > 300 ? s.substring(0, 300) + "..." : s;
    }

    private static String describe(Snap s) {
        StringBuilder b = new StringBuilder(s.dim + ": ");
        for (Body x : s.bodies) b.append(String.format("[%s %d blocks %d BEs at %.1f %.1f %.1f v %.2f w %.3f] ", x.signature, x.blocks, x.beMap.size(), x.pos.x, x.pos.y, x.pos.z, x.lin.length(), x.ang.length()));
        b.append("seated ").append(s.seated.size()).append(", aboard ").append(s.aboardTypes);
        return b.toString();
    }

    private static double gravity(ServerLevel level) {
        return com.spacemod.flight.Flight.gravity(level);
    }

    private static void say(Run r, String msg) {
        r.src.sendSystemMessage(Component.literal(msg));
    }

    private static void log(Run r, String msg) {
        SpaceMod.LOGGER.info("[transfer test] {}", msg);
    }
}
