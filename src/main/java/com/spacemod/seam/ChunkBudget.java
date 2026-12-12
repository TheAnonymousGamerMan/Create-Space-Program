package com.spacemod.seam;

/** Limits for optional loading and chart packet work at 20 ticks per second. */
public final class ChunkBudget {
    private ChunkBudget() {}

    public static int ahead(double tickMs) {
        if (tickMs >= 50) return 0;
        if (tickMs >= 45) return 8;
        if (tickMs >= 38) return 16;
        if (tickMs >= 30) return 32;
        return 64;
    }

    // Favour nearby new slots and the leading edge, independent of the chart's rotation.
    public static double arrivalScore(int x, int z, double unitX, double unitZ) {
        double lateral = x * unitZ - z * unitX;
        double behind = Math.min(0, x * unitX + z * unitZ);
        return x * x + z * z + lateral * lateral + 2 * behind * behind;
    }

    public static int batch(double tickMs, float quota, int cornerBacklog) {
        int limit = tickMs >= 45 ? 16 : tickMs >= 38 ? 24 : 40;
        // Spend spare quota on a large corner transition only while ticks are cheap.
        if (tickMs < 30 && cornerBacklog > 40) limit += Math.min(24, cornerBacklog - 40);
        return Math.min(limit, Math.max(0, (int) quota));
    }

    // Give a pressured corner up to 2 ms of extra work only if recent batches
    // were cheap. Never exceed the sender's quota or expand when already over 50 ms.
    public static int catchUp(double tickMs, float quota, int backlog, double microsPerChunk) {
        int base = batch(tickMs, quota, backlog);
        if (tickMs < 38 || tickMs >= 50 || !(microsPerChunk > 0) || backlog <= base) return base;
        int extra = Math.min(16, (int) (2000 / microsPerChunk));
        return Math.min(Math.min((int) quota, backlog), base + extra);
    }

    // Vanilla asynchronously drains the mailbox, so also limit submissions per frame.
    // Sections outside this budget stay dirty and are reconsidered at their new distance.
    public static int meshes(int queued) {
        return Math.clamp(192 - queued, 0, 96);
    }

    // Each band fits a full vanilla render distance (up to 32, plus the border).
    // Distance breaks ties within each deadline, independent of canonical coordinates.
    private static final int BAND = 4096;

    public static int deliveryOrder(int dx, int dz, int radius, int deadline) {
        int distance = priority(dx, dz);
        if (distance < 32) return distance;
        boolean visible = inRenderRange(distance, radius);
        // Service a last-chance swap before the continuous influx of ordinary
        // terrain. The nearby square always wins, even against expiring swaps.
        int band = deadline == 0 ? (visible ? 1 : 2) : (visible ? 2 : 5) + deadline;
        return band * BAND + distance;
    }

    // Spare slots can serve visible chunks and last-chance border swaps.
    public static boolean spareEligible(long order) {
        return order < 6L * BAND;
    }

    public static boolean urgent(long order) {
        return order < 3L * BAND;
    }

    // Bound the next batch using recent packet cost and time already spent
    // this tick. Allow progress even on an overloaded server.
    public static int paced(int limit, double elapsedMs, double microsPerChunk) {
        if (!(microsPerChunk > 0)) return limit;
        double remaining = Math.clamp(45 - elapsedMs, 0, 25);
        return Math.min(limit, Math.max(4, (int) (remaining * 1000 / microsPerChunk)));
    }

    public static boolean inRenderRange(long priority, int radius) {
        return priority <= 32L + (long) radius * radius;
    }

    // Prioritize the whole nearby square checked by /csp test sky.
    public static int priority(int dx, int dz) {
        int d = dx * dx + dz * dz;
        return Math.max(Math.abs(dx), Math.abs(dz)) <= 3 ? d : 32 + d;
    }
}
