package com.spacemod.content;

import com.spacemod.flight.Craft;
import com.spacemod.flight.Flight;
import com.spacemod.flight.FlightConfig;
import dev.ryanhcode.sable.api.block.BlockEntitySubLevelActor;
import dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle;
import dev.ryanhcode.sable.api.physics.mass.MassData;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.server.level.ServerLevel;
import dev.ryanhcode.sable.Sable;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3d;

/**
 * Attitude control (built-in reaction wheels): steers the ship's turn rate, measured against
 * space (not the turning ground), to the pilot's input; with no input it holds the rotation at
 * zero. W/S pitch the nose down/up, A/D yaw left/right, Q/E roll left/right.
 */
public class FlightComputerBlockEntity extends BlockEntity implements BlockEntitySubLevelActor {
    private String shipName = "";
    final ItemStack[] frequencies = new ItemStack[FlightLinks.COUNT * 2];
    private FlightLinks links;

    public FlightComputerBlockEntity(BlockPos pos, BlockState state) {
        super(SpaceBlocks.FLIGHT_COMPUTER_BE.get(), pos, state);
        java.util.Arrays.fill(frequencies, ItemStack.EMPTY);
    }

    public String shipName() { return shipName; }

    void configure(String name, ItemStack[] pairs) {
        disconnect();
        shipName = name;
        System.arraycopy(pairs, 0, frequencies, 0, frequencies.length);
        links = FlightLinks.create(this, frequencies);
        setChanged();
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (!shipName.isEmpty()) tag.putString("ShipName", shipName);
        for (int i = 0; i < frequencies.length; i++)
            if (!frequencies[i].isEmpty()) tag.put("FlightLink" + i, frequencies[i].save(registries));
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        disconnect();
        shipName = FlightComputerMenu.cleanName(tag.getString("ShipName"));
        for (int i = 0; i < frequencies.length; i++)
            frequencies[i] = ItemStack.parseOptional(registries, tag.getCompound("FlightLink" + i));
        links = FlightLinks.create(this, frequencies);
    }

    void tickLinks() {
        if (links == null || !(level instanceof ServerLevel server)) return;
        if (Sable.HELPER.getContaining(this) instanceof ServerSubLevel ship) {
            Craft c = Flight.craft(ship);
            if (c != null && c.pilot != null && server.getGameTime() - c.lastInputTick <= 10
                    && server.getPlayerByUUID(c.pilot) instanceof net.minecraft.server.level.ServerPlayer pilot
                    && Flight.isPiloting(pilot, ship)) {
                links.drive(server, c);
                return;
            }
        }
        disconnect();
    }

    private void disconnect() {
        if (links != null && level instanceof ServerLevel server) links.drive(server, null);
    }

    @Override
    public void setRemoved() {
        disconnect();
        super.setRemoved();
    }

    @Override
    public void onChunkUnloaded() {
        disconnect();
        super.onChunkUnloaded();
    }

    /** The craft's nose, top and right in the ship's own axes. */
    public Vector3d[] axes() {
        BlockState s = getBlockState();
        Direction fwd = s.getValue(FlightComputerBlock.FACING);
        Direction top = fwd.getAxis().isVertical() ? s.getValue(FlightComputerBlock.TOP) : Direction.UP;
        if (fwd == Direction.DOWN) top = top.getOpposite();
        Vector3d f = new Vector3d(fwd.getStepX(), fwd.getStepY(), fwd.getStepZ());
        Vector3d u = new Vector3d(top.getStepX(), top.getStepY(), top.getStepZ());
        Vector3d r = f.cross(u, new Vector3d());
        return new Vector3d[]{f, u, r};
    }

    @Override
    public void sable$physicsTick(ServerSubLevel subLevel, RigidBodyHandle handle, double timeStep) {
        Craft c = Flight.craft(subLevel);
        if (c == null || handle == null) return;
        MassData mass = subLevel.getMassTracker();
        if (mass == null || mass.isInvalid()) return;
        Vector3d[] a = axes();
        double rate = FlightConfig.TURN_RATE.get();
        // wanted turn rate (ship axes): pitch up turns the nose towards the top, yaw right towards the right
        Vector3d want = new Vector3d()
                .fma(rate * c.pitch, a[2])
                .fma(-rate * c.yaw, a[1])
                .fma(rate * c.roll, a[0]);
        // Attitude hold: with no pitch/yaw input, turn the thrust axis onto the hold target
        // (rate limited, braking in time: speed <= sqrt(2 a angle)); roll input still applies.
        double torque = torque(c);
        if (c.pitch == 0 && c.yaw == 0 && c.holdWorld != null) {
            want = holdRate(c, a, subLevel, rate, mass, torque).fma(rate * c.roll, a[0]);
        }
        // current turn rate relative to space, in ship axes (the frame's own turning is not the ship's)
        Vector3d w = handle.getAngularVelocity(new Vector3d());
        w.sub(c.lastOmega.x(), c.lastOmega.y(), c.lastOmega.z());
        subLevel.logicalPose().orientation().transformInverse(w);
        Vector3d err = want.sub(w, new Vector3d());
        double len = err.length();
        // the most the turn rate changes this tick: the wheels' torque over the moment of inertia about
        // the change wanted (Dec 11, Reaction Wheels: a heavier ship turns slower), capped at turnAcceleration
        double maxStep = alpha(mass, torque, len > 1e-12 ? err : new Vector3d(0, 1, 0)) * timeStep;
        // for the gimbals (Dec 10): the turn asked for, as a share of the full turn rate, for as long
        // as it is asked (steering keys or a hold turning the ship), like KSP's gimbals; with nothing
        // asked, the small corrections that hold the rotation still (the error, as a share of the
        // most the wheels give in a tick). The first version used only the error, which falls to
        // nothing once the ship turns at the rate asked: the bell twitched, then stood straight.
        double wl = want.length();
        if (wl > 1e-6 && rate > 0) {
            double k = Math.min(1.0, wl / rate) / wl;
            c.turnX = want.x * k; c.turnY = want.y * k; c.turnZ = want.z * k;
        } else {
            double share = maxStep > 0 ? Math.min(1.0, len / maxStep) : 0;
            if (len > 1e-9) { c.turnX = err.x / len * share; c.turnY = err.y / len * share; c.turnZ = err.z / len * share; }
            else c.turnX = c.turnY = c.turnZ = 0;
        }
        if (len > maxStep) err.mul(maxStep / len);
        Vector3d impulse = mass.getInertiaTensor().transform(err, new Vector3d());
        handle.applyLinearAndAngularImpulse(new Vector3d(), impulse, true);
    }

    /** Turning torque on a ship: the Flight Computer's own plus each Reaction Wheel's (Dec 11). */
    public static double torque(Craft c) {
        return FlightConfig.COMPUTER_TORQUE.get() + Math.max(0, c.wheels) * FlightConfig.WHEEL_TORQUE.get();
    }

    /**
     * Angular acceleration (rad/s^2) a torque gives about direction n (ship axes): torque over the
     * moment of inertia about n, at most turnAcceleration.
     */
    public static double alpha(MassData mass, double torque, org.joml.Vector3dc n) {
        double cap = FlightConfig.TURN_ACCELERATION.get();
        double l = n.length();
        if (mass == null || mass.isInvalid() || l < 1e-12) return cap;
        Vector3d u = new Vector3d(n).div(l);
        double inertia = u.dot(mass.getInertiaTensor().transform(new Vector3d(u)));
        return inertia > 1e-9 ? Math.min(cap, torque / inertia) : cap;
    }

    /** Wanted turn rate (ship axes) that brings the thrust axis (else the nose) onto the hold target. */
    private static Vector3d holdRate(Craft c, Vector3d[] a, ServerSubLevel subLevel, double rate, MassData mass, double torque) {
        Vector3d target = new Vector3d(c.holdWorld.x(), c.holdWorld.y(), c.holdWorld.z());
        subLevel.logicalPose().orientation().transformInverse(target);
        Vector3d axis = c.thrustLocal != null ? new Vector3d(c.thrustLocal.x(), c.thrustLocal.y(), c.thrustLocal.z()) : new Vector3d(a[0]);
        Vector3d turn = axis.cross(target, new Vector3d());
        double sin = turn.length(), cos = axis.dot(target);
        double angle = Math.atan2(sin, cos);
        if (angle < 1e-4) return new Vector3d();
        if (sin < 1e-6) {
            // pointing straight away: any perpendicular will do; prefer turning about the ship's top or right
            Vector3d p = Math.abs(axis.dot(a[1])) < 0.9 ? a[1] : a[2];
            turn = axis.cross(p, new Vector3d());
        }
        turn.normalize();
        double brake = Math.sqrt(2.0 * 0.6 * alpha(mass, torque, turn) * angle); // brakes in time with what the wheels give (Dec 11)
        // near the target: closes 2x the angle a second, 6x in an auto burn (Dec 11: at 2x it trailed the
        // remaining burn's slowly turning direction by about 1 deg, which left 0.05 m/s sideways)
        double gain = c.autoBurning ? 6.0 : 2.0;
        double speed = Math.min(rate, Math.min(brake, gain * angle));
        return turn.mul(speed);
    }
}
