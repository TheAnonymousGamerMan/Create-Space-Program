package com.spacemod.content;

import net.minecraft.core.Direction;

/**
 * Anything on a ship that pushes it by the Flight Computer's throttle (Dec 2): the Rocket Engine,
 * and the Thruster (Thruster Top on a Thruster Base). Flight counts these for the thrust axis,
 * the ship's top acceleration and the engine count.
 */
public interface Engine {
    /** Which way the exhaust goes (the ship is pushed the other way). */
    Direction nozzle();

    /** Thrust at full throttle, in Rocket Engines. */
    double thrustFactor();

    /** False while it can't fire (a Thruster Top without its base). */
    boolean ready();
}
