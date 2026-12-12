package com.spacemod.client;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.*;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.ClientCommandHandler;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/** Only installed in the disposable client created by Test-MouseTour.ps1. */
public final class MouseTourTest {
    private static int step, ticks;
    private static Vec3 home;
    private static java.util.concurrent.CompletableFuture<Boolean> ship;
    private static double travelled;
    private static long deadline = System.nanoTime() + 180_000_000_000L;

    public static void tick(ClientTickEvent.Post event) {
        var mc = Minecraft.getInstance();
        if (step == 5) return;
        if (System.nanoTime() > deadline) {
            System.out.println("MOUSE_TOUR_TIMEOUT " + step + " screen " + mc.screen);
            mc.stop();
            return;
        }
        if (!mc.isGameLoadFinished() || mc.getOverlay() != null) return;
        if (step == 0) {
            step++;
            mc.options.pauseOnLostFocus = false;
            mc.options.renderDistance().set(6);
            mc.options.simulationDistance().set(5);
            mc.options.framerateLimit().set(60);
            mc.createWorldOpenFlows().createFreshLevel("Tour", new LevelSettings("Tour", GameType.CREATIVE,
                    false, Difficulty.PEACEFUL, true, new GameRules(), WorldDataConfiguration.DEFAULT),
                    new WorldOptions(122L, false, false), r -> r.registryOrThrow(Registries.WORLD_PRESET)
                            .getOrThrow(WorldPresets.FLAT).createWorldDimensions(), mc.screen);
            return;
        }
        if (mc.player == null || mc.screen != null) return;
        if (step == 1 && ++ticks >= 50) {
            home = mc.player.position();
            ClientCommandHandler.runCommand("csp test mouse auto");
            step++;
            ticks = 0;
        } else if (step == 2 && ++ticks >= 25) {
            if (!MouseTour.running()) throw new AssertionError("Auto command did not start");
            ClientCommandHandler.runCommand("csp test mouse stop");
            if (MouseTour.running() || MousePacing.measuring()) throw new AssertionError("Stop failed");
            var server = mc.getSingleplayerServer();
            ship = server.submit(() -> com.spacemod.command.FlightCommand.buildTestShip(server.overworld(),
                    net.minecraft.core.BlockPos.containing(home.add(80, 4, 0)), net.minecraft.core.Direction.NORTH) != null);
            step++;
            ticks = 0;
        } else if (step == 3 && ++ticks >= 30 && ship.isDone()) {
            if (!ship.join()) throw new AssertionError("Failed to create test ship");
            ClientCommandHandler.runCommand("csp test mouse auto");
            step++;
            ticks = 0;
        } else if (step == 4) {
            double distance = home.distanceTo(mc.player.position());
            travelled = Math.max(travelled, distance);
            if (MouseTour.running() || ++ticks < 40) return;
            if (distance > 0.2 || travelled < 80 || mc.player.getAbilities().flying)
                throw new AssertionError("Route or restore failed: distance " + distance + ", travelled " + travelled);
            System.out.println("MOUSE_TOUR_OK travelled " + travelled + ", returned within " + distance);
            step++;
            mc.stop();
        }
    }
}
