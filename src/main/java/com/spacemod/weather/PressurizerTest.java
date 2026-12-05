package com.spacemod.weather;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.SpaceMod;
import com.spacemod.content.PressurizerBlockEntity;
import com.spacemod.content.SpaceBlocks;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * /spacemod test weather pressurizers:
 * <ol>
 * <li>-4. PressurizerChecks on copies in the background: strength by speed, grouping (adding,
 *     cancelling, the cap), a pressurizer low in the simulation (stays put, deepens, lowers the
 *     pressure, follows a ship, fills and goes), a pressurizer high (dries the air);</li>
 * <li>5. live: a Low Pressurizer on a creative motor 3 blocks east of you: the weather hears it and
 *     makes a low there aiming for what it asks; a High Pressurizer on its own motor beside it
 *     weakens it; with both motors gone the low aims for 0. Everything placed is put back and the
 *     test's low removed.</li>
 * </ol>
 */
public final class PressurizerTest {
    private PressurizerTest() {}

    private static final class Run {
        CommandSourceStack src;
        Weather w;
        ServerLevel level;
        BlockPos motorA, lowPos, motorB, highPos;
        final Map<BlockPos, BlockState> old = new LinkedHashMap<>();
        CompletableFuture<Object[]> checks;
        int stage, ticks, waitSteps = -1, anchorId = -1;
        boolean checksSaid;
        long started;
        final List<String> problems = new ArrayList<>();
    }

    private static Run run;

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("weather").then(Commands.literal("pressurizers").executes(PressurizerTest::start)))));
    }

    private static BlockState motor() {
        Block b = BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath("create", "creative_motor"));
        return b == Blocks.AIR ? null : b.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.UP);
    }

    private static int start(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        ServerPlayer p = src.getPlayer();
        if (p == null) { src.sendFailure(Component.literal("Run this as a player.")); return 0; }
        if (run != null) { src.sendFailure(Component.literal("A pressurizer test is already running.")); return 0; }
        Weather w = Weather.of(p.level());
        if (w == null || w.statics == null) { src.sendFailure(Component.literal("No running weather here (not a planet with air, or still starting).")); return 0; }
        if (motor() == null) { src.sendFailure(Component.literal("Create's creative motor isn't there.")); return 0; }
        Run r = new Run();
        r.src = src; r.w = w; r.level = p.serverLevel();
        r.started = System.currentTimeMillis();
        // background checks on copies
        WeatherSim.State copy = w.state.copy();
        for (WeatherSim.System3 x : new ArrayList<>(copy.systems)) if (x.anchor != 0) copy.systems.remove(x);
        WeatherSim.Statics st = w.statics;
        WeatherSim.Params prm = Weather.params(true);
        long now = w.level.getGameTime();
        double[][] suns = new double[161][];
        for (int i = 0; i <= 160; i++) suns[i] = w.sun(now + i * 100L);
        double R = w.planet.radius();
        double low = WeatherConfig.PRESSURIZER_LOW.get(), high = WeatherConfig.PRESSURIZER_HIGH.get(), cap = WeatherConfig.PRESSURIZER_CAP.get();
        double join = WeatherConfig.PRESSURIZER_JOIN.get(), radius = WeatherConfig.PRESSURIZER_RADIUS.get() / R;
        r.checks = CompletableFuture.supplyAsync(() -> {
            List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
            PressurizerChecks.run(w.grid, st, copy, prm, h -> suns[Math.max(0, Math.min(160, (int) Math.round(h * 10)))], R, low, high, cap, join, radius, lines, problems);
            return new Object[]{lines, problems};
        }, command -> { Thread t = new Thread(command, "spacemod pressurizer test"); t.setDaemon(true); t.setPriority(Thread.MIN_PRIORITY); t.start(); });
        // live: a low pressurizer on a motor, 3 east; later a high one 2 further east
        BlockPos base = p.blockPosition().east(3);
        for (int dy = 0; dy < 8; dy++) {
            BlockPos m = base.above(dy);
            if (r.level.getBlockState(m).canBeReplaced() && r.level.getBlockState(m.above()).canBeReplaced()
                    && r.level.getBlockState(m.east(2)).canBeReplaced() && r.level.getBlockState(m.east(2).above()).canBeReplaced()) { base = m; break; }
        }
        r.motorA = base; r.lowPos = base.above(); r.motorB = base.east(2); r.highPos = r.motorB.above();
        for (BlockPos q : List.of(r.motorA, r.lowPos, r.motorB, r.highPos)) r.old.put(q, r.level.getBlockState(q));
        r.level.setBlockAndUpdate(r.lowPos, SpaceBlocks.LOW_PRESSURIZER.get().defaultBlockState());
        r.level.setBlockAndUpdate(r.motorA, motor());
        say(src, String.format("Pressurizer test: checking on copies in the background, and a Low Pressurizer on a creative motor at %d %d %d...",
                r.lowPos.getX(), r.lowPos.getY(), r.lowPos.getZ()));
        r.waitSteps = w.stepsDone + 1; // its first report comes within a second; then a step
        if (w.frozen) w.manualSteps += 8;
        run = r;
        return 1;
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        Run r = run;
        if (r == null) return;
        r.ticks++;
        if (r.ticks > 20 * 150) { r.problems.add("the test took over 2.5 minutes (weather frozen? /spacemod weather resume)"); finish(r); return; }
        if (!r.checksSaid && r.checks.isDone()) {
            r.checksSaid = true;
            try {
                Object[] out = r.checks.get();
                @SuppressWarnings("unchecked") List<String> lines = (List<String>) out[0];
                @SuppressWarnings("unchecked") List<String> problems = (List<String>) out[1];
                for (String l : lines) say(r.src, l);
                r.problems.addAll(problems);
            } catch (Exception e) {
                SpaceMod.LOGGER.error("[weather] pressurizer checks failed", e);
                r.problems.add("the background checks crashed (" + e + ")");
            }
        }
        Weather w = r.w;
        if (r.waitSteps >= 0) {
            if (w.stepsDone <= r.waitSteps) return;
            r.waitSteps = -1;
        }
        WeatherSim.System3 sys = nearest(r);
        switch (r.stage) {
            case 0 -> { // the low on its own
                PressurizerBlockEntity be = r.level.getBlockEntity(r.lowPos) instanceof PressurizerBlockEntity x ? x : null;
                double asks = be == null ? 0 : be.asks();
                say(r.src, String.format("  5. Low Pressurizer at %.0f RPM, asking %+.1f hPa: the weather has %d running pressurizer(s); %s",
                        be == null ? 0 : Math.abs(be.getSpeed()), asks, w.pressurizers.size(),
                        sys == null ? "NO pressurizer system near it" : String.format("pressurizer low #%d aiming for %+.1f hPa, now %+.1f", sys.id, sys.target, sys.amp)));
                if (be == null || !be.running()) r.problems.add("the low pressurizer doesn't run on the creative motor");
                if (sys == null) r.problems.add("no pressurizer low was made");
                else {
                    r.anchorId = sys.id;
                    if (Math.abs(sys.target - asks) > 0.05) r.problems.add("the pressurizer low doesn't aim for what the pressurizer asks");
                    if (sys.amp >= 0) r.problems.add("the pressurizer low isn't deepening");
                }
                r.level.setBlockAndUpdate(r.highPos, SpaceBlocks.HIGH_PRESSURIZER.get().defaultBlockState());
                r.level.setBlockAndUpdate(r.motorB, motor());
                r.ticks = 0;
                r.stage = 1;
            }
            case 1 -> { // a high beside it
                if (r.ticks < 30) return;
                r.waitSteps = w.stepsDone;
                r.stage = 2;
            }
            case 2 -> {
                PressurizerBlockEntity lo = r.level.getBlockEntity(r.lowPos) instanceof PressurizerBlockEntity x ? x : null;
                PressurizerBlockEntity hi = r.level.getBlockEntity(r.highPos) instanceof PressurizerBlockEntity x ? x : null;
                double sum = (lo == null ? 0 : lo.asks()) + (hi == null ? 0 : hi.asks());
                say(r.src, String.format("     with a High Pressurizer beside it (asking %+.1f hPa): together %+.1f hPa; %s",
                        hi == null ? 0 : hi.asks(), sum, sys == null ? "no pressurizer system" : String.format("the system #%d now aims for %+.1f hPa", sys.id, sys.target)));
                if (sys == null || Math.abs(sys.target - sum) > 0.05 || Math.abs(sys.target) >= Math.abs(lo == null ? 0 : lo.asks())) r.problems.add("the high pressurizer didn't weaken the low beside it");
                if (sys != null && r.anchorId >= 0 && sys.id != r.anchorId) r.problems.add("the low and high made separate systems");
                r.level.setBlockAndUpdate(r.motorA, Blocks.AIR.defaultBlockState());
                r.level.setBlockAndUpdate(r.motorB, Blocks.AIR.defaultBlockState());
                r.ticks = 0;
                r.stage = 3;
            }
            case 3 -> { // stopped: reports expire after 3 s, then a step
                if (r.ticks < 70) return;
                r.waitSteps = w.stepsDone;
                r.stage = 4;
            }
            case 4 -> {
                WeatherSim.System3 x = byId(r);
                say(r.src, String.format("     both motors gone: %d running pressurizer(s); %s", w.pressurizers.size(),
                        x == null ? "the system is gone" : String.format("the system #%d aims for %+.1f hPa (now %+.1f), filling", x.id, x.target, x.amp)));
                if (x != null && x.target != 0) r.problems.add("the pressurizer system doesn't fill once its pressurizers stop");
                r.stage = 5;
            }
            default -> { if (r.checksSaid) finish(r); }
        }
    }

    @javax.annotation.Nullable
    private static WeatherSim.System3 nearest(Run r) {
        double[] xz = com.spacemod.content.WeatherRadarBlockEntity.worldXZ(r.level, r.lowPos);
        var d = WeatherLocal.direction(r.w.planet, xz[0], xz[1]);
        WeatherSim.System3 best = null;
        double bd = Math.cos(2 * WeatherConfig.PRESSURIZER_JOIN.get() / r.w.planet.radius());
        for (WeatherSim.System3 x : r.w.state.systems) {
            if (x.anchor == 0) continue;
            double dd = x.x * d.x() + x.y * d.y() + x.z * d.z();
            if (dd >= bd) { bd = dd; best = x; }
        }
        return best;
    }

    @javax.annotation.Nullable
    private static WeatherSim.System3 byId(Run r) {
        for (WeatherSim.System3 x : r.w.state.systems) if (x.id == r.anchorId) return x;
        return null;
    }

    private static void finish(Run r) {
        run = null;
        for (BlockPos q : List.of(r.motorA, r.motorB, r.lowPos, r.highPos)) if (r.old.containsKey(q)) r.level.setBlockAndUpdate(q, r.old.get(q));
        int id = r.anchorId;
        if (id >= 0) r.w.edit(s -> s.systems.removeIf(x -> x.id == id && x.anchor != 0)); // the test's low goes with it
        String verdict = r.problems.isEmpty() ? "Pressurizer test PASSED (the machines and the test's low were removed again)" : "Pressurizer test found problems: " + String.join("; ", r.problems);
        say(r.src, verdict + String.format(" (%.0f s)", (System.currentTimeMillis() - r.started) / 1000.0));
    }

    private static void say(CommandSourceStack src, String s) {
        src.sendSystemMessage(Component.literal(s));
        SpaceMod.LOGGER.info("[weather test pressurizers] {}", s);
    }
}
