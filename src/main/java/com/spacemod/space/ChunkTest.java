package com.spacemod.space;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.spacemod.SpaceMod;
import com.spacemod.planet.Atlas;
import com.spacemod.planet.CubeSphere.Face;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * /spacemod test chunks [speed] [altitude]: can the server keep chunks ready under a craft flying
 * low over the planet at orbital speed?
 *
 * A simulated player (TestBots) flies a straight line across the cube face you are on, in the
 * direction you look, from 32 blocks inside one side of the face to 32 inside the other, at the
 * given speed (default: circular orbital speed at the given altitude, default 300 m), at that
 * height. Each tick, every chunk within 6 chunks of it (well inside the 8-chunk view, so it should
 * have been loaded while still further out) must be loaded on the server; one that isn't is a
 * hole. Recorded each second: holes, chunks newly generated (not on disk yet) and loaded from
 * disk, chunks waiting to be unloaded, the server tick time. PASSED with no hole after the first
 * 3 s and the server tick averaging under 50 ms. The bot is removed at the end. The client side
 * (drawing what arrives) is reported by the [chunks] client lines while you fly yourself.
 */
public final class ChunkTest {
    private ChunkTest() {}

    private static final int INNER = 6, WARMUP_TICKS = 60;

    private static final class Run {
        CommandSourceStack src;
        ServerLevel level;
        ServerPlayer bot;
        Vec3 from, dir;
        double speed, length, y, done;
        int tick;
        int holesNow, holeTicks, worstHoles, generated, fromDisk, secGenerated, secDisk, secHoles;
        long tickNanosSum, secTickNanos, worstTickNanos;
        int secTicks;
        long tickStart;
        final List<String> problems = new ArrayList<>();
    }

    private static Run run;

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("test").requires(s -> s.hasPermission(2))
                .then(Commands.literal("chunks").executes(c -> start(c.getSource(), -1, 300))
                        .then(Commands.argument("speed", DoubleArgumentType.doubleArg(5, 2000))
                                .executes(c -> start(c.getSource(), DoubleArgumentType.getDouble(c, "speed"), 300))
                                .then(Commands.argument("altitude", DoubleArgumentType.doubleArg(0, 2000))
                                        .executes(c -> start(c.getSource(), DoubleArgumentType.getDouble(c, "speed"), DoubleArgumentType.getDouble(c, "altitude"))))))));
    }

    private static int start(CommandSourceStack src, double speed, double altitude) {
        if (run != null) { src.sendFailure(Component.literal("A chunk test is already running.")); return 0; }
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        ServerLevel level = p.serverLevel();
        Planet planet = Planets.round(level.dimension());
        if (planet == null) { src.sendFailure(Component.literal("Stand on a round planet first.")); return 0; }
        if (speed <= 0) {
            var body = com.spacemod.orbit.Celestial.bodyOf(level.dimension());
            speed = body == null ? 100 : Math.sqrt(body.mu / (planet.radius() + altitude));
        }
        Atlas atlas = Atlas.of(planet.circumference());
        Face face = null;
        for (Face f : Face.values()) if (atlas.contains(f, atlas.toHomeX(f, p.getX()), p.getZ())) { face = f; break; }
        if (face == null) { src.sendFailure(Component.literal("You're not on a face (in the unused land beside an edge?).")); return 0; }
        // the line through you along your look, clipped to the face (32 blocks in)
        double yaw = Math.toRadians(p.getYRot());
        Vec3 dir = new Vec3(-Math.sin(yaw), 0, Math.cos(yaw));
        double hx = atlas.toHomeX(face, p.getX()), hz = p.getZ();
        double back = 0, fwd = 0;
        while (atlas.depth(face, hx - dir.x * (back + 8), hz - dir.z * (back + 8)) > 32 && atlas.contains(face, hx - dir.x * (back + 8), hz - dir.z * (back + 8))) back += 8;
        while (atlas.depth(face, hx + dir.x * (fwd + 8), hz + dir.z * (fwd + 8)) > 32 && atlas.contains(face, hx + dir.x * (fwd + 8), hz + dir.z * (fwd + 8))) fwd += 8;
        double length = back + fwd;
        if (length < speed * 5) {
            src.sendFailure(Component.literal(String.format("Only %.0f blocks of this face lie along your look (%.1f s at %.0f m/s): face along the face's middle and try again.",
                    length, length / speed, speed)));
            return 0;
        }
        double y = level.getSeaLevel() + altitude;
        Vec3 from = new Vec3(p.getX() - dir.x * back, y, p.getZ() - dir.z * back);
        // a running start: the flyer appears already moving (AheadGen sees its speed from the first second)
        ServerPlayer bot = TestBots.spawn(level, "ChunkBot", from, false);
        if (bot == null) { src.sendFailure(Component.literal("Couldn't make the test player.")); return 0; }
        bot.setNoGravity(true);
        Run r = new Run();
        r.src = src;
        r.level = level;
        r.bot = bot;
        r.from = from;
        r.dir = dir;
        r.speed = speed;
        r.length = length;
        r.y = y;
        run = r;
        say(r, String.format("Chunk test: a simulated player flies %.0f blocks across face %s at %.0f m/s (%.1f chunks a second), %.0f m up, for %.1f s.",
                length, face, speed, speed / 16, altitude, length / speed));
        return 1;
    }

    @SubscribeEvent
    public static void onChunkLoad(ChunkEvent.Load event) {
        Run r = run;
        if (r == null || event.getLevel() != r.level) return;
        if (event.isNewChunk()) { r.generated++; r.secGenerated++; }
        else { r.fromDisk++; r.secDisk++; }
    }

    @SubscribeEvent
    public static void onTickPre(ServerTickEvent.Pre event) {
        if (run != null) run.tickStart = System.nanoTime();
    }

    @SubscribeEvent
    public static void onTickPost(ServerTickEvent.Post event) {
        Run r = run;
        if (r == null) return;
        long ns = System.nanoTime() - r.tickStart;
        if (r.tick > 0) { // the command's own tick doesn't count
            r.tickNanosSum += ns;
            r.secTickNanos += ns;
            r.secTicks++;
            r.worstTickNanos = Math.max(r.worstTickNanos, ns);
        }
        if (r.bot.isRemoved() || r.bot.level() != r.level) { finish(event.getServer(), r, "the test player left the level"); return; }
        // move along the line
        r.done = Math.min(r.length, r.done + r.speed / 20.0);
        Vec3 at = r.from.add(r.dir.scale(r.done));
        r.bot.teleportTo(r.level, at.x, r.y, at.z, 0, 0);
        r.bot.setDeltaMovement(r.dir.scale(r.speed / 20.0));
        // holes: chunks near the bot not loaded
        ChunkPos c = new ChunkPos(r.bot.blockPosition());
        int holes = 0;
        for (int dx = -INNER; dx <= INNER; dx++)
            for (int dz = -INNER; dz <= INNER; dz++)
                if (dx * dx + dz * dz <= INNER * INNER && r.level.getChunkSource().getChunkNow(c.x + dx, c.z + dz) == null) holes++;
        if (r.tick >= WARMUP_TICKS) {
            r.secHoles = Math.max(r.secHoles, holes);
            r.worstHoles = Math.max(r.worstHoles, holes);
            if (holes > 0) r.holeTicks++;
        }
        r.tick++;
        if (r.tick % 20 == 0) {
            say(r, String.format("  %2d s: %3.0f%% along | holes near it: %d | generated %d, from disk %d | waiting to unload %s | tick %.1f ms | %s",
                    r.tick / 20, 100 * r.done / r.length, r.secHoles, r.secGenerated, r.secDisk, unloadQueue(r.level),
                    r.secTicks == 0 ? 0.0 : r.secTickNanos / 1e6 / r.secTicks, com.spacemod.planet.AheadGen.status()));
            r.secHoles = r.secGenerated = r.secDisk = 0;
            r.secTickNanos = 0;
            r.secTicks = 0;
        }
        if (r.done >= r.length) finish(event.getServer(), r, null);
    }

    private static String unloadQueue(ServerLevel level) {
        try {
            var cm = level.getChunkSource().chunkMap;
            java.lang.reflect.Field f = net.minecraft.server.level.ChunkMap.class.getDeclaredField("toDrop");
            f.setAccessible(true);
            Object o = f.get(cm);
            return o instanceof it.unimi.dsi.fastutil.longs.LongSet s ? String.valueOf(s.size()) : "?";
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "?";
        }
    }

    private static void finish(MinecraftServer server, Run r, String abort) {
        run = null;
        TestBots.remove(r.bot);
        if (abort != null) { say(r, "Chunk test stopped: " + abort); return; }
        int ticks = Math.max(1, r.tick - 1);
        double avg = r.tickNanosSum / 1e6 / ticks;
        say(r, String.format("  in all: %d chunks generated, %d from disk; server tick %.1f ms on average, %.1f ms worst; holes near it in %d of %d ticks (at most %d at once)",
                r.generated, r.fromDisk, avg, r.worstTickNanos / 1e6, r.holeTicks, Math.max(0, r.tick - WARMUP_TICKS), r.worstHoles));
        if (r.holeTicks > 0) r.problems.add(String.format("chunks within %d of the craft weren't loaded in %d ticks (at most %d at once)%s",
                INNER, r.holeTicks, r.worstHoles, r.generated > r.fromDisk ? ": most chunks had to be generated (the planet isn't pregenerated here, /spacemod pregen status)" : ""));
        if (avg > 50) r.problems.add(String.format("the server tick averaged %.1f ms (over 50 ms: the server falls behind)", avg));
        if (r.problems.isEmpty()) say(r, "Chunk test PASSED.");
        else {
            say(r, "Chunk test: " + r.problems.size() + " problem(s):");
            for (String s : r.problems) say(r, "  - " + s);
        }
    }

    /** Stopped by /spacemod test stop. */
    public static boolean stop() {
        Run r = run;
        if (r == null) return false;
        run = null;
        TestBots.remove(r.bot);
        return true;
    }

    private static void say(Run r, String s) {
        r.src.sendSystemMessage(Component.literal(s));
        SpaceMod.LOGGER.info("[chunk test] {}", s);
    }
}
