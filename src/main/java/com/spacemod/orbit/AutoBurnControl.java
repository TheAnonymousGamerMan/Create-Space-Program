package com.spacemod.orbit;

/** Timing and pulse sizing for a maneuver at 20 server ticks per second. */
public final class AutoBurnControl {
    private AutoBurnControl() {}

    public static final double TOLERANCE = 0.02;
    private static final double TICK = 0.05;

    public static boolean finished(D3 remaining) {
        return remaining.length() <= TOLERANCE;
    }

    /** Choose the server tick nearest the intended start of the burn. */
    public static boolean due(double secondsToNode, double left, double accel) {
        return secondsToNode <= 0.5 * left / accel + TICK / 2;
    }

    /** Fraction of the next tick inside the centered burn window. Put sub-tick burns
     * on the nearest tick midpoint so a tiny first pulse can't end them prematurely. */
    public static double openingPulse(double secondsToNode, double left, double accel) {
        double duration = left / accel;
        if (duration <= TICK) return secondsToNode <= TICK ? duration / TICK : 0;
        return Math.clamp(1 + (duration / 2 - secondsToNode) / TICK, 0, 1);
    }

    public static double vacuumThrottle(D3 remaining, D3 heading, double accel) {
        if (heading == null || !(accel > 0)) return 0;
        // A full final pulse along this heading must leave room for steering error.
        if (remaining.cross(heading).length() > TOLERANCE / 2)
            return throttle(remaining, heading, accel, 0);
        return Math.clamp(remaining.dot(heading) / (accel * TICK), 0, 1);
    }

    /** Estimate only forward assistance. Never extrapolate a collision beyond the drag estimate. */
    public static double assist(double measured, double engineDv, double dragAccel) {
        return Math.max(0, Math.min(measured - engineDv, dragAccel * TICK));
    }

    public static double throttle(D3 remaining, D3 heading, double accel, double assist) {
        if (heading == null || !(accel > 0)) return 0;
        // The hold intentionally leads sideways errors, so use the actual engine direction.
        double along = remaining.dot(heading);
        if (!(along > 0)) return 0;
        double fullTick = accel * TICK;
        double eased = Math.clamp(along / (accel * 0.5), 0.02, 1.0);
        // Keep a small powered step if the previous drag estimate exceeds the remainder.
        // Guidance measures the result each tick the engine fires.
        double budget = Math.max(0.1 * along, along - assist);
        double pulse = Math.min(1.0, budget / fullTick);
        return along <= 0.05 ? pulse : Math.min(eased, pulse);
    }
}
