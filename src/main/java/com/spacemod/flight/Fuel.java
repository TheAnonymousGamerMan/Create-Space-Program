package com.spacemod.flight;

import com.spacemod.SpaceMod;
import com.spacemod.content.SpaceFluids;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.plot.PlotChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Rocket fuel on a ship (Dec 11). Thrusters burn Rocket Fuel from any Create Fluid Tank (any block
 * with a fluid tank, really) on the ship: fuelImpulse impulse per mB for an iron Thruster, more for
 * better bases (divided by their tier's fuel use). An engine adds what it burns to Craft.fuelThisTick
 * on the physics tick; here, on the server tick, it is taken out of the tanks, and the ship's fuel,
 * capacity and delta-v left (fuel x impulse per mB / mass: the fuel itself weighs nothing) are
 * worked out for the HUD. With no fuel left, Craft.hasFuel is false and the engines stop.
 * The fuelRequired setting (on by default) and Craft.freeFuel (tests) skip all this.
 */
public final class Fuel {
    private Fuel() {}

    /** Ships whose tanks get filled once they are found (ship build, Dec 11). */
    private static final Set<UUID> FILL = ConcurrentHashMap.newKeySet();
    private static final int RESCAN = 20;

    /** Fill this ship's tanks with Rocket Fuel once they are found (the next few seconds). */
    public static void fillWhenFound(ServerSubLevel ship) {
        if (ship != null) FILL.add(ship.getUniqueId());
    }

    /** Each server tick, after the engines have run: tanks, burning, readouts. */
    static void tick(ServerLevel level, ServerSubLevel ship, Craft c) {
        long now = level.getGameTime();
        if (c.fuelTanks == null || now - c.fuelScanTick >= RESCAN) {
            c.fuelTanks = tanks(level, ship);
            c.fuelScanTick = now;
            if (!c.fuelTanks.isEmpty() && FILL.remove(ship.getUniqueId())) {
                int put = fill(c.fuelTanks);
                SpaceMod.LOGGER.info("[fuel] ship {}: filled its tanks with {} mB of Rocket Fuel", ship.getUniqueId().toString().substring(0, 8), put);
            }
        }
        boolean free = c.freeFuel || !FlightConfig.FUEL_REQUIRED.get();
        double use = c.fuelThisTick;
        c.fuelThisTick = 0;
        if (!free && use > 0) {
            c.fuelDebt += use;
            int want = (int) Math.floor(c.fuelDebt);
            if (want > 0) c.fuelDebt -= drain(c.fuelTanks, want);
            if (c.fuelDebt > 1000) c.fuelDebt = 1000; // ran dry mid-tick: don't owe it forever
        }
        long[] ac = amount(c.fuelTanks);
        c.fuel = ac[0];
        c.fuelCapacity = ac[1];
        c.hasFuel = free || c.fuel > 0;
        c.deltaV = free ? Double.POSITIVE_INFINITY : deltaV(c.fuel, c.mass, c.fuelFactor);
        if (!c.hasFuel) c.maxAccel = 0;
    }

    /** Delta-v (m/s) from mb of fuel for a ship of mass m and engines of this fuel use: mb x impulse per mB / m (the fuel weighs nothing). */
    public static double deltaV(double mb, double m, double fuelFactor) {
        if (!(m > 0)) return 0;
        return Math.max(0, mb) * FlightConfig.FUEL_IMPULSE.get() / Math.max(1e-6, fuelFactor) / m;
    }

    /** Every distinct fluid handler on the ship (a multi-block Create tank answers with one handler for all its blocks). */
    public static List<IFluidHandler> tanks(ServerLevel level, ServerSubLevel ship) {
        if (ship == null || ship.getPlot() == null) return Collections.emptyList();
        Set<IFluidHandler> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<IFluidHandler> out = new ArrayList<>();
        for (PlotChunkHolder holder : ship.getPlot().getLoadedChunks()) {
            LevelChunk chunk = holder.getChunk();
            if (chunk == null) continue;
            for (BlockEntity be : chunk.getBlockEntities().values()) {
                IFluidHandler h = level.getCapability(Capabilities.FluidHandler.BLOCK, be.getBlockPos(), null);
                if (h != null && seen.add(h)) out.add(h);
            }
        }
        return out;
    }

    /** Rocket Fuel in the tanks and their room for it (mB): tanks holding something else don't count. */
    public static long[] amount(List<IFluidHandler> tanks) {
        long fuel = 0, cap = 0;
        if (tanks == null) return new long[]{0, 0};
        for (IFluidHandler h : tanks)
            for (int i = 0; i < h.getTanks(); i++) {
                FluidStack s = h.getFluidInTank(i);
                if (s.isEmpty() || s.is(SpaceFluids.ROCKET_FUEL.get())) {
                    fuel += s.getAmount();
                    if (h.isFluidValid(i, new FluidStack(SpaceFluids.ROCKET_FUEL.get(), 1))) cap += h.getTankCapacity(i);
                }
            }
        return new long[]{fuel, cap};
    }

    /** Take up to mb of Rocket Fuel from the tanks; what was taken. */
    public static int drain(List<IFluidHandler> tanks, int mb) {
        int got = 0;
        if (tanks == null) return 0;
        for (IFluidHandler h : tanks) {
            if (got >= mb) break;
            got += h.drain(new FluidStack(SpaceFluids.ROCKET_FUEL.get(), mb - got), IFluidHandler.FluidAction.EXECUTE).getAmount();
        }
        return got;
    }

    /** Fill every tank with Rocket Fuel; how much went in. */
    public static int fill(List<IFluidHandler> tanks) {
        int put = 0;
        if (tanks == null) return 0;
        for (IFluidHandler h : tanks)
            put += h.fill(new FluidStack(SpaceFluids.ROCKET_FUEL.get(), 1_000_000), IFluidHandler.FluidAction.EXECUTE);
        return put;
    }

    /** Empty every tank of Rocket Fuel; how much came out. */
    public static int empty(List<IFluidHandler> tanks) {
        return drain(tanks, Integer.MAX_VALUE / 2);
    }

    /** mB an engine burns for an impulse (force x seconds), at its fuel use (1 = iron). */
    public static double burn(double impulse, double fuelUse) {
        return impulse * fuelUse / FlightConfig.FUEL_IMPULSE.get();
    }
}
