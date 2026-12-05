package com.spacemod.seam;

import com.spacemod.planet.Atlas;
import com.spacemod.planet.Chart;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.Frames;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.planet.RigidMap;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;

/**
 * Directions between two things on different faces (or across the seam): the map that takes
 * real positions near {@code from} into the frame of {@code to} (the copy of from's land as seen
 * from to's face). Null when no conversion is needed (same face, nearby, or not a round planet).
 */
public final class CrossFrame {
    private CrossFrame() {}

    @Nullable
    public static RigidMap map(Level level, double fromX, double fromZ, double toX, double toZ) {
        Planet planet = Planets.round(level.dimension());
        if (planet == null || !Seam.foldableZ(fromZ) || !Seam.foldableZ(toZ)) return null;
        Atlas a = Atlas.of(planet.circumference());
        CubeSphere s = a.sphere();
        CubeSphere.Face f1 = s.faceAt(fromX, fromZ), f2 = s.faceAt(toX, toZ);
        if (f1 == null || f2 == null) return null;
        if (f1 == f2 && Math.abs(fromX - toX) < 256 && Math.abs(fromZ - toZ) < 256) return null;
        RigidMap m = Frames.realToClient(Chart.at(a, toX, toZ), fromX, fromZ, toX, toZ);
        return m == null || m.isIdentity() ? null : m;
    }

    /** Vector from {@code to} towards {@code from}, in to's frame (vanilla's attacker - target). */
    public static double[] offset(Level level, double fromX, double fromZ, double toX, double toZ) {
        RigidMap m = map(level, fromX, fromZ, toX, toZ);
        if (m == null) return new double[]{fromX - toX, fromZ - toZ};
        return new double[]{m.x(fromX, fromZ) - toX, m.z(fromX, fromZ) - toZ};
    }

    /** A direction at {@code from} turned into to's frame. */
    public static double[] turn(Level level, double fromX, double fromZ, double toX, double toZ, double dx, double dz) {
        RigidMap m = map(level, fromX, fromZ, toX, toZ);
        if (m == null) return new double[]{dx, dz};
        return new double[]{m.dx(dx, dz), m.dz(dx, dz)};
    }

    /**
     * Squared distance between two points on a round planet, horizontally along the planet's
     * surface (what a player there sees), or the plain squared distance off round planets.
     */
    public static double distanceSqr(Level level, double x1, double y1, double z1, double x2, double y2, double z2) {
        Planet planet = Planets.round(level.dimension());
        double dy = y1 - y2;
        if (planet == null || !Seam.foldableZ(z1) || !Seam.foldableZ(z2)) {
            double dx = x1 - x2, dz = z1 - z2;
            return dx * dx + dy * dy + dz * dz;
        }
        CubeSphere s = planet.sphere();
        double along = Math.acos(Math.max(-1.0, Math.min(1.0, s.point(x1, z1).dot(s.point(x2, z2))))) * s.radius();
        return along * along + dy * dy;
    }

    /** The player nearest to (x, y, z) measured along the planet (see distanceSqr), or null. */
    @Nullable
    public static net.minecraft.world.entity.player.Player nearestPlayer(Level level, double x, double y, double z) {
        net.minecraft.world.entity.player.Player best = null;
        double bestD = Double.MAX_VALUE;
        for (net.minecraft.world.entity.player.Player p : level.players()) {
            if (p.isSpectator() || !net.minecraft.world.entity.EntitySelector.NO_SPECTATORS.test(p)) continue;
            double d = distanceSqr(level, x, y, z, p.getX(), p.getY(), p.getZ());
            if (d < bestD) {
                bestD = d;
                best = p;
            }
        }
        return best;
    }

    /** Point (x, z) as seen from (fromX, fromZ): in from's frame when they are on different faces / across the seam. */
    public static double[] seenFrom(Level level, double x, double z, double fromX, double fromZ) {
        RigidMap m = map(level, x, z, fromX, fromZ);
        return m == null ? null : new double[]{m.x(x, z), m.z(x, z)};
    }

    /** Target's X as seen from the shooter's face (for aiming across an edge). */
    public static double aimX(net.minecraft.world.entity.Entity self, net.minecraft.world.entity.Entity target) {
        if (self == null || target == null || target == self || self.level().isClientSide()) return target.getX();
        double[] p = seenFrom(self.level(), target.getX(), target.getZ(), self.getX(), self.getZ());
        return p == null ? target.getX() : p[0];
    }

    /** Target's Z as seen from the shooter's face. */
    public static double aimZ(net.minecraft.world.entity.Entity self, net.minecraft.world.entity.Entity target) {
        if (self == null || target == null || target == self || self.level().isClientSide()) return target.getZ();
        double[] p = seenFrom(self.level(), target.getX(), target.getZ(), self.getX(), self.getZ());
        return p == null ? target.getZ() : p[1];
    }

    /** A motion of the target turned into the shooter's frame (for leading a moving target). */
    public static net.minecraft.world.phys.Vec3 aimMotion(net.minecraft.world.entity.Entity self, net.minecraft.world.entity.Entity target, net.minecraft.world.phys.Vec3 v) {
        if (self == null || target == null || self.level().isClientSide()) return v;
        double[] d = turn(self.level(), target.getX(), target.getZ(), self.getX(), self.getZ(), v.x, v.z);
        return new net.minecraft.world.phys.Vec3(d[0], v.y, d[1]);
    }
}
