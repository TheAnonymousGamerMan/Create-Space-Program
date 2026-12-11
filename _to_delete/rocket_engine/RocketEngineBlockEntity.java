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

/** Pushes the ship it is on (Sable) every physics substep, by the ship's throttle. */
public class RocketEngineBlockEntity extends BlockEntity implements BlockEntitySubLevelActor, Engine {
    public RocketEngineBlockEntity(BlockPos pos, BlockState state) {
        super(SpaceBlocks.ROCKET_ENGINE_BE.get(), pos, state);
    }

    @Override
    public Direction nozzle() {
        return getBlockState().getValue(RocketEngineBlock.FACING);
    }

    @Override
    public double thrustFactor() {
        return 1.0;
    }

    @Override
    public boolean ready() {
        return true;
    }

    @Override
    public void sable$physicsTick(ServerSubLevel subLevel, RigidBodyHandle handle, double timeStep) {
        Craft c = Flight.craft(subLevel);
        if (c == null || c.throttle <= 0 || handle == null) return;
        Direction nozzle = getBlockState().getValue(RocketEngineBlock.FACING);
        // less thrust in space (spaceThrustScale), full power low in the atmosphere
        double scale = Flight.thrustScale(subLevel.getLevel(), subLevel.logicalPose().position().y());
        double f = FlightConfig.ENGINE_THRUST.get() * scale * c.throttle * timeStep;
        // impulse in the ship's own (plot) axes, at the block centre in plot coordinates
        Vector3d impulse = new Vector3d(-nozzle.getStepX() * f, -nozzle.getStepY() * f, -nozzle.getStepZ() * f);
        handle.applyImpulseAtPoint(new Vector3d(worldPosition.getX() + 0.5, worldPosition.getY() + 0.5, worldPosition.getZ() + 0.5), impulse);
        c.thrustThisTick = true;
        c.impulseThisTick += f; // for calibration logging (N s)
    }

    @Override
    public void sable$tick(ServerSubLevel subLevel) {
        Craft c = Flight.craft(subLevel);
        if (c == null || c.throttle <= 0 || !(level instanceof ServerLevel server)) return;
        Direction nozzle = getBlockState().getValue(RocketEngineBlock.FACING);
        double x = worldPosition.getX() + 0.5 + nozzle.getStepX() * 0.7;
        double y = worldPosition.getY() + 0.5 + nozzle.getStepY() * 0.7;
        double z = worldPosition.getZ() + 0.5 + nozzle.getStepZ() * 0.7;
        int n = 1 + (int) Math.round(3 * c.throttle);
        server.sendParticles(ParticleTypes.FLAME, x, y, z, n, 0.15, 0.15, 0.15, 0.02);
        if (c.throttle > 0.5) server.sendParticles(ParticleTypes.LARGE_SMOKE, x, y, z, 1, 0.2, 0.2, 0.2, 0.01);
    }
}
