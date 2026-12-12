package com.spacemod.space;

import com.spacemod.SpaceMod;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.SolarSystem;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicBoolean;

/** The planner's parallel streams share this pool, leaving capacity for the game. */
final class TrajectoryTest {
    private TrajectoryTest() {}

    private static final ForkJoinPool POOL = new ForkJoinPool(
            Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 1, 8));
    private static final AtomicBoolean BUSY = new AtomicBoolean();

    interface Check {
        void run(SolarSystem system, double time, List<String> lines, List<String> problems);
    }

    static int start(CommandSourceStack src, String tag, String title, Check check) {
        var server = src.getServer();
        var system = Celestial.system();
        double time = server.overworld().getGameTime() / 20.0;
        if (!BUSY.compareAndSet(false, true)) {
            src.sendFailure(Component.literal("A trajectory test is already running. Wait for its result."));
            return 0;
        }
        var player = src.getEntity() instanceof ServerPlayer p ? p : null;
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        src.sendSuccess(() -> Component.literal(title + " running in the background..."), false);
        CompletableFuture.runAsync(() -> check.run(system, time, lines, problems), POOL)
                .whenComplete((unused, error) -> {
                    BUSY.set(false);
                    if (error != null) {
                        problems.add("the test crashed: " + error);
                        SpaceMod.LOGGER.error("[{}] test crashed", tag, error);
                    }
                    lines.add(title + (problems.isEmpty() ? " PASSED" : " found problems: " + String.join("; ", problems)));
                    for (String line : lines) SpaceMod.LOGGER.info("[{}] {}", tag, line);
                    if (!server.isRunning()) return;
                    server.execute(() -> {
                        if (player != null && server.getPlayerList().getPlayer(player.getUUID()) != player) return;
                        for (String line : lines) src.sendSuccess(() -> Component.literal(line), false);
                    });
                });
        return 1;
    }
}
