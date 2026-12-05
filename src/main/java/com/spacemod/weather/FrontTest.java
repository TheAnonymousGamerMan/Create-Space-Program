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
 * /spacemod test weather fronts: the checks in FrontChecks (forced fronts of each kind, 5 free
 * weather days, squall-line conditions, circulation by hemisphere, continuity across cube edges),
 * run in the background on copies of this planet's weather; and, live, a cold front laid through
 * you in the real weather: after 4 steps it must still be there (it survived the background
 * steps), have aged, and have cooled its cold side against its warm side. It is removed after.
 */
public final class FrontTest {
    private FrontTest() {}

    private static final class Run {
        CommandSourceStack src;
        Weather w;
        ServerPlayer player;
        CompletableFuture<FrontChecks.Report> checks;
        long started;
        int frontId, startSteps, ticks;
        double before;
        String live;
        boolean liveDone;
        final List<String> problems = new ArrayList<>();
    }

    private static Run run;

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("weather").then(Commands.literal("fronts").executes(FrontTest::start)))));
    }

    private static int start(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        if (run != null) { src.sendFailure(Component.literal("A fronts test is already running.")); return 0; }
        Weather w = Weather.of(p.level());
        if (w == null || w.statics == null) { src.sendFailure(Component.literal("No running weather here (not a planet with air, or still starting).")); return 0; }
        Run r = new Run();
        r.src = src; r.w = w; r.player = p;
        r.started = System.currentTimeMillis();
        V3 d = WeatherLocal.direction(w.planet, p.getX(), p.getZ());
        // the background checks, on a copy (the live state and its random numbers are untouched)
        WeatherSim.State copy = w.state.copy();
        copy.forced.clear();
        WeatherSim.Statics st = w.statics;
        WeatherSim.Params prm = Weather.params(true);
        long now = w.level.getGameTime();
        double[][] suns = new double[1201][];
        for (int i = 0; i <= 1200; i++) suns[i] = w.sun(now + i * 100L); // the Sun every 0.1 weather hours, worked out here (server thread)
        r.checks = CompletableFuture.supplyAsync(() -> FrontChecks.run(w.grid, st, copy, prm, h -> suns[Math.max(0, Math.min(1200, (int) Math.round(h * 10)))], d),
                command -> { Thread t = new Thread(command, "spacemod fronts test"); t.setDaemon(true); t.setPriority(Thread.MIN_PRIORITY); t.start(); });
        // live: a cold front through the player
        double u = WeatherSim.steering(prm);
        int[] id = new int[1];
        w.edit(s -> {
            if (id[0] == 0) id[0] = s.nextId;
            s.nextId = Math.max(s.nextId, id[0] + 1);
            s.freeFronts.add(Fronts.free(Fronts.COLD, d, 270, 0.5, 10, 3, id[0], u));
        });
        r.frontId = id[0];
        r.before = across(w, id[0]);
        r.startSteps = w.stepsDone;
        if (w.frozen) w.manualSteps += 4;
        run = r;
        say(src, "Fronts test: checking on copies of this planet's weather in the background (about half a minute), and a cold front laid through you in the real weather for 4 steps...");
        return 1;
    }

    /** Warm side minus cold side (deg C), two widths out from the live front, along its inner points; NaN if it's gone. */
    private static double across(Weather w, int id) {
        Fronts.Front f = null;
        for (Fronts.Front x : w.state.freeFronts) if (x.id == id) f = x;
        if (f == null) return Double.NaN;
        double[] t = FrontChecks.toD(w.state.t);
        double sum = 0; int m = 0;
        for (int i = 1; i < f.count() - 1; i++) {
            V3 p = f.point(i);
            double[] d = Fronts.distance(f, p);
            V3 nn = new V3(d[2], d[3], d[4]);
            double a = 2 * Fronts.WIDTH;
            sum += w.grid.sample(t, p.scale(Math.cos(a)).add(nn.scale(-Math.sin(a))).normalize()) - w.grid.sample(t, p.scale(Math.cos(a)).add(nn.scale(Math.sin(a))).normalize());
            m++;
        }
        return sum / m;
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        Run r = run;
        if (r == null) return;
        r.ticks++;
        if (!r.liveDone && (r.w.stepsDone - r.startSteps >= 4 || r.ticks > 1200)) {
            r.liveDone = true;
            Fronts.Front f = null;
            if (r.w.state != null) for (Fronts.Front x : r.w.state.freeFronts) if (x.id == r.frontId) f = x;
            int steps = r.w.stepsDone - r.startSteps;
            if (f == null) {
                r.live = String.format("  6. live: the cold front laid through you was gone after %d step(s)", steps);
                r.problems.add("the live cold front didn't survive the weather's steps");
            } else {
                double after = across(r.w, r.frontId);
                r.live = String.format("  6. live: after %d step(s) the cold front through you is still there, aged %.1f h (from 1.0); warm side minus cold side %.1f C before, %.1f C after (%+.1f)",
                        steps, f.age, r.before, after, after - r.before);
                if (steps < 4) r.problems.add("the live weather didn't step (" + steps + " of 4 steps in a minute)");
                if (f.age < 1.15) r.problems.add("the live front didn't age");
                if (!(after - r.before > 0.5)) r.problems.add("the live front didn't cool its cold side against its warm side");
            }
            int id = r.frontId;
            r.w.edit(s -> s.freeFronts.removeIf(x -> x.id == id));
        }
        if (r.liveDone && r.checks.isDone()) {
            run = null;
            FrontChecks.Report rep;
            try {
                rep = r.checks.get();
            } catch (Exception e) {
                SpaceMod.LOGGER.error("[weather] fronts test failed", e);
                say(r.src, "Fronts test: the background checks crashed (" + e + "); see the log.");
                return;
            }
            for (String l : rep.lines) say(r.src, l);
            say(r.src, r.live);
            List<String> all = new ArrayList<>(rep.problems);
            all.addAll(r.problems);
            String verdict = all.isEmpty() ? "Fronts test PASSED" : "Fronts test found problems: " + String.join("; ", all);
            say(r.src, verdict + String.format(" (%.0f s)", (System.currentTimeMillis() - r.started) / 1000.0));
            for (String l : rep.lines) SpaceMod.LOGGER.info("[weather test fronts] {}", l);
            SpaceMod.LOGGER.info("[weather test fronts] {}", r.live);
            SpaceMod.LOGGER.info("[weather test fronts] {}", verdict);
        }
    }

    private static void say(CommandSourceStack src, String s) {
        src.sendSystemMessage(Component.literal(s));
    }
}
