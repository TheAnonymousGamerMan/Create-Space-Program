package com.spacemod.mixin;

import com.spacemod.planet.Atlas;
import com.spacemod.planet.Chart;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.Frames;
import com.spacemod.planet.RigidMap;
import com.spacemod.seam.Alias;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.HashSet;
import java.util.Set;

/**
 * A mob's targets (a player, a villager's bed...) are real positions. On another face, or over
 * the east-west seam, that real position is somewhere else entirely on the plane, so the mob
 * found no path. Convert each target into the mob's own frame first: the copy of it that sits
 * just over the edge from the mob, where pathfinding sees the real blocks (PathNavigationRegionMixin).
 */
@Mixin(PathNavigation.class)
public abstract class PathNavigationMixin {

    @Shadow
    @Final
    protected Mob mob;

    @Shadow
    @Final
    protected Level level;

    @ModifyVariable(method = "createPath(Ljava/util/Set;IZIF)Lnet/minecraft/world/level/pathfinder/Path;",
            at = @At("HEAD"), argsOnly = true)
    private Set<BlockPos> spacemod$targetsInMobFrame(Set<BlockPos> targets) {
        if (targets.isEmpty()) return targets;
        Atlas a = Alias.atlas(level);
        if (a == null) return targets;
        CubeSphere s = a.sphere();
        double mx = mob.getX(), mz = mob.getZ();
        CubeSphere.Face mobFace = s.faceAt(mx, mz);
        if (mobFace == null) return targets;
        Set<BlockPos> out = null;
        Chart chart = null;
        for (BlockPos t : targets) {
            double tx = t.getX() + 0.5, tz = t.getZ() + 0.5;
            CubeSphere.Face f = s.faceAt(tx, tz);
            boolean far = Math.abs(tx - mx) > 256 || Math.abs(tz - mz) > 256;
            if (f == null || (f == mobFace && !far)) continue;
            if (chart == null) chart = Chart.at(a, mx, mz);
            RigidMap m = Frames.realToClient(chart, tx, tz, mx, mz);
            if (m == null) continue;
            BlockPos c = new BlockPos((int) Math.floor(m.x(tx, tz)), t.getY(), (int) Math.floor(m.z(tx, tz)));
            if (c.equals(t)) continue;
            if (out == null) out = new HashSet<>(targets);
            out.remove(t);
            out.add(c);
        }
        return out == null ? targets : out;
    }
}
