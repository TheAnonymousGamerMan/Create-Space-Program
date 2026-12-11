package com.spacemod.content;

import net.minecraft.core.Direction;

/**
 * Anything on a ship that pushes it by the Flight Computer's throttle (Dec 2): the Thruster
 * (Thruster Top on a Thruster Base; the one-block Rocket Engine was removed Dec 11). Flight counts these for the thrust axis,
 * the ship's top acceleration and the engine count.
 */
public interface Engine {
    /** Which way the exhaust goes (the ship is pushed the other way). */
    Direction nozzle();

    /** Which way it pushes the ship (unit, ship axes): against the nozzle unless it leans (a gimbal). */
    default double[] push() {
        Direction n = nozzle();
        return new double[]{-n.getStepX(), -n.getStepY(), -n.getStepZ()};
    }

    /** Thrust at full throttle, in engine units (FlightConfig engineThrust). */
    double thrustFactor();

    /** False while it can't fire (a Thruster Top without its base). */
    boolean ready();

    /** Fuel it burns for the same push (Dec 11, Rocket Fuel): 1 for iron, less for better Thruster Bases. */
    default double fuelUse() {
        return 1.0;
    }

    /** How much better than usual it is in vacuum (Dec 10, Thruster tiers): times spaceThrustScale. */
    default double spaceFactor() {
        return 1.0;
    }
}
