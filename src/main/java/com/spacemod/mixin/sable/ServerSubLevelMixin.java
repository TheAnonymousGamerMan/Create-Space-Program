package com.spacemod.mixin.sable;

import com.spacemod.flight.Flight;
import dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Before every physics substep: orbital gravity and attitude bookkeeping for spacecraft (see Flight). */
@Mixin(value = ServerSubLevel.class, remap = false)
public abstract class ServerSubLevelMixin {
    @Inject(method = "prePhysicsTick", at = @At("HEAD"))
    private void spacemod$orbitalGravity(SubLevelPhysicsSystem system, RigidBodyHandle handle, double timeStep, CallbackInfo ci) {
        com.spacemod.space.SpaceBubbles.prePhysics((ServerSubLevel) (Object) this, handle);
        Flight.prePhysics((ServerSubLevel) (Object) this, system, handle, timeStep);
    }
}
