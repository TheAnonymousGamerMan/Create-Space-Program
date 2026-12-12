package com.spacemod.flight;

import com.spacemod.SpaceMod;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Diagnostics for stutter while flying: server tick times and how much the players' chunk views
 * were rebuilt. Every 5 s with a slow tick (over 50 ms) or a big view change, one "[ticks]" line:
 * slow ticks, the worst, average tick time, and view rebuilds (chunks forgotten / re-sent / newly
 * sent to clients). Lets server stalls and chunk-resend floods be told apart from client stutter.
 */
public final class TickWatch {
    private TickWatch() {}

    private static long tickStart;
    public static double elapsedMs() {
        return tickStart == 0 ? 0 : (System.nanoTime() - tickStart) / 1e6;
    }

    private static int ticks, slow;
    private static double worstMs, sumMs;
    public static int viewRebuilds, chunksForgotten, chunksResent, chunksNew, biggestRebuild;
    private static final java.util.Map<String, Integer> REASONS = new java.util.TreeMap<>();

    public static void reason(String why) {
        String k = why.startsWith("chart ") ? "chart changed" : why.startsWith("view distance") ? "view distance" : why;
        REASONS.merge(k, 1, Integer::sum);
    }

    @SubscribeEvent
    public static void onPre(ServerTickEvent.Pre event) {
        tickStart = System.nanoTime();
    }

    @SubscribeEvent
    public static void onPost(ServerTickEvent.Post event) {
        if (!FlightConfig.DIAGNOSTICS.get()) return;
        double ms = (System.nanoTime() - tickStart) / 1e6;
        ticks++;
        sumMs += ms;
        if (ms > 50) slow++;
        worstMs = Math.max(worstMs, ms);
        if (ticks < 100) return;
        if (slow > 0 || biggestRebuild > 100) {
            SpaceMod.LOGGER.info("[ticks] last 5 s: {} ticks over 50 ms (worst {} ms, average {} ms) | {} view rebuilds: {} chunks forgotten, {} re-sent, {} new (biggest rebuild {})",
                    slow, String.format("%.0f", worstMs), String.format("%.1f", sumMs / ticks),
                    viewRebuilds, chunksForgotten, chunksResent, chunksNew, biggestRebuild);
            SpaceMod.LOGGER.info("[ticks] why the views were rebuilt: {}", REASONS);
        }
        ticks = slow = 0;
        worstMs = sumMs = 0;
        viewRebuilds = chunksForgotten = chunksResent = chunksNew = biggestRebuild = 0;
        REASONS.clear();
    }
}
