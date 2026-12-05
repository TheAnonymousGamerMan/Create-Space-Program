package com.spacemod.content;

import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import com.spacemod.seam.Seam;
import com.spacemod.weather.WeatherLocal;
import com.spacemod.weather.Warnings;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3d;

import javax.annotation.Nullable;
import java.util.List;

/**
 * See WeatherRadarBlock. Computes the comparator signal once a second, turning or not (rotation
 * only spins the dish, Nov 29), and its redstone warning (W5, see Warnings): a hazard, a radius
 * and a lead time set on the radar's Warnings tab; the output is held against flicker.
 */
public class WeatherRadarBlockEntity extends KineticBlockEntity {
    private int signal;
    private int timer;
    /** The warning: hazard, radius (blocks), lead time (weather hours; 0 = observations only). */
    private Warnings.Hazard hazard = Warnings.Hazard.OFF;
    private int radius = 250, lead = 0;
    private final Warnings.Hold hold = new Warnings.Hold();
    /** Why the output is what it is (shown on the radar), and the raw reading before the hold. */
    private String why = "warning off";
    private int raw;
    private long lastSent;

    public WeatherRadarBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    public WeatherRadarBlockEntity(BlockPos pos, BlockState state) {
        this(SpaceBlocks.WEATHER_RADAR_BE.get(), pos, state);
    }

    /** True while the dish turns (a shaft with speed, not over-stressed). */
    public boolean running() {
        return getSpeed() != 0;
    }

    public int signal() {
        return signal;
    }

    @Override
    public void tick() {
        super.tick();
        if (level == null || level.isClientSide) return;
        if (++timer < 20) return;
        timer = 0;
        int s = signalFor(here());
        if (s != signal) {
            signal = s;
            level.updateNeighbourForOutputSignal(worldPosition, getBlockState().getBlock());
        }
        updateWarning();
    }

    /** The warning, once a second: read, held, and passed on to neighbours and players when it changes. */
    private void updateWarning() {
        com.spacemod.weather.Weather w = com.spacemod.weather.Weather.of(level);
        Warnings.Reading r;
        if (w == null || hazard == Warnings.Hazard.OFF) r = new Warnings.Reading(0, hazard == Warnings.Hazard.OFF ? "warning off" : "no weather here");
        else {
            double[] xz = worldXZ(level, worldPosition);
            r = com.spacemod.weather.Weather.warning(w, hazard, radius, lead, xz[0], xz[1]);
        }
        int before = hold.out;
        int out = hold.update(r.strength(), level.getGameTime());
        boolean whyChanged = !r.why().equals(why) || r.strength() != raw;
        raw = r.strength();
        why = r.why();
        if (out != before) {
            level.updateNeighborsAt(worldPosition, getBlockState().getBlock());
            setChanged();
        }
        long now = level.getGameTime();
        if (out != before || (whyChanged && now - lastSent >= 100)) {
            lastSent = now;
            sendData();
        }
    }

    /** The warning's redstone output now (0-15). */
    public int warningOutput() {
        return hold.out;
    }

    public Warnings.Hazard hazard() { return hazard; }
    public int radius() { return radius; }
    public int lead() { return lead; }
    public String why() { return why; }
    public int rawWarning() { return raw; }

    /** Sets the warning (from the radar's screen, checked on the server). */
    public void configure(Warnings.Hazard h, int radiusBlocks, int leadHours) {
        hazard = h;
        radius = Math.max(0, Math.min(8000, radiusBlocks));
        lead = Math.max(0, Math.min(24, leadHours));
        timer = 19; // read again on the next tick
        setChanged();
        sendData();
    }

    @Override
    protected void write(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.write(tag, registries, clientPacket);
        tag.putInt("WarnHazard", hazard.ordinal());
        tag.putInt("WarnRadius", radius);
        tag.putInt("WarnLead", lead);
        tag.putInt("WarnOut", hold.out);
        if (clientPacket) { tag.putString("WarnWhy", why); tag.putInt("WarnRaw", raw); }
    }

    @Override
    protected void read(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.read(tag, registries, clientPacket);
        hazard = Warnings.Hazard.of(tag.getInt("WarnHazard"));
        radius = tag.contains("WarnRadius") ? tag.getInt("WarnRadius") : 250;
        lead = tag.getInt("WarnLead");
        hold.out = tag.getInt("WarnOut");
        if (clientPacket) { why = tag.getString("WarnWhy"); raw = tag.getInt("WarnRaw"); }
    }

    /** Comparator strength for a local weather: 0 dry, 1-11 rain or snow by intensity, 12-15 a storm by thunder. */
    public static int signalFor(@Nullable WeatherLocal l) {
        if (l == null || !l.wet()) return 0;
        if (l.storm()) return Math.min(15, 12 + (int) Math.round((l.thunder() - 0.5) * 6));
        return Math.max(1, Math.min(11, (int) Math.ceil(Math.min(1, l.rain()) * 11)));
    }

    /** The weather where the radar is (on a ship: where the ship is). */
    @Nullable
    public WeatherLocal here() {
        if (level == null) return null;
        double[] xz = worldXZ(level, worldPosition);
        return WeatherLocal.at(level, xz[0], xz[1]);
    }

    /**
     * World x and z of a block, also when it is on a Sable ship: ship blocks live at far-away
     * storage (plot) positions, so they are carried through the ship's pose.
     */
    public static double[] worldXZ(Level level, BlockPos pos) {
        double x = pos.getX() + 0.5, y = pos.getY() + 0.5, z = pos.getZ() + 0.5;
        if (Seam.foldableZ(z)) return new double[]{x, z};
        SubLevel ship = Sable.HELPER.getContaining(level, x, z);
        if (ship == null) return new double[]{x, z};
        Pose3dc pose = ship.logicalPose();
        Vector3d v = new Vector3d(x, y, z).sub(pose.rotationPoint());
        pose.orientation().transform(v);
        v.add(pose.position());
        return new double[]{v.x, v.z};
    }

    @Override
    public boolean addToGoggleTooltip(List<Component> tooltip, boolean isPlayerSneaking) {
        boolean added = super.addToGoggleTooltip(tooltip, isPlayerSneaking);
        WeatherLocal l = level == null ? null : here();
        tooltip.add(Component.literal("    Weather Radar: " + (l == null ? "no weather here"
                : (l.storm() ? "storm" : l.wet() ? (l.snow() ? "snow" : "rain") : "dry") + String.format(", signal %d", signal))));
        if (hazard != Warnings.Hazard.OFF)
            tooltip.add(Component.literal(String.format("    Warning (%s, %d blocks, %s): redstone %d", hazard.label, radius, lead == 0 ? "observed only" : "+" + lead + " h", hold.out)));
        return true;
    }
}
