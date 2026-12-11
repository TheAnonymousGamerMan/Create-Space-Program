package com.spacemod.flight;

import java.util.function.IntUnaryOperator;

/** Tank drains are whole mB. Keep the unused part of the last paid mB for the next engine. */
final class FuelMeter {
    private double credit;

    double credit() {
        return credit;
    }

    /** Return only the impulse covered by fuel actually withdrawn, including any prior credit. */
    double pay(double impulse, double cost, IntUnaryOperator drain) {
        if (!(impulse > 0) || !(cost > 0) || !Double.isFinite(cost)) return 0;
        if (cost > credit) credit += drain.applyAsInt((int) Math.ceil(cost - credit));
        double paid = Math.min(cost, credit);
        credit -= paid;
        return impulse * (paid / cost);
    }
}
