package com.spacemod.client.corner;

/** Lighting readiness is column-wide in the vanilla 1.21.1 client light engine.
 * Recheck on every compilation pass so newly lit chunks are never held back. */
public final class ColumnLighting {
    public static final byte UNKNOWN = 0, READY = 1, WAITING = 2;
    private static final int WIDTH = 65;
    private final long[] keys = new long[WIDTH * WIDTH];
    private final byte[] status = new byte[keys.length];
    private Object engine;
    private int hits, checks;

    public void reset() {
        if (engine != null) java.util.Arrays.fill(status, UNKNOWN);
        engine = null;
        hits = checks = 0;
    }

    private static int slot(int x, int z) {
        return Math.floorMod(x, WIDTH) + WIDTH * Math.floorMod(z, WIDTH);
    }

    public byte lookup(Object currentEngine, int x, int z) {
        if (currentEngine != engine) {
            if (engine != null) java.util.Arrays.fill(status, UNKNOWN);
            engine = currentEngine;
        }
        checks++;
        int index = slot(x, z);
        long key = ((long) x << 32) | (z & 0xffffffffL);
        if (keys[index] != key || status[index] == UNKNOWN) return UNKNOWN;
        hits++;
        return status[index];
    }

    public void store(int x, int z, boolean ready) {
        int index = slot(x, z);
        keys[index] = ((long) x << 32) | (z & 0xffffffffL);
        status[index] = ready ? READY : WAITING;
    }

    public int hits() { return hits; }
    public int checks() { return checks; }
}
