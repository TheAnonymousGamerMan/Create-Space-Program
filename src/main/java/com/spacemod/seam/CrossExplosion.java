package com.spacemod.seam;

import com.spacemod.planet.Atlas;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.Frames;
import com.spacemod.planet.RigidMap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Explosion damage and push for entities over a turned edge (or across the seam).
 *
 * Vanilla collects entities in a flat box around the blast. Past the edge of the blast's face
 * that box covers the unused area of the plane, while the land seen there is stored on another
 * face. For each part of the box that is off the face, {@link Frames#toReal} gives the map into
 * that face; entities in the mapped box are hurt and pushed exactly as vanilla would, with the
 * maths done in the blast's frame and the push turned into the entity's frame. Blocks need
 * nothing: block reads and writes in the unused area already go to the real blocks.
 */
public final class CrossExplosion {
    private CrossExplosion() {}

    public static void apply(Explosion ex, Level level, double x, double y, double z, float radius,
                             Entity source, ExplosionDamageCalculator calc,
                             net.minecraft.world.damagesource.DamageSource damageSource) {
        if (level.isClientSide()) return;
        Atlas a = Alias.atlas(level);
        if (a == null || !Seam.foldableZ(z)) return;
        float f2 = radius * 2.0F;
        double minX = Math.floor(x - f2 - 1.0), maxX = Math.floor(x + f2 + 1.0);
        double minZ = Math.floor(z - f2 - 1.0), maxZ = Math.floor(z + f2 + 1.0);
        double minY = Math.floor(y - f2 - 1.0), maxY = Math.floor(y + f2 + 1.0);
        CubeSphere s = a.sphere();
        CubeSphere.Face home = s.faceAt(x, z);
        double half = a.circumference() / 2.0;
        // Faces are axis-aligned squares on the plane: if all four corners are on the blast's face
        // (and inside the seam), the whole box is.
        if (home != null && maxX < half && minX >= -half
                && s.faceAt(minX, minZ) == home && s.faceAt(maxX, minZ) == home
                && s.faceAt(minX, maxZ) == home && s.faceAt(maxX, maxZ) == home) return;

        Set<RigidMap> maps = new LinkedHashSet<>();
        for (double px = minX; px <= maxX + 1e-9; px += Math.max(1.0, (maxX - minX) / 12.0)) {
            for (double pz = minZ; pz <= maxZ + 1e-9; pz += Math.max(1.0, (maxZ - minZ) / 12.0)) {
                RigidMap m = Frames.toReal(a, px, pz, null);
                if (m != null && !m.isIdentity()) maps.add(m);
            }
        }
        if (maps.isEmpty()) return;

        AABB flat = new AABB(minX, minY, minZ, maxX, maxY, maxZ);
        Set<Entity> done = new HashSet<>();
        for (RigidMap m : maps) {
            double ax = m.x(minX, minZ), az = m.z(minX, minZ), bx = m.x(maxX, maxZ), bz = m.z(maxX, maxZ);
            AABB real = new AABB(Math.min(ax, bx), minY, Math.min(az, bz), Math.max(ax, bx), maxY, Math.max(az, bz));
            if (real.intersects(flat)) continue; // not a different place (shouldn't happen)
            RigidMap back = m.inverse();
            Vec3 centreThere = new Vec3(m.x(x, z), y, m.z(x, z)); // the blast as seen from that face
            List<Entity> list = level.getEntities(source, real);
            for (Entity e : list) {
                if (!done.add(e) || e.ignoreExplosion(ex)) continue;
                double fx = back.x(e.getX(), e.getZ()), fz = back.z(e.getX(), e.getZ());
                RigidMap check = Frames.toReal(a, fx, fz, null);
                if (check == null || !check.equals(m)) { done.remove(e); continue; } // another copy covers it
                double dx0 = fx - x, dy0 = e.getY() - y, dz0 = fz - z;
                double d11 = Math.sqrt(dx0 * dx0 + dy0 * dy0 + dz0 * dz0) / f2;
                if (d11 > 1.0) continue;
                double d5 = fx - x;
                double d7 = (e instanceof PrimedTnt ? e.getY() : e.getEyeY()) - y;
                double d9 = fz - z;
                double d12 = Math.sqrt(d5 * d5 + d7 * d7 + d9 * d9);
                if (d12 == 0.0) continue;
                d5 /= d12;
                d7 /= d12;
                d9 /= d12;
                if (calc.shouldDamageEntity(ex, e)) e.hurt(damageSource, calc.getEntityDamageAmount(ex, e));
                double d13 = (1.0 - d11) * Explosion.getSeenPercent(centreThere, e) * calc.getKnockbackMultiplier(e);
                double d10 = e instanceof LivingEntity le ? d13 * (1.0 - le.getAttributeValue(Attributes.EXPLOSION_KNOCKBACK_RESISTANCE)) : d13;
                Vec3 push = new Vec3(m.dx(d5, d9) * d10, d7 * d10, m.dz(d5, d9) * d10);
                push = net.neoforged.neoforge.event.EventHooks.getExplosionKnockback(level, ex, e, push);
                if (e instanceof Player p && (p.isSpectator() || (p.isCreative() && p.getAbilities().flying))) continue;
                e.setDeltaMovement(e.getDeltaMovement().add(push));
                e.hurtMarked = true; // send the new motion (players move themselves; vanilla's explode packet isn't sent to them)
            }
        }
    }
}
