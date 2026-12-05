package com.spacemod.weather;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.SpaceMod;
import com.spacemod.planet.CubeSphere.V3;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * /spacemod test weather thunderstorms: thunderstorms need lift, instability and moisture, all
 * three (StormIngredients, on made-up air and on a copy of a day of this planet's weather, in the
 * background), plus the three ingredients where you stand now.
 */
public final class ThunderTest {
    private ThunderTest() {}

    private static CompletableFuture<Object[]> job;
    private static CommandSourceStack src;

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("weather").then(Commands.literal("thunderstorms").executes(ThunderTest::start)))));
    }

    private static int start(CommandContext<CommandSourceStack> c) {
        CommandSourceStack s = c.getSource();
        ServerPlayer p = s.getPlayer();
        if (p == null) { s.sendFailure(Component.literal("Run this as a player.")); return 0; }
        if (job != null) { s.sendFailure(Component.literal("A thunderstorm test is already running.")); return 0; }
        Weather w = Weather.of(p.level());
        if (w == null || w.statics == null) { s.sendFailure(Component.literal("No running weather here (not a planet with air, or still starting).")); return 0; }
        src = s;
        // where you stand: the three ingredients now
        V3 d = WeatherLocal.direction(w.planet, p.getX(), p.getZ());
        int k = w.grid.cellOf(d);
        WeatherSim.State st = w.state;
        double sinDec = w.sun(w.level.getGameTime())[1];
        double clim = WeatherSim.climate(w.grid, w.statics, Weather.params(true), k, sinDec);
        double td = WeatherSim.dewpoint(st.q[k]), rh = st.q[k] / WeatherSim.saturation(st.t[k]);
        say(s, String.format("Thunderstorm test: here now air %.1f C (usual %.1f C), dewpoint %.1f C, humidity %.0f%%, pressure %+.1f hPa, thunder %.0f%%, rain %.0f%%; checking on made-up air and a copy of a day in the background...",
                st.t[k], clim, td, rh * 100, st.p[k], st.thunder[k] * 100, WeatherSim.intensity(st.precip[k]) * 100));
        WeatherSim.State copy = st.copy();
        WeatherSim.Statics sts = w.statics;
        WeatherSim.Params prm = Weather.params(true);
        long now = w.level.getGameTime();
        double[][] suns = new double[241][];
        for (int i = 0; i <= 240; i++) suns[i] = w.sun(now + i * 100L);
        job = CompletableFuture.supplyAsync(() -> {
            List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
            StormIngredients.run(w.grid, sts, copy, prm, h -> suns[Math.max(0, Math.min(240, (int) Math.round(h * 10)))], lines, problems);
            return new Object[]{lines, problems};
        }, command -> { Thread t = new Thread(command, "spacemod thunderstorm test"); t.setDaemon(true); t.setPriority(Thread.MIN_PRIORITY); t.start(); });
        return 1;
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        if (job == null || !job.isDone()) return;
        CompletableFuture<Object[]> j = job;
        job = null;
        try {
            Object[] out = j.get();
            @SuppressWarnings("unchecked") List<String> lines = (List<String>) out[0];
            @SuppressWarnings("unchecked") List<String> problems = (List<String>) out[1];
            for (String l : lines) say(src, l);
            say(src, problems.isEmpty() ? "Thunderstorm test PASSED" : "Thunderstorm test found problems: " + String.join("; ", problems));
        } catch (Exception e) {
            SpaceMod.LOGGER.error("[weather] thunderstorm test failed", e);
            say(src, "Thunderstorm test: the background checks crashed (" + e + ")");
        }
    }

    private static void say(CommandSourceStack s, String m) {
        s.sendSystemMessage(Component.literal(m));
        SpaceMod.LOGGER.info("[weather test thunderstorms] {}", m);
    }
}
