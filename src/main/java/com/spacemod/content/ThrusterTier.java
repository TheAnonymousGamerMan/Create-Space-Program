package com.spacemod.content;

/**
 * The Thruster's tiers (Dec 10), set by its base (the bell): each better, and dearer, than the last.
 * thrust: times the iron base's push; gimbalDeg: how far the bell swings; space: times the iron
 * base's strength in vacuum (where engines run at spaceThrustScale of their push in air); fuel: fuel
 * used for the same push, for when there is fuel (shown only, until then).
 */
public enum ThrusterTier {
    IRON(1, "Iron", 1.0, 4.0, 1.0, 1.00),
    DIAMOND(2, "Diamond", 1.5, 6.0, 1.25, 0.85),
    BRASS(3, "Brass", 2.0, 8.0, 1.5, 0.70),
    NETHERITE(4, "Netherite", 3.0, 10.0, 2.0, 0.55);

    public final int number;
    public final String material;
    public final double thrust, gimbalDeg, space, fuel;

    ThrusterTier(int number, String material, double thrust, double gimbalDeg, double space, double fuel) {
        this.number = number;
        this.material = material;
        this.thrust = thrust;
        this.gimbalDeg = gimbalDeg;
        this.space = space;
        this.fuel = fuel;
    }

    /** The gimbal's swing in radians. */
    public double gimbal() {
        return Math.toRadians(gimbalDeg);
    }
}
