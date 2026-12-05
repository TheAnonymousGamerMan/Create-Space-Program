package com.spacemod.client.space;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.spacemod.SpaceMod;
import com.spacemod.space.HandOffNet;
import dev.ryanhcode.sable.Sable;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/**
 * The client half of a managed hand-off (space/HandOff, HandOffNet). Minecraft can't keep drawing
 * the old dimension while the new one gets ready: on a dimension change it builds a new client
 * level and points its single world renderer at it, and Sable's client copy of the ship goes
 * with the old level. So between the move and the moment the new view is complete, the last
 * frame of the old view is held on screen (kept from the frames drawn while armed), instead of
 * vanilla's "Loading terrain". It is shown only until the new level has the ship, the seat and
 * the planet/sky view ready; then the camera gets its old direction back (turned like the ship)
 * and the new view appears. If that takes more than 3 s, vanilla's loading screen takes over.
 */
public final class HandOffClient {
    private HandOffClient() {}

    private enum Phase { IDLE, ARMED, COMMITTED }

    private static Phase phase = Phase.IDLE;
    private static int id;
    private static ResourceLocation destination;
    private static long armedAt, committedAt;
    private static boolean haveFrame, wasSeated;
    private static float yaw, pitch, bodyYaw;
    private static long gameTime, dayTime;
    private static boolean clockCarried;
    private static Quaternionf turn = new Quaternionf();
    private static TextureTarget held;
    private static final long TIMEOUT_MS = 3000, ARMED_MAX_MS = 15000;

    public static void init() {
        HandOffNet.clientPrepare = HandOffClient::prepare;
        HandOffNet.clientCommit = HandOffClient::commit;
        NeoForge.EVENT_BUS.addListener(RenderFrameEvent.Post.class, e -> capture());
        NeoForge.EVENT_BUS.addListener(ClientPlayerNetworkEvent.LoggingOut.class, e -> reset());
        // a move that never reached this client (it wasn't carried along) must not leave it waiting
        // for ever: the next hand-off was then ignored (Nov 28)
        NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.client.event.ClientTickEvent.Post.class, e -> checkTimeout());
    }

    private static void reset() {
        phase = Phase.IDLE;
        haveFrame = false;
    }

    private static void prepare(HandOffNet.Prepare p) {
        checkTimeout();
        if (phase == Phase.COMMITTED) return;
        if (phase != Phase.ARMED || id != p.id()) {
            haveFrame = false;
            SpaceMod.LOGGER.info("[hand-off] #{} armed: keeping the view for the move to {}", p.id(), p.destination());
        }
        phase = Phase.ARMED;
        id = p.id();
        destination = p.destination();
        armedAt = System.currentTimeMillis();
        PacketDistributor.sendToServer(new HandOffNet.Armed(p.id()));
    }

    /** While armed: copy each finished frame, so the last one before the move can be held. */
    private static void capture() {
        if (phase != Phase.ARMED) return;
        if (System.currentTimeMillis() - armedAt > ARMED_MAX_MS) { // the move never came (turned back)
            reset();
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        RenderTarget main = mc.getMainRenderTarget();
        if (held == null || held.width != main.width || held.height != main.height) {
            if (held != null) held.destroyBuffers();
            held = new TextureTarget(main.width, main.height, false, Minecraft.ON_OSX);
        }
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, main.frameBufferId);
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, held.frameBufferId);
        GlStateManager._glBlitFrameBuffer(0, 0, main.width, main.height, 0, 0, held.width, held.height, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
        main.bindWrite(false);
        haveFrame = true;
    }

    private static void commit(HandOffNet.Commit c) {
        Minecraft mc = Minecraft.getInstance();
        if (phase != Phase.ARMED || c.id() != id || !haveFrame || mc.player == null) {
            SpaceMod.LOGGER.info("[hand-off] #{} commit without a kept view (phase {}, frame {}): normal loading screen", c.id(), phase, haveFrame);
            reset();
            return;
        }
        phase = Phase.COMMITTED;
        committedAt = System.currentTimeMillis();
        lastReason = "";
        FreezeSampler.start();
        destination = c.destination();
        turn = new Quaternionf(c.qx(), c.qy(), c.qz(), c.qw());
        yaw = mc.player.getYRot();
        pitch = mc.player.getXRot();
        bodyYaw = mc.player.yBodyRot;
        gameTime = mc.level == null ? 0 : mc.level.getGameTime();
        dayTime = mc.level == null ? 0 : mc.level.getDayTime();
        clockCarried = false;
        wasSeated = mc.player.getVehicle() != null;
    }

    /** A managed hand-off is under way: the held frame stands in for the loading screen. */
    public static boolean active() {
        return phase == Phase.COMMITTED && haveFrame && System.currentTimeMillis() - committedAt < TIMEOUT_MS;
    }

    /** Past the time limit: let vanilla's loading screen carry on (and say so once). */
    public static void checkTimeout() {
        if (phase == Phase.COMMITTED && System.currentTimeMillis() - committedAt >= TIMEOUT_MS) {
            String why = notReadyReason();
            SpaceMod.LOGGER.warn("[hand-off] #{} new view not ready after {} ms ({}): normal loading screen", id, TIMEOUT_MS, why);
            PacketDistributor.sendToServer(new HandOffNet.Shown(id, (int) TIMEOUT_MS, "timed out, loading screen: " + why));
            FreezeSampler.stopAndLog(id);
            reset();
        }
    }

    /** Why the new view isn't ready yet, or null if it is. */
    private static String notReadyReason() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return "no level or player yet";
        if (!mc.level.dimension().location().equals(destination)) return "still in " + mc.level.dimension().location();
        // the new client level's clock starts at 0 until the server's next time packet (up to a
        // second): carry the old one over, so the sky, globe and orbits are drawn for the right time
        if (!clockCarried) {
            clockCarried = true;
            long ticks = (System.currentTimeMillis() - committedAt) / 50;
            if (mc.level.getGameTime() < gameTime) {
                SpaceMod.LOGGER.info("[hand-off] #{} new level's clock was {} (old {}): carried over", id, mc.level.getGameTime(), gameTime);
                mc.level.setGameTime(gameTime + ticks);
                mc.level.setDayTime(dayTime + ticks);
            }
        }
        if (wasSeated) {
            Entity seat = mc.player.getVehicle();
            if (seat == null) return "not seated again yet";
            if (Sable.HELPER.getContaining(seat) == null) return "ship not received yet";
        }
        boolean space = destination.equals(SpaceMod.id("space"));
        if (space && !OrbitView.ready()) return "bubble not known yet";
        if (com.spacemod.client.sky.LocalSky.get(0.0F) == null) return space ? "space view not ready" : "position on the planet not received yet";
        if (!space) {
            // the ground under the ship: its chunk is in, so no hole where the land should be
            Entity e = mc.player.getVehicle() != null ? mc.player.getVehicle() : mc.player;
            org.joml.Vector3d w = Sable.HELPER.projectOutOfSubLevel(mc.level, new org.joml.Vector3d(e.getX(), e.getY(), e.getZ()), new org.joml.Vector3d());
            if (!mc.level.getChunkSource().hasChunk((int) Math.floor(w.x) >> 4, (int) Math.floor(w.z) >> 4)) return "ground under the ship not received yet";
        }
        return null;
    }

    private static String lastReason;

    public static boolean ready() {
        String why = notReadyReason();
        // timeline of what the reveal waited for (where the held frame's time goes)
        if (!java.util.Objects.equals(why, lastReason)) {
            lastReason = why;
            SpaceMod.LOGGER.info("[hand-off] #{} +{} ms: {}", id, System.currentTimeMillis() - committedAt, why == null ? "ready" : "waiting: " + why);
        }
        return why == null;
    }

    /** The new view is ready: camera direction back (turned like the ship), and reveal. */
    public static void reveal() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            // Nov 28: turning the look with the ship pointed the camera the wrong way: a seated
            // player's look is relative to the ship (Sable turns the camera with it), and the
            // ship's attitude is carried over, so the same yaw/pitch is the same view
            float ny = yaw, np = pitch;
            SpaceMod.LOGGER.info("[hand-off] #{} camera: before {} / {}, after the move {} / {}, set back to {} / {}", id,
                    String.format("%.1f", yaw), String.format("%.1f", pitch),
                    String.format("%.1f", mc.player.getYRot()), String.format("%.1f", mc.player.getXRot()),
                    String.format("%.1f", ny), String.format("%.1f", np));
            mc.player.setYRot(ny);
            mc.player.setXRot(np);
            mc.player.yRotO = ny;
            mc.player.xRotO = np;
            mc.player.setYHeadRot(ny);
            // the body too (seen in third person: it was turned in the seat after a descent, Nov 28)
            mc.player.yBodyRot = bodyYaw;
            mc.player.yBodyRotO = bodyYaw;
            mc.player.yHeadRotO = ny;
        }
        int ms = (int) (System.currentTimeMillis() - committedAt);
        SpaceMod.LOGGER.info("[hand-off] #{} new view shown {} ms after the move", id, ms);
        FreezeSampler.stopAndLog(id);
        PacketDistributor.sendToServer(new HandOffNet.Shown(id, ms, "ready"));
        reset();
    }

    /** Draws the held frame over the whole window (in place of the loading screen). */
    public static void drawHeld() {
        if (held == null) return;
        var w = Minecraft.getInstance().getWindow();
        held.blitToScreen(w.getWidth(), w.getHeight(), false);
    }
}
