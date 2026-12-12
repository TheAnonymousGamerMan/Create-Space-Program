package com.spacemod.client;

import com.spacemod.SpaceMod;
import com.spacemod.compat.MouseRoute;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;

/** Automated, client-driven benchmark in a private creative or spectator world. */
final class MouseTour {
    private static final String[] LABELS = {"Stationary turn", "Moving turn", "Ship approach"};
    private static MouseTour current;
    private final LocalPlayer player;
    private final Vec3 start;
    private final float yaw, pitch;
    private final boolean flying;
    private final CompletableFuture<MouseRoute> pending;
    private final String[] results = new String[3];
    private MouseRoute route;
    private Vec3 heading;
    private int stage, setupTicks;
    private long stageStart;
    private boolean trackingSeen;

    private MouseTour(Minecraft mc, LocalPlayer p) {
        player = p;
        start = p.position();
        yaw = p.getYRot();
        pitch = p.getXRot();
        flying = p.getAbilities().flying;
        var server = mc.getSingleplayerServer();
        var id = p.getUUID();
        pending = server.submit(() -> {
            var owner = server.getPlayerList().getPlayer(id);
            return owner == null ? null : MouseRoute.plan(owner);
        });
    }

    static boolean running() { return current != null; }

    private String label() {
        return stage == 2 && route.target() == null ? "Exploration" : LABELS[stage];
    }

    private static void say(String line) {
        SpaceMod.LOGGER.info("[mouse auto] {}", line);
        Minecraft.getInstance().gui.getChat().addMessage(Component.literal(line));
    }

    private static boolean eligible(LocalPlayer p) {
        return p != null && p.isAlive() && !p.isPassenger() && !p.isSleeping()
                && (p.isCreative() || p.isSpectator()) && !p.isFallFlying();
    }

    static int start() {
        Minecraft mc = Minecraft.getInstance();
        if (running() || MousePacing.measuring()) {
            say("A test is running. Use /csp test mouse stop first.");
            return 0;
        }
        if (mc.getSingleplayerServer() == null || mc.getSingleplayerServer().isPublished() || !eligible(mc.player)) {
            say("Auto test needs a private single-player world. Use Creative or Spectator and dismount first.");
            return 0;
        }
        current = new MouseTour(mc, mc.player);
        say("Auto test starting. Leave controls idle. Open a menu to cancel and return.");
        return 1;
    }

    static int stop() {
        if (running()) current.finish("Auto test stopped.", true);
        else if (MousePacing.measuring()) {
            MousePacing.cancelMeasurement();
            say("Mouse test stopped.");
        }
        return 1;
    }

    static void disconnect() {
        current = null;
        MousePacing.cancelMeasurement();
    }

    static boolean checkClient() {
        var t = current;
        var mc = Minecraft.getInstance();
        if (t == null) return false;
        if (mc.player != t.player || mc.level != t.player.level() || !eligible(mc.player)
                || mc.getSingleplayerServer() == null || mc.getSingleplayerServer().isPublished()) {
            t.finish("Auto test cancelled because the player or world changed.", false);
            return false;
        }
        if (t.route != null && (mc.screen != null || mc.isPaused()
                || (!mc.isWindowActive() && mc.options.pauseOnLostFocus))) {
            t.finish("Auto test cancelled.", true);
            return false;
        }
        return true;
    }

    static void tick() {
        if (checkClient()) current.advance();
    }

    private void advance() {
        if (route == null) {
            if (!pending.isDone() || Minecraft.getInstance().screen != null) return;
            if (pending.isCompletedExceptionally() || (route = pending.getNow(null)) == null) {
                finish("Could not plan the test route.", false);
                return;
            }
            Vec3 delta = route.target() == null ? Vec3.ZERO : route.target().subtract(start).multiply(1, 0, 1);
            heading = delta.lengthSqr() < 0.01 ? Vec3.directionFromRotation(0, yaw) : delta.normalize();
            if (route.target() == null) say("No nearby ship found. Phase 3 will explore along your starting heading.");
            else SpaceMod.LOGGER.info("[mouse auto] Ship target {} from {} at tracking range {}", route.target(), start, route.range());
        }
        if (stage == 3) {
            finish("Auto test complete.", true);
            return;
        }
        player.setDeltaMovement(Vec3.ZERO);
        if (!MousePacing.measuring()) {
            if (stage > 0 && !player.getAbilities().flying) {
                player.getAbilities().flying = true;
                player.onUpdateAbilities();
            }
            if (stage == 2 && route.target() != null && setupTicks++ < 200
                    && player.position().distanceTo(route.target()) < Math.min(450, route.range() + 48)) {
                move(heading.scale(-2.5));
                return;
            }
            setupTicks = 0;
            say("Auto " + (stage + 1) + "/3  " + label() + " (15s)");
            MousePacing.measure();
            stageStart = System.nanoTime();
        }
        double seconds = (System.nanoTime() - stageStart) / 1e9;
        float turn = yaw + (float) (seconds * 72);
        if (stage == 1) move(heading.scale(-0.28));
        if (stage == 2) {
            Vec3 end = route.target() == null ? start.add(heading.scale(240)) : route.target();
            Vec3 delta = end.subtract(player.position()).multiply(1, 0, 1);
            double speed = Math.min(3, delta.length() / Math.max(1, (14 - seconds) * 20));
            if (delta.lengthSqr() > 4) {
                move(delta.normalize().scale(speed));
                turn = (float) Math.toDegrees(Math.atan2(-delta.x, delta.z));
            } else turn = player.getYRot();
            turn = (float) (turn + (delta.lengthSqr() > 4 ? 30 * Math.sin(seconds * 1.8) : 0));
        }
        player.setYRot(turn);
        player.setXRot(stage == 2 ? 22 : 12);
    }

    private void move(Vec3 direction) {
        double altitude = Math.min(player.level().getMaxBuildHeight() - 4, start.y + 36);
        player.move(MoverType.SELF, direction.add(0, Math.clamp(altitude - player.getY(), -1, 1), 0));
    }

    static void completeSample(double fps, double worst, int stalls, double arrival) {
        var t = current;
        t.trackingSeen |= arrival > 0;
        t.results[t.stage] = String.format(Locale.ROOT, "%s  %.1f FPS, worst %.1f ms, %d >=100 ms%s",
                t.label(), fps, worst, stalls, arrival > 0 ? String.format(Locale.ROOT, ", arrival %.1f ms", arrival) : "");
        t.stage++;
    }

    private void finish(String message, boolean restore) {
        current = null;
        MousePacing.cancelMeasurement();
        if (restore && route != null) {
            player.setDeltaMovement(Vec3.ZERO);
            player.setYRot(yaw);
            player.setXRot(pitch);
            player.getAbilities().flying = flying;
            player.onUpdateAbilities();
            var server = Minecraft.getInstance().getSingleplayerServer();
            var id = player.getUUID();
            var dimension = player.level().dimension();
            var home = route;
            server.execute(() -> {
                var owner = server.getPlayerList().getPlayer(id);
                if (owner == null || owner.level().dimension() != dimension || !owner.isAlive()
                        || owner.isPassenger() || !(owner.isCreative() || owner.isSpectator())) return;
                Vec3 pos = home.origin();
                owner.teleportTo(owner.serverLevel(), pos.x, pos.y, pos.z, Set.of(), home.yaw(), home.pitch());
            });
        }
        say(message);
        for (String result : results) if (result != null) say(result);
        if (stage == 3 && !trackingSeen) say("No ship arrival recorded. Approach timing is unconfirmed.");
    }
}
