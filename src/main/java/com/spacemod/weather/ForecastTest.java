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
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * /spacemod test weather forecast (W4):
 * <ol>
 * <li>-3. ForecastChecks on copies in the background: the live state and its random numbers
 *     untouched, the forecast's own repeatable random stream, frame labels, and skill against the
 *     live run continued on a copy (and against assuming nothing changes);</li>
 * <li>4. the live forecast: issued within the last FORECAST_EVERY weather hours (plus the time to
 *     make one), its frames at issue + lead;</li>
 * <li>5. your game: asks for the forecast as the radar does, and must hold the server's (issue
 *     hour, frames) and read the same +1 h rain and temperature at you;</li>
 * <li>6. verification: once the live weather reaches the forecast's +1 h, the forecast is scored
 *     against what actually happened (rain correlation at least 0.5, temperature within 2 C on
 *     average).</li>
 * </ol>
 */
public final class ForecastTest {
    private ForecastTest() {}

    private static final class Run {
        CommandSourceStack src;
        Weather w;
        ServerPlayer player;
        V3 at;
        CompletableFuture<Object[]> checks;
        Forecaster.Forecast verify;
        long started;
        int token, ticks, probeTick = -1;
        boolean checksSaid, probeSaid, verifyDone;
        WeatherNet.ForecastReport answer;
        final List<String> problems = new ArrayList<>();
    }

    private static Run run;

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("weather").then(Commands.literal("forecast").executes(ForecastTest::start)))));
    }

    private static int start(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        if (run != null) { src.sendFailure(Component.literal("A forecast test is already running.")); return 0; }
        Weather w = Weather.of(p.level());
        if (w == null || w.statics == null) { src.sendFailure(Component.literal("No running weather here (not a planet with air, or still starting).")); return 0; }
        Run r = new Run();
        r.src = src; r.w = w; r.player = p;
        r.started = System.currentTimeMillis();
        r.at = WeatherLocal.direction(w.planet, p.getX(), p.getZ());
        WeatherSim.State copy = w.state.copy();
        WeatherSim.Statics st = w.statics;
        WeatherSim.Params prm = Weather.params(true);
        long now = w.level.getGameTime();
        double[][] suns = new double[241][];
        for (int i = 0; i <= 240; i++) suns[i] = w.sun(now + i * 100L);
        r.checks = CompletableFuture.supplyAsync(() -> {
            List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
            ForecastChecks.run(w.grid, st, copy, prm, h -> suns[Math.max(0, Math.min(240, (int) Math.round(h * 10)))], lines, problems);
            return new Object[]{lines, problems};
        }, command -> { Thread t = new Thread(command, "spacemod forecast test"); t.setDaemon(true); t.setPriority(Thread.MIN_PRIORITY); t.start(); });
        if (w.frozen) w.manualSteps += 12;
        run = r;
        say(src, "Weather forecast test: checking on copies in the background (about 20 s), and waiting for a live forecast to come true (up to about a weather hour, 50 real seconds)...");
        return 1;
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        Run r = run;
        if (r == null) return;
        r.ticks++;
        Weather w = r.w;
        // 1-3
        if (!r.checksSaid && r.checks.isDone()) {
            r.checksSaid = true;
            try {
                Object[] out = r.checks.get();
                @SuppressWarnings("unchecked") List<String> lines = (List<String>) out[0];
                @SuppressWarnings("unchecked") List<String> problems = (List<String>) out[1];
                for (String l : lines) say(r.src, l);
                r.problems.addAll(problems);
            } catch (Exception e) {
                SpaceMod.LOGGER.error("[weather] forecast checks failed", e);
                r.problems.add("the background checks crashed (" + e + ")");
            }
        }
        // 4-5: the live forecast, once there is one
        Forecaster.Forecast f = w.forecast;
        if (r.probeTick < 0 && f != null && w.forecastPacket != null) {
            double age = w.state.time - f.issueTime();
            boolean labels = f.frames().size() == Forecaster.LEADS.length;
            for (Forecaster.Frame fr : f.frames()) labels &= Math.abs(fr.time() - (f.issueTime() + fr.lead())) < 1e-9;
            say(r.src, String.format("  4. live forecast: issued at weather hour %.1f (now %.1f, %.1f h ago = %.1f real min), %d frames at +%s h valid at issue + lead: %s; made in %.0f ms; %d made since loading",
                    f.issueTime(), w.state.time, age, age * 50 / 60, f.frames().size(), ForecastChecks.leads(), labels ? "yes" : "NO", f.makeMs(), w.forecastsMade));
            if (!labels) r.problems.add("the live forecast's frames aren't at issue + lead");
            if (age > WeatherConfig.FORECAST_EVERY.get() + 0.5) r.problems.add(String.format("the live forecast is %.1f weather hours old", age));
            if (age < -1e-6) r.problems.add("the live forecast is issued in the future");
            r.verify = f;
            // 5. your game: as the radar asks
            PacketDistributor.sendToPlayer(r.player, w.forecastPacket);
            r.token = (int) (Math.random() * 1e9);
            PacketDistributor.sendToPlayer(r.player, new WeatherNet.ForecastProbe(r.token, r.at.x(), r.at.y(), r.at.z()));
            r.probeTick = r.ticks;
        }
        if (r.probeTick >= 0 && !r.probeSaid && (r.answer != null || r.ticks - r.probeTick > 200)) {
            r.probeSaid = true;
            if (r.answer == null) {
                say(r.src, "  5. your game: no answer within 10 s");
                r.problems.add("your game didn't answer about its forecast");
            } else {
                WeatherNet.ForecastReport a = r.answer;
                Forecaster.Frame one = r.verify.at(1);
                double[] inten = new double[w.grid.cells];
                for (int k = 0; k < inten.length; k++) inten[k] = WeatherSim.intensity(one.state().precip[k]);
                double rain = w.grid.sample(inten, r.at);
                double temp = w.grid.sample(StormTracker.toD(one.state().t), r.at);
                say(r.src, String.format("  5. your game holds the forecast issued at weather hour %.1f (server %.1f), %d frames; its +1 h at you: rain %.0f%%, %.1f C (server %.0f%%, %.1f C)",
                        a.issueTime(), r.verify.issueTime(), a.frames(), a.rain1() * 100, a.temp1(), rain * 100, temp));
                if (Math.abs(a.issueTime() - r.verify.issueTime()) > 1e-6 || a.frames() != r.verify.frames().size())
                    r.problems.add("your game's forecast isn't the server's");
                if (Math.abs(a.rain1() - rain) > 0.03 || Math.abs(a.temp1() - temp) > 0.6)
                    r.problems.add("your game reads the forecast differently from the server");
            }
        }
        // 6. verification against what happened
        if (r.verify != null && !r.verifyDone && w.state.time >= r.verify.issueTime() + 1 - 0.05) {
            r.verifyDone = true;
            Forecaster.Frame one = r.verify.at(1);
            Forecaster.Score sc = Forecaster.score(w.grid, one.state(), w.state);
            say(r.src, String.format("  6. the +1 h forecast against what happened (weather hour %.1f): rain correlation %.2f, rain caught where it rained %.0f%%, temperature off by %.1f C, pressure by %.1f hPa on average",
                    w.state.time, sc.rainCorr(), sc.rainHits() * 100, sc.tempErr(), sc.presErr()));
            if (sc.rainCorr() < 0.5) r.problems.add(String.format("the live +1 h rain forecast correlated only %.2f", sc.rainCorr()));
            if (sc.tempErr() > 2) r.problems.add(String.format("the live +1 h temperatures were off by %.1f C", sc.tempErr()));
        }
        boolean timedOut = r.ticks > 20 * 180;
        if ((r.checksSaid && r.probeSaid && r.verifyDone) || timedOut) {
            run = null;
            if (!r.checksSaid) r.problems.add("the background checks didn't finish");
            if (r.verify == null) r.problems.add("no live forecast was issued (weather frozen? /spacemod weather resume)");
            else if (!r.verifyDone) r.problems.add("the live weather didn't reach the forecast's +1 h in 3 minutes");
            String verdict = r.problems.isEmpty() ? "Weather forecast test PASSED" : "Weather forecast test found problems: " + String.join("; ", r.problems);
            say(r.src, verdict + String.format(" (%.0f s)", (System.currentTimeMillis() - r.started) / 1000.0));
        }
    }

    static void report(ServerPlayer sp, WeatherNet.ForecastReport a) {
        Run r = run;
        if (r != null && r.player == sp && a.token() == r.token) r.answer = a;
    }

    private static void say(CommandSourceStack src, String s) {
        src.sendSystemMessage(Component.literal(s));
        SpaceMod.LOGGER.info("[weather test forecast] {}", s);
    }
}
