package com.spacemod.compat;

import com.spacemod.planet.Atlas;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.Frames;
import com.spacemod.planet.Planet;
import com.spacemod.planet.RigidMap;
import com.spacemod.seam.PacketCopy;
import com.spacemod.seam.PlayerView;
import com.spacemod.seam.Seam;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.physics.PhysicsPipeline;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.network.packets.ClientboundSableSnapshotDualPacket;
import dev.ryanhcode.sable.network.packets.tcp.ClientboundRecentlySplitSubLevelPacket;
import dev.ryanhcode.sable.network.packets.tcp.ClientboundStartTrackingSubLevelPacket;
import dev.ryanhcode.sable.network.udp.SableUDPPacket;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Sable physics ships (Create Aeronautics) on a round planet.
 *
 * A ship is one rigid body with one pose, so it keeps one frame while it straddles a cube edge
 * or the east-west seam: its anchor (centre of mass) decides which side it is on.
 *  - Server: once the anchor is past an edge (or the seam) by {@link Frames#CROSS_MARGIN}, the
 *    ship is teleported to its real place on the other side, turned with the edge. Non-player
 *    entities riding it move with it; players follow through their own movement packets.
 *  - Clients: every ship pose (start tracking, movement snapshots over TCP or Sable's UDP, splits)
 *    is redrawn per player through their chart, so ships move smoothly across edges, seams and
 *    corners on screen. A player standing on a ship sends positions inside the ship, which keep
 *    their chart and view following them.
 *  - Tracking range is measured on each player's screen, so ships across a seam or edge load.
 */
public final class SableAdapter {
    private SableAdapter() {}

    public static final ThreadLocal<Boolean> REENTRY = ThreadLocal.withInitial(() -> false);

    /** Ticks after a crossing before the same ship may cross again (unless it is far past). */
    static final int CROSS_COOLDOWN_TICKS = 10;
    static final double CROSS_FORCE_DEPTH = 8.0;
    private static final java.util.Map<ServerSubLevel, Long> LAST_CROSS = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * The face each ship's frame belongs to (the face it was last on). Near a corner the empty
     * wedge of the flat layout borders two different edges, and only this says which one a ship
     * went past (see {@link Frames#resolveFrom}).
     */
    private static final java.util.Map<SubLevel, CubeSphere.Face> HOME = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    public static CubeSphere.Face homeOf(SubLevel ship, Atlas atlas) {
        CubeSphere.Face f = HOME.get(ship);
        if (f == null) {
            Vector3dc p = ship.logicalPose().position();
            f = Frames.guessHome(atlas, p.x(), p.z());
            HOME.put(ship, f);
        }
        return f;
    }

    /** Sets the face a ship's frame belongs to (after it was placed somewhere new, e.g. restored on its orbit). */
    public static void setHome(SubLevel ship, CubeSphere.Face face) {
        HOME.put(ship, face);
    }

    /** The ship a snapshot entry / packet is about, on the server. */
    @Nullable
    static SubLevel shipAt(PlayerView v, long plotCoordinate) {
        SubLevelContainer c = SubLevelContainer.getContainer(v.level);
        return c == null ? null : c.getSubLevel(ChunkPos.getX(plotCoordinate), ChunkPos.getZ(plotCoordinate));
    }

    // ------------------------------------------------------------------ pose maths

    /** The same pose drawn through a rigid map (shift + quarter turns about the vertical). */
    static Pose3d apply(Pose3dc pose, RigidMap m) {
        Pose3d out = new Pose3d(pose);
        Vector3dc p = pose.position();
        out.position().set(m.x(p.x(), p.z()), p.y(), m.z(p.x(), p.z()));
        turn(m.r).mul(pose.orientation(), out.orientation());
        return out;
    }

    /** In place: the same as {@link #apply}. */
    static void applyInPlace(Pose3d pose, RigidMap m) {
        Vector3d p = pose.position();
        p.set(m.x(p.x, p.z), p.y, m.z(p.x, p.z));
        turn(m.r).mul(pose.orientation(), pose.orientation());
    }

    /** Rotation by r quarter turns, matching RigidMap: (x, z) -> (-z, x) for r = 1. */
    static Quaterniond turn(int r) {
        return new Quaterniond().rotationY(-Math.floorMod(r, 4) * Math.PI / 2);
    }

    static Vector3d turned(Vector3dc v, RigidMap m) {
        return new Vector3d(m.dx(v.x(), v.z()), v.y(), m.dz(v.x(), v.z()));
    }

    static Vector3f turned(Vector3fc v, RigidMap m) {
        return new Vector3f((float) m.dx(v.x(), v.z()), v.y(), (float) m.dz(v.x(), v.z()));
    }

    /** World position of a point given in the ship's own (plot) coordinates. */
    static Vector3d toWorld(Pose3dc pose, double x, double y, double z) {
        Vector3d v = new Vector3d(x, y, z).sub(pose.rotationPoint());
        pose.orientation().transform(v);
        return v.add(pose.position());
    }

    /** How this player's screen draws a ship whose anchor is at (x, z), or null if it can't. */
    @Nullable
    static RigidMap frame(PlayerView v, @Nullable SubLevel ship, double x, double z) {
        if (!Seam.foldableZ(z)) return null;
        // Draw the ship in the same copy as the land under it (the cell the view's chunks use).
        // Picking the copy nearest the player instead could, near a corner, choose the copy in the
        // face-less quadrant (hidden by the corner fan), so the ship appeared away from its land.
        double half = v.atlas.circumference() / 2.0;
        boolean onFace = x >= -half && x < half && v.atlas.sphere().faceAt(x, z) != null;
        RigidMap toReal = onFace ? RigidMap.IDENTITY
                : ship != null ? Frames.resolveFrom(v.atlas, homeOf(ship, v.atlas), x, z).map() : Frames.toReal(v.atlas, x, z, null);
        if (toReal != null) {
            double rx = toReal.x(x, z), rz = toReal.z(x, z);
            com.spacemod.seam.Cell c = v.primaryCell(rx, rz);
            if (c != null) {
                RigidMap realToHome = RigidMap.translation(Math.round(v.atlas.toHomeX(c.face(), rx) - rx), 0);
                return c.homeToClient().after(realToHome).after(toReal);
            }
        }
        if (ship == null) return Frames.frameToClient(v.chart, x, z, v.clientX, v.clientZ);
        return Frames.frameToClient(v.chart, homeOf(ship, v.atlas), x, z, v.clientX, v.clientZ);
    }

    // ------------------------------------------------------------------ outbound packets

    /** A Sable payload as this player should see it (the same object if nothing changes). */
    public static CustomPacketPayload rewrite(ServerPlayer player, PlayerView v, CustomPacketPayload p) {
        if (p.getClass().getName().equals("dev.simulated_team.simulated.network.packets.physics_staff.PhysicsStaffBeamPacket")) {
            return staffBeam(v, p);
        }
        if (p instanceof ClientboundSableSnapshotDualPacket snap) {
            return snapshot(v, snap);
        }
        if (p instanceof ClientboundStartTrackingSubLevelPacket st) {
            RigidMap m = frame(v, shipAt(v, st.plotCoordinate()), st.pose().position().x(), st.pose().position().z());
            if (m == null || m.isIdentity()) return p;
            return new ClientboundStartTrackingSubLevelPacket(st.plotCoordinate(), st.subLevelID(),
                    apply(st.lastPose(), m), apply(st.pose(), m), st.bounds(), st.name(), st.gameTick());
        }
        if (p instanceof ClientboundRecentlySplitSubLevelPacket rs) {
            RigidMap m = frame(v, null, rs.pose().position().x(), rs.pose().position().z());
            if (m == null || m.isIdentity()) return p;
            return new ClientboundRecentlySplitSubLevelPacket(rs.splitSubLevelID(), rs.splitFromID(), apply(rs.pose(), m));
        }
        return p;
    }

    private static ClientboundSableSnapshotDualPacket snapshot(PlayerView v, ClientboundSableSnapshotDualPacket snap) {
        List<ClientboundSableSnapshotDualPacket.Entry> out = new ArrayList<>(snap.entries().size());
        boolean changed = false;
        for (ClientboundSableSnapshotDualPacket.Entry e : snap.entries()) {
            RigidMap m = frame(v, shipAt(v, e.plotCoordinate()), e.pose().position().x(), e.pose().position().z());
            if (m == null || m.isIdentity()) {
                out.add(e);
                continue;
            }
            changed = true;
            out.add(new ClientboundSableSnapshotDualPacket.Entry(e.plotCoordinate(), apply(e.pose(), m),
                    turned(e.linearVelocity(), m), turned(e.angularVelocity(), m)));
        }
        return changed ? PacketCopy.copyWith(snap, "entries", out) : snap;
    }

    /** Sable's UDP channel (it bypasses the vanilla connection). */
    public static SableUDPPacket rewriteUdp(ServerPlayer player, SableUDPPacket packet) {
        if (!(packet instanceof ClientboundSableSnapshotDualPacket snap)) return packet;
        PlayerView v = Seam.view(player);
        return v == null ? packet : snapshot(v, snap);
    }

    /** Tracking range on the player's screen; null = not a round planet, use Sable's own test. */
    @Nullable
    public static Boolean shouldLoad(Player player, Vector3dc pos, double range) {
        if (!(player instanceof ServerPlayer sp)) return null;
        PlayerView v = Seam.view(sp);
        if (v == null || !Seam.foldableZ(pos.z())) return null;
        RigidMap m = frame(v, null, pos.x(), pos.z());
        if (m == null) return false;
        double dx = m.x(pos.x(), pos.z()) - v.clientX, dz = m.z(pos.x(), pos.z()) - v.clientZ, dy = pos.y() - player.getY();
        return dx * dx + dy * dy + dz * dz < range * range;
    }

    /**
     * A player sitting on a seat inside a ship: the client sends no position while riding (Sable
     * only sends one now and then), so the server's idea of where they are on their screen used
     * to lag up to ~2 s and then jump, rebuilding half the chunk view at once (black patches,
     * a long server tick, a jerk). Follow them every server tick from where Sable puts them in the
     * world instead, and let the chunk view move one row at a time.
     */
    public static void followSeated(ServerPlayer player) {
        Entity seat = player.getVehicle();
        if (seat == null || Seam.foldableZ(seat.getZ())) return; // only seats inside a ship's plot
        PlayerView v = Seam.existingView(player);
        if (v == null) return;
        SubLevel ship = Sable.HELPER.getContaining(player.level(), seat.getX(), seat.getZ());
        if (ship == null) return;
        double wx = player.getX(), wz = player.getZ();
        if (!Seam.foldableZ(wz)) {
            Vector3d w = toWorld(ship.logicalPose(), player.getX(), player.getY(), player.getZ());
            wx = w.x;
            wz = w.z;
        }
        RigidMap m = frame(v, ship, wx, wz);
        if (m == null) return;
        double cx = m.x(wx, wz), cz = m.z(wx, wz);
        if (v.chart.update(cx, cz)) {
            m = frame(v, ship, wx, wz);
            if (m == null) return;
            cx = m.x(wx, wz);
            cz = m.z(wx, wz);
        }
        v.clientX = cx;
        v.clientZ = cz;
        v.lastTurns = m.inverse().r;
        player.serverLevel().getChunkSource().move(player);
    }

    // ------------------------------------------------------------------ inbound: standing on a ship

    /**
     * A player on a ship sends positions inside the ship (Sable turns them into world positions
     * after this). Follow them with their chart and view, and keep their server position in the
     * ship's frame. Returns true if handled (the packet must not be folded as a world position).
     */
    public static boolean foldPlotMove(ServerPlayer player, ServerboundMovePlayerPacket packet) {
        if (!packet.hasPosition()) return false;
        double px = packet.getX(0), py = packet.getY(0), pz = packet.getZ(0);
        if (Seam.foldableZ(pz)) return false;
        PlayerView v = Seam.view(player);
        if (v == null) return false;
        SubLevel ship = Sable.HELPER.getContaining(player.level(), px, pz);
        if (ship == null) return false;
        Vector3d w = toWorld(ship.logicalPose(), px, py, pz);
        RigidMap m = frame(v, ship, w.x, w.z);
        if (m == null) return true;
        double cx = m.x(w.x, w.z), cz = m.z(w.x, w.z);
        if (v.chart.update(cx, cz)) {
            m = frame(v, ship, w.x, w.z);
            if (m == null) return true;
            cx = m.x(w.x, w.z);
            cz = m.z(w.x, w.z);
        }
        RigidMap toShip = m.inverse();
        int turns = toShip.r; // client -> ship frame
        // where the player was a moment ago, in the ship's frame
        double ex = w.x - toShip.dx(cx - v.clientX, cz - v.clientZ);
        double ez = w.z - toShip.dz(cx - v.clientX, cz - v.clientZ);
        int dt = Math.floorMod(turns - v.lastTurns, 4);
        if (dt != 0 || Math.hypot(ex - player.getX(), ez - player.getZ()) > 8.0) {
            Seam.transfer(player, player.getX(), player.getZ(), ex, ez, dt);
        }
        if ((Boolean) PacketCopy.get(packet, "hasRot")) {
            PacketCopy.set(packet, "yRot", packet.getYRot(0) + 90.0F * turns);
        }
        v.clientX = cx;
        v.clientZ = cz;
        v.lastTurns = turns;
        return true;
    }

    /** Entities riding a ship live in the ship's frame and are moved with it, not by the wrap handler. */
    public static boolean aboard(Entity e) {
        return Sable.HELPER.getTrackingSubLevel(e) != null;
    }

    // ------------------------------------------------------------------ server: ships crossing edges

    /**
     * Bodies that touch (joined parts of one Aeronautics ship: hull, bearings, propellers...) are
     * one group and always cross together, decided by the group's centre. Crossing them one by
     * one would leave a joint stretched between two frames for a tick and yank the ship around.
     */
    public static void crossEdges(SubLevelPhysicsSystem system, SubLevelContainer container) {
        ServerLevel level = system.getLevel();
        Planet planet = Seam.planet(level);
        if (planet == null) return;
        Atlas atlas = Atlas.of(planet.circumference());
        double half = planet.circumference() / 2.0;
        List<ServerSubLevel> ships = new ArrayList<>();
        for (SubLevel sub : container.getAllSubLevels()) {
            if (!sub.isRemoved() && sub instanceof ServerSubLevel ship && Seam.foldableZ(ship.logicalPose().position().z)) ships.add(ship);
        }
        for (List<ServerSubLevel> group : groups(ships)) {
            ServerSubLevel lead = group.get(0);
            CubeSphere.Face home = homeOf(lead, atlas);
            double cx = 0, cz = 0;
            for (ServerSubLevel s : group) {
                cx += s.logicalPose().position().x / group.size();
                cz += s.logicalPose().position().z / group.size();
                HOME.put(s, home); // one frame per group
            }
            // On real land the server's flat world is the truth: the ship is simply there. Only
            // re-home it (no teleport). Teleporting because the old home frame "went past" one of
            // its edges, while the centre was on another face's real land, made ships near a
            // corner jump and turn 90 degrees back and forth (the three faces around a corner are
            // laid out side by side on the plane, all but one pair contiguous).
            if (cx >= -half && cx < half) {
                CubeSphere.Face here = atlas.sphere().faceAt(cx, cz);
                if (here != null) {
                    if (here != home) for (ServerSubLevel s : group) HOME.put(s, here);
                    continue;
                }
            }
            Frames.Real r = Frames.resolveFrom(atlas, home, cx, cz);
            if (r.face() == home) {
                // still on its own face; only the east-west seam can need a jump (one lap)
                double past = Math.max(cx - half, -half - cx);
                if (past >= Frames.CROSS_MARGIN && !r.map().isIdentity()) cross(system, level, group, r.map(), home);
                continue;
            }
            if (r.depth() < Frames.CROSS_MARGIN) continue; // not clearly past the edge yet
            if (r.map().isIdentity()) { // neighbours drawn side by side: same frame, new face
                for (ServerSubLevel s : group) HOME.put(s, r.face());
                continue;
            }
            // a ship hovering on an edge would otherwise hop back and forth every tick
            long now = level.getGameTime();
            Long last = LAST_CROSS.get(lead);
            if (last != null && now - last < CROSS_COOLDOWN_TICKS && r.depth() < CROSS_FORCE_DEPTH) continue;
            for (ServerSubLevel s : group) LAST_CROSS.put(s, now);
            cross(system, level, group, r.map(), r.face());
        }
    }

    /** Touching bodies, grouped (bounding boxes grown by {@link #GROUP_GAP} blocks). */
    public static List<List<ServerSubLevel>> groups(List<ServerSubLevel> ships) {
        int n = ships.size();
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) parent[i] = i;
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                if (touch(ships.get(i), ships.get(j))) parent[find(parent, i)] = find(parent, j);
            }
        }
        java.util.Map<Integer, List<ServerSubLevel>> by = new java.util.LinkedHashMap<>();
        for (int i = 0; i < n; i++) by.computeIfAbsent(find(parent, i), k -> new ArrayList<>()).add(ships.get(i));
        List<List<ServerSubLevel>> out = new ArrayList<>(by.values());
        // lead = the biggest body (its frame wins if the group's members disagree)
        for (List<ServerSubLevel> g : out) g.sort((a, b) -> Double.compare(volume(b), volume(a)));
        return out;
    }

    static final double GROUP_GAP = 1.5;

    private static int find(int[] p, int i) {
        while (p[i] != i) i = p[i] = p[p[i]];
        return i;
    }

    private static boolean touch(SubLevel a, SubLevel b) {
        var x = a.boundingBox();
        var y = b.boundingBox();
        return x.minX() - GROUP_GAP <= y.maxX() && y.minX() - GROUP_GAP <= x.maxX()
                && x.minY() - GROUP_GAP <= y.maxY() && y.minY() - GROUP_GAP <= x.maxY()
                && x.minZ() - GROUP_GAP <= y.maxZ() && y.minZ() - GROUP_GAP <= x.maxZ();
    }

    private static double volume(SubLevel s) {
        var b = s.boundingBox();
        return (b.maxX() - b.minX()) * (b.maxY() - b.minY()) * (b.maxZ() - b.minZ());
    }

    private static void cross(SubLevelPhysicsSystem system, ServerLevel level, List<ServerSubLevel> group, RigidMap m, CubeSphere.Face newHome) {
        Pose3d leadPose = group.get(0).logicalPose();
        double fromX = leadPose.position().x, fromZ = leadPose.position().z;
        double toX = m.x(fromX, fromZ), toZ = m.z(fromX, fromZ);

        // riders (non-player) go with it; players follow through their packets
        java.util.Set<SubLevel> members = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        members.addAll(group);
        double y = leadPose.position().y;
        List<Entity> riders = level.getEntities((Entity) null,
                new AABB(fromX - 160, y - 160, fromZ - 160, fromX + 160, y + 160, fromZ + 160),
                e -> !(e instanceof ServerPlayer) && !e.isPassenger() && !Seam.carriesPlayer(e)
                        && members.contains(Sable.HELPER.getTrackingSubLevel(e)));

        PhysicsPipeline pipeline = system.getPipeline();
        for (ServerSubLevel ship : group) {
            HOME.put(ship, newHome);
            Pose3d pose = ship.logicalPose();
            Vector3d lin = pipeline.getLinearVelocity(ship, new Vector3d());
            Vector3d ang = pipeline.getAngularVelocity(ship, new Vector3d());
            Pose3d target = apply(pose, m);
            pipeline.teleport(ship, target.position(), target.orientation());
            pipeline.addLinearAndAngularVelocity(ship, turned(lin, m).sub(lin), turned(ang, m).sub(ang));

            // Sable's own bookkeeping, in the new frame (no sweep across the planet for one tick).
            // Sable's teleport already sets the current pose on some pipelines: set it, don't move it.
            pose.position().set(target.position());
            pose.orientation().set(target.orientation());
            applyInPlace((Pose3d) ship.lastPose(), m);
            ship.latestLinearVelocity.set(turned(ship.latestLinearVelocity, m));
            ship.latestAngularVelocity.set(turned(ship.latestAngularVelocity, m));
            ship.updateBoundingBox();
            ship.forceUpdateGlobalBounds();
            com.spacemod.flight.Flight.onTeleport(ship, m);
        }

        for (Entity e : riders) Seam.transfer(e, fromX, fromZ, toX, toZ, m.r);
        com.spacemod.SpaceMod.LOGGER.info("[ships] ship ({} bodies) moved across {} onto {}: ({}, {}) -> ({}, {}), turned {} deg, {} riders moved",
                group.size(), m.r == 0 ? "the seam" : "a cube edge", newHome, Math.round(fromX), Math.round(fromZ),
                Math.round(toX), Math.round(toZ), 90 * m.r, riders.size());
    }
    // ------------------------------------------------------------------ a ship drawn in a different copy: resync

    /** Last client position of each ship's anchor, per player (to spot a jump to another copy). */
    private static final java.util.Map<ServerPlayer, java.util.Map<SubLevel, double[]>> LAST_SEEN =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * When a player's view changes so that a ship is drawn in a different place (near a corner
     * the same land can appear in two copies), Sable's client would slide it there. Instead the
     * player stops tracking it; Sable starts again at once with a full resync in the new place.
     */
    public static void checkFrameJumps(ServerLevel level, SubLevelContainer container) {
        for (SubLevel sub : container.getAllSubLevels()) {
            if (sub.isRemoved() || !(sub instanceof ServerSubLevel ship)) continue;
            Vector3d pos = ship.logicalPose().position();
            if (!Seam.foldableZ(pos.z)) continue;
            java.util.Collection<java.util.UUID> tracking = ship.getTrackingPlayers();
            for (java.util.UUID id : new ArrayList<>(tracking)) {
                ServerPlayer p = level.getServer().getPlayerList().getPlayer(id);
                if (p == null || p.level() != level) continue;
                PlayerView v = Seam.existingView(p);
                if (v == null) continue;
                RigidMap m = frame(v, ship, pos.x, pos.z);
                if (m == null) continue;
                double cx = m.x(pos.x, pos.z), cz = m.z(pos.x, pos.z);
                java.util.Map<SubLevel, double[]> seen = LAST_SEEN.computeIfAbsent(p, k -> new java.util.WeakHashMap<>());
                double[] last = seen.put(ship, new double[]{cx, cz, Math.floorMod(m.r, 4)});
                if (last == null) continue;
                double travel = ship.latestLinearVelocity.length() / 20.0;
                // A turn of the drawn copy (crossing the glued edges behind a corner) is a jump even
                // when the anchor moves only a little: Sable's client would swing the ship round.
                boolean turned = last.length > 2 && last[2] != Math.floorMod(m.r, 4);
                if (turned || Math.hypot(cx - last[0], cz - last[1]) > 16.0 + 3 * travel) {
                    SubLevelContainer c = SubLevelContainer.getContainer(level);
                    long plot = ChunkPos.asLong(ship.getPlot().plotPos.x - c.getOrigin().x, ship.getPlot().plotPos.z - c.getOrigin().y);
                    p.connection.send(new net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket(
                            new dev.ryanhcode.sable.network.packets.tcp.ClientboundStopTrackingSubLevelPacket(plot)));
                    tracking.remove(id); // Sable re-adds and fully resyncs this tick
                    seen.remove(ship);
                }
            }
        }
    }

    // ------------------------------------------------------------------ punching a ship

    /** The player handling a punch packet (set while Sable handles it). */
    public static final ThreadLocal<Player> PUNCHER = new ThreadLocal<>();

    /**
     * A punch's hit offset or direction, sent in the player's view orientation, turned into the
     * punched ship's own frame (directions relative to a ship the player stands on are left alone).
     */
    public static Vector3d punchVector(net.minecraft.core.BlockPos punched, Vector3dc v, boolean direction) {
        Vector3d out = new Vector3d(v);
        Player player = PUNCHER.get();
        if (!(player instanceof ServerPlayer sp)) return out;
        if (direction && Sable.HELPER.getTrackingSubLevel(sp) != null) return out;
        PlayerView view = Seam.existingView(sp);
        SubLevel target = Sable.HELPER.getContaining(sp.level(), punched.getX(), punched.getZ());
        if (view == null || target == null) return out;
        Vector3dc pos = target.logicalPose().position();
        RigidMap m = frame(view, target, pos.x(), pos.z());
        if (m == null || m.r == 0) return out;
        RigidMap toShip = m.inverse();
        return new Vector3d(toShip.dx(v.x(), v.z()), v.y(), toShip.dz(v.x(), v.z()));
    }

    // ------------------------------------------------------------------ physics terrain past an edge

    /**
     * The block Sable's physics should collide with: past a turned edge (the unused area of the
     * flat layout) the real block across the edge, turned, the same as the rest of the game sees
     * there. Null = the plain block. Only blocks in loaded real chunks (never loads one).
     */
    @Nullable
    public static net.minecraft.world.level.block.state.BlockState physicsBlock(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos) {
        if (!(level instanceof ServerLevel server)) return null;
        Atlas atlas = com.spacemod.seam.Alias.atlas(server);
        if (atlas == null || !com.spacemod.seam.Alias.unused(atlas, pos.getX(), pos.getZ())) return null;
        com.spacemod.seam.Alias.Hit h = com.spacemod.seam.Alias.resolve(atlas, pos.getX(), pos.getZ());
        if (h == null) return null;
        var real = server.getChunkSource().getChunkNow(h.x() >> 4, h.z() >> 4);
        if (real == null) return null;
        return real.getBlockState(h.pos(pos.getY())).rotate(com.spacemod.seam.ChunkRotation.rotation(-h.turns()));
    }

    /** True if this chunk is in the unused area of a round planet (its physics blocks are aliases). */
    public static boolean aliasedChunk(net.minecraft.world.level.Level level, int cx, int cz) {
        Atlas atlas = level instanceof ServerLevel ? com.spacemod.seam.Alias.atlas(level) : null;
        return atlas != null && com.spacemod.seam.Alias.unusedChunk(atlas, cx, cz);
    }

    /**
     * A real block near a turned edge changed: update the physics copies of it past the edge
     * (Sable only updates the block itself). Sable ignores blocks whose chunk isn't in physics.
     */
    public static void aliasBlockChange(SubLevelPhysicsSystem system, net.minecraft.core.SectionPos section, int lx, int ly, int lz,
                                        net.minecraft.world.level.block.state.BlockState oldState, net.minecraft.world.level.block.state.BlockState newState) {
        ServerLevel level = system.getLevel();
        Atlas atlas = com.spacemod.seam.Alias.atlas(level);
        if (atlas == null) return;
        int x = section.minBlockX() + lx, y = section.minBlockY() + ly, z = section.minBlockZ() + lz;
        if (!Seam.foldableZ(z)) return;
        CubeSphere.Face face = atlas.sphere().faceAt(x + 0.5, z + 0.5);
        if (face == null || atlas.depth(face, atlas.toHomeX(face, x + 0.5), z + 0.5) > com.spacemod.seam.Alias.MAX_DISTANCE) return;
        double qx = atlas.toHomeX(face, x + 0.5), qz = z + 0.5;
        for (CubeSphere.Face g : CubeSphere.Face.values()) {
            for (Atlas.Side t : Atlas.Side.values()) {
                Atlas.Edge e = atlas.edge(g, t);
                if (e.to() != face || e.map().r == 0) continue; // only turned edges have an unused area beside them
                RigidMap back = e.map().inverse(); // face's home coords -> g's home coords
                double px = atlas.toCanonicalX(back.x(qx, qz)), pz = back.z(qx, qz);
                int bx = (int) Math.floor(px), bz = (int) Math.floor(pz);
                if (!com.spacemod.seam.Alias.unused(atlas, bx, bz)) continue;
                com.spacemod.seam.Alias.Hit h = com.spacemod.seam.Alias.resolve(atlas, bx, bz);
                if (h == null || h.x() != x || h.z() != z) continue; // that unused block belongs to another edge
                var rot = com.spacemod.seam.ChunkRotation.rotation(-h.turns());
                system.getPipeline().handleBlockChange(net.minecraft.core.SectionPos.of(bx >> 4, y >> 4, bz >> 4), null,
                        bx & 15, y & 15, bz & 15, oldState.rotate(rot), newState.rotate(rot));
            }
        }
    }
    // ------------------------------------------------------------------ Simulated's physics staff

    /** The ship with this id in the player's level, or null. */
    @Nullable
    static SubLevel shipById(ServerPlayer p, java.util.UUID id) {
        SubLevelContainer c = SubLevelContainer.getContainer(p.level());
        return c == null || id == null ? null : c.getSubLevel(id);
    }

    /** Client -> ship frame for a ship as this player sees it, or null. */
    @Nullable
    static RigidMap clientToShip(ServerPlayer p, PlayerView v, SubLevel ship) {
        Vector3dc pos = ship.logicalPose().position();
        RigidMap m = frame(v, ship, pos.x(), pos.z());
        return m == null ? null : m.inverse();
    }

    /**
     * Dragging with the physics staff: the goal comes as an offset from the player's eyes and the
     * ship's wanted orientation, both in the player's view. Returns {goal offset, orientation} that
     * put the same goal in the ship's frame, measured from the player's eyes on the server (the
     * staff resends this every tick while dragging), or null to leave the packet alone.
     */
    @Nullable
    public static Object[] staffDrag(ServerPlayer p, java.util.UUID shipId, Vector3dc goal, org.joml.Quaterniondc orientation) {
        PlayerView v = Seam.existingView(p);
        SubLevel ship = v == null ? null : shipById(p, shipId);
        if (ship == null) return null;
        RigidMap toShip = clientToShip(p, v, ship);
        if (toShip == null || toShip.isIdentity()) return null;
        double gx = v.clientX + goal.x(), gz = v.clientZ + goal.z();
        Vector3d g = new Vector3d(toShip.x(gx, gz) - p.getX(), goal.y(), toShip.z(gx, gz) - p.getZ());
        Quaterniond q = turn(toShip.r).mul(orientation, new Quaterniond());
        return new Object[]{g, q};
    }

    /** A point the staff clicked (world position in the player's view), in the ship's frame; null = unchanged. */
    @Nullable
    public static Vector3d staffPoint(ServerPlayer p, java.util.UUID shipId, Vector3dc point) {
        PlayerView v = Seam.existingView(p);
        SubLevel ship = v == null ? null : shipById(p, shipId);
        if (ship == null) return null;
        RigidMap toShip = clientToShip(p, v, ship);
        if (toShip == null || toShip.isIdentity()) return null;
        return new Vector3d(toShip.x(point.x(), point.z()), point.y(), toShip.z(point.x(), point.z()));
    }

    /** Any world point (in a ship's or the real frame) drawn in this player's view; null = unchanged. */
    @Nullable
    public static Vector3d pointToClient(PlayerView v, Vector3dc p) {
        RigidMap m = frame(v, null, p.x(), p.z());
        return m == null || m.isIdentity() ? null : new Vector3d(m.x(p.x(), p.z()), p.y(), m.z(p.x(), p.z()));
    }

    /** The staff's beam shown to other players: both ends redrawn in the viewer's view. */
    public static CustomPacketPayload staffBeam(PlayerView v, CustomPacketPayload beam) {
        try {
            Vector3dc start = (Vector3dc) PacketCopy.get(beam, "start"), end = (Vector3dc) PacketCopy.get(beam, "end");
            Vector3d s = pointToClient(v, start), e = pointToClient(v, end);
            if (s == null && e == null) return beam;
            return PacketCopy.copyWith(beam, "start", s != null ? s : start, "end", e != null ? e : end);
        } catch (RuntimeException ex) {
            PacketCopy.warnOnce("PhysicsStaffBeamPacket", ex);
            return beam;
        }
    }
}
