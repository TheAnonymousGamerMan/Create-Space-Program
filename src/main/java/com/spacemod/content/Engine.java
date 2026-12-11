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

    /** Thrust at full throttle, in engine units (FlightConfig engineThrust). */
    double thrustFactor();

    /** False while it can't fire (a Thruster Top without its base). */
    boolean ready();

    /** How much better than usual it is in vacuum (Dec 10, Thruster tiers): times spaceThrustScale. */
    default double spaceFactor() {
        return 1.0;
    }
}
