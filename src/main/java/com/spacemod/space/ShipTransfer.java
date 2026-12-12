package com.spacemod.space;

import com.spacemod.SpaceMod;
import dev.egg.dimensionalsable.SubLevelWarper;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Moves a ship (with every body connected to it) to another dimension.
 *
 * The move itself is Dimensional Sable's (SubLevelWarper; unverified with our Sable until the
 * round-trip test passes). Seated players are our job: Dimensional Sable re-seats them in the same
 * tick, and with Sable 2.0.6 that left a player at the seat's storage position (Nov 27 crash).
 * So we remember who sat where, and on the next tick make sure each of them is in the new
 * dimension, seated on the same seat and at the ship's real position; anyone who isn't is placed
 * at their seat's world position and seated again. ChunkMapPlotGuardMixin keeps the chunk view
 * sane in between.
 */
public final class ShipTransfer {
    private ShipTransfer() {}

    /** A seated player at the moment of the move. */
    public record Seated(UUID player, UUID seat, String name, net.minecraft.core.BlockPos seatPos) {}

    /** What one move did. */
    public record Result(int bodies, List<Seated> seated, ServerLevel from, ServerLevel to) {}

    private record Pending(Result result, long dueTick, java.util.function.Consumer<List<String>> report, int attempt) {}

    /** ticks to wait for a seat's block to be readable again before giving up */
    private static final int SEAT_RETRIES = 40;

    private static final List<Pending> PENDING = new ArrayList<>();

    /** The bodies that move with this one (joined by bearings, ropes...), this one first. */
    public static List<ServerSubLevel> group(ServerSubLevel ship) {
        return SubLevelWarper.getSubLevelGroup(ship);
    }

    /**
     * Move the ship's group so the lead body ends at {@code position} in {@code to}, turned by
     * {@code turn} (identity = same orientation). Velocities turn with it. The seat check runs on
     * the next server tick and its findings go to {@code report} (may be null).
     */
    public static Result warp(ServerSubLevel ship, ServerLevel to, Vector3dc position, Quaterniondc turn,
                              java.util.function.Consumer<List<String>> report) {
        return warp(ship, to, position, turn, report, false);
    }

    /**
     * seatOurselves: take seated players out of Dimensional Sable's hands (Nov 28: it sometimes
     * moved the ship but left the seated player in the old dimension, so they vanished for a tick
     * until the seat check brought them over). Each is lifted off the seat before the move, then in
     * the same tick put into the new dimension at the seat's real position and sat back down on the
     * same seat block (or, if the block can't be read yet, by the seat check on the next ticks).
     */
    public static Result warp(ServerSubLevel ship, ServerLevel to, Vector3dc position, Quaterniondc turn,
                              java.util.function.Consumer<List<String>> report, boolean seatOurselves) {
        ServerLevel from = ship.getLevel();
        List<ServerSubLevel> group = group(ship);
        Set<SubLevel> members = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        members.addAll(group);

        List<Seated> seated = new ArrayList<>();
        for (ServerPlayer p : from.players()) {
            Entity seat = p.getVehicle();
            if (seat == null) continue;
            SubLevel s = Sable.HELPER.getContaining(seat);
            if (s != null && members.contains(s)) seated.add(new Seated(p.getUUID(), seat.getUUID(), p.getScoreboardName(), seat.blockPosition()));
        }

        // velocities before the move (Dimensional Sable carried them over at only ~90% in the
        // Nov 27 test: 5.580 -> 5.022 m/s), turned like the ship, to set exactly afterwards
        SubLevelPhysicsSystem fromSys = SubLevelPhysicsSystem.get(from);
        java.util.Map<UUID, Vector3d[]> vel = new java.util.HashMap<>();
        for (ServerSubLevel s : group) {
            Vector3d lin = fromSys.getPipeline().getLinearVelocity(s, new Vector3d());
            Vector3d ang = fromSys.getPipeline().getAngularVelocity(s, new Vector3d());
            vel.put(s.getUniqueId(), new Vector3d[]{turn.transform(lin), turn.transform(ang)});
        }

        // the target chunk must be loaded and stay loaded, or Sable puts the arriving ship away at once
        int cx = (int) Math.floor(position.x()) >> 4, cz = (int) Math.floor(position.z()) >> 4;
        to.getChunk(cx, cz);
        net.minecraft.world.level.ChunkPos cp = new net.minecraft.world.level.ChunkPos(cx, cz);
        to.getChunkSource().addRegionTicket(SpaceBubbles.TICKET, cp, 2, cp, true);
        if (SpaceBubbles.isSpace(from)) SpaceBubbles.forget(from, group.stream().map(ServerSubLevel::getUniqueId).toList());
        if (seatOurselves) {
            for (Seated st : seated) {
                ServerPlayer p = from.getServer().getPlayerList().getPlayer(st.player());
                if (p != null && p.getVehicle() != null) p.stopRiding();
            }
        }
        int n = SubLevelWarper.warpConnectedSubLevels(ship, group, to, new Vector3d(position), new Quaterniond(turn));
        Result r = new Result(n, seated, from, to);
        if (seatOurselves) seatAfterMove(r, position);

        SubLevelPhysicsSystem toSys = SubLevelPhysicsSystem.get(to);
        SubLevelContainer toContainer = SubLevelContainer.getContainer(to);
        int fixed = 0, found = 0;
        double worst = 0;
        if (toSys != null && toContainer != null) {
            for (SubLevel s : toContainer.getAllSubLevels()) {
                Vector3d[] want = vel.get(s.getUniqueId());
                if (want == null || s.isRemoved() || !(s instanceof ServerSubLevel ss)) continue;
                // Sable's first tracking packet includes both poses. No part
                // of the first interpolation segment belongs in the old level.
                if (from != to && ss.lastPose() instanceof dev.ryanhcode.sable.companion.math.Pose3d previous)
                    previous.set(ss.logicalPose());
                found++;
                Vector3d lin = toSys.getPipeline().getLinearVelocity(ss, new Vector3d());
                Vector3d ang = toSys.getPipeline().getAngularVelocity(ss, new Vector3d());
                double err = Math.max(lin.distance(want[0]), ang.distance(want[1]));
                worst = Math.max(worst, err);
                if (err > 1e-6) {
                    toSys.getPipeline().addLinearAndAngularVelocity(ss, new Vector3d(want[0]).sub(lin), new Vector3d(want[1]).sub(ang));
                    fixed++;
                }
            }
        }
        SpaceMod.LOGGER.info("[transfer] velocities: {} of {} bodies found by id after the move, {} corrected (worst carried-over error {} m/s)",
                found, group.size(), fixed, String.format("%.4f", worst));
        SpaceMod.LOGGER.info("[transfer] moved {} bodies from {} to {} at {} {} {}; {} seated player(s): {}",
                n, from.dimension().location(), to.dimension().location(),
                Math.round(position.x()), Math.round(position.y()), Math.round(position.z()),
                seated.size(), seated.stream().map(Seated::name).toList());
        PENDING.add(new Pending(r, to.getServer().getTickCount() + 1, report, 0));
        return r;
    }

    /** Same tick as the move: each lifted-off player goes to the new dimension at their seat and sits down. */
    private static void seatAfterMove(Result r, Vector3dc lead) {
        for (Seated st : r.seated()) {
            ServerPlayer p = r.to().getServer().getPlayerList().getPlayer(st.player());
            if (p == null) continue;
            try {
                net.minecraft.core.BlockPos sp = st.seatPos();
                SubLevel there = Sable.HELPER.getContaining(r.to(), sp.getX() + 0.5, sp.getZ() + 0.5);
                Vec3 at = there != null ? there.logicalPose().transformPosition(Vec3.atCenterOf(sp))
                        : new Vec3(lead.x(), lead.y(), lead.z());
                if (p.getVehicle() != null) p.stopRiding();
                p.teleportTo(r.to(), at.x, at.y + 0.5, at.z, Set.of(), p.getYRot(), p.getXRot());
                boolean seatBlock = r.to().getBlockState(sp).getBlock().getClass().getName().endsWith("SeatBlock");
                Entity made = seatBlock ? remakeSeat(r.to(), sp, p) : null;
                SpaceMod.LOGGER.info("[transfer] {}: moved by us to {} at {}{}", st.name(), r.to().dimension().location(), fmt(at),
                        made != null ? ", seated on " + sp.toShortString()
                                : seatBlock ? ", seat could not be made yet (seat check will retry)"
                                : ", seat block not readable yet (seat check will retry)");
            } catch (RuntimeException e) {
                SpaceMod.LOGGER.warn("[transfer] {}: moving the player ourselves failed; the seat check will retry", st.name(), e);
            }
        }
    }

    /** Stop the given bodies (linear and angular velocity 0), found by id in the level. */
    public static void zeroVelocity(ServerLevel level, List<UUID> ids) {
        SubLevelPhysicsSystem sys = SubLevelPhysicsSystem.get(level);
        SubLevelContainer c = SubLevelContainer.getContainer(level);
        if (sys == null || c == null) return;
        for (SubLevel s : c.getAllSubLevels()) {
            if (s instanceof ServerSubLevel ss && !ss.isRemoved() && ids.contains(ss.getUniqueId())) sys.getPipeline().resetVelocity(ss);
        }
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (PENDING.isEmpty()) return;
        MinecraftServer server = event.getServer();
        List<Pending> again = new ArrayList<>();
        for (Iterator<Pending> it = PENDING.iterator(); it.hasNext(); ) {
            Pending p = it.next();
            if (server.getTickCount() < p.dueTick) continue;
            it.remove();
            List<Seated> wait = new ArrayList<>();
            List<String> lines = checkSeats(server, p.result, p.attempt < SEAT_RETRIES ? wait : null);
            if (!wait.isEmpty()) {
                Result rest = new Result(p.result.bodies(), wait, p.result.from(), p.result.to());
                again.add(new Pending(rest, server.getTickCount() + 1, p.report, p.attempt + 1));
            }
            if (lines.isEmpty()) continue;
            for (String l : lines) SpaceMod.LOGGER.info("[transfer] {}", l);
            if (p.report != null) p.report.accept(lines);
        }
        PENDING.addAll(again);
    }

    /** Make sure every player who sat in the ship is seated again at the ship's real position. */
    /**
     * wait: when not null, players whose seat entity is gone and whose seat block can't be read yet
     * are put there to be checked again next tick instead of being reported (Nov 27, Overworld ->
     * space: one tick after the move the ship's storage chunk read void_air, "chunk loaded false",
     * and Create had removed the seat entity because its block seemed gone).
     */
    static List<String> checkSeats(MinecraftServer server, Result r, List<Seated> wait) {
        List<String> out = new ArrayList<>();
        SubLevelContainer container = SubLevelContainer.getContainer(r.to);
        for (Seated s : r.seated) {
            ServerPlayer p = server.getPlayerList().getPlayer(s.player);
            if (p == null) { out.add(s.name + ": logged out"); continue; }
            Entity seat = r.to.getEntity(s.seat);
            // already sat on a newly made seat on the same block (the old seat entity, if it is
            // still around, has no rider and Create removes it on its own)
            if (p.level() == r.to && p.getVehicle() != null && p.getVehicle().blockPosition().equals(s.seatPos)) seat = p.getVehicle();
            boolean inLevel = p.level() == r.to;
            boolean riding = seat != null && p.getVehicle() == seat;
            boolean inPlot = container != null && container.inBounds(p.chunkPosition());
            if (inLevel && riding && !inPlot) {
                out.add(s.name + ": seated in the new dimension at " + fmt(p.position()) + " (re-seated)");
                continue;
            }
            String why = (!inLevel ? "still in " + p.level().dimension().location() : "")
                    + (!riding ? (seat == null ? " seat not found" : " not riding the seat") : "")
                    + (inPlot ? " at a ship-storage position " + fmt(p.position()) : "");
            if (seat == null) {
                // the seat entity is gone (Nov 27, Overworld -> space: the player was re-seated, then
                // dismounted the next tick and the seat was missing; its block was still there). Say
                // what the block reads now, and if it is still a seat, make a new seat entity on it.
                net.minecraft.core.BlockPos sp = s.seatPos;
                boolean loaded = r.to.hasChunk(sp.getX() >> 4, sp.getZ() >> 4);
                net.minecraft.world.level.block.state.BlockState st = r.to.getBlockState(sp);
                String block = st.getBlock().getClass().getSimpleName();
                if (!st.getBlock().getClass().getName().endsWith("SeatBlock") && wait != null && st.isAir()) {
                    if (r.to.getServer().getTickCount() % 10 == 0 || !WAITING.contains(s.player)) SpaceMod.LOGGER.info("[transfer] {}: seat gone, its block at {} reads {} (chunk loaded {}): checking again next tick", s.name, sp.toShortString(), st, loaded);
                    WAITING.add(s.player);
                    wait.add(s);
                    continue;
                }
                WAITING.remove(s.player);
                if (!st.getBlock().getClass().getName().endsWith("SeatBlock")) {
                    out.add(s.name + ": NOT FIXED:" + why + " (seat block at " + sp.toShortString() + " reads " + st + ", chunk loaded " + loaded + ")");
                    continue;
                }
                if (!inLevel) {
                    // left behind (Nov 28: twice in a hand-off Dimensional Sable moved the ship but
                    // not the seated player, who stayed in the old dimension): bring them over to
                    // where the seat really is first; a seat can't be made for a player elsewhere
                    SubLevel shipThere = Sable.HELPER.getContaining(r.to, sp.getX() + 0.5, sp.getZ() + 0.5);
                    Vec3 at = shipThere != null ? shipThere.logicalPose().transformPosition(Vec3.atCenterOf(sp)) : Vec3.atCenterOf(sp);
                    if (p.getVehicle() != null) p.stopRiding();
                    p.teleportTo(r.to, at.x, at.y + 0.5, at.z, Set.of(), p.getYRot(), p.getXRot());
                    why += " (brought over from the old dimension)";
                }
                Entity made = remakeSeat(r.to, sp, p);
                if (made == null) {
                    out.add(s.name + ": NOT FIXED:" + why + " (seat block " + block + " still there, chunk loaded " + loaded + ", but making a new seat failed)");
                    continue;
                }
                seat = made;
                why += " (seat entity re-made on its block, chunk loaded " + loaded + ")";
            }
            SubLevel ship = Sable.HELPER.getContaining(seat);
            Vec3 w = ship != null ? ship.logicalPose().transformPosition(seat.position()) : seat.position();
            if (p.getVehicle() != null) p.stopRiding();
            p.teleportTo(r.to, w.x, w.y, w.z, Set.of(), p.getYRot(), p.getXRot());
            boolean ok = p.startRiding(seat, true);
            out.add(s.name + ": fixed (" + why.trim() + ") -> placed at " + fmt(w) + ", seated " + ok);
        }
        return out;
    }

    private static final Set<UUID> WAITING = new java.util.HashSet<>();

    /** Create's own SeatBlock.sitDown(level, pos, entity): a fresh seat entity, the player riding it. */
    static Entity remakeSeat(ServerLevel level, net.minecraft.core.BlockPos pos, ServerPlayer p) {
        try {
            Class<?> c = Class.forName("com.simibubi.create.content.contraptions.actors.seat.SeatBlock");
            c.getMethod("sitDown", net.minecraft.world.level.Level.class, net.minecraft.core.BlockPos.class, Entity.class).invoke(null, level, pos, p);
            return p.getVehicle();
        } catch (ReflectiveOperationException | RuntimeException e) {
            SpaceMod.LOGGER.warn("[transfer] could not make a new seat at {}", pos, e);
            return null;
        }
    }

    static String fmt(Vec3 v) {
        return String.format("%.1f %.1f %.1f", v.x, v.y, v.z);
    }
}
