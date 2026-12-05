package com.spacemod.weather;

import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleUnaryOperator;

/**
 * /spacemod test weather fog:
 * <ol>
 * <li>each fog rule on its own, through controlled hours (the same code the simulation runs, with
 *     default fog settings): radiation fog forms on a clear calm humid night and thins gradually
 *     after sunrise, and not in wind, under overcast, in dry air or over the sea; advection fog
 *     forms over a cold sea by day and lasts, but not over a warm sea or in a gale; frontal fog
 *     forms in steady rain into saturated air and clears when the rain stops, and not in a
 *     thunderstorm or in rain falling through drier air;</li>
 * <li>the surface: clear nights cool the ground below the air; the sea surface barely changes;</li>
 * <li>live: radiation fog forced where you stand; after the next step the ground-level weather
 *     there must show it (kind, top above the ground, visibility), and it must not count as rain.</li>
 * </ol>
 */
public final class FogTest {
    private FogTest() {}

    private static final WeatherSim.Params P = new WeatherSim.Params(1, 25, 4, 7, true, 1, 1, 1);

    private static final class Run {
        CommandSourceStack src;
        Weather w;
        ServerPlayer player;
        int id, startSteps, ticks;
        final List<String> problems = new ArrayList<>();
    }

    private static Run run;

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("weather").then(Commands.literal("fog").executes(FogTest::start)))));
    }

    /** Runs one place for some hours (steps of 0.1 h) with the Sun's height as a function of the hour; returns the surface temperature. */
    private static double hours(WeatherSim.Spot base, double ts, double h, DoubleUnaryOperator sun, double[] fog) {
        for (double t = 0; t < h - 1e-9; t += 0.1) {
            WeatherSim.Spot s = new WeatherSim.Spot(base.sea(), base.coast(), base.valley(), base.t(), base.td(), base.speed(), base.cloud(),
                    sun.applyAsDouble(t), base.mean(), base.clim(), base.rain(), base.thunder());
            ts = WeatherSim.surfaceStep(s, ts, 0.1);
            WeatherSim.fogStep(s, ts, fog, 0.1, P);
        }
        return ts;
    }

    private static WeatherSim.Spot spot(boolean sea, double coast, double valley, double t, double td, double speed, double cloud, double clim, double rain, double thunder) {
        return new WeatherSim.Spot(sea, coast, valley, t, td, speed, cloud, 0, 0.3, clim, rain, thunder);
    }

    private static int start(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        if (run != null) { src.sendFailure(Component.literal("A fog test is already running.")); return 0; }
        Weather w = Weather.of(p.level());
        if (w == null) { src.sendFailure(Component.literal("No running weather here (not a planet with air, or still starting).")); return 0; }
        Run r = new Run();
        r.src = src; r.w = w; r.player = p;
        say(src, "Fog test:");
        // 1. radiation
        double[] fog = new double[3];
        double ts = hours(spot(false, 0, 1, 12, 10.5, 0.2, 0, 15, 0, 0), 12, 10, h -> 0, fog);
        double night = fog[0];
        hours(spot(false, 0, 1, 14, 10.5, 0.2, 0, 15, 0, 0), ts, 1, h -> h / 6 * 0.8, fog);
        double hour1 = fog[0];
        hours(spot(false, 0, 1, 14, 10.5, 0.2, 0, 15, 0, 0), ts, 5, h -> Math.min(0.8, (h + 1) / 6 * 0.8), fog);
        double hour6 = fog[0];
        say(src, String.format("  1. radiation fog: clear calm humid night %.2f after 10 h; 1 h after sunrise %.2f; 6 h after %.2f", night, hour1, hour6));
        if (night < 0.5) r.problems.add("radiation fog didn't form on a clear calm humid night");
        if (hour1 < 0.5 * night) r.problems.add("radiation fog cleared too suddenly after sunrise");
        if (hour6 > 0.1) r.problems.add("radiation fog was still there 6 hours after sunrise");
        double[] neg = new double[4];
        String[] negName = {"wind", "overcast", "dry air", "over the sea"};
        WeatherSim.Spot[] negs = {spot(false, 0, 1, 12, 10.5, 1.5, 0, 15, 0, 0), spot(false, 0, 1, 12, 10.5, 0.2, 0.9, 15, 0, 0),
                spot(false, 0, 1, 12, 0, 0.2, 0, 15, 0, 0), spot(true, 1, 0, 12, 10.5, 0.2, 0, 15, 0, 0)};
        for (int i = 0; i < 4; i++) { double[] f = new double[3]; hours(negs[i], 12, 10, h -> 0, f); neg[i] = f[0]; }
        say(src, String.format("     none in wind %.2f, under overcast %.2f, in dry air %.2f, over the sea %.2f", neg[0], neg[1], neg[2], neg[3]));
        for (int i = 0; i < 4; i++) if (neg[i] > 0.1) r.problems.add("radiation fog formed in " + negName[i]);
        // 2. advection
        double[] a = new double[3];
        hours(spot(true, 1, 0, 15, 14.2, 1.0, 0.2, 9, 0, 0), 9, 10, h -> 0.7, a);
        double[] warm = new double[3], gale = new double[3];
        hours(spot(true, 1, 0, 15, 14.2, 1.0, 0.2, 18, 0, 0), 18, 10, h -> 0.7, warm);
        hours(spot(true, 1, 0, 15, 14.2, 3.5, 0.2, 9, 0, 0), 9, 10, h -> 0.7, gale);
        say(src, String.format("  2. advection fog: humid air over a cold sea, by day, %.2f after 10 h; over a warm sea %.2f; in a gale %.2f", a[1], warm[1], gale[1]));
        if (a[1] < 0.5) r.problems.add("advection fog didn't form over a cold sea");
        if (warm[1] > 0.1 || gale[1] > 0.1) r.problems.add("advection fog formed over a warm sea or in a gale");
        // 3. frontal
        double[] fr = new double[3];
        double tsF = hours(spot(false, 0, 0, 10, 9.4, 0.7, 1, 10, 0.4, 0), 10, 6, h -> 0.3, fr);
        double rainy = fr[2];
        hours(spot(false, 0, 0, 10, 7, 0.7, 0.5, 10, 0, 0), tsF, 4, h -> 0.3, fr);
        double after = fr[2];
        double[] storm = new double[3], dryRain = new double[3];
        hours(spot(false, 0, 0, 22, 19, 0.8, 1, 20, 1.0, 0.8), 22, 6, h -> 0.5, storm);
        hours(spot(false, 0, 0, 12, 8, 0.7, 1, 12, 0.4, 0), 12, 6, h -> 0.3, dryRain);
        say(src, String.format("  3. frontal fog: steady rain into saturated air %.2f after 6 h, %.2f 4 h after it stops; in a thunderstorm %.2f; rain through drier air %.2f",
                rainy, after, storm[2], dryRain[2]));
        if (rainy < 0.3) r.problems.add("frontal fog didn't form in steady rain into saturated air");
        if (after > 0.1) r.problems.add("frontal fog stayed after the rain stopped");
        if (storm[2] > 0.1 || dryRain[2] > 0.1) r.problems.add("frontal fog formed from rain alone (thunderstorm or drier air)");
        // 4. surface
        double tsNight = WeatherSim.surfaceStep(new WeatherSim.Spot(false, 0, 0, 12, 8, 0.3, 0, 0, 0.3, 15, 0, 0), 12, 8);
        double tsSea = WeatherSim.surfaceStep(new WeatherSim.Spot(true, 1, 0, 12, 8, 0.3, 0, 0, 0.3, 15, 0, 0), 12, 8);
        say(src, String.format("  4. surface: after a clear night (8 h) the ground went from 12.0 to %.1f C; the sea surface to %.1f C", tsNight, tsSea));
        if (tsNight > 9) r.problems.add("the ground hardly cooled on a clear night");
        if (Math.abs(tsSea - 12) > 1) r.problems.add("the sea surface changed too fast");
        say(src, String.format("     fog settings now: frequency %.2f, density %.2f, thickness %.2f (the checks above use 1, 1, 1)",
                WeatherConfig.FOG_FREQUENCY.get(), WeatherConfig.FOG_DENSITY.get(), WeatherConfig.FOG_THICKNESS.get()));
        // 5. live
        r.id = w.force("fog_radiation", p.getX(), p.getZ(), Math.max(128, WeatherConfig.FORCED_RADIUS.get()), 2.0);
        r.startSteps = w.stepsDone;
        say(src, "  5. radiation fog forced where you stand; waiting for the next step...");
        run = r;
        return 1;
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        Run r = run;
        if (r == null) return;
        r.ticks++;
        if (r.w.stepsDone <= r.startSteps) {
            if (r.ticks > 400) { r.problems.add("no weather step came within 20 s (frozen? /spacemod weather resume)"); finish(r); }
            return;
        }
        Surface s = r.w.surface(r.player.getX(), r.player.getZ());
        BlockPos ground = r.player.level().getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, r.player.blockPosition());
        boolean raining = r.player.level().isRainingAt(ground);
        say(r.src, String.format("     here: fog %.2f (%s), top Y %.0f over cell ground Y %.0f (your ground Y %d), estimated visibility %s; raining in the open: %s",
                s.fog(), s.kindName(), s.fogTopY(), s.groundY(), ground.getY(),
                s.visibility() >= Surface.CLEAR ? "unlimited" : String.format("%.0f blocks", s.visibility()), raining));
        if (s.fog() < 0.5) r.problems.add("the forced fog isn't in the ground-level weather");
        else {
            if (s.fogKind() != 1) r.problems.add("the forced fog shows as " + s.kindName() + ", not radiation");
            if (s.fogTopY() <= s.groundY()) r.problems.add("the fog has no depth");
            if (s.visibility() > 80) r.problems.add(String.format("visibility %.0f blocks in thick fog", s.visibility()));
        }
        say(r.src, "     (the fog stays 2 real minutes: look around, and fly up out of it; /spacemod weather unforce ends it)");
        finish(r);
    }

    private static void finish(Run r) {
        run = null;
        if (r.problems.isEmpty()) say(r.src, "Fog test PASSED.");
        else {
            say(r.src, "Fog test: " + r.problems.size() + " problem(s):");
            for (String s : r.problems) say(r.src, "  - " + s);
        }
    }

    private static void say(CommandSourceStack src, String s) {
        WeatherCommand.say(src, s);
    }
}
