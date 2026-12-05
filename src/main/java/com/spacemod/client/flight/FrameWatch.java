package com.spacemod.client.flight;

import com.spacemod.SpaceMod;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Diagnostics for stutter while flying: every 5 s while the player is riding something (and at
 * least one frame took over 50 ms), one "[frames]" line: slow frames, the worst one, average fps,
 * how many chunks the client received and dropped in that window, and the chunk-section render
 * queue. Tells chunk loading / meshing stutter apart from other causes.
 */
public final class FrameWatch {
    private FrameWatch() {}

    private static long last;
    private static long windowStart;
    private static int frames, slow;
    private static double worstMs;
    private static int chunksAtStart = -1;
    private static int maxChunks, minChunks;

    public static void init() {
        NeoForge.EVENT_BUS.addListener(RenderFrameEvent.Pre.class, e -> onFrame());
    }

    private static void onFrame() {
        Minecraft mc = Minecraft.getInstance();
        long now = System.nanoTime();
        if (mc.level == null || mc.player == null || mc.isPaused()) {
            last = 0;
            windowStart = 0;
            return;
        }
        int chunks = mc.level.getChunkSource().getLoadedChunksCount();
        if (last != 0) {
            double ms = (now - last) / 1e6;
            frames++;
            if (ms > 50) slow++;
            worstMs = Math.max(worstMs, ms);
            maxChunks = Math.max(maxChunks, chunks);
            minChunks = Math.min(minChunks, chunks);
        }
        last = now;
        if (windowStart == 0) {
            windowStart = now;
            chunksAtStart = chunks;
            maxChunks = minChunks = chunks;
            return;
        }
        double secs = (now - windowStart) / 1e9;
        if (secs < 5) return;
        if (slow > 0 && mc.player.isPassenger() && com.spacemod.client.globe.GlobeConfig.DIAGNOSTIC_LOGS.get()) {
            SpaceMod.LOGGER.info("[frames] last {} s riding: {} frames over 50 ms (worst {} ms), {} fps average | client chunks {} -> {} (low {}, high {}) | render distance {} | sections: {}",
                    String.format("%.0f", secs), slow, String.format("%.0f", worstMs), String.format("%.0f", frames / secs),
                    chunksAtStart, chunks, minChunks, maxChunks, mc.options.getEffectiveRenderDistance(),
                    mc.levelRenderer.getSectionStatistics());
        }
        windowStart = now;
        frames = slow = 0;
        worstMs = 0;
        chunksAtStart = chunks;
        maxChunks = minChunks = chunks;
    }
}
