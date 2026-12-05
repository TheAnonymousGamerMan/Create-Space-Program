package com.spacemod.mixin;

import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.seam.Seam;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Reach checks on a round planet. Vanilla measures straight-line distance between canonical
 * positions, but a block just over a turned edge (or round a corner) belongs to another face,
 * which can be thousands of blocks away on the flat plane: the server silently dropped breaking,
 * placing and attacking across such edges. Also accept anything within reach measured along the
 * planet's real surface.
 */
@Mixin(Player.class)
public abstract class PlayerReachMixin {

    @Inject(method = "canInteractWithBlock", at = @At("RETURN"), cancellable = true)
    private void spacemod$reachOnSphere(BlockPos pos, double distance, CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ()) return;
        Player self = (Player) (Object) this;
        double range = self.blockInteractionRange() + distance;
        if (withinOnSphere(self, new AABB(pos), range)) cir.setReturnValue(true);
    }

    @Inject(method = "canInteractWithEntity(Lnet/minecraft/world/phys/AABB;D)Z", at = @At("RETURN"), cancellable = true)
    private void spacemod$entityReachOnSphere(AABB box, double distance, CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ()) return;
        Player self = (Player) (Object) this;
        double range = self.entityInteractionRange() + distance;
        if (withinOnSphere(self, box, range)) {
            cir.setReturnValue(true);
        } else if (!self.level().isClientSide() && System.currentTimeMillis() - lastLog > 1000) {
            lastLog = System.currentTimeMillis();
            com.spacemod.SpaceMod.LOGGER.debug("[spacemod reach] {} can't reach entity box {} from eye {} (flat {} blocks, on the planet {} blocks, reach {})",
                    self.getGameProfile().getName(), box, self.getEyePosition(),
                    String.format("%.1f", Math.sqrt(box.distanceToSqr(self.getEyePosition()))), String.format("%.1f", sphereDistance(self, box)), String.format("%.1f", range));
        }
    }

    private static long lastLog;

    private static double sphereDistance(Player p, AABB box) {
        Planet planet = Planets.round(p.level().dimension());
        if (planet == null) return Double.NaN;
        CubeSphere s = planet.sphere();
        Vec3 eye = p.getEyePosition(), c = box.getCenter();
        return Math.acos(Math.max(-1.0, Math.min(1.0, s.point(eye.x, eye.z).dot(s.point(c.x, c.z))))) * s.radius();
    }

    private static boolean withinOnSphere(Player p, AABB box, double range) {
        if (p.level().isClientSide()) return false; // the client works in its own (flat) view
        Planet planet = Planets.round(p.level().dimension());
        if (planet == null) return false;
        Vec3 eye = p.getEyePosition();
        Vec3 c = box.getCenter();
        if (!Seam.foldableZ(eye.z) || !Seam.foldableZ(c.z)) return false;
        CubeSphere s = planet.sphere();
        CubeSphere.V3 a = s.point(eye.x, eye.z), b = s.point(c.x, c.z);
        double along = Math.acos(Math.max(-1.0, Math.min(1.0, a.dot(b)))) * s.radius();
        double half = 0.5 * Math.max(box.getXsize(), box.getZsize());
        double horizontal = Math.max(0.0, along - half);
        double vertical = Math.max(0.0, Math.max(box.minY - eye.y, eye.y - box.maxY));
        return horizontal * horizontal + vertical * vertical < range * range;
    }
}
