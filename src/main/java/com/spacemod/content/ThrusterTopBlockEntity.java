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
 * nozzle down, with THRUST_FACTOR engine units of thrust at full throttle. The push acts at the
 * middle of the pair; flame and smoke come out under the base.
 *
 * <p>Dec 10, gimbal: the nozzle swings (whether firing or not, as in KSP) up to Gimbal.MAX towards helping the turn the
 * Flight Computer asks for (Craft.turnX/Y/Z), at Gimbal.RATE, and the push leans with it, so a
 * thruster away from the centre of mass steers the ship too. The base draws the swing.
 */
public class ThrusterTopBlockEntity extends BlockEntity implements BlockEntitySubLevelActor, Engine {
    /** A two-block engine: this many engine units (FlightConfig engineThrust) for an iron base. */
    public static final double THRUST_FACTOR = 2.0;

    /** The gimbal's tilt now (ship axes, radians; see Gimbal), worked out on the physics tick, passed to the base each tick. */
    private volatile double[] tilt = new double[3];
    /** Diagnostics: the last target and lever (null: not worked out). */
    private volatile double[] dbgWant = new double[3], dbgLever;

    public ThrusterTopBlockEntity(BlockPos pos, BlockState state) {
        super(SpaceBlocks.THRUSTER_TOP_BE.get(), pos, state);
    }

    /** Diagnostics (Dec 11): the lever (point - centre of mass) and tilt (radians) of the last physics tick. */
    public double[] debugLever() { return dbgLever; }
    public double[] debugTilt() { return tilt; }

    @Override
    public double[] push() {
        // where the push really goes (Dec 11): leaning with the gimbal, so the Flight Computer points
        // that at the node rather than the bell's rest axis (the lean that keeps the push through the
        // centre of mass left the auto burn 0.043 m/s off sideways)
        // only the steady lean, averaged over about a second of firing: the quick swings that steer
        // would otherwise feed back (leaning to turn moves the push away from where it should point)
        return Gimbal.direction(new double[]{0, 1, 0}, steady);
    }

    /** The tilt averaged over about a second while firing (back to none when not), for push(). */
    private volatile double[] steady = new double[3];

    @Override
    public double fuelUse() {
        ThrusterTier t = tier();
        return t == null ? 1.0 : t.fuel;
    }

    @Override
    public Direction nozzle() {
        return Direction.DOWN;
    }

    /** The tier of the base right below (Dec 10), or null if there is none. */
    @javax.annotation.Nullable
    public ThrusterTier tier() {
        return level != null && level.getBlockState(worldPosition.below()).getBlock() instanceof ThrusterBaseBlock b ? b.tier : null;
    }

    @Override
    public double thrustFactor() {
        ThrusterTier t = tier();
        return THRUST_FACTOR * (t == null ? 1.0 : t.thrust);
    }

    @Override
    public double spaceFactor() {
        ThrusterTier t = tier();
        return t == null ? 1.0 : t.space;
    }

    /** Complete: a base (any tier) is right below. */
    @Override
    public boolean ready() {
        return tier() != null;
    }

    @Override
    public void sable$physicsTick(ServerSubLevel subLevel, RigidBodyHandle handle, double timeStep) {
        Craft c = Flight.craft(subLevel);
        if (c == null || handle == null || !ready()) return;
        Vector3d at = new Vector3d(worldPosition.getX() + 0.5, worldPosition.getY(), worldPosition.getZ() + 0.5);
        double[] a = {0, 1, 0};
        // the gimbal: towards helping the turn asked for, whether firing or not (Dec 10: as KSP's
        // gimbals do; it only moved while firing, so on the ground with the engine off steering never
        // showed it); the push leans with it only while firing
        double[] want = new double[3];
        dbgLever = null;
        {
            dev.ryanhcode.sable.api.physics.mass.MassData mass = subLevel.getMassTracker();
            if (mass != null && !mass.isInvalid()) {
                org.joml.Vector3dc com = mass.getCenterOfMass();
                double[] r = {at.x - com.x(), at.y - com.y(), at.z - com.z()};
                ThrusterTier tt = tier();
                want = Gimbal.target(new double[]{c.turnX, c.turnY, c.turnZ}, r, a, tt == null ? Gimbal.MAX : tt.gimbal());
                dbgLever = r;
            }
        }
        tilt = Gimbal.step(tilt, want, timeStep);
        {
            double k = Math.min(1.0, timeStep / 1.0);
            double[] goal = c.throttle > 0 ? tilt : new double[3];
            steady = new double[]{steady[0] + (goal[0] - steady[0]) * k, steady[1] + (goal[1] - steady[1]) * k, steady[2] + (goal[2] - steady[2]) * k};
        }
        dbgWant = want;
        if (c.throttle <= 0 || !c.hasFuel) return; // no Rocket Fuel left: no push (Dec 11)
        // the tier (Dec 10): its push, and how well it does in vacuum
        double scale = Flight.thrustScale(subLevel.getLevel(), subLevel.logicalPose().position().y(), spaceFactor());
        double f = FlightConfig.ENGINE_THRUST.get() * thrustFactor() * scale * c.throttle * timeStep;
        // up in the ship's own (plot) axes, leaning with the gimbal, at the middle of the pair (the top of the base)
        double[] d = Gimbal.direction(a, tilt);
        handle.applyImpulseAtPoint(at, new Vector3d(d[0] * f, d[1] * f, d[2] * f));
        c.thrustThisTick = true;
        c.impulseThisTick += f;
        c.fuelThisTick += com.spacemod.flight.Fuel.burn(f, fuelUse()); // taken from the tanks on the server tick
    }

    @Override
    public void sable$tick(ServerSubLevel subLevel) {
        // the gimbal's tilt to the base, which sends it to clients to draw
        boolean baseFound = level != null && level.getBlockEntity(worldPosition.below()) instanceof ThrusterBaseBlockEntity;
        if (baseFound && level.getBlockEntity(worldPosition.below()) instanceof ThrusterBaseBlockEntity base) {
            double[] t = tilt;
            base.setTilt(t[0], t[1], t[2]);
        }
        Craft c = Flight.craft(subLevel);
        // diagnostics (Dec 10: in game the bell never swung and nothing was sent): once a second
        if (level != null && level.getGameTime() % 20 == 0 && c != null) {
            double[] t = tilt, w = dbgWant, r = dbgLever;
            com.spacemod.SpaceMod.LOGGER.debug("[gimbal] server: thruster at {} ready {} base found {} | throttle {} | turn {} {} {} | lever {} | target {} deg | tilt {} deg",
                    worldPosition.toShortString(), ready(), baseFound, String.format("%.2f", c.throttle),
                    String.format("%.2f", c.turnX), String.format("%.2f", c.turnY), String.format("%.2f", c.turnZ),
                    r == null ? "none (no mass)" : String.format("%.2f %.2f %.2f", r[0], r[1], r[2]),
                    String.format("%.2f", Math.toDegrees(Math.sqrt(w[0] * w[0] + w[1] * w[1] + w[2] * w[2]))),
                    String.format("%.2f", Math.toDegrees(Math.sqrt(t[0] * t[0] + t[1] * t[1] + t[2] * t[2]))));
        }
        if (c == null || c.throttle <= 0 || !c.hasFuel || !(level instanceof ServerLevel server) || !ready()) return; // no flame once the fuel is out (Dec 11)
        // out of the bell's mouth, which leans the other way to the push
        double[] d = Gimbal.direction(new double[]{0, 1, 0}, tilt);
        double x = worldPosition.getX() + 0.5 - 1.3 * d[0], y = worldPosition.getY() - 1.3 * d[1], z = worldPosition.getZ() + 0.5 - 1.3 * d[2];
        int n = 2 + (int) Math.round(5 * c.throttle);
        server.sendParticles(ParticleTypes.FLAME, x, y, z, n, 0.2, 0.15, 0.2, 0.03);
        if (c.throttle > 0.4) server.sendParticles(ParticleTypes.LARGE_SMOKE, x, y - 0.3, z, 1 + (int) (2 * c.throttle), 0.25, 0.2, 0.25, 0.015);
    }
}
