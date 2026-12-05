package com.spacemod.client.space;

import com.spacemod.SpaceMod;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Where the client's main thread spends a hand-off (diagnostics, Nov 28): the held frame lasted
 * 630-670 ms going up and ~280 ms coming down, all of it before our readiness check first ran,
 * i.e. inside Minecraft's dimension change. From Commit until the reveal, a background thread
 * samples the render thread's stack every 20 ms; the reveal logs the most common frames.
 */
final class FreezeSampler {
    private FreezeSampler() {}

    private static volatile Thread target;
    private static volatile boolean running;
    private static final Map<String, Integer> COUNTS = new HashMap<>();
    private static int samples;

    static void start() {
        target = Thread.currentThread(); // called on the render thread
        synchronized (COUNTS) {
            COUNTS.clear();
            samples = 0;
        }
        running = true;
        Thread t = new Thread(() -> {
            while (running) {
                Thread tt = target;
                if (tt != null) record(tt.getStackTrace());
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "spacemod-handoff-sampler");
        t.setDaemon(true);
        t.start();
    }

    /** The deepest frames that belong to the game or a mod (skip JDK/LWJGL internals): a short path. */
    private static void record(StackTraceElement[] st) {
        StringBuilder key = new StringBuilder();
        int taken = 0;
        for (StackTraceElement e : st) {
            String c = e.getClassName();
            if (c.startsWith("java.") || c.startsWith("jdk.") || c.startsWith("sun.") || c.startsWith("org.lwjgl")) continue;
            if (taken > 0) key.append(" < ");
            key.append(c.substring(c.lastIndexOf('.') + 1)).append('.').append(e.getMethodName());
            if (++taken == 4) break;
        }
        synchronized (COUNTS) {
            COUNTS.merge(key.toString(), 1, Integer::sum);
            samples++;
        }
    }

    static void stopAndLog(int id) {
        running = false;
        List<Map.Entry<String, Integer>> top;
        int n;
        synchronized (COUNTS) {
            n = samples;
            top = COUNTS.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(8).collect(Collectors.toList());
        }
        SpaceMod.LOGGER.info("[hand-off] #{} main thread during the move ({} samples, 20 ms apart):", id, n);
        for (Map.Entry<String, Integer> e : top) {
            SpaceMod.LOGGER.info("[hand-off]   {} ms  {}", e.getValue() * 20, e.getKey());
        }
    }
}
