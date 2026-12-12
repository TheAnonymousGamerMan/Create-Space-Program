package com.spacemod.planet;

/** Monotonic time for position packets, excluding intervals the integrated server was paused. */
public final class PositionClock {
    private boolean paused;
    private long pauseStart, excluded;

    public void paused(boolean value, long now) {
        if (paused == value) return;
        if (value) pauseStart = now;
        else excluded += now - pauseStart;
        paused = value;
    }

    public long activeTime(long now) {
        return (paused ? pauseStart : now) - excluded;
    }

    public boolean fresh(long receivedAt, long now) {
        return activeTime(now) - receivedAt < 2_000_000_000L;
    }
}
