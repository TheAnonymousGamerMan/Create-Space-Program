package com.spacemod.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.spacemod.planet.Atlas;
import com.spacemod.planet.Chart;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.planet.RigidMap;
import com.spacemod.planet.TruePosition;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;
import org.joml.Quaternionf;
import org.lwjgl.glfw.GLFW;

/**
 * A heading-up minimap of what the client has loaded (so it shows exactly what the player sees,
 * including the second view behind a cube corner), with a testing overlay from the server:
 * face edges (yellow), the corner seam (red) and true north (N on the rim).
 *
 * Drawn from a double-buffered image: a back image is filled a few rows per frame around a
 * fixed centre, then swapped in whole, so the map never tears while moving; between swaps the
 * front image scrolls smoothly under the player.
 */
public final class Minimap {
    private Minimap() {}

    public static final KeyMapping OPEN_MAP = new KeyMapping("key.spacemod.world_map", GLFW.GLFW_KEY_M, "key.categories.spacemod");
    public static final KeyMapping TOGGLE = new KeyMapping("key.spacemod.minimap", GLFW.GLFW_KEY_N, "key.categories.spacemod");
    public static final KeyMapping ZOOM = new KeyMapping("key.spacemod.minimap_zoom", GLFW.GLFW_KEY_B, "key.categories.spacemod");
    public static final KeyMapping DEBUG = new KeyMapping("key.spacemod.map_debug", GLFW.GLFW_KEY_COMMA, "key.categories.spacemod");

    private static boolean debug = false;

    /** Testing overlay (cube face edges, corner seam) on the maps. */
    public static boolean debugLines() {
        return debug;
    }

    private static final int SIZE = 192;           // texture pixels (covers the rotated 128 window)
    private static final int VIEW = 128;           // on-screen size (GUI pixels)
    private static final int ROWS_PER_FRAME = 24;  // back-image rows computed per frame
    private static final int[] ZOOMS = {1, 2, 4, 8, 16}; // blocks per pixel

    private static boolean enabled = true;
    private static int zoomIndex = 0;

    private static DynamicTexture front, back;
    private static ResourceLocation frontId, backId;
    private static int frontCx, frontCz, frontZoom = 1; // block at the image centre
    private static int backCx, backCz, backZoom = 1, backRow = SIZE; // SIZE = not filling
    private static boolean frontValid;
    private static java.lang.ref.WeakReference<ClientLevel> imageLevel = new java.lang.ref.WeakReference<>(null);
    private static int lastSwapTick;

    // ------------------------------------------------------------------ input

    public static void onClientTick() {
        while (OPEN_MAP.consumeClick()) com.spacemod.client.map.WorldMapScreen.open();
        while (TOGGLE.consumeClick()) enabled = !enabled;
        while (DEBUG.consumeClick()) debug = !debug;
        while (ZOOM.consumeClick()) {
            zoomIndex = (zoomIndex + 1) % ZOOMS.length;
            backRow = SIZE; // restart at the new zoom
        }
    }

    // ------------------------------------------------------------------ drawing the image

    private static void ensureTextures(Minecraft mc) {
        if (front != null) return;
        front = new DynamicTexture(new NativeImage(SIZE, SIZE, true));
        back = new DynamicTexture(new NativeImage(SIZE, SIZE, true));
        frontId = mc.getTextureManager().register("spacemod_minimap_a", front);
        backId = mc.getTextureManager().register("spacemod_minimap_b", back);
    }

    /** Fills a few rows of the back image; swaps it to the front when complete. */
    private static void work(ClientLevel level, LocalPlayer player) {
        int zoom = ZOOMS[zoomIndex];
        if (imageLevel.get() != level) {
            imageLevel = new java.lang.ref.WeakReference<>(level);
            frontValid = false;
            backRow = SIZE;
        }
        if (backRow >= SIZE) {
            // Refresh terrain edits while stationary, but avoid continuously
            // sampling 36,864 columns when only the HUD rotation has changed.
            int age = player.tickCount - lastSwapTick;
            if (frontValid && zoom == frontZoom && player.getBlockX() == frontCx
                    && player.getBlockZ() == frontCz && age >= 0 && age < 10) return;
            backCx = player.getBlockX();
            backCz = player.getBlockZ();
            backZoom = zoom;
            backRow = 0;
        }
        NativeImage img = back.getPixels();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        Explored explored = Explored.now(level);
        int end = Math.min(SIZE, backRow + ROWS_PER_FRAME);
        for (int j = backRow; j < end; j++) {
            int z = backCz + (j - SIZE / 2) * backZoom;
            for (int i = 0; i < SIZE; i++) {
                int x = backCx + (i - SIZE / 2) * backZoom;
                int c = com.spacemod.client.map.MapColours.column(level, pos, x, z, 0, -backZoom);
                if (c == com.spacemod.client.map.MapColours.UNLOADED) c = explored == null ? 0xFF000000 : explored.colour(x, z);
                img.setPixelRGBA(i, j, c);
            }
        }
        backRow = end;
        if (backRow >= SIZE) { // swap
            back.upload();
            DynamicTexture t = front; front = back; back = t;
            ResourceLocation id = frontId; frontId = backId; backId = id;
            frontCx = backCx;
            frontCz = backCz;
            frontZoom = backZoom;
            lastSwapTick = player.tickCount;
            frontValid = true;
        }
    }

    /**
     * What the player has explored, seen through their current view: client column -> real
     * column (with the view the server last described) -> recorded colour. Null off round planets.
     */
    private record Explored(com.spacemod.client.map.MapStore store, Atlas atlas, Chart chart,
                            it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Chart.Placement> placements) {
        static Explored now(ClientLevel level) {
            com.spacemod.client.map.MapStore store = com.spacemod.client.map.MapRecorder.store();
            Planet planet = Planets.round(level.dimension());
            TruePosition t = TruePosition.fresh();
            if (store == null || planet == null || t == null) return null;
            Atlas atlas = Atlas.of(planet.circumference());
            Chart chart = t.chart(atlas);
            return chart == null ? null : new Explored(store, atlas, chart, new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>());
        }

        int colour(int x, int z) {
            int cx = x >> 4, cz = z >> 4;
            long k = net.minecraft.world.level.ChunkPos.asLong(cx, cz);
            Chart.Placement p = placements.get(k);
            if (p == null) {
                p = chart.placeChunk(cx, cz);
                placements.put(k, p);
            }
            if (!p.resolved()) return 0xFF000000;
            RigidMap m = p.clientToHome();
            int c = store.colour(atlas.toCanonicalBlockX(m.blockX(x, z)), m.blockZ(x, z));
            return c == 0 ? 0xFF000000 : c;
        }
    }

    // ------------------------------------------------------------------ HUD

    private static boolean positionLost;

    public static void render(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (!enabled || player == null || level == null || mc.options.hideGui || mc.getDebugOverlay().showDebugScreen()) return;
        ensureTextures(mc);
        work(level, player);
        if (!frontValid) return;

        float pt = delta.getGameTimeDeltaPartialTick(true);
        double px = player.xo + (player.getX() - player.xo) * pt;
        double pz = player.zo + (player.getZ() - player.zo) * pt;
        float yaw = player.getViewYRot(pt);
        TruePosition t = SpaceModClient.mapPosition();
        boolean lost = t == null && Planets.round(level.dimension()) != null;
        if (lost != positionLost) {
            positionLost = lost;
            var veh = player.getVehicle();
            com.spacemod.SpaceMod.LOGGER.info("[seat] client: map position {} | player at {} {} {}, riding {}",
                    lost ? "LOST (no update for 2 s)" : "back",
                    String.format("%.1f", player.getX()), String.format("%.1f", player.getY()), String.format("%.1f", player.getZ()),
                    veh == null ? "nothing" : veh.getType().toShortString() + String.format(" at %.1f %.1f %.1f", veh.getX(), veh.getY(), veh.getZ()));
        }
        boolean northUp = t != null && (t.northX() != 0 || t.northZ() != 0);
        // degrees to turn the client-space map by: true north up (or, until we know where north
        // is, the player's heading up)
        float mapTurn = northUp
                ? (float) (-90.0 - Math.toDegrees(Math.atan2(t.northZ(), t.northX())))
                : -(yaw + 180.0F);

        // below the status-effect icons (top right), if any are showing
        boolean good = false, bad = false;
        for (var e : player.getActiveEffects()) {
            if (!e.showIcon()) continue;
            if (e.getEffect().value().isBeneficial()) good = true; else bad = true;
        }
        int x0 = g.guiWidth() - VIEW - 6, y0 = 6 + ((good ? 1 : 0) + (bad ? 1 : 0)) * 26;
        int cx = x0 + VIEW / 2, cy = y0 + VIEW / 2;
        g.fill(x0 - 2, y0 - 2, x0 + VIEW + 2, y0 + VIEW + 2, 0xC0000000);
        g.enableScissor(x0, y0, x0 + VIEW, y0 + VIEW);
        g.pose().pushPose();
        g.pose().translate(cx, cy, 0);
        g.pose().mulPose(new Quaternionf().rotateZ((float) Math.toRadians(mapTurn)));
        // map space: 1 unit = 1 texture pixel = frontZoom blocks, origin = player
        float ox = (float) ((frontCx + 0.5 - px) / frontZoom), oz = (float) ((frontCz + 0.5 - pz) / frontZoom);
        g.pose().translate(ox, oz, 0);
        g.blit(frontId, -SIZE / 2, -SIZE / 2, 0, 0, SIZE, SIZE, SIZE, SIZE);
        if (debug) drawOverlay(g, level, frontCx + 0.5, frontCz + 0.5, frontZoom);
        g.pose().popPose();
        g.disableScissor();

        // player arrow, pointing where the player faces (straight up when the map turns with them)
        float facing = yaw + 90.0F + mapTurn; // screen angle of the facing direction (degrees)
        g.pose().pushPose();
        g.pose().translate(cx + 0.5F, cy + 0.5F, 0);
        g.pose().mulPose(new Quaternionf().rotateZ((float) Math.toRadians(facing + 90.0F)));
        g.fill(-4, -4, 5, 5, 0x60000000);
        for (int row = 0; row < 5; row++) g.fill(-row, -3 + row, row + 1, -2 + row, 0xFFFFFFFF);
        g.fill(0, -4, 1, -3, 0xFFFF4040);
        g.pose().popPose();

        if (northUp) { // N on the rim, toward true north (the top, as the map is north-up)
            double a = Math.toRadians(mapTurn);
            double sx = t.northX() * Math.cos(a) - t.northZ() * Math.sin(a);
            double sy = t.northX() * Math.sin(a) + t.northZ() * Math.cos(a);
            double len = Math.hypot(sx, sy), rim = VIEW / 2.0 - 7;
            int nx = (int) Math.round(cx + sx / len * rim), ny = (int) Math.round(cy + sy / len * rim);
            g.fill(nx - 5, ny - 5, nx + 5, ny + 5, 0xA0000000);
            g.drawCenteredString(mc.font, "N", nx, ny - 4, 0xFFFF5555);
        }

        // readout under the map
        Planet planet = Planets.round(level.dimension());
        String line1 = t != null ? Planet.formatLatLonDegrees(t.lat(), t.lon()) + "  " + t.face()
                : planet != null ? "position not received yet" : level.dimension().location().getPath();
        String line2 = ZOOMS[zoomIndex] + " block" + (ZOOMS[zoomIndex] > 1 ? "s" : "") + "/px"
                + (debug ? "   debug: edges yellow, seam red" : "");
        g.drawString(mc.font, line1, x0, y0 + VIEW + 4, 0xFFFFFF, true);
        g.drawString(mc.font, line2, x0, y0 + VIEW + 14, 0xA0A0A0, true);
    }

    /**
     * Face edges (yellow) and the corner seam (red), in map space: (wx, wz) client block
     * coordinates appear at ((wx - centreX) / zoom, (wz - centreZ) / zoom).
     */
    private static void drawOverlay(GuiGraphics g, ClientLevel level, double centreX, double centreZ, int zoom) {
        TruePosition t = TruePosition.fresh();
        Planet planet = Planets.round(level.dimension());
        if (t == null || planet == null) return;
        RigidMap toClient = t.toClient();
        if (toClient == null) return;
        Atlas atlas = Atlas.of(planet.circumference());
        CubeSphere.Face home;
        try {
            home = CubeSphere.Face.valueOf(t.home());
        } catch (IllegalArgumentException e) {
            return;
        }
        int hx0 = atlas.x0(home), hz0 = atlas.z0(home), s = atlas.size();
        // the home face's square in client coordinates (axis-aligned: views turn in quarter turns)
        double ax = toClient.x(hx0, hz0), az = toClient.z(hx0, hz0);
        double bx = toClient.x(hx0 + s, hz0 + s), bz = toClient.z(hx0 + s, hz0 + s);
        double minX = Math.min(ax, bx), maxX = Math.max(ax, bx), minZ = Math.min(az, bz), maxZ = Math.max(az, bz);
        float reach = SIZE; // map units: enough to cover the window
        int edge = 0xC0FFE040;
        for (double ex : new double[]{minX, maxX}) {
            float u = (float) ((ex - centreX) / zoom);
            if (Math.abs(u) < reach) fillF(g, u - 0.5F, -reach, u + 0.5F, reach, edge);
        }
        for (double ez : new double[]{minZ, maxZ}) {
            float v = (float) ((ez - centreZ) / zoom);
            if (Math.abs(v) < reach) fillF(g, -reach, v - 0.5F, reach, v + 0.5F, edge);
        }
        if (t.divider() >= 0 && t.cornerX() != 0) { // the seam: a ray from the active corner
            double kx = toClient.x(t.cornerX() < 0 ? hx0 : hx0 + s, t.cornerZ() < 0 ? hz0 : hz0 + s);
            double kz = toClient.z(t.cornerX() < 0 ? hx0 : hx0 + s, t.cornerZ() < 0 ? hz0 : hz0 + s);
            float u = (float) ((kx - centreX) / zoom), v = (float) ((kz - centreZ) / zoom);
            g.pose().pushPose();
            g.pose().translate(u, v, 0);
            g.pose().mulPose(new Quaternionf().rotateZ((float) Math.toRadians(t.divider() * Chart.DIVIDER_STEP)));
            fillF(g, 0, -0.75F, reach * 2, 0.75F, 0xE0FF3030);
            g.pose().popPose();
        }
    }

    /** GuiGraphics.fill with float corners (the pose may be scaled or turned). */
    private static void fillF(GuiGraphics g, float x1, float y1, float x2, float y2, int argb) {
        g.pose().pushPose();
        g.pose().translate(x1, y1, 0);
        g.pose().scale((x2 - x1) / 64.0F, (y2 - y1) / 64.0F, 1.0F);
        g.fill(0, 0, 64, 64, argb);
        g.pose().popPose();
    }
}
