package com.spacemod.planet;

/** Horizontal motion in the player's continuous chart, including across rotated edges. */
public final class ChartMotion {
    private ChartMotion() {}

    public record Target(Chart chart, double x, double z) {}

    /** Sample every four ticks. Look half a second ahead, at most three chunks. */
    public static Target predict(Chart chart, double x, double z, double dx, double dz) {
        double distance = Math.hypot(dx, dz);
        if (!(distance >= 4 && distance <= 48)) return null;
        double scale = Math.min(2.5, 48 / distance);
        var k = chart.key();
        Chart copy = Chart.of(chart.atlas(), k.home(), k.toClient(), k.cornerX(), k.cornerZ(), k.divider());
        // Advance in small steps so the divider follows the approach to a vertex.
        int steps = (int) Math.ceil(distance * scale / 4);
        for (int i = 1; i <= steps; i++) {
            copy.update(x + dx * scale * i / steps, z + dz * scale * i / steps);
        }
        return new Target(copy, x + dx * scale, z + dz * scale);
    }

    /** Keep a teleport in the current frame only for overlapping views on the same face. */
    public static Target overlap(Chart chart, double fromX, double fromZ, double x, double z, int radius) {
        Atlas atlas = chart.atlas();
        double hx = atlas.toHomeX(chart.home(), x);
        if (!atlas.contains(chart.home(), hx, z)) return null;
        double cx = chart.toClient().x(hx, z), cz = chart.toClient().z(hx, z);
        if (!(Math.hypot(cx - fromX, cz - fromZ) < 32.0 * radius)) return null;
        double[] real = chart.toCanonical(cx, cz);
        if (Math.hypot(real[0] - x, real[1] - z) > 1e-7) return null;
        return new Target(chart, cx, cz);
    }
}
