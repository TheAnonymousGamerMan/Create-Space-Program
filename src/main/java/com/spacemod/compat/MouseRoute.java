package com.spacemod.compat;

import com.spacemod.flight.SpacecraftRegistry;
import com.spacemod.seam.PlayerView;
import com.spacemod.seam.Seam;
import dev.ryanhcode.sable.SableConfig;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/** Resolve targets on the integrated server using the same chart as ship tracking. */
public record MouseRoute(Vec3 origin, float yaw, float pitch, Vec3 target, double range) {
    public static MouseRoute plan(ServerPlayer player) {
        var level = player.serverLevel();
        PlayerView view = Seam.view(player);
        double range = SableConfig.SUB_LEVEL_TRACKING_RANGE.getAsDouble();
        Vec3 eye = view == null ? player.position() : new Vec3(view.clientX, player.getY(), view.clientZ);
        Vec3 best = null;
        double score = Double.POSITIVE_INFINITY;
        var ships = SubLevelContainer.getContainer(level);
        var positions = new java.util.TreeMap<java.util.UUID, Vec3>();
        for (var e : SpacecraftRegistry.get(level.getServer()).all()) {
            if (!e.rails && level.dimension().location().toString().equals(e.dimension))
                positions.put(e.id, new Vec3(e.x, e.y, e.z));
        }
        if (ships != null) for (var ship : ships.getAllSubLevels()) {
            if (ship.isRemoved()) continue;
            var p = ship.logicalPose().position();
            positions.put(ship.getUniqueId(), new Vec3(p.x(), p.y(), p.z()));
        }
        for (Vec3 p : positions.values()) {
            if (!Seam.foldableZ(p.z)) continue;
            if (view != null) {
                var map = SableAdapter.frame(view, null, p.x, p.z);
                if (map == null) continue;
                p = new Vec3(map.x(p.x, p.z), p.y, map.z(p.x, p.z));
            }
            double distance = p.distanceTo(eye);
            if (distance > 640 || Math.abs(p.y - eye.y) > 128) continue;
            // Prefer an approach that can capture a fresh tracking packet.
            double rank = distance + (distance < range ? 1000 : 0);
            if (rank < score) {
                best = p;
                score = rank;
            }
        }
        return new MouseRoute(player.position(), player.getYRot(), player.getXRot(), best, range);
    }
}
