package com.spacemod.client;

import com.spacemod.SpaceMod;
import com.spacemod.planet.Planets;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Client half of ChunkBoost's report: every 5 s while the player moves faster than 30 m/s over a
 * round planet, how many chunks within render distance the client has, and the world renderer's
 * own section numbers (as on F3: sections drawn / total, and the build queue).
 */
public final class ChunkWatchClient {
    private ChunkWatchClient() {}

    private static Vec3 last;
    private static double speed;
    private static long ticks;

    public static void init() {
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, e -> tick());
    }

    private static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) { last = null; return; }
        ticks++;
        if (ticks % 20 == 0) {
            Vec3 at = mc.player.position();
            double v = last == null ? 0 : at.distanceTo(last);
            speed = v > 2000 ? 0 : v;
            last = at;
        }
        if (ticks % 100 != 50 || speed <= 30 || Planets.round(mc.level.dimension()) == null) return;
        try {
            int rd = mc.options.getEffectiveRenderDistance();
            int cx = mc.player.chunkPosition().x, cz = mc.player.chunkPosition().z;
            int in = 0, have = 0;
            for (int x = -rd; x <= rd; x++) for (int z = -rd; z <= rd; z++) {
                if (x * x + z * z > rd * rd) continue;
                in++;
                if (mc.level.getChunkSource().hasChunk(cx + x, cz + z)) have++;
            }
            SpaceMod.LOGGER.info("[chunks] client: {} m/s, render distance {}: has {} of {} chunks around it | {} | fps {}",
                    Math.round(speed), rd, have, in, mc.levelRenderer.getSectionStatistics(), mc.getFps());
        } catch (RuntimeException ex) {
            SpaceMod.LOGGER.info("[chunks] client report failed: {}", ex.toString());
        }
    }
}
