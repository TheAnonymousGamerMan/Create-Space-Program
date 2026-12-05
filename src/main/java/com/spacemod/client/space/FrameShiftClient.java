package com.spacemod.client.space;

import com.spacemod.SpaceMod;
import com.spacemod.space.FrameShift;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.network.client.SubLevelSnapshotInterpolator;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.Map;
import java.util.WeakHashMap;

/** Client side of {@link FrameShift}: shift buffered ship poses and entity positions at once. */
public final class FrameShiftClient {
    private FrameShiftClient() {}

    /** A shift still to apply to snapshots arriving late (UDP), per ship interpolator. */
    public record Pending(Vector3d dp, Vector3d newPos, long until) {
        /** A pose taken before the move: closer to the new position once shifted. */
        public boolean before(Vector3dc p) {
            return p.distanceSquared(newPos) > new Vector3d(p).add(dp).distanceSquared(newPos);
        }
    }

    public static final Map<SubLevelSnapshotInterpolator, Pending> PENDING = new WeakHashMap<>();

    public static void init() {
        FrameShift.clientReceiver = FrameShiftClient::accept;
    }

    static void accept(FrameShift s) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || !level.dimension().location().equals(s.dimension())) return;
        Vector3d dp = new Vector3d(s.dx(), s.dy(), s.dz());
        long now = level.getGameTime();
        com.spacemod.flight.OrbitalGravity.frameShifted(level);
        int shiftedShips = 0, shiftedPoses = 0;
        SubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container != null) {
            for (FrameShift.Ship sh : s.ships()) {
                for (SubLevel sl : container.getAllSubLevels()) {
                    if (!(sl instanceof ClientSubLevel c) || !c.getUniqueId().equals(sh.id())) continue;
                    Pending p = new Pending(dp, new Vector3d(sh.x(), sh.y(), sh.z()), now + 200);
                    SubLevelSnapshotInterpolator in = c.getInterpolator();
                    for (int i = 0; i < in.buffer.size(); i++) {
                        SubLevelSnapshotInterpolator.Snapshot snap = in.buffer.get(i);
                        if (p.before(snap.pose().position())) {
                            Pose3d moved = new Pose3d(snap.pose());
                            moved.position().add(dp);
                            in.buffer.set(i, new SubLevelSnapshotInterpolator.Snapshot(snap.gameTick(), moved));
                            shiftedPoses++;
                        }
                    }
                    shiftIfBefore(p, in.getInterpolatedPose());
                    shiftIfBefore(p, c.logicalPose());
                    shiftIfBefore(p, c.lastPose());
                    PENDING.put(in, p);
                    shiftedShips++;
                }
            }
        }
        int shiftedEntities = 0;
        for (int id : s.entities()) {
            Entity e = level.getEntity(id);
            if (e == null || e == mc.player) continue; // the local player moves with its own teleport packet
            e.setPos(e.getX() + dp.x, e.getY() + dp.y, e.getZ() + dp.z);
            e.xo += dp.x; e.yo += dp.y; e.zo += dp.z;
            e.xOld += dp.x; e.yOld += dp.y; e.zOld += dp.z;
            shiftedEntities++;
        }
        String pushed = "";
        if (mc.player != null && s.pushed().contains(mc.player.getId())) {
            var before = mc.player.getDeltaMovement();
            mc.player.setDeltaMovement(before.add(s.dvx() / 20, s.dvy() / 20, s.dvz() / 20));
            pushed = String.format(", your velocity %.1f %.1f %.1f -> %.1f %.1f %.1f m/s", before.x * 20, before.y * 20, before.z * 20,
                    before.x * 20 + s.dvx(), before.y * 20 + s.dvy(), before.z * 20 + s.dvz());
        }
        SpaceMod.LOGGER.info("[bubbles] client frame shift {} {} {}: {} ship(s), {} buffered pose(s), {} entit(ies){}",
                Math.round(dp.x), Math.round(dp.y), Math.round(dp.z), shiftedShips, shiftedPoses, shiftedEntities, pushed);
    }

    private static void shiftIfBefore(Pending p, Pose3dc pose) {
        if (pose instanceof Pose3d m && p.before(m.position())) m.position().add(p.dp());
    }

    /** For the snapshot mixin: the shifted pose if this late snapshot was taken before the move, else null. */
    public static Pose3dc lateSnapshot(SubLevelSnapshotInterpolator in, Pose3dc data) {
        Pending p = PENDING.get(in);
        if (p == null) return null;
        ClientLevel level = Minecraft.getInstance().level;
        if (level != null && level.getGameTime() > p.until()) { PENDING.remove(in); return null; }
        if (!p.before(data.position())) return null;
        Pose3d moved = new Pose3d(data);
        moved.position().add(p.dp());
        return moved;
    }
}
