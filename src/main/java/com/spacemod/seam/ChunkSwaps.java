package com.spacemod.seam;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.world.level.ChunkPos;
import java.util.function.LongConsumer;

/** Distant client slots whose old contents must be retired with the next full packet. */
public final class ChunkSwaps {
    private final Long2IntOpenHashMap started = new Long2IntOpenHashMap();
    private static final int MAX_TICKS = 4;
    public int paired, expired, approached;

    public static boolean nearby(long slot, long center) {
        return Math.abs(ChunkPos.getX(slot) - ChunkPos.getX(center)) <= 3
                && Math.abs(ChunkPos.getZ(slot) - ChunkPos.getZ(center)) <= 3;
    }

    public boolean waiting(long slot) { return started.containsKey(slot); }
    // 0 = last chance, 1 = due next tick, 2 = younger swap, 3 = no swap.
    public int deadline(long slot, int tick) {
        if (!waiting(slot)) return 3;
        int age = tick - started.get(slot);
        return Math.clamp(MAX_TICKS - 1 - age, 0, 2);
    }
    public int size() { return started.size(); }

    public void defer(long slot, int tick) {
        // Reversing direction can replace the requested copy again. Never extend its lifetime.
        started.putIfAbsent(slot, tick);
    }

    public boolean remove(long slot) {
        if (!started.containsKey(slot)) return false;
        started.remove(slot);
        return true;
    }

    public boolean replace(long slot) {
        if (!remove(slot)) return false;
        paired++;
        return true;
    }

    /** Do not leave old terrain in the client cache if delivery stalls or the player approaches. */
    public void flush(int tick, long center, LongConsumer forget) {
        for (var it = started.long2IntEntrySet().fastIterator(); it.hasNext();) {
            var entry = it.next();
            long slot = entry.getLongKey();
            if (nearby(slot, center)) approached++;
            else if (tick - entry.getIntValue() >= MAX_TICKS) expired++;
            else continue;
            it.remove();
            forget.accept(slot);
        }
    }
}
