package com.spacemod.content;

import com.spacemod.flight.Craft;
import com.spacemod.flight.Flight;
import com.spacemod.flight.FlightConfig;
import dev.ryanhcode.sable.api.block.BlockEntitySubLevelActor;
import dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3d;

/**
 * The Thruster (Dec 2): this Thruster Top with a Thruster Base right below it is one engine,
 * nozzle down (fixed, user's choice), with THRUST_FACTOR Rocket Engines of thrust at full
 * throttle. The push acts at the middle of the pair; flame and smoke come out under the base.
 */
public class ThrusterTopBlockEntity extends BlockEntity implements BlockEntitySubLevelActor, Engine {
    /** A two-block engine: twice a Rocket Engine. */
    public static final double THRUST_FACTOR = 2.0;

    public ThrusterTopBlockEntity(BlockPos pos, BlockState state) {
        super(SpaceBlocks.THRUSTER_TOP_BE.get(), pos, state);
    }

    @Override
    public Direction nozzle() {
        return Direction.DOWN;
    }

    @Override
    public double thrustFactor() {
        return THRUST_FACTOR;
    }

    /** Complete: the base is right below. */
    @Override
    public boolean ready() {
        return level != null && level.getBlockState(worldPosition.below()).is(SpaceBlocks.THRUSTER_BASE.get());
    }

    @Override
    public void sable$physicsTick(ServerSubLevel subLevel, RigidBodyHandle handle, double timeStep) {
        Craft c = Flight.craft(subLevel);
        if (c == null || c.throttle <= 0 || handle == null || !ready()) return;
        double scale = Flight.thrustScale(subLevel.getLevel(), subLevel.logicalPose().position().y());
        double f = FlightConfig.ENGINE_THRUST.get() * THRUST_FACTOR * scale * c.throttle * timeStep;
        // up in the ship's own (plot) axes, at the middle of the pair (the top of the base)
        handle.applyImpulseAtPoint(new Vector3d(worldPosition.getX() + 0.5, worldPosition.getY(), worldPosition.getZ() + 0.5), new Vector3d(0, f, 0));
        c.thrustThisTick = true;
        c.impulseThisTick += f;
    }

    @Override
    public void sable$tick(ServerSubLevel subLevel) {
        Craft c = Flight.craft(subLevel);
        if (c == null || c.throttle <= 0 || !(level instanceof ServerLevel server) || !ready()) return;
        double x = worldPosition.getX() + 0.5, y = worldPosition.getY() - 1.3, z = worldPosition.getZ() + 0.5;
        int n = 2 + (int) Math.round(5 * c.throttle);
        server.sendParticles(ParticleTypes.FLAME, x, y, z, n, 0.2, 0.15, 0.2, 0.03);
        if (c.throttle > 0.4) server.sendParticles(ParticleTypes.LARGE_SMOKE, x, y - 0.3, z, 1 + (int) (2 * c.throttle), 0.25, 0.2, 0.25, 0.015);
    }
}
