package com.spacemod.client.map;

import com.mojang.blaze3d.platform.NativeImage;
import com.spacemod.client.Minimap;
import com.spacemod.planet.Atlas;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.CubeSphere.Face;
import com.spacemod.planet.CubeSphere.V3;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.planet.TruePosition;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.glfw.GLFW;

/**
 * The explored planet as a seamless, north-up map: an orthographic view of the sphere centred
 * on a chosen point. Zoomed in it is an ordinary local map (no face edges, no turns, corners join
 * up like anywhere else); zoomed out it is a globe. Drag to move (spin the globe), scroll to zoom,
 * C to centre on yourself.
 *
 * Every pixel is the real point of the planet under it: screen -> sphere point -> cube face and
 * real block -> explored colour. Drawn on all CPU cores: at the GUI resolution every frame while
 * the view moves (a quarter of it on slow machines), then sharpened to the window's real
 * resolution once it stops. Double-buffered, so it never tears.
 */
public final class WorldMapScreen extends Screen {
    private static final long FRAME_BUDGET_NANOS = 8_000_000; // sharper stages: drawing time per frame
    /** A moving view is redrawn at the GUI resolution while that takes less than this. */
    private static final long DRAG_BUDGET_NANOS = 20_000_000;
    /** How long a full drawing of each stage last took (the sharpest that fits is used while moving). */
    private final long[] fillNanos = new long[3];
    private long lastTimingLog;

    /** Drawing threads: each takes a band of rows (all but two of the CPU's threads). */
    private static final java.util.concurrent.ForkJoinPool POOL =
            new java.util.concurrent.ForkJoinPool(Math.max(1, Runtime.getRuntime().availableProcessors() - 2));
    private static final int SPACE = abgr(0xFF06080B);
    private static final int UNEXPLORED = 0xFF2B323B; // ARGB, shaded per pixel

    private final Planet planet;
    private final Atlas atlas;
    /** In a spacecraft: the orbit and maneuver node over the map (shared with the 3D orbit map). */
    private final com.spacemod.client.flight.NodePlanner planner = new com.spacemod.client.flight.NodePlanner();
    private boolean flying;
    /** In flight the view is fixed in space: the planet turns under it, so the orbit holds still. */
    private double inertialLon = Double.NaN;
    /**
     * Map frame in flight: space-fixed (default; the view holds still against the stars and the
     * planet turns under it, so the orbit holds still) or planet-fixed (the view holds still over
     * the ground and the orbit drifts west). Display only: the ship, its orbit and the node are
     * the same either way. Kept between openings.
     */
    private static boolean spaceFixed = true;
    private int[] frameButton;
    /** Plan buttons ({x0, y0, x1, y1}, target body name) and the warp-to-node button. */
    private final java.util.List<Object[]> planButtons = new java.util.ArrayList<>();
    private double flightExtent; // metres (= blocks) from the centre that the orbit reaches
    private final CubeSphere sphere;
    private final double radius;

    // view: centre (lat/lon, degrees) and blocks per GUI pixel
    private double lat0, lon0;
    private double scale;
    private static double rememberedScale = 2;
    private int version; // bumps whenever the view changes
    /**
     * Bumps when the user changes the view (drag, zoom, centre, resize), but not when the
     * space-fixed view turns with the planet: those small turns keep the sharp picture on screen
     * while the next one is drawn in the background (no blurry quick redraw), and everything drawn
     * over the map uses the shown picture's longitude so it stays lined up.
     */
    private int userVersion;
    private double shownLon, fillLon;

    /**
     * The image in three stages, each sharper than the last: a quarter of the GUI resolution
     * (drawn at once whenever the view moves), the GUI resolution, then the window's real pixel
     * resolution. Each stage is filled a few rows at a time and only shown once complete, and the
     * sharpest complete stage for the current view is drawn. A stage's texture keeps its last
     * complete picture while it is being redrawn, so refreshing never flickers.
     */
    private final Stage[] stages = new Stage[3];

    private static final class Stage {
        DynamicTexture texture;
        ResourceLocation id;
        int w, h;
        double step;          // GUI px per pixel
        int shownVersion = -1; // view version of the picture in the texture
        int workVersion = -1;  // view version being drawn
        int row;               // next row to draw (h = done)
        int workChanges;       // store changes when this drawing started
        double shownLon, workLon; // view centre longitude of the picture / of the drawing in progress
        int shownUser = -1, workUser = -1; // userVersion of the picture / of the drawing in progress
    }

    private int texW, texH; // window pixels the stages were made for
    private int doneChanges = -1;
    private long doneTime;

    public WorldMapScreen(Planet planet) {
        this(planet, false);
    }

    /**
     * In the space dimension (spaceMode): the same map as in low orbit over the planet the bubble
     * orbits (Nov 29: the space map was the solar-system view, which looked different and had no
     * node editor). Its colours come from the server's survey (RemoteMap) instead of what this
     * game recorded, and "you" is the camera's point over the planet (OrbitView).
     */
    private final boolean spaceMode;
    @javax.annotation.Nullable
    private final RemoteMap remoteMap;

    public WorldMapScreen(Planet planet, boolean spaceMode) {
        super(Component.literal("Map of " + planet.name() + (spaceMode ? " (from space)" : "")));
        this.planet = planet;
        this.spaceMode = spaceMode;
        this.remoteMap = spaceMode ? RemoteMap.of(planet.dimension()) : null;
        this.planner.dim = planet.dimension();
        this.atlas = Atlas.of(planet.circumference());
        this.sphere = atlas.sphere();
        this.radius = sphere.radius();
        this.scale = rememberedScale;
        centreOnPlayer();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void centreOnPlayer() {
        double[] h = here();
        if (h != null) {
            lat0 = clampLat(h[0]);
            lon0 = h[1];
            version++;
            userVersion++;
        }
    }

    /** The planet this map shows (in space: the one the bubble orbits, not the level's dimension). */
    private net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dim() {
        return planet.dimension();
    }

    /** Latitude and longitude (degrees) of the point under you, or null if not known. */
    @javax.annotation.Nullable
    private double[] here() {
        if (!spaceMode) {
            TruePosition t = com.spacemod.client.SpaceModClient.mapPosition();
            return t == null ? null : new double[]{t.lat(), t.lon()};
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return null;
        com.spacemod.client.space.OrbitView.Camera c = com.spacemod.client.space.OrbitView.camera(mc.player.getEyePosition(), com.spacemod.client.space.OrbitView.time());
        if (c == null) return null;
        com.spacemod.orbit.D3 u = c.u().normalize();
        return new double[]{Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, u.y())))), Math.toDegrees(Math.atan2(u.z(), u.x()))};
    }

    private static double clampLat(double lat) {
        return Math.max(-89.9, Math.min(89.9, lat));
    }

    private double maxScale() { // the whole globe fits with a margin (in flight: the whole orbit)
        // out to the whole solar system (every planet's orbit round the Sun)
        return Math.max(Math.max(radius, flying ? flightExtent : othersExtent), systemExtent()) / (Math.min(width, height) * 0.42);
    }

    // ------------------------------------------------------------------ projection

    /** Unit vectors of the view: up (the centre point), east and north there. */
    private double[][] frame() {
        return frame(lon0);
    }

    /** The view frame of the picture on screen (it can trail the view by a fraction of a pixel while the planet turns). */
    private double[][] frameShown() {
        return frame(shownLon);
    }

    private double[][] frame(double lonDeg) {
        double la = Math.toRadians(lat0), lo = Math.toRadians(lonDeg);
        double[] up = {Math.cos(la) * Math.cos(lo), Math.sin(la), Math.cos(la) * Math.sin(lo)};
        double[] north = {-Math.sin(la) * Math.cos(lo), Math.cos(la), -Math.sin(la) * Math.sin(lo)};
        double[] east = {-Math.sin(lo), 0, Math.cos(lo)};
        return new double[][]{up, east, north};
    }

    /** Sphere point under screen offset (u, v) GUI px from the centre, or null in space. */
    private static V3 unproject(double[][] f, double u, double v, double k) {
        double x = u * k, y = -v * k; // east, north on the unit sphere
        double rr = x * x + y * y;
        if (rr > 1) return null;
        double z = Math.sqrt(1 - rr);
        double[] up = f[0], east = f[1], north = f[2];
        return new V3(z * up[0] + x * east[0] + y * north[0],
                z * up[1] + x * east[1] + y * north[1],
                z * up[2] + x * east[2] + y * north[2]);
    }

    /** Screen offset of a sphere point, or null if it is on the far side. */
    private double[] project(double[][] f, V3 p, double k) {
        double z = p.x() * f[0][0] + p.y() * f[0][1] + p.z() * f[0][2];
        if (z < 0) return null;
        double x = p.x() * f[1][0] + p.y() * f[1][1] + p.z() * f[1][2];
        double y = p.x() * f[2][0] + p.y() * f[2][1] + p.z() * f[2][2];
        return new double[]{x / k, -y / k};
    }

    // ------------------------------------------------------------------ drawing the image

    private void ensureTextures() {
        var window = Minecraft.getInstance().getWindow();
        int w = Math.max(16, window.getWidth()), h = Math.max(16, window.getHeight());
        if (stages[0] != null && w == texW && h == texH) return;
        releaseTextures();
        texW = w;
        texH = h;
        var tm = Minecraft.getInstance().getTextureManager();
        // a sixth, half and all of the window's pixels: while the view moves the sharpest one that
        // can be drawn within a frame is used, the full one once it stops
        int[][] sizes = {{Math.max(4, (w + 5) / 6), Math.max(4, (h + 5) / 6)}, {Math.max(4, (w + 1) / 2), Math.max(4, (h + 1) / 2)}, {w, h}};
        for (int i = 0; i < 3; i++) {
            Stage st = new Stage();
            st.w = sizes[i][0];
            st.h = sizes[i][1];
            st.step = width / (double) st.w;
            st.row = st.h;
            st.texture = new DynamicTexture(new NativeImage(st.w, st.h, true));
            st.id = tm.register("spacemod_worldmap_" + i, st.texture);
            stages[i] = st;
        }
    }

    private void releaseTextures() {
        var tm = Minecraft.getInstance().getTextureManager();
        for (int i = 0; i < 3; i++) {
            if (stages[i] != null) tm.release(stages[i].id);
            stages[i] = null;
        }
    }

    @Override
    public void removed() {
        planner.close();
        releaseTextures();
        releaseFocusTexture();
        super.removed();
    }

    /** {@link #fill} split into bands of rows drawn at the same time. Returns when all are done. */
    private void fillParallel(NativeImage img, double step, int from, int to, MapStore store) {
        int rows = to - from;
        int parts = Math.min(rows, POOL.getParallelism() * 3);
        if (parts <= 1) {
            fill(img, step, from, to, store);
            return;
        }
        if (store != null) store.pin();
        try {
            java.util.List<java.util.concurrent.Callable<Void>> tasks = new java.util.ArrayList<>(parts);
            for (int p = 0; p < parts; p++) {
                int a = from + (int) ((long) rows * p / parts), b = from + (int) ((long) rows * (p + 1) / parts);
                tasks.add(() -> {
                    fill(img, step, a, b, store);
                    return null;
                });
            }
            for (java.util.concurrent.Future<Void> f : POOL.invokeAll(tasks)) f.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException e) {
            throw new RuntimeException(e.getCause());
        } finally {
            if (store != null) store.unpin();
        }
    }

    /**
     * Fills rows [from, to) of an image whose pixels are {@code step} GUI px apart. Each pixel
     * reads the stored level whose pixel size is closest to its own (1, 4 or 16 blocks), so the
     * map is sharp but not grainy at every zoom.
     */
    private void fill(NativeImage img, double step, int from, int to, MapStore store) {
        double[][] f = frame(fillLon);
        double k = scale / radius;      // unit-sphere units per GUI pixel
        double blocksPerPixel = scale * step;
        int level = blocksPerPixel <= 2 ? 0 : blocksPerPixel <= 8 ? 1 : 2;
        MapStore.Sampler sampler = store == null ? null : store.new Sampler(level, false); // never waits for the disk
        boolean grid = scale > 6;       // globe shading when zoomed out
        boolean debug = Minimap.debugLines();
        boolean sunGlobe = com.spacemod.planet.Planets.isSun(planet.dimension());
        // relief on the globe when zoomed out (Dec 6): ridges lit from the upper left of the view
        com.spacemod.planet.ReliefGrid relief = grid && !sunGlobe ? Relief.of(planet.dimension()) : null;
        V3 reliefLight = new V3(f[0][0] * 0.62 + f[2][0] * 0.55 - f[1][0] * 0.55, f[0][1] * 0.62 + f[2][1] * 0.55 - f[1][1] * 0.55,
                f[0][2] * 0.62 + f[2][2] * 0.55 - f[1][2] * 0.55).normalize();
        int w = img.getWidth();
        Face[] above = new Face[w];
        for (int j = from; j < to; j++) {
            double v = (j + 0.5) * step - height / 2.0;
            Face left = null;
            for (int i = 0; i < w; i++) {
                double u = (i + 0.5) * step - width / 2.0;
                V3 p = unproject(f, u, v, k);
                if (p == null) {
                    img.setPixelRGBA(i, j, 0); // clear: what lies behind the globe is drawn first (Dec 6)
                    left = null;
                    above[i] = null;
                    continue;
                }
                Face face = sphere.faceOf(p);
                double x = sphere.wrapX(sphere.x(face, p)), z = sphere.z(face, p);
                int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
                int c;
                boolean rgb = remoteMap != null; // RemoteMap: 0xRRGGBB; MapStore: ABGR
                if (rgb) c = remoteMap.colour(bx, bz, level == 0 ? 1 : level == 1 ? 4 : 16);
                else c = sampler == null ? 0 : sampler.colour(bx, bz);
                // limb darkening: the globe looks round when zoomed out
                double facing = p.x() * f[0][0] + p.y() * f[0][1] + p.z() * f[0][2];
                double light = grid ? 0.55 + 0.45 * facing : 1.0;
                if (relief != null && c != 0) light *= relief.shade(p, reliefLight, radius, Relief.EXAGGERATION);
                int argb;
                if (sunGlobe) argb = com.spacemod.orbit.SunLook.globeColour(c == 0 ? 0 : rgb ? 0xFF000000 | c : argbOf(c), bx, bz, facing); // Dec 5: the Sun glows, surveyed or not
                else argb = c == 0 ? shade(UNEXPLORED, light) : shade(rgb ? 0xFF000000 | c : argbOf(c), light);
                if (debug && ((left != null && left != face) || (above[i] != null && above[i] != face))) {
                    argb = mix(argb, 0xFFFFE040, 0.8); // cube face edge (testing)
                }
                img.setPixelRGBA(i, j, abgr(argb));
                left = face;
                above[i] = face;
            }
        }
    }

    /** A soft glow round a disc: from colour (with alpha a0) at r0 fading to nothing at r1. */
    static void glow(GuiGraphics g, double cx, double cy, double r0, double r1, int rgb, float a0) {
        org.joml.Matrix4f m = g.pose().last().pose();
        com.mojang.blaze3d.systems.RenderSystem.enableBlend();
        com.mojang.blaze3d.systems.RenderSystem.defaultBlendFunc();
        com.mojang.blaze3d.systems.RenderSystem.setShader(net.minecraft.client.renderer.GameRenderer::getPositionColorShader);
        var buf = com.mojang.blaze3d.vertex.Tesselator.getInstance().begin(com.mojang.blaze3d.vertex.VertexFormat.Mode.TRIANGLES, com.mojang.blaze3d.vertex.DefaultVertexFormat.POSITION_COLOR);
        float rr = ((rgb >> 16) & 0xFF) / 255F, gg = ((rgb >> 8) & 0xFF) / 255F, bb = (rgb & 0xFF) / 255F;
        int n = 96;
        for (int i = 0; i < n; i++) {
            double a = 2 * Math.PI * i / n, a1 = 2 * Math.PI * (i + 1) / n;
            float x0 = (float) (cx + Math.cos(a) * r0), y0 = (float) (cy + Math.sin(a) * r0);
            float x1 = (float) (cx + Math.cos(a1) * r0), y1 = (float) (cy + Math.sin(a1) * r0);
            float X0 = (float) (cx + Math.cos(a) * r1), Y0 = (float) (cy + Math.sin(a) * r1);
            float X1 = (float) (cx + Math.cos(a1) * r1), Y1 = (float) (cy + Math.sin(a1) * r1);
            buf.addVertex(m, x0, y0, 0).setColor(rr, gg, bb, a0);
            buf.addVertex(m, X0, Y0, 0).setColor(rr, gg, bb, 0F);
            buf.addVertex(m, X1, Y1, 0).setColor(rr, gg, bb, 0F);
            buf.addVertex(m, x0, y0, 0).setColor(rr, gg, bb, a0);
            buf.addVertex(m, X1, Y1, 0).setColor(rr, gg, bb, 0F);
            buf.addVertex(m, x1, y1, 0).setColor(rr, gg, bb, a0);
        }
        var mesh = buf.build();
        if (mesh != null) com.mojang.blaze3d.vertex.BufferUploader.drawWithShader(mesh);
        com.mojang.blaze3d.systems.RenderSystem.disableBlend();
    }

    private static int argbOf(int abgrColour) {
        int a = abgrColour >>> 24, b = (abgrColour >> 16) & 0xFF, g = (abgrColour >> 8) & 0xFF, r = abgrColour & 0xFF;
        return a << 24 | r << 16 | g << 8 | b;
    }

    private static int abgr(int argb) {
        int a = argb >>> 24, r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
        return a << 24 | b << 16 | g << 8 | r;
    }

    private static int shade(int argb, double light) {
        int r = (int) (((argb >> 16) & 0xFF) * light), g = (int) (((argb >> 8) & 0xFF) * light), b = (int) ((argb & 0xFF) * light);
        return 0xFF000000 | Math.min(255, r) << 16 | Math.min(255, g) << 8 | Math.min(255, b);
    }

    private static int mix(int argb, int with, double t) {
        int r = (int) (((argb >> 16) & 0xFF) * (1 - t) + ((with >> 16) & 0xFF) * t);
        int g = (int) (((argb >> 8) & 0xFF) * (1 - t) + ((with >> 8) & 0xFF) * t);
        int b = (int) ((argb & 0xFF) * (1 - t) + (with & 0xFF) * t);
        return 0xFF000000 | r << 16 | g << 8 | b;
    }

    // ------------------------------------------------------------------ screen

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        lastMouseX = mouseX;
        lastMouseY = mouseY;
        this.mouseX = mouseX;
        this.mouseY = mouseY;
        followSpin(partialTick);
        if (!home()) {
            renderSystem(g, mouseX, mouseY, partialTick);
            return;
        }
        if (spaceMode) {
            // the bubble is now in another body's sphere of influence: show that one, gliding from
            // this zoom to one that frames your orbit there (Dec 5: it followed the nearest body,
            // jumping from planet to planet on the way, and kept a zoom that fitted the old one)
            Planet now = com.spacemod.client.space.OrbitView.soiPlanet();
            if (now != null && !now.dimension().equals(planet.dimension())) {
                WorldMapScreen next = new WorldMapScreen(now, true);
                next.scale = scale;
                next.glide = true;
                Minecraft.getInstance().setScreen(next);
                return;
            }
            // round a body with no dimension (Jupiter, Dec 6): the map is the Sun's, focused on it
            var ref = com.spacemod.client.space.OrbitView.refBody();
            String rn = ref == null ? null : ref.name;
            if (!java.util.Objects.equals(rn, lastRefName) && width > 0) {
                if (ref != null && ref.parent != null && dimOf(ref) == null) setFocus(ref);
                else if (lastRefName != null && focus != null && dimOf(focusBody()) == null) setFocus(homeBody());
                lastRefName = rn;
            }
            remoteMap.pump();
        }
        ensureTextures();
        MapStore store = spaceMode ? null : MapRecorder.store();
        int changes = spaceMode ? remoteMap.version : store == null ? 0 : store.changes;
        long now = System.currentTimeMillis();
        // whenever the view moved (dragging, zooming): redraw at once, on all cores, at the GUI
        // resolution if that fits in a frame, else at a quarter of it
        boolean spinPicture = stages[0].shownUser == userVersion || stages[1].shownUser == userVersion || stages[2].shownUser == userVersion;
        if (stages[0].shownVersion != version && stages[1].shownVersion != version && stages[2].shownVersion != version && !spinPicture) {
            // the sharpest stage whose last full drawing fitted in a frame
            int pick = 0;
            for (int i = 2; i >= 1; i--) {
                if (fillNanos[i] < DRAG_BUDGET_NANOS) {
                    pick = i;
                    break;
                }
            }
            for (int i = pick + 1; i < 3; i++) fillNanos[i] = (long) (fillNanos[i] * 0.9); // retry sharper ones soon
            Stage moving = stages[pick];
            long t0 = System.nanoTime();
            fillLon = lon0;
            fillParallel(moving.texture.getPixels(), moving.step, 0, moving.h, store);
            moving.texture.upload();
            moving.shownVersion = moving.workVersion = version;
            moving.shownLon = moving.workLon = lon0;
            moving.shownUser = moving.workUser = userVersion;
            moving.row = moving.h;
            moving.workChanges = changes;
            long took = System.nanoTime() - t0;
            fillNanos[pick] = fillNanos[pick] == 0 ? took : (fillNanos[pick] * 3 + took) / 4; // smoothed
            if (Minimap.debugLines() && com.spacemod.client.globe.GlobeConfig.DIAGNOSTIC_LOGS.get() && now - lastTimingLog > 5000) { // timings only in debug view
                lastTimingLog = now;
                com.spacemod.SpaceMod.LOGGER.info("[map] moving view drawn at {} ({}x{} px) in {} ms on {} threads; last times: sixth {} ms, half {} ms, full {} ms",
                        pick == 2 ? "full window resolution" : pick == 1 ? "half window resolution" : "a sixth of the window resolution",
                        moving.w, moving.h, fillNanos[pick] / 1_000_000, POOL.getParallelism(),
                        fillNanos[0] / 1_000_000, fillNanos[1] / 1_000_000, fillNanos[2] / 1_000_000);
            }
        }
        // newly explored land: redraw the sharper stages (in the background) now and then
        boolean refresh = changes != doneChanges && now - doneTime > 2000;
        long start = System.nanoTime();
        for (int i = 1; i < 3 && System.nanoTime() - start < FRAME_BUDGET_NANOS; i++) {
            Stage st = stages[i];
            if (i == 2 && st.w == stages[1].w) { // GUI scale 1: the GUI stage is already full resolution
                st.shownVersion = stages[1].shownVersion;
                st.shownLon = stages[1].shownLon;
                st.shownUser = stages[1].shownUser;
                continue;
            }
            boolean stale = st.shownVersion != version || (refresh && st.workChanges != changes);
            // a redraw for an earlier turn of the planet is still in progress: finish it first
            // (restarting at every quarter-pixel turn would never finish a sharp picture)
            boolean spinLag = st.row < st.h && st.workUser == userVersion && st.workVersion != version;
            if (!spinLag && (st.workVersion != version || (stale && st.row >= st.h))) {
                if (!stale && st.workVersion == version) continue;
                st.workVersion = version;
                st.workChanges = changes;
                st.workLon = lon0;
                st.workUser = userVersion;
                st.row = 0;
            }
            if (st.row >= st.h) continue;
            if (i == 1 && stages[2].shownVersion == version) continue; // already sharper
            // turning with the planet: keep the full-resolution picture going rather than the GUI one
            if (i == 1 && stages[2].w != stages[1].w && stages[2].shownUser == userVersion) continue;
            while (st.row < st.h && System.nanoTime() - start < FRAME_BUDGET_NANOS) {
                int end = Math.min(st.h, st.row + 8 * POOL.getParallelism());
                fillLon = st.workLon;
                fillParallel(st.texture.getPixels(), st.step, st.row, end, store);
                st.row = end;
            }
            if (st.row >= st.h) {
                st.texture.upload();
                st.shownVersion = st.workVersion;
                st.shownLon = st.workLon;
                st.shownUser = st.workUser;
                if (i == 2 || stages[2].w == stages[1].w) {
                    doneChanges = st.workChanges;
                    doneTime = now;
                }
            }
            break; // one stage at a time, sharpest last
        }
        // draw the sharpest stage that shows the current view
        Stage best = null;
        for (int i = 2; i >= 0 && best == null; i--) if (stages[i].shownVersion == version) best = stages[i];
        for (int i = 2; i >= 0 && best == null; i--) if (stages[i].shownUser == userVersion) best = stages[i]; // a moment behind the planet's turn
        if (best == null) best = stages[0];
        if (best == stages[2] && stages[2].w == stages[1].w) best = stages[1];
        shownLon = best.shownUser == userVersion ? best.shownLon : lon0;
        // space, and the bodies behind the globe, under the globe's picture (Dec 6: they were drawn
        // over it with the parts inside the globe's disc cut out triangle by triangle, leaving black
        // teeth round its edge, e.g. Enceladus in front of Saturn)
        g.fill(0, 0, width, height, 0xFF06080B);
        drawBehindHome(g, partialTick);
        com.mojang.blaze3d.systems.RenderSystem.enableBlend();
        com.mojang.blaze3d.systems.RenderSystem.defaultBlendFunc();
        g.pose().pushPose();
        g.pose().scale(width / (float) best.w, height / (float) best.h, 1);
        g.blit(best.id, 0, 0, 0, 0, best.w, best.h, best.w, best.h);
        g.pose().popPose();
        com.mojang.blaze3d.systems.RenderSystem.disableBlend();
        if (com.spacemod.planet.Planets.isSun(planet.dimension())) { // the Sun's corona round its disc
            double rd = radius / scale;
            glow(g, width / 2.0, height / 2.0, rd, rd * 1.35, 0xFFB040, 0.55F);
        }
        // the weather's clouds, over the land and under the grid, orbits, nodes and markers
        com.spacemod.client.weather.MapClouds.draw(g, planet, frameShown(), scale / radius, width, height, partialTick);
        drawStars(g, partialTick);
        drawSystem(g, partialTick, true);
        if (scale > 6) drawGraticule(g);
        drawPlayer(g);
        planner.mouse(mouseX, mouseY);
        drawFlight(g, partialTick);
        glideToOrbit();
        if (!flying) drawOtherOrbits(g, partialTick);

        // readouts
        double[][] f = frameShown();
        V3 p = unproject(f, mouseX - width / 2.0, mouseY - height / 2.0, scale / radius);
        String cursor = "";
        if (p != null) {
            double la = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, p.y()))));
            double lo = Math.toDegrees(Math.atan2(p.z(), p.x()));
            cursor = Planet.formatLatLonDegrees(la, lo) + (Minimap.debugLines() ? "  " + sphere.faceOf(p) : "");
        }
        g.drawString(font, title.getString(), 6, 6, 0xFFFFFF, true);
        g.drawCenteredString(font, "N", width / 2, 4, 0xFFFF6060);
        g.drawString(font, cursor, 6, height - 24, 0xFFFFFF, true);
        String zoom = scale >= 1 ? (int) Math.round(scale) + " blocks/px" : "1/" + Math.round(1 / scale) + " block/px";
        g.drawString(font, zoom + (flying ? "   C: centre   K: clouds   Tab: focus body   " : "   drag: move   scroll: zoom (Shift: faster)   C: centre on you   K: clouds   Tab / click: focus body   ")
                + Minimap.OPEN_MAP.getTranslatedKeyMessage().getString() + ": close", 6, height - 12, 0xA0A0A0, true);
        if (store == null && !spaceMode) g.drawCenteredString(font, "Nothing recorded on this planet yet", width / 2, 24, 0xFFFF8080);
        super.render(g, mouseX, mouseY, partialTick);
    }

    // ------------------------------------------------------------------ solar system (KSP-style focus)

    /**
     * The body the view is centred on. The planet you are on (home) is drawn from the full map
     * (the raster above); any other focus is drawn as lit spheres coloured from the sky textures
     * (SkyTextures), in a view fixed in space (sysLat / sysLon: the viewing direction in the
     * solar system's canonical frame). Tab cycles the focus, a click on a body focuses it.
     */
    private com.spacemod.orbit.SolarSystem.Body focus;
    private double sysLat = 60, sysLon = 0;
    private final java.util.List<Object[]> bodyTargets = new java.util.ArrayList<>(); // {Body, x, y, r}

    private com.spacemod.orbit.SolarSystem.Body homeBody() {
        return com.spacemod.orbit.Celestial.bodyOf(planet.dimension());
    }

    /** The reference body last seen in space (to follow it into Jupiter's sphere of influence). */
    private String lastRefName;

    /** After an SOI change: easing the zoom to frame your orbit round the new body. */
    private boolean glide;
    private long glideLastMs;

    private void glideToOrbit() {
        if (!glide) return;
        long ms = System.currentTimeMillis();
        double dt = glideLastMs == 0 ? 0.016 : Math.min(0.1, (ms - glideLastMs) / 1000.0);
        glideLastMs = ms;
        if (!flying || !(flightExtent > 0)) return;
        double target = Math.max(minScale(), Math.min(maxScale(), 1.1 * flightExtent / (Math.min(width, height) * 0.42)));
        scale = com.spacemod.orbit.SunLook.glideStep(scale, target, dt);
        version++;
        if (scale == target) glide = false;
    }

    private boolean home() {
        return focus == null || focus.name.equals(homeBody().name);
    }

    /** The current system's body of that name (the system can be replaced when sizes arrive). */
    private com.spacemod.orbit.SolarSystem.Body focusBody() {
        if (focus == null) return homeBody();
        com.spacemod.orbit.SolarSystem.Body b = com.spacemod.orbit.Celestial.system().byName(focus.name);
        return b != null ? b : homeBody();
    }

    @javax.annotation.Nullable
    private static net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimOf(com.spacemod.orbit.SolarSystem.Body b) {
        return Planets.dimensionNamed(b.name);
    }

    private double systemTime(float partialTick) {
        return clockTime(partialTick);
    }

    /** Your clock: in space your bubble's (time warp runs it ahead of the world), else the world's. */
    private static double clockTime(float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        if (com.spacemod.client.space.OrbitView.ready()) return com.spacemod.client.space.OrbitView.time();
        return mc.level == null ? 0 : com.spacemod.orbit.Celestial.time(mc.level.getGameTime(), partialTick);
    }

    /** Zoomed out past the globe: the view turns with space, not with the planet. */
    private boolean zoomedOut() {
        return scale > radius / (Math.min(width, height) * 0.42) * 1.2;
    }

    private double minScale() {
        if (home()) return 0.25;
        com.spacemod.orbit.SolarSystem.Body b = focusBody();
        return dimOf(b) != null ? 0.5 : b.radius / (Math.min(width, height) * 0.42); // planets: zoom into their map
    }

    /**
     * How far out you can zoom: the whole solar system seen from the body in view, the outermost
     * planet's orbit included (Dec 6: it stopped at the Overworld's orbit, so Mars's and Jupiter's
     * orbits couldn't be seen whole).
     */
    private double systemExtent() {
        com.spacemod.orbit.SolarSystem sys = com.spacemod.orbit.Celestial.system();
        double far = 0;
        for (com.spacemod.orbit.SolarSystem.Body b : sys.bodies())
            if (b.parent == sys.sun && b.orbit != null) far = Math.max(far, b.orbit.a());
        double t = systemTime(0);
        double off = focusBody().position(t).sub(sys.sun.position(t)).length(); // the view is centred on this body
        return (far + off) * 1.15;
    }

    private static double[][] frameAt(double latDeg, double lonDeg) {
        double la = Math.toRadians(latDeg), lo = Math.toRadians(lonDeg);
        double[] up = {Math.cos(la) * Math.cos(lo), Math.sin(la), Math.cos(la) * Math.sin(lo)};
        double[] north = {-Math.sin(la) * Math.cos(lo), Math.cos(la), -Math.sin(la) * Math.sin(lo)};
        double[] east = {-Math.sin(lo), 0, Math.cos(lo)};
        return new double[][]{up, east, north};
    }

    /** A canonical vector (blocks) as {right, up, toward the viewer} in the current view. */
    private double[] view(com.spacemod.orbit.D3 v, double t) {
        double[][] f;
        if (home()) {
            v = com.spacemod.orbit.Celestial.canonicalToBody(planet.dimension(), v, t);
            f = frameShown();
        } else {
            f = frameAt(sysLat, sysLon);
        }
        return new double[]{v.x() * f[1][0] + v.y() * f[1][1] + v.z() * f[1][2],
                v.x() * f[2][0] + v.y() * f[2][1] + v.z() * f[2][2],
                v.x() * f[0][0] + v.y() * f[0][1] + v.z() * f[0][2]};
    }

    /** Inverse of {@link #view}. */
    private com.spacemod.orbit.D3 unview(double x, double y, double z, double t) {
        double[][] f = home() ? frameShown() : frameAt(sysLat, sysLon);
        com.spacemod.orbit.D3 v = new com.spacemod.orbit.D3(f[1][0] * x + f[2][0] * y + f[0][0] * z,
                f[1][1] * x + f[2][1] * y + f[0][1] * z, f[1][2] * x + f[2][2] * y + f[0][2] * z);
        return home() ? com.spacemod.orbit.Celestial.bodyToCanonical(planet.dimension(), v, t) : v;
    }

    private void setFocus(com.spacemod.orbit.SolarSystem.Body b) {
        if (b == null || (focus != null && b.name.equals(focusBody().name)) || (focus == null && b.name.equals(homeBody().name))) return;
        double t = systemTime(0);
        com.spacemod.orbit.D3 dir = unview(0, 0, 1, t); // the current viewing direction, canonical
        focus = b;
        if (home()) {
            com.spacemod.orbit.D3 body = com.spacemod.orbit.Celestial.canonicalToBody(planet.dimension(), dir, t);
            lat0 = clampLat(Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, body.y())))));
            lon0 = Math.toDegrees(Math.atan2(body.z(), body.x()));
            inertialLon = Double.NaN;
        } else {
            sysLat = Math.max(-89.9, Math.min(89.9, Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, dir.y()))))));
            sysLon = Math.toDegrees(Math.atan2(dir.z(), dir.x()));
        }
        scale = Math.max(minScale(), Math.min(maxScale(), b.radius / (Math.min(width, height) * 0.22)));
        version++;
        userVersion++;
    }

    private void cycleFocus() {
        java.util.List<com.spacemod.orbit.SolarSystem.Body> all = com.spacemod.orbit.Celestial.system().bodies();
        String now = focusBody().name;
        int i = 0;
        for (int k = 0; k < all.size(); k++) if (all.get(k).name.equals(now)) i = k;
        setFocus(all.get((i + 1) % all.size()));
    }

    /** Focus is another body: space, stars, orbits and the bodies, no map raster. */
    private void renderSystem(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        flying = planner.update(partialTick); // your own orbit stands out among the others
        giantView = null;
        planButtons.clear();
        this.mouseX = mouseX;
        this.mouseY = mouseY;
        g.fill(0, 0, width, height, 0xFF06080B);
        double t = systemTime(partialTick);
        double cx = width / 2.0, cy = height / 2.0, focal = Math.min(width, height) * 0.9;
        for (double[] st : STARS) {
            double[] q = view(new com.spacemod.orbit.D3(st[0], st[1], st[2]), t);
            if (q[2] > -0.05) continue;
            double sx = cx + q[0] / -q[2] * focal, sy = cy - q[1] / -q[2] * focal;
            if (sx < 0 || sy < 0 || sx >= width || sy >= height) continue;
            int c = (int) (st[3] * 230);
            g.fill((int) sx, (int) sy, (int) sx + 1, (int) sy + 1, 0xFF000000 | c << 16 | c << 8 | Math.min(255, c + 25));
        }
        if (flying) planner.mouse(mouseX, mouseY);
        drawSystem(g, partialTick, false);
        g.drawString(font, "Map: " + focusBody().name, 6, 6, 0xFFFFFF, true);
        if (flying && giantView != null) {
            // round Jupiter or Saturn (Dec 6, "I can't plan a maneuver over there"): the node editor,
            // its panel and the Plan buttons, as over a planet
            float small = com.spacemod.client.flight.NodePlanner.SMALL;
            planner.drawPanel(g, font, (int) (width - 344 * small - 4), 6, true, small);
            com.spacemod.client.flight.NodePlanner.drawKeys(g, font, 6, height - 36, width, small);
            com.spacemod.client.flight.FlightClient.drawMapHud(g, partialTick, width, height);
            drawPlanButtons(g);
        }
        String zoom = scale >= 1000 ? String.format("%.1fk blocks/px", scale / 1000) : (int) Math.round(scale) + " blocks/px";
        g.drawString(font, zoom + "   drag: turn   scroll: zoom (Shift: faster)   Tab / click: focus body   C: back to you   "
                + Minimap.OPEN_MAP.getTranslatedKeyMessage().getString() + ": close", 6, height - 12, 0xA0A0A0, true);
        super.render(g, mouseX, mouseY, partialTick);
    }

    /**
     * Orbits (the Moon round the Overworld, the Overworld round the Sun) and the bodies, centred on
     * the focus. With the home planet in focus its globe is the map raster, so it is not drawn
     * again, and what lies behind it is hidden.
     */
    /**
     * The bodies behind the home globe that show round its edge, drawn whole before the globe's
     * picture (which is clear outside the globe), far ones first.
     */
    private void drawBehindHome(GuiGraphics g, float partialTick) {
        com.spacemod.orbit.SolarSystem sys = com.spacemod.orbit.Celestial.system();
        double t = systemTime(partialTick);
        com.spacemod.orbit.SolarSystem.Body fb = focusBody();
        com.spacemod.orbit.D3 c = fb.position(t);
        double cx = width / 2.0, cy = height / 2.0, homeR = radius / scale;
        java.util.List<com.spacemod.orbit.SolarSystem.Body> order = new java.util.ArrayList<>(sys.bodies());
        java.util.Map<String, double[]> at = new java.util.HashMap<>();
        for (com.spacemod.orbit.SolarSystem.Body b : order) at.put(b.name, view(b.position(t).sub(c), t));
        order.sort(java.util.Comparator.comparingDouble(b -> at.get(b.name)[2]));
        com.spacemod.orbit.D3 sunPos = sys.sun.position(t);
        for (com.spacemod.orbit.SolarSystem.Body b : order) {
            if (b.name.equals(homeBody().name)) continue;
            double[] q = at.get(b.name);
            double sx = cx + q[0] / scale, sy = cy - q[1] / scale, r = b.radius / scale;
            if (r < 2.5 || !(q[2] < 0) || Math.hypot(sx - cx, sy - cy) >= homeR + r) continue;
            if (Math.hypot(sx - cx, sy - cy) + r < homeR) continue; // fully hidden
            if (sx + r < -50 || sy + r < -50 || sx - r > width + 50 || sy - r > height + 50) continue;
            if (b.parent == null) glow(g, sx, sy, r, r * 1.35, 0xFFB040, 0.6F);
            double[] sun = b.parent == null ? null : view(sunPos.sub(b.position(t)).normalize(), t);
            boolean ringed = com.spacemod.planet.GasGiant.ringed(b);
            if (ringed) drawMapRings(g, b, t, c, true, 0);
            drawSphere(g, b, sx, sy, r, sun, t, 0);
            if (ringed) drawMapRings(g, b, t, c, false, 0);
        }
    }

    private void drawSystem(GuiGraphics g, float partialTick, boolean homeMode) {
        bodyTargets.clear();
        com.spacemod.orbit.SolarSystem sys = com.spacemod.orbit.Celestial.system();
        double t = systemTime(partialTick);
        com.spacemod.orbit.SolarSystem.Body fb = focusBody();
        com.spacemod.orbit.D3 c = fb.position(t);
        double cx = width / 2.0, cy = height / 2.0;
        double homeR = homeMode ? radius / scale : 0;
        for (com.spacemod.orbit.SolarSystem.Body b : sys.bodies()) {
            if (b.parent == null || b.orbit == null) continue;
            if (b.orbit.a() / scale < 6) continue; // too small to see
            double period = b.orbit.period();
            com.spacemod.orbit.D3 base = b.parent.position(t).sub(c);
            // the bodies' own orbits in grey, never your orbit's blue (Nov 29: the Overworld's orbit round
            // the Sun, a straight blue line across the Moon map, looked like a path of yours); fainter
            // when the orbit is far bigger than the screen and shows as a straight line
            double across = 2 * b.orbit.a() / scale / Math.max(width, height);
            int alpha = across > 4 ? 0x40 : 0x90;
            int n = 720, colour = alpha << 24 | (b.name.equals("Moon") ? 0xB8B8B8 : 0x8A93A0);
            // points at fixed places on the orbit (not starting from now): sliding them along the
            // circle every frame made the long Overworld orbit line shimmer (Nov 28)
            double step = period / n, t0 = Math.floor(t / step) * step;
            double[] prev = null;
            for (int k = 0; k <= n; k++) {
                com.spacemod.orbit.D3 p = base.add(b.orbit.position(t0 + step * k));
                double[] q = view(p, t);
                double sx = cx + q[0] / scale, sy = cy - q[1] / scale;
                boolean hidden = homeMode && q[2] < 0 && Math.hypot(sx - cx, sy - cy) < homeR;
                double[] cur = hidden ? null : new double[]{sx, sy};
                if (prev != null && cur != null) {
                    double[] seg = clip(prev[0], prev[1], cur[0], cur[1], -20, -20, width + 20, height + 20);
                    if (seg != null) line(g, seg[0], seg[1], seg[2], seg[3], 1.2F, colour);
                }
                prev = cur;
            }
        }
        // bodies, far ones first
        java.util.List<com.spacemod.orbit.SolarSystem.Body> order = new java.util.ArrayList<>(sys.bodies());
        java.util.Map<String, double[]> at = new java.util.HashMap<>();
        for (com.spacemod.orbit.SolarSystem.Body b : order) at.put(b.name, view(b.position(t).sub(c), t));
        order.sort(java.util.Comparator.comparingDouble(b -> at.get(b.name)[2]));
        com.spacemod.orbit.D3 sunPos = sys.sun.position(t);
        for (com.spacemod.orbit.SolarSystem.Body b : order) {
            double[] q = at.get(b.name);
            double sx = cx + q[0] / scale, sy = cy - q[1] / scale, r = b.radius / scale;
            boolean isHome = homeMode && b.name.equals(homeBody().name);
            if (sx + r < -50 || sy + r < -50 || sx - r > width + 50 || sy - r > height + 50) continue;
            bodyTargets.add(new Object[]{b, sx, sy, Math.max(r, 7)});
            if (isHome) continue;
            boolean behindHome = homeMode && q[2] < 0 && Math.hypot(sx - cx, sy - cy) < homeR + r;
            if (behindHome && Math.hypot(sx - cx, sy - cy) + r < homeR) continue; // fully hidden
            if (behindHome && r >= 2.5) continue; // drawn before the globe (drawBehindHome)
            if (b.parent == null && !behindHome) glow(g, sx, sy, Math.max(r, 2.5), Math.max(r * 1.35, 9), 0xFFB040, 0.6F); // the Sun shines (Dec 5)
            if (r < 2.5) {
                int col = com.spacemod.client.sky.BodyColours.dot(b);
                int d = b.parent == null ? 3 : 2;
                g.fill((int) sx - d, (int) sy - d, (int) sx + d + 1, (int) sy + d + 1, col);
            } else {
                double[] sun = b.parent == null ? null : view(sunPos.sub(b.position(t)).normalize(), t);
                boolean ringed = com.spacemod.planet.GasGiant.ringed(b);
                if (ringed) drawMapRings(g, b, t, c, true, behindHome ? homeR : 0); // Saturn (Dec 6): the far half first
                if (!homeMode && b.name.equals(fb.name) && dimOf(b) != null) drawFocusRaster(g, b, dimOf(b), sx, sy, r, sun, t);
                else drawSphere(g, b, sx, sy, r, sun, t, behindHome ? homeR : 0);
                if (ringed) drawMapRings(g, b, t, c, false, behindHome ? homeR : 0);
            }
            // a name only where it can be read (Dec 10: zoomed out, Sun / Nether / Overworld / Moon and
            // Jupiter's moons were written over each other, and over your path's pins): at least 24 px
            // from its parent on screen, or the body in focus
            boolean crowded = false;
            if (b.parent != null && !b.name.equals(fb.name)) {
                double[] pq = at.get(b.parent.name);
                if (pq != null) crowded = Math.hypot(q[0] / scale - pq[0] / scale, q[1] / scale - pq[1] / scale) < 24 + r;
            }
            if (r < Math.min(width, height) * 0.3 && !crowded) {
                int lc = b.name.equals(fb.name) ? 0xFFFFE080 : 0xFFD0D0D0;
                g.drawCenteredString(font, b.name, (int) sx, (int) (sy + Math.max(r, 3) + 3), lc);
            }
        }
        // spacecraft orbits round the other planets (round the home planet: drawOtherOrbits / drawFlight)
        // focused on any other body while you fly (Dec 10: only round Jupiter or Saturn was your full
        // path drawn; focused on Mars on the way there, it was one plain orbit round the Sun with no
        // encounter and no planned path): your path across every sphere of influence, the node and
        // its editor, as over home
        boolean ownScene = !homeMode && flying && planner.s != null && planner.homeBody() != null;
        for (com.spacemod.orbit.SolarSystem.Body b : order) {
            var dim = dimOf(b);
            // a body with no dimension (Jupiter, Dec 6) has no orbit list: your own orbit round it
            if (!ownScene && dim == null && b.parent != null && flying && planner.s != null && planner.homeBody() == b)
                drawOwnOrbit(g, b, t, c, homeMode ? homeR : 0, false);
            if (dim == null || (homeMode && b.name.equals(homeBody().name))) continue;
            if (b.radius / scale < 6 && b.parent != null) continue; // the Sun's orbits are far bigger than its disc
            drawCraftOrbits(g, b, dim, t, c, homeMode ? homeR : 0, ownScene);
        }
        if (ownScene) drawOwnOrbit(g, planner.homeBody(), t, c, 0, true);
    }

    /**
     * Every spacecraft's orbit round another planet (OrbitList, which the server now sends for
     * every round planet): states in that planet's inertial frame, placed in the solar system at
     * the planet. Parts behind that planet (or behind the home globe) are faint.
     */
    private void drawCraftOrbits(GuiGraphics g, com.spacemod.orbit.SolarSystem.Body b,
                                 net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dim,
                                 double t, com.spacemod.orbit.D3 c, double homeR, boolean ownElsewhere) {
        com.spacemod.flight.OrbitList list = com.spacemod.client.flight.FlightClient.orbits(dim.location());
        if (list == null || list.entries().isEmpty()) return;
        final com.spacemod.orbit.D3 at = b.position(t).sub(c);
        final double cx = width / 2.0, cy = height / 2.0, R = b.radius;
        final double[] centre = view(at, t);
        final double bx = cx + centre[0] / scale, by = cy - centre[1] / scale;
        com.spacemod.client.flight.NodePlanner.View v = new com.spacemod.client.flight.NodePlanner.View() {
            @Override
            public double[] project(com.spacemod.orbit.D3 r) {
                double[] q = view(at.add(b.fromLocal(r)), t);
                return new double[]{cx + q[0] / scale, cy - q[1] / scale};
            }

            @Override
            public boolean hidden(com.spacemod.orbit.D3 r) {
                double[] q = view(at.add(b.fromLocal(r)), t);
                double sx = cx + q[0] / scale, sy = cy - q[1] / scale;
                if (q[2] < centre[2] && Math.hypot(sx - bx, sy - by) < R / scale) return true;
                return homeR > 0 && q[2] < 0 && Math.hypot(sx - cx, sy - cy) < homeR;
            }
        };
        // your own ship: the entry right where your telemetry says you are (the list has no owner)
        boolean mineHere = !ownElsewhere && flying && planner.s != null && planner.homeBody() != null && b.name.equals(planner.homeBody().name);
        com.spacemod.orbit.D3 me = mineHere ? com.spacemod.orbit.Kepler.propagate(list.mu(), planner.s.r(), planner.s.v(), t - planner.now).r() : null;
        int i = 0;
        java.util.List<Runnable> last = new java.util.ArrayList<>(); // yours, drawn over the others
        for (com.spacemod.flight.OrbitList.Entry e : list.entries()) {
            com.spacemod.orbit.Kepler.State s;
            try {
                s = com.spacemod.orbit.Kepler.propagate(list.mu(), e.state().r(), e.state().v(), t - e.t());
            } catch (RuntimeException ex) {
                continue;
            }
            com.spacemod.orbit.Orbit o = com.spacemod.orbit.Orbit.of(list.mu(), s.r(), s.v());
            double ext = orbitExtent(o, s.r(), b);
            boolean mine = me != null && s.r().sub(me).length() < 25;
            // yours drawn by the node editor's scene (ownElsewhere): not again here
            if (ownElsewhere && flying && planner.s != null && planner.homeBody() != null && b.name.equals(planner.homeBody().name)) {
                com.spacemod.orbit.D3 mine2 = com.spacemod.orbit.Kepler.propagate(list.mu(), planner.s.r(), planner.s.v(), t - planner.now).r();
                if (s.r().sub(mine2).length() < 25) continue;
            }
            int hue = mine ? OWN_ORBIT : ORBIT_COLOURS[i++ % ORBIT_COLOURS.length];
            double[] q = v.project(s.r());
            boolean vis = !v.hidden(s.r());
            if (mine) {
                me = null; // only one
                last.add(() -> {
                    com.spacemod.client.flight.NodePlanner.drawOrbitPath(g, v, o.sample(720, R, ext), 0xFF000000 | hue, 0x60000000 | hue, 2.2F);
                    drawApsides(g, v, o, R);
                    g.fill((int) q[0] - 3, (int) q[1] - 3, (int) q[0] + 3, (int) q[1] + 3, 0xFFFFFFFF);
                    g.drawString(font, ownShipLabel() + orbitNote(o, R), (int) q[0] + 5, (int) q[1] - 4, 0xFFFFFFFF, true);
                });
                continue;
            }
            // while you fly, other ships are faint, named only under the mouse
            boolean quiet = flying;
            int line = quiet ? 0x70000000 | hue : 0xFF000000 | hue;
            com.spacemod.client.flight.NodePlanner.drawOrbitPath(g, v, o.sample(720, R, ext), line, quiet ? 0x20000000 | hue : 0x40000000 | hue, quiet ? 0.8F : 1.2F);
            g.fill((int) q[0] - 2, (int) q[1] - 2, (int) q[0] + 2, (int) q[1] + 2, vis ? line : 0x80000000 | hue);
            boolean hover = Math.hypot(mouseX - q[0], mouseY - q[1]) < 30;
            if (vis && (!quiet || hover)) g.drawString(font, e.label() + orbitNote(o, R), (int) q[0] + 4, (int) q[1] - 4, 0xFF000000 | hue, true);
        }
        for (Runnable r : last) r.run();
    }

    private static final int OWN_ORBIT = 0x66CCFF;

    /**
     * Your orbit's periapsis and apoapsis on the solar-system map (Dec 6: orbiting Enceladus and
     * looking from another body, e.g. Jupiter, your orbit had no periapsis): a dot and its height
     * at each, when the orbit is at least 30 px across on the screen and not round.
     */
    private void drawApsides(GuiGraphics g, com.spacemod.client.flight.NodePlanner.View v, com.spacemod.orbit.Orbit o, double R) {
        if (!(o.e > 1e-3)) return;
        com.spacemod.orbit.D3 pe = o.positionAt(0);
        double[] p = v.project(pe);
        if (p == null) return;
        double[] far = v.project(o.closed() ? o.positionAt(Math.PI) : pe.scale(-3));
        if (far == null || Math.hypot(far[0] - p[0], far[1] - p[1]) < 30) return;
        int col = v.hidden(pe) ? 0x8066CCFF : 0xFF66CCFF;
        g.fill((int) p[0] - 2, (int) p[1] - 2, (int) p[0] + 2, (int) p[1] + 2, col);
        g.drawString(font, String.format("Pe %,.0f m", o.rp - R), (int) p[0] + 4, (int) p[1] + 3, col, true);
        if (o.closed()) {
            com.spacemod.orbit.D3 ap = o.positionAt(Math.PI);
            double[] a = v.project(ap);
            if (a == null) return;
            int ca = v.hidden(ap) ? 0x8066CCFF : 0xFF66CCFF;
            g.fill((int) a[0] - 2, (int) a[1] - 2, (int) a[0] + 2, (int) a[1] + 2, ca);
            g.drawString(font, String.format("Ap %,.0f m", o.ra - R), (int) a[0] + 4, (int) a[1] + 3, ca, true);
        }
    }

    /** Your orbit round a body that has no orbit list (Jupiter: no dimension), from your telemetry. */
    /** The view the node editor draws through when round a body with no map of its own (Jupiter, Saturn), else null. */
    @javax.annotation.Nullable
    private com.spacemod.client.flight.NodePlanner.View giantView;

    /**
     * edit: the full node editor is drawn (your path across every sphere of influence, the node and
     * its handles, the planned path) round b, wherever the map is focused (Dec 10: before, only
     * focused on a giant), and takes the mouse; else just your orbit.
     */
    private void drawOwnOrbit(GuiGraphics g, com.spacemod.orbit.SolarSystem.Body b, double t, com.spacemod.orbit.D3 c, double homeR, boolean edit) {
        final com.spacemod.orbit.D3 at = b.position(t).sub(c);
        final double cx = width / 2.0, cy = height / 2.0, R = b.radius;
        final double[] centre = view(at, t);
        com.spacemod.client.flight.NodePlanner.View v = new com.spacemod.client.flight.NodePlanner.View() {
            @Override
            public double[] project(com.spacemod.orbit.D3 r) {
                double[] q = view(at.add(b.fromLocal(r)), t);
                return new double[]{cx + q[0] / scale, cy - q[1] / scale};
            }

            @Override
            public boolean hidden(com.spacemod.orbit.D3 r) {
                double[] q = view(at.add(b.fromLocal(r)), t);
                double sx = cx + q[0] / scale, sy = cy - q[1] / scale;
                double bx = cx + centre[0] / scale, by = cy - centre[1] / scale;
                if (q[2] < centre[2] && Math.hypot(sx - bx, sy - by) < R / scale) return true;
                return homeR > 0 && q[2] < 0 && Math.hypot(sx - cx, sy - cy) < homeR;
            }
        };
        if (edit) {
            // the editor works at its own time (now), the system map at its own (the same, unless
            // paused); draw it at the editor's
            final double tn = planner.now;
            final com.spacemod.orbit.D3 atN = b.position(tn).sub(c);
            final double[] centreN = view(atN, t);
            com.spacemod.client.flight.NodePlanner.View ve = new com.spacemod.client.flight.NodePlanner.View() {
                @Override
                public double[] project(com.spacemod.orbit.D3 r) {
                    double[] q = view(atN.add(b.fromLocal(r)), t);
                    return new double[]{cx + q[0] / scale, cy - q[1] / scale};
                }

                @Override
                public boolean hidden(com.spacemod.orbit.D3 r) {
                    double[] q = view(atN.add(b.fromLocal(r)), t);
                    double sx = cx + q[0] / scale, sy = cy - q[1] / scale;
                    double bx = cx + centreN[0] / scale, by = cy - centreN[1] / scale;
                    return q[2] < centreN[2] && Math.hypot(sx - bx, sy - by) < R / scale;
                }
            };
            giantView = ve;
            planner.drawScene(g, font, ve);
            return;
        }
        com.spacemod.orbit.Kepler.State s;
        try {
            s = com.spacemod.orbit.Kepler.propagate(b.mu, planner.s.r(), planner.s.v(), t - planner.now);
        } catch (RuntimeException ex) {
            return;
        }
        com.spacemod.orbit.Orbit o = com.spacemod.orbit.Orbit.of(b.mu, s.r(), s.v());
        double ext = orbitExtent(o, s.r(), b);
        com.spacemod.client.flight.NodePlanner.drawOrbitPath(g, v, o.sample(720, R, ext), 0xFF000000 | OWN_ORBIT, 0x60000000 | OWN_ORBIT, 2.2F);
        drawApsides(g, v, o, R);
        double[] q = v.project(s.r());
        if (q == null) return;
        g.fill((int) q[0] - 3, (int) q[1] - 3, (int) q[0] + 3, (int) q[1] + 3, 0xFFFFFFFF);
        g.drawString(font, ownShipLabel() + orbitNote(o, R), (int) q[0] + 5, (int) q[1] - 4, 0xFFFFFFFF, true);
    }
    private static String ownShipLabel() {
        var telemetry = com.spacemod.client.flight.FlightClient.latestTelemetry();
        return telemetry == null || telemetry.shipName().isEmpty() ? "You" : telemetry.shipName();
    }
    private double mouseX, mouseY;


    /**
     * A body as a sphere on the screen: each vertex a point of its visible half, coloured from its
     * sky texture where that point is on the body, and lit by the Sun (the Sun itself glows).
     * Triangles inside the home globe's disc are left out when the body is behind it.
     */
    /** drawSphere with the map as a texture: the lit map, then (the Overworld) its blue haze added on top. */
    private void drawTexturedSphere(GuiGraphics g, net.minecraft.resources.ResourceLocation texId, float[] px, float[] uvs,
                                    float[] lightOf, float[] hazeOf, boolean overworld, int rings, int sectors, double occluder) {
        org.joml.Matrix4f m = g.pose().last().pose();
        double cx = width / 2.0, cy = height / 2.0;
        var tess = com.mojang.blaze3d.vertex.Tesselator.getInstance();
        for (int pass = 0; pass < (overworld ? 2 : 1); pass++) {
            com.mojang.blaze3d.vertex.BufferBuilder buf;
            if (pass == 0) {
                com.mojang.blaze3d.systems.RenderSystem.setShader(net.minecraft.client.renderer.GameRenderer::getPositionTexColorShader);
                com.mojang.blaze3d.systems.RenderSystem.setShaderTexture(0, texId);
                buf = tess.begin(com.mojang.blaze3d.vertex.VertexFormat.Mode.TRIANGLES, com.mojang.blaze3d.vertex.DefaultVertexFormat.POSITION_TEX_COLOR);
            } else {
                com.mojang.blaze3d.systems.RenderSystem.setShader(net.minecraft.client.renderer.GameRenderer::getPositionColorShader);
                com.mojang.blaze3d.systems.RenderSystem.enableBlend();
                com.mojang.blaze3d.systems.RenderSystem.blendFunc(com.mojang.blaze3d.platform.GlStateManager.SourceFactor.ONE, com.mojang.blaze3d.platform.GlStateManager.DestFactor.ONE);
                buf = tess.begin(com.mojang.blaze3d.vertex.VertexFormat.Mode.TRIANGLES, com.mojang.blaze3d.vertex.DefaultVertexFormat.POSITION_COLOR);
            }
            int drawn = 0;
            float[] qu = new float[4];
            for (int i = 0; i < rings; i++) {
                for (int j = 0; j < sectors; j++) {
                    int j1 = (j + 1) % sectors;
                    int[] q = {i * sectors + j, i * sectors + j1, (i + 1) * sectors + j1, (i + 1) * sectors + j};
                    if (occluder > 0) {
                        double mx = (px[q[0] * 2] + px[q[2] * 2]) / 2, my = (px[q[0] * 2 + 1] + px[q[2] * 2 + 1]) / 2;
                        if (Math.hypot(mx - cx, my - cy) < occluder) continue;
                    }
                    // a quad across the map's date line: its u taken round the same way (the texture repeats)
                    float lo = 9, hi = -9;
                    for (int k = 0; k < 4; k++) { qu[k] = uvs[q[k] * 2]; lo = Math.min(lo, qu[k]); hi = Math.max(hi, qu[k]); }
                    if (hi - lo > 0.5F) for (int k = 0; k < 4; k++) if (qu[k] < 0.5F) qu[k] += 1.0F;
                    for (int k : new int[]{0, 1, 2, 0, 2, 3}) {
                        int v = q[k];
                        if (pass == 0) {
                            float l = lightOf[v] * (1.0F - hazeOf[v]);
                            buf.addVertex(m, px[v * 2], px[v * 2 + 1], 0).setUv(qu[k], uvs[v * 2 + 1]).setColor(l, l, l, 1.0F);
                        } else {
                            float h = lightOf[v] * hazeOf[v];
                            buf.addVertex(m, px[v * 2], px[v * 2 + 1], 0).setColor(0.55F * h, 0.72F * h, 1.00F * h, 1.0F);
                        }
                    }
                    drawn++;
                }
            }
            if (drawn > 0) com.mojang.blaze3d.vertex.BufferUploader.drawWithShader(buf.buildOrThrow());
            else buf.build();
        }
        com.mojang.blaze3d.systems.RenderSystem.defaultBlendFunc();
        com.mojang.blaze3d.systems.RenderSystem.enableCull();
    }

    /**
     * Saturn's rings on the map (Dec 6): its equator's annulus in the map's view, see-through by
     * GasGiant.ring, dark in Saturn's shadow; the half beyond Saturn's centre (far) or this side of
     * it. c: the map's centre (canonical); occluder: the home globe's radius when it hides things.
     */
    private void drawMapRings(GuiGraphics g, com.spacemod.orbit.SolarSystem.Body b, double t, com.spacemod.orbit.D3 c, boolean far, double occluder) {
        double R = b.radius, ro = com.spacemod.planet.GasGiant.ringOuter(b);
        double[] rows = com.spacemod.planet.GasGiant.ringSamples(b, 48); // Uranus (Dec 6): clustered on its narrow rings
        if (ro * R / scale < 2.5) return;
        com.spacemod.orbit.D3[] rp = com.spacemod.planet.GasGiant.ringPlane(b);
        com.spacemod.orbit.D3 centre = b.position(t).sub(c);
        com.spacemod.orbit.D3 sunDir = com.spacemod.orbit.Celestial.system().sun.position(t).sub(b.position(t)).normalize();
        com.spacemod.orbit.D3 nCan = rp[0].cross(rp[1]);
        double tilt = Math.abs(sunDir.dot(nCan)), light = 0.4 + 0.6 * Math.min(1.0, tilt * 4);
        double[] q0 = view(centre, t);
        double cx = width / 2.0, cy = height / 2.0;
        int nr = rows.length - 1, ns = 288;
        float[] px = new float[(nr + 1) * ns * 2], col = new float[(nr + 1) * ns * 4];
        boolean[] back = new boolean[(nr + 1) * ns];
        for (int i = 0; i <= nr; i++) {
            double rr = rows[i];
            float[] rc0 = com.spacemod.planet.GasGiant.ring(b.name, rr);
            boolean arcs = com.spacemod.planet.GasGiant.NEPTUNE.equals(b.name); // Neptune's arcs vary round the ring
            for (int k = 0; k < ns; k++) {
                double ph = 2 * Math.PI * k / ns;
                float[] rc = arcs ? com.spacemod.planet.GasGiant.ring(b.name, rr, ph) : rc0;
                com.spacemod.orbit.D3 off = rp[0].scale(Math.cos(ph) * rr * R).add(rp[1].scale(Math.sin(ph) * rr * R));
                double[] q = view(centre.add(off), t);
                int idx = i * ns + k;
                px[idx * 2] = (float) (cx + q[0] / scale);
                px[idx * 2 + 1] = (float) (cy - q[1] / scale);
                back[idx] = q[2] < q0[2];
                double along = off.dot(sunDir);
                // Saturn's shadow, its edge softened over a few mesh steps (Dec 6: a hard on/off per
                // vertex drew it as a staircase)
                double sh = along < 0 ? 0.1 + 0.9 * softEdge((off.sub(sunDir.scale(along)).length() - R) / (0.12 * R)) : 1.0;
                col[idx * 4] = (float) (rc[0] * light * sh);
                col[idx * 4 + 1] = (float) (rc[1] * light * sh);
                col[idx * 4 + 2] = (float) (rc[2] * light * sh);
                col[idx * 4 + 3] = rc[3];
            }
        }
        g.flush();
        com.mojang.blaze3d.systems.RenderSystem.disableCull();
        com.mojang.blaze3d.systems.RenderSystem.enableBlend();
        com.mojang.blaze3d.systems.RenderSystem.defaultBlendFunc();
        com.mojang.blaze3d.systems.RenderSystem.setShader(net.minecraft.client.renderer.GameRenderer::getPositionColorShader);
        org.joml.Matrix4f m = g.pose().last().pose();
        com.mojang.blaze3d.vertex.BufferBuilder buf = com.mojang.blaze3d.vertex.Tesselator.getInstance().begin(
                com.mojang.blaze3d.vertex.VertexFormat.Mode.TRIANGLES, com.mojang.blaze3d.vertex.DefaultVertexFormat.POSITION_COLOR);
        int drawn = 0;
        for (int i = 0; i < nr; i++) {
            for (int k = 0; k < ns; k++) {
                int k1 = (k + 1) % ns;
                int[] q = {i * ns + k, i * ns + k1, (i + 1) * ns + k1, (i + 1) * ns + k};
                if (back[q[0]] != far) continue;
                if (col[q[0] * 4 + 3] + col[q[2] * 4 + 3] < 0.01F) continue;
                if (occluder > 0) {
                    double mx = (px[q[0] * 2] + px[q[2] * 2]) / 2, my = (px[q[0] * 2 + 1] + px[q[2] * 2 + 1]) / 2;
                    if (Math.hypot(mx - cx, my - cy) < occluder) continue;
                }
                for (int v : new int[]{q[0], q[1], q[2], q[0], q[2], q[3]})
                    buf.addVertex(m, px[v * 2], px[v * 2 + 1], 0).setColor(col[v * 4], col[v * 4 + 1], col[v * 4 + 2], col[v * 4 + 3]);
                drawn++;
            }
        }
        if (drawn > 0) com.mojang.blaze3d.vertex.BufferUploader.drawWithShader(buf.buildOrThrow());
        else buf.build();
        com.mojang.blaze3d.systems.RenderSystem.enableCull();
    }

    /** 0 well inside (x below -0.5), 1 well outside (above 0.5), smooth between. */
    public static double softEdge(double x) {
        double u = Math.max(0, Math.min(1, x + 0.5));
        return u * u * (3 - 2 * u);
    }

    private void drawSphere(GuiGraphics g, com.spacemod.orbit.SolarSystem.Body b, double sx, double sy, double r,
                            @javax.annotation.Nullable double[] sun, double t, double occluder) {
        var dim = dimOf(b);
        com.spacemod.client.sky.SkyTextures.Tex tex = dim == null ? null : com.spacemod.client.sky.SkyTextures.get(dim);
        boolean overworld = b.name.equals("Overworld");
        int fallback = overworld ? 0x3C64B4 : 0x9C9B97;
        // finer as it gets bigger: about one ring per 2 GUI px of radius
        final int SPH_RINGS = (int) Math.max(12, Math.min(140, r / 2.0)), SPH_SECTORS = SPH_RINGS * 2;
        int n = (SPH_RINGS + 1) * SPH_SECTORS;
        float[] px = new float[n * 2], col = new float[n * 3];
        // with the planet's map as a texture (Nov 29: one colour per mesh point looked blurry):
        // per point its place on the map, its sunlight and its haze (added in a second pass)
        boolean giant = com.spacemod.planet.GasGiant.is(b);
        // Jupiter (Dec 6): its cloud texture, mipmapped (one colour per mesh point made swirly moire)
        net.minecraft.resources.ResourceLocation texId = giant && sun != null ? com.spacemod.client.sky.JupiterTexture.get(b.name)
                : sun == null || dim == null ? null : com.spacemod.client.sky.SkyTextures.texture(dim, tex, fallback);
        float[] uvs = new float[n * 2], lightOf = new float[n], hazeOf = new float[n];
        for (int i = 0; i <= SPH_RINGS; i++) {
            double rho = Math.sin(i / (double) SPH_RINGS * Math.PI / 2), nz = Math.sqrt(Math.max(0, 1 - rho * rho));
            for (int j = 0; j < SPH_SECTORS; j++) {
                double phi = 2 * Math.PI * j / SPH_SECTORS, u = rho * Math.cos(phi), v = rho * Math.sin(phi);
                int k = i * SPH_SECTORS + j;
                px[k * 2] = (float) (sx + u * r);
                px[k * 2 + 1] = (float) (sy - v * r);
                double rr, gg, bb;
                if (sun == null) { // the Sun
                    double limb = 0.75 + 0.25 * nz;
                    rr = 1.0 * limb;
                    gg = 0.93 * limb;
                    bb = 0.72 * limb;
                } else {
                    com.spacemod.orbit.D3 can = unview(u, v, nz, t);
                    if (giant) { // Jupiter (Dec 6): its cloud bands (texture), lit, a little darker at the limb
                        float[] uv = com.spacemod.client.sky.SkyTextures.uv(com.spacemod.planet.GasGiant.bodyFixed(b, can, t));
                        uvs[k * 2] = uv[0];
                        uvs[k * 2 + 1] = uv[1];
                        double lit = u * sun[0] + v * sun[1] + nz * sun[2];
                        lightOf[k] = (float) Math.min(1.0, (Math.max(0.0, Math.min(1.0, lit * 1.2 + 0.05)) + 0.07) * (0.72 + 0.28 * nz));
                        hazeOf[k] = 0.0F;
                        continue;
                    }
                    com.spacemod.orbit.D3 surf = com.spacemod.orbit.Celestial.canonicalToBody(dim, can, t);
                    if (texId != null) {
                        float[] uv = com.spacemod.client.sky.SkyTextures.uv(surf);
                        uvs[k * 2] = uv[0];
                        uvs[k * 2 + 1] = uv[1];
                        double lit = u * sun[0] + v * sun[1] + nz * sun[2];
                        lightOf[k] = (float) Math.min(1.0, Math.max(0.0, Math.min(1.0, lit * 1.2 + 0.05)) + 0.07);
                        hazeOf[k] = overworld ? (float) (0.15 + 0.45 * (1 - nz)) : 0.0F;
                        continue;
                    }
                    int cc = com.spacemod.client.sky.SkyTextures.sample(tex, surf, fallback);
                    rr = (cc >> 16 & 0xFF) / 255.0;
                    gg = (cc >> 8 & 0xFF) / 255.0;
                    bb = (cc & 0xFF) / 255.0;
                    if (overworld) {
                        double h = 0.15 + 0.45 * (1 - nz);
                        rr += (0.55 - rr) * h;
                        gg += (0.72 - gg) * h;
                        bb += (1.00 - bb) * h;
                    }
                    double lit = u * sun[0] + v * sun[1] + nz * sun[2];
                    double light = Math.max(0.0, Math.min(1.0, lit * 1.2 + 0.05)) + 0.07;
                    rr *= light;
                    gg *= light;
                    bb *= light;
                }
                col[k * 3] = (float) Math.min(1, rr);
                col[k * 3 + 1] = (float) Math.min(1, gg);
                col[k * 3 + 2] = (float) Math.min(1, bb);
            }
        }
        g.flush();
        com.mojang.blaze3d.systems.RenderSystem.disableCull();
        if (texId != null) {
            drawTexturedSphere(g, texId, px, uvs, lightOf, hazeOf, overworld, SPH_RINGS, SPH_SECTORS, occluder);
            return;
        }
        com.mojang.blaze3d.systems.RenderSystem.setShader(net.minecraft.client.renderer.GameRenderer::getPositionColorShader);
        org.joml.Matrix4f m = g.pose().last().pose();
        com.mojang.blaze3d.vertex.BufferBuilder buf = com.mojang.blaze3d.vertex.Tesselator.getInstance().begin(
                com.mojang.blaze3d.vertex.VertexFormat.Mode.TRIANGLES, com.mojang.blaze3d.vertex.DefaultVertexFormat.POSITION_COLOR);
        double cx = width / 2.0, cy = height / 2.0;
        int drawn = 0;
        for (int i = 0; i < SPH_RINGS; i++) {
            for (int j = 0; j < SPH_SECTORS; j++) {
                int j1 = (j + 1) % SPH_SECTORS;
                int a = i * SPH_SECTORS + j, b1 = i * SPH_SECTORS + j1, c2 = (i + 1) * SPH_SECTORS + j1, d = (i + 1) * SPH_SECTORS + j;
                if (occluder > 0) {
                    double mx = (px[a * 2] + px[c2 * 2]) / 2, my = (px[a * 2 + 1] + px[c2 * 2 + 1]) / 2;
                    if (Math.hypot(mx - cx, my - cy) < occluder) continue;
                }
                for (int v : new int[]{a, b1, c2, a, c2, d}) {
                    buf.addVertex(m, px[v * 2], px[v * 2 + 1], 0).setColor(col[v * 3], col[v * 3 + 1], col[v * 3 + 2], 1.0F);
                }
                drawn++;
            }
        }
        if (drawn > 0) com.mojang.blaze3d.vertex.BufferUploader.drawWithShader(buf.buildOrThrow());
        else buf.build();
        com.mojang.blaze3d.systems.RenderSystem.enableCull();
    }

    /** A click on a body (other than in the flight editor): focus it. */
    private boolean clickBody(double mouseX, double mouseY) {
        com.spacemod.orbit.SolarSystem.Body best = null;
        double bestD = Double.MAX_VALUE;
        String current = focusBody().name;
        for (Object[] o : bodyTargets) {
            if (((com.spacemod.orbit.SolarSystem.Body) o[0]).name.equals(current)) continue;
            double d = Math.hypot(mouseX - (double) o[1], mouseY - (double) o[2]);
            if (d <= (double) o[3] + 4 && d < bestD) {
                bestD = d;
                best = (com.spacemod.orbit.SolarSystem.Body) o[0];
            }
        }
        if (best == null) return false;
        setFocus(best);
        return true;
    }

    // ------------------------------------------------------------------ focused planet, drawn like the home map

    private DynamicTexture focusTex;
    private ResourceLocation focusId;
    private int focusTexW, focusTexH, focusVersion = -1;
    private String focusKey = "";
    private long focusMovedAt, focusDrawnAt;
    private boolean focusCoarse;

    private void releaseFocusTexture() {
        if (focusId != null) Minecraft.getInstance().getTextureManager().release(focusId);
        focusId = null;
        focusTex = null;
    }

    /**
     * The focused planet (not the one you are on) drawn per pixel from its real map colours
     * (RemoteMap: the server's pregen survey at 16, 4 or 1 block a pixel, whichever the zoom
     * needs), lit by the Sun; where no survey data has come yet, its sky picture. Redrawn when
     * the view moves (coarsely while it is moving), when map data arrives, and as it turns.
     */
    private void drawFocusRaster(GuiGraphics g, com.spacemod.orbit.SolarSystem.Body b,
                                 net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dim,
                                 double sx, double sy, double r, double[] sun, double t) {
        Planet p = Planets.round(dim);
        if (p == null) {
            drawSphere(g, b, sx, sy, r, sun, t, 0);
            return;
        }
        var window = Minecraft.getInstance().getWindow();
        int W = Math.max(16, window.getWidth()), H = Math.max(16, window.getHeight());
        if (focusTex == null || W != focusTexW || H != focusTexH) {
            releaseFocusTexture();
            focusTexW = W;
            focusTexH = H;
            focusTex = new DynamicTexture(new NativeImage(W, H, true));
            focusId = Minecraft.getInstance().getTextureManager().register("spacemod_worldmap_focus", focusTex);
            focusKey = "";
        }
        RemoteMap remote = RemoteMap.of(dim);
        long now = System.currentTimeMillis();
        String key = b.name + "/" + sysLat + "/" + sysLon + "/" + scale + "/" + width + "/" + height;
        boolean moved = !key.equals(focusKey);
        if (moved) {
            focusKey = key;
            focusMovedAt = now;
        }
        boolean settling = now - focusMovedAt < 150;
        boolean redraw = moved || (focusCoarse && !settling) || now - focusDrawnAt > 500
                || (remote.version != focusVersion && now - focusDrawnAt > 120);
        if (redraw) {
            int step = settling ? 3 : 1;
            fillFocus(focusTex.getPixels(), remote, p, dim, sx, sy, r, sun, t, step);
            focusTex.upload();
            focusVersion = remote.version;
            focusDrawnAt = now;
            focusCoarse = step > 1;
        }
        remote.pump();
        com.mojang.blaze3d.systems.RenderSystem.enableBlend();
        com.mojang.blaze3d.systems.RenderSystem.defaultBlendFunc();
        g.pose().pushPose();
        g.pose().scale(width / (float) W, height / (float) H, 1);
        g.blit(focusId, 0, 0, 0, 0, W, H, W, H);
        g.pose().popPose();
        com.mojang.blaze3d.systems.RenderSystem.disableBlend();
    }

    private void fillFocus(NativeImage img, RemoteMap remote, Planet p,
                           net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dim,
                           double sx, double sy, double r, double[] sun, double t, int step) {
        int W = img.getWidth(), H = img.getHeight();
        img.fillRect(0, 0, W, H, 0);
        remote.beginFill();
        double gpx = width / (double) W; // GUI px per window pixel
        // view axes -> the planet's body-fixed frame (one rotation for the whole picture)
        com.spacemod.orbit.D3 ax = com.spacemod.orbit.Celestial.canonicalToBody(dim, unview(1, 0, 0, t), t);
        com.spacemod.orbit.D3 ay = com.spacemod.orbit.Celestial.canonicalToBody(dim, unview(0, 1, 0, t), t);
        com.spacemod.orbit.D3 az = com.spacemod.orbit.Celestial.canonicalToBody(dim, unview(0, 0, 1, t), t);
        CubeSphere sph = CubeSphere.of(p.circumference());
        double bpp = scale * gpx; // blocks per window pixel
        int level = bpp <= 1.5 ? 1 : bpp <= 6 ? 4 : 16;
        com.spacemod.client.sky.SkyTextures.Tex sky = com.spacemod.client.sky.SkyTextures.get(dim);
        // relief (Dec 6): its ridges lit by the Sun, as from a real orbit (the Sun itself: none)
        final com.spacemod.planet.ReliefGrid relief = sun == null ? null : Relief.of(dim);
        final V3 lightB = sun == null ? null : new V3(ax.x() * sun[0] + ay.x() * sun[1] + az.x() * sun[2],
                ax.y() * sun[0] + ay.y() * sun[1] + az.y() * sun[2], ax.z() * sun[0] + ay.z() * sun[1] + az.z() * sun[2]).normalize();
        final double planetR = p.radius();
        boolean overworld = dim.equals(net.minecraft.world.level.Level.OVERWORLD);
        int fallback = overworld ? 0x3C64B4 : 0x9C9B97;
        int x0 = Math.max(0, (int) Math.floor((sx - r) / gpx)), x1 = Math.min(W, (int) Math.ceil((sx + r) / gpx) + 1);
        int y0 = Math.max(0, (int) Math.floor((sy - r) / gpx)), y1 = Math.min(H, (int) Math.ceil((sy + r) / gpx) + 1);
        if (x0 >= x1 || y0 >= y1) return;
        int rows = (y1 - y0 + step - 1) / step;
        int parts = Math.max(1, Math.min(rows, POOL.getParallelism() * 3));
        java.util.List<java.util.concurrent.Callable<Void>> tasks = new java.util.ArrayList<>(parts);
        for (int q = 0; q < parts; q++) {
            int ra = y0 + (int) ((long) rows * q / parts) * step, rb = y0 + (int) ((long) rows * (q + 1) / parts) * step;
            tasks.add(() -> {
                for (int j = ra; j < Math.min(rb, y1); j += step) {
                    double v = -((j + step * 0.5) * gpx - sy) / r;
                    for (int i = x0; i < x1; i += step) {
                        double u = ((i + step * 0.5) * gpx - sx) / r;
                        double rr = u * u + v * v;
                        if (rr > 1) continue;
                        double nz = Math.sqrt(1 - rr);
                        double px = ax.x() * u + ay.x() * v + az.x() * nz;
                        double py = ax.y() * u + ay.y() * v + az.y() * nz;
                        double pz = ax.z() * u + ay.z() * v + az.z() * nz;
                        V3 pv = new V3(px, py, pz);
                        Face face = sph.faceOf(pv);
                        int bx = (int) Math.floor(sph.wrapX(sph.x(face, pv))), bz = (int) Math.floor(sph.z(face, pv));
                        int c = remote.colour(bx, bz, level);
                        if (c == 0) c = com.spacemod.client.sky.SkyTextures.sample(sky, new com.spacemod.orbit.D3(px, py, pz), fallback);
                        double cr = (c >> 16 & 0xFF) / 255.0, cg = (c >> 8 & 0xFF) / 255.0, cb = (c & 0xFF) / 255.0;
                        if (overworld) { // a little air at the limb
                            double h = 0.35 * (1 - nz) * (1 - nz);
                            cr += (0.55 - cr) * h;
                            cg += (0.72 - cg) * h;
                            cb += (1.00 - cb) * h;
                        }
                        double lit = sun == null ? 1.0 : u * sun[0] + v * sun[1] + nz * sun[2]; // the Sun lights itself
                        double light = 0.14 + 0.86 * Math.max(0.0, Math.min(1.0, lit * 1.5 + 0.1));
                        if (relief != null && lit > -0.15) light *= relief.shade(pv, lightB, planetR, Relief.EXAGGERATION);
                        int ir = (int) Math.min(255, cr * light * 255), ig = (int) Math.min(255, cg * light * 255), ib = (int) Math.min(255, cb * light * 255);
                        int abgr = 0xFF000000 | ib << 16 | ig << 8 | ir;
                        for (int dj = 0; dj < step && j + dj < H; dj++)
                            for (int di = 0; di < step && i + di < W; di++) img.setPixelRGBA(i + di, j + dj, abgr);
                    }
                }
                return null;
            });
        }
        try {
            for (java.util.concurrent.Future<Void> f : POOL.invokeAll(tasks)) f.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException e) {
            throw new RuntimeException(e.getCause());
        }
    }

    private static final double[][] STARS = stars(700);

    private static double[][] stars(int n) {
        java.util.Random r = new java.util.Random(11);
        double[][] out = new double[n][4];
        for (int i = 0; i < n; i++) {
            double z = r.nextDouble() * 2 - 1, a = r.nextDouble() * Math.PI * 2, q = Math.sqrt(1 - z * z);
            out[i][0] = q * Math.cos(a);
            out[i][1] = z;
            out[i][2] = q * Math.sin(a);
            out[i][3] = 0.3 + 0.7 * Math.pow(r.nextDouble(), 3);
        }
        return out;
    }

    /**
     * Stars behind the globe, in flight: fixed directions in space (inertial), turned into the
     * planet's frame at the current time and seen past the globe (the directions behind it from
     * the viewer, spread with a gnomonic projection). In the space-fixed view they hold still,
     * which shows that it is the planet that turns; in the planet-fixed view they wheel slowly.
     */
    private void drawStars(GuiGraphics g, float partialTick) {
        if (!com.spacemod.client.flight.FlightClient.flying() && !zoomedOut()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        double t = clockTime(partialTick);
        double[][] f = frameShown();
        double disc = radius / scale + 1.5, focal = Math.min(width, height) * 0.9;
        double cx = width / 2.0, cy = height / 2.0;
        for (double[] st : STARS) {
            com.spacemod.orbit.D3 b = com.spacemod.orbit.Celestial.toBody(dim(), new com.spacemod.orbit.D3(st[0], st[1], st[2]), t);
            double z = b.x() * f[0][0] + b.y() * f[0][1] + b.z() * f[0][2];
            if (z > -0.05) continue; // only the sky beyond the globe, away from the viewer
            double x = b.x() * f[1][0] + b.y() * f[1][1] + b.z() * f[1][2];
            double y = b.x() * f[2][0] + b.y() * f[2][1] + b.z() * f[2][2];
            double sx = cx + x / -z * focal, sy = cy - y / -z * focal;
            if (sx < 0 || sy < 0 || sx >= width || sy >= height) continue;
            if (Math.hypot(sx - cx, sy - cy) < disc) continue; // behind the planet
            int c = (int) (st[3] * 230);
            g.fill((int) sx, (int) sy, (int) sx + 1, (int) sy + 1, 0xFF000000 | c << 16 | c << 8 | Math.min(255, c + 25));
        }
    }

    /** The planet's turn (degrees) now, from the shared celestial clock. */
    private double spinDegrees(float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return 0;
        return Math.toDegrees(com.spacemod.orbit.Celestial.rotationAngle(dim(), clockTime(partialTick)));
    }

    /**
     * In flight: keep the view's centre fixed in space (the planet turns under it, as in KSP's map
     * view), so an orbit doesn't slide over the map. A body-frame longitude is the inertial one
     * minus the planet's turn (Celestial.toBody = turnY(-angle)). Only redrawn once the turn moves
     * the picture by half a pixel.
     */
    private void followSpin(float partialTick) {
        // in flight, or zoomed out past the globe (the Moon's orbit should hold still)
        if (!(com.spacemod.client.flight.FlightClient.flying() || zoomedOut()) || !spaceFixed) {
            inertialLon = Double.NaN;
            return;
        }
        double spin = spinDegrees(partialTick);
        if (Double.isNaN(inertialLon)) inertialLon = lon0 + spin;
        double want = ((inertialLon - spin) % 360.0 + 540.0) % 360.0 - 180.0;
        double d = ((want - lon0) % 360.0 + 540.0) % 360.0 - 180.0;
        // the largest on-screen move this turn would cause: at the globe's rim (not at the view
        // centre, whose latitude factor goes to zero when looking down at a pole)
        double px = Math.abs(Math.toRadians(d)) * radius / scale;
        if (px >= 0.25) {
            lon0 = want;
            version++;
        }
    }

    private long lastLockLog;

    /**
     * Diagnostics (every 3 s while flying with the map open): where the orbit's plane points in
     * space (longitude of its ascending node, inertial and over the ground), where the view centre
     * points (inertial and over the ground), and where the orbit's node lands on the screen. If the
     * orbit holds still in space and the view follows the spin, the screen position stays put.
     */
    private void logLock(float partialTick) {
        long nowMs = System.currentTimeMillis();
        if (!com.spacemod.client.globe.GlobeConfig.DIAGNOSTIC_LOGS.get() || nowMs - lastLockLog < 3000 || planner.s == null) return;
        lastLockLog = nowMs;
        com.spacemod.orbit.D3 h = planner.s.r().cross(planner.s.v());
        com.spacemod.orbit.D3 node = new com.spacemod.orbit.D3(0, 1, 0).cross(h);
        double nodeLonInertial = Math.toDegrees(Math.atan2(node.z(), node.x()));
        double spinView = spinDegrees(partialTick);
        double spinOrbit = Math.toDegrees(com.spacemod.orbit.Celestial.rotationAngle(dim(), planner.now));
        com.spacemod.orbit.D3 nb = com.spacemod.orbit.Celestial.toBody(dim(), node.normalize(), planner.now);
        double[][] f = frameShown();
        double sx = nb.x() * f[1][0] + nb.y() * f[1][1] + nb.z() * f[1][2];
        double sy = nb.x() * f[2][0] + nb.y() * f[2][1] + nb.z() * f[2][2];
        com.spacemod.SpaceMod.LOGGER.info("[map lock] flying {} | orbit node: inertial lon {} deg, over ground lon {} deg | view: lon0 {} deg, inertial {} | spin view {} deg, spin at orbit time {} deg | node on screen ({}, {}) radii",
                com.spacemod.client.flight.FlightClient.flying(), String.format("%.2f", nodeLonInertial),
                String.format("%.2f", Math.toDegrees(Math.atan2(nb.z(), nb.x()))), String.format("%.2f", lon0),
                Double.isNaN(inertialLon) ? "off" : String.format("%.2f", ((inertialLon % 360) + 360) % 360),
                String.format("%.2f", spinView % 360), String.format("%.2f", spinOrbit % 360), String.format("%.3f", sx), String.format("%.3f", sy));
    }

    /** After the user moves the view: keep the new centre fixed in space. */
    private void reanchor() {
        if (!Double.isNaN(inertialLon)) inertialLon = lon0 + spinDegrees(0);
    }

    /**
     * In a spacecraft: the orbit drawn over the map, in the planet's frame as it lies right now
     * (the planet turns under it, so it slowly drifts against the ground), with the node editor.
     */
    private void drawFlight(GuiGraphics g, float partialTick) {
        flying = planner.update(partialTick);
        if (!flying) {
            frameButton = null;
            return;
        }
        final double[][] f = frameShown();
        final double now = planner.now;
        // round the Sun the telemetry is about the Sun, while the map shows the nearest planet
        // (Dec 2: the orbit was drawn as if about that planet, at the Sun's scale, so off screen):
        // move it to the map's planet, at the map's scale
        final com.spacemod.orbit.SolarSystem.Body hb = planner.homeBody(), mb = homeBody();
        final boolean shifted = hb != null && mb != null && hb != mb;
        final com.spacemod.orbit.D3 off = shifted ? mb.toLocal(hb.position(now).sub(mb.position(now))) : null;
        flightExtent = planner.extent() + (off == null ? 0 : off.length());
        final double k = scale / radius, R = shifted ? radius : planner.R;
        com.spacemod.client.flight.NodePlanner.View view = new com.spacemod.client.flight.NodePlanner.View() {
            private double[] xyz(com.spacemod.orbit.D3 r) {
                if (shifted) r = mb.toLocal(hb.fromLocal(r)).add(off);
                com.spacemod.orbit.D3 b = com.spacemod.orbit.Celestial.toBody(dim(), r, now).scale(1.0 / R);
                return new double[]{b.x() * f[1][0] + b.y() * f[1][1] + b.z() * f[1][2],
                        b.x() * f[2][0] + b.y() * f[2][1] + b.z() * f[2][2],
                        b.x() * f[0][0] + b.y() * f[0][1] + b.z() * f[0][2]};
            }

            @Override
            public double[] project(com.spacemod.orbit.D3 r) {
                double[] p = xyz(r);
                return new double[]{width / 2.0 + p[0] / k, height / 2.0 - p[1] / k};
            }

            @Override
            public boolean hidden(com.spacemod.orbit.D3 r) {
                double[] p = xyz(r);
                return p[2] < 0 && p[0] * p[0] + p[1] * p[1] < 1.0;
            }
        };
        planner.drawScene(g, font, view);
        logLock(partialTick);
        float small = com.spacemod.client.flight.NodePlanner.SMALL;
        planner.drawPanel(g, font, (int) (width - 344 * small - 4), 6, true, small);
        com.spacemod.client.flight.NodePlanner.drawKeys(g, font, 6, height - 36, width, small);
        com.spacemod.client.flight.FlightClient.drawMapHud(g, partialTick, width, height);
        drawFrameButton(g);
        drawPlanButtons(g);
    }

    /** Largest orbit extent (blocks from the centre) among the other crafts drawn, for the zoom-out limit. */
    private double othersExtent;

    /**
     * Not piloting: every spacecraft's orbit around this planet (OrbitList from the server), each
     * with a dot where the craft is now and its name. Piloting: only your own orbit (drawFlight).
     */
    private void drawOtherOrbits(GuiGraphics g, float partialTick) {
        othersExtent = 0;
        com.spacemod.flight.OrbitList list = com.spacemod.client.flight.FlightClient.orbits(dim().location());
        Minecraft mc = Minecraft.getInstance();
        if (list == null || list.entries().isEmpty() || mc.level == null) return;
        double now = com.spacemod.orbit.Celestial.time(mc.level.getGameTime(), partialTick);
        final double[][] f = frameShown();
        final double k = scale / radius, R = list.radius();
        com.spacemod.client.flight.NodePlanner.View view = new com.spacemod.client.flight.NodePlanner.View() {
            private double[] xyz(com.spacemod.orbit.D3 r) {
                com.spacemod.orbit.D3 b = com.spacemod.orbit.Celestial.toBody(dim(), r, now).scale(1.0 / R);
                return new double[]{b.x() * f[1][0] + b.y() * f[1][1] + b.z() * f[1][2],
                        b.x() * f[2][0] + b.y() * f[2][1] + b.z() * f[2][2],
                        b.x() * f[0][0] + b.y() * f[0][1] + b.z() * f[0][2]};
            }

            @Override
            public double[] project(com.spacemod.orbit.D3 r) {
                double[] p = xyz(r);
                return new double[]{width / 2.0 + p[0] / k, height / 2.0 - p[1] / k};
            }

            @Override
            public boolean hidden(com.spacemod.orbit.D3 r) {
                double[] p = xyz(r);
                return p[2] < 0 && p[0] * p[0] + p[1] * p[1] < 1.0;
            }
        };
        int i = 0;
        for (com.spacemod.flight.OrbitList.Entry e : list.entries()) {
            com.spacemod.orbit.Kepler.State s;
            try {
                s = com.spacemod.orbit.Kepler.propagate(list.mu(), e.state().r(), e.state().v(), now - e.t());
            } catch (RuntimeException ex) {
                continue;
            }
            com.spacemod.orbit.Orbit o = com.spacemod.orbit.Orbit.of(list.mu(), s.r(), s.v());
            double ext = orbitExtent(o, s.r(), homeBody());
            othersExtent = Math.max(othersExtent, ext);
            int hue = ORBIT_COLOURS[i++ % ORBIT_COLOURS.length];
            com.spacemod.client.flight.NodePlanner.drawOrbitPath(g, view, o.sample(720, R, ext), 0xFF000000 | hue, 0x40000000 | hue, 1.2F);
            double[] q = view.project(s.r());
            if (q == null) continue;
            boolean vis = !view.hidden(s.r());
            int dot = vis ? 0xFF000000 | hue : 0x80000000 | hue;
            g.fill((int) q[0] - 2, (int) q[1] - 2, (int) q[0] + 2, (int) q[1] + 2, dot);
            if (vis) g.drawString(font, e.label() + orbitNote(o, R), (int) q[0] + 4, (int) q[1] - 4, 0xFF000000 | hue, true);
        }
    }

    /** " · Pe 120 m", " · impact" (periapsis below the surface) or " · escape" after a ship's name. */
    private static String orbitNote(com.spacemod.orbit.Orbit o, double R) {
        if (o.rp < R) return " · impact";
        String pe = String.format(" · Pe %.0f m", o.rp - R);
        return o.closed() ? pe : pe + ", escape";
    }

    /**
     * How far out to draw an orbit: to its apoapsis (a little past), but within the body's sphere
     * of influence, and always as far as the ship is now. It was capped at 6 radii: ships 8-14 km
     * out on the 4096 world (6 R = 3.9 km) had no line at all (Nov 28).
     */
    private static double orbitExtent(com.spacemod.orbit.Orbit o, com.spacemod.orbit.D3 rNow, com.spacemod.orbit.SolarSystem.Body b) {
        double soi = Double.isFinite(b.soi) ? b.soi : sunExtent(); // the Sun: past the outermost planet
        double ext = Double.isFinite(o.ra) && o.ra > 0 ? o.ra * 1.02 : soi;
        return Math.max(Math.min(ext, soi), rNow.length() * 1.02);
    }

    /** How far orbits round the Sun are drawn: twice the outermost planet's distance. */
    private static double sunExtent() {
        double far = 0;
        for (com.spacemod.orbit.SolarSystem.Body b : com.spacemod.orbit.Celestial.system().bodies())
            if (b.parent != null && b.parent.parent == null && b.orbit != null) far = Math.max(far, b.orbit.a()); // circular orbits
        return far > 0 ? 2 * far : 1e6;
    }

    private static final int[] ORBIT_COLOURS = {0x66CCFF, 0xFFB347, 0x9CFF8A, 0xFF7AD9, 0xFFF07A, 0xB7A0FF};

    private void toggleFrame() {
        spaceFixed = !spaceFixed;
        inertialLon = Double.NaN; // re-anchored where the view is now (no jump)
    }

    /** The view-frame toggle, under the title: which frame is showing, and how to switch. */
    private void drawFrameButton(GuiGraphics g) {
        String key = com.spacemod.client.flight.FlightClient.MAP_FRAME.getTranslatedKeyMessage().getString();
        String label = "View: " + (spaceFixed ? "Space-fixed" : "Planet-fixed") + "  [" + key + "]";
        String note = spaceFixed ? "orbit holds still, planet turns under it" : "view holds still over the ground, orbit drifts west";
        int x = 6, y = 20, w = font.width(label) + 8;
        g.fill(x, y, x + w, y + 12, 0xC0202020);
        int edge = spaceFixed ? 0xFF66CCFF : 0xFFE8E070;
        g.fill(x, y, x + w, y + 1, edge);
        g.fill(x, y + 11, x + w, y + 12, edge);
        g.fill(x, y, x + 1, y + 12, edge);
        g.fill(x + w - 1, y, x + w, y + 12, edge);
        g.drawString(font, label, x + 4, y + 2, edge, false);
        com.spacemod.client.flight.FlightHud.small(g, font, note + " · click to switch", x + 1, y + 14, 0xFF909090, 0.65F);
        frameButton = new int[]{x, y, x + w, y + 12};
    }

    /**
     * Under the view toggle: "Plan to" buttons for the other planets and moons (TransferPlanner on
     * the server sets a maneuver node aimed at a periapsis above the target), and in space the time
     * warp buttons: to the node, and off.
     */
    private void drawPlanButtons(GuiGraphics g) {
        planButtons.clear();
        int x = 6, y = 44;
        // the body you are round (in space round Jupiter the map is the Sun's: Dec 6)
        String home = planner.s != null && planner.homeBody() != null ? planner.homeBody().name : homeBody().name;
        com.spacemod.flight.FlightNet.Telemetry tel = com.spacemod.client.flight.FlightClient.latestTelemetry();
        java.util.List<String[]> items = new java.util.ArrayList<>();
        // round Jupiter (Dec 6): its moons
        // round Saturn (Dec 6): Titan and Enceladus; from either giant, the other one too
        String[] targets = home.equals("Jupiter") ? new String[]{"Io", "Europa", "Ganymede", "Callisto", "Saturn"}
                : home.equals("Io") || home.equals("Europa") || home.equals("Ganymede") || home.equals("Callisto")
                ? new String[]{"Io", "Europa", "Ganymede", "Callisto", "Jupiter"}
                : home.equals("Saturn") ? new String[]{"Titan", "Enceladus", "Jupiter", "Uranus"}
                : home.equals("Titan") || home.equals("Enceladus") ? new String[]{"Titan", "Enceladus", "Saturn"}
                // round Uranus (Dec 6): its five moons
                : home.equals("Uranus") ? new String[]{"Miranda", "Ariel", "Umbriel", "Titania", "Oberon", "Saturn", "Neptune"}
                : java.util.List.of("Miranda", "Ariel", "Umbriel", "Titania", "Oberon").contains(home)
                ? new String[]{"Miranda", "Ariel", "Umbriel", "Titania", "Oberon", "Uranus"}
                // round Neptune (Dec 6): Triton
                : home.equals("Neptune") ? new String[]{"Triton", "Uranus", "Pluto"}
                : home.equals("Triton") ? new String[]{"Neptune"}
                // round Pluto (Dec 6): Charon, and back in
                : home.equals("Pluto") ? new String[]{"Charon", "Neptune", "Overworld"}
                : home.equals("Charon") ? new String[]{"Pluto"}
                : new String[]{"Moon", "Mars", "Nether", "Jupiter", "Saturn", "Uranus", "Neptune", "Pluto", "Overworld"};
        // the destinations go in one "Plan" drop-down (Dec 8, user: "a planner menu or popup button so it
        // doesn't clutter the screen"); the few contextual buttons (auto burn, warp) stay beside it
        java.util.List<String[]> dests = new java.util.ArrayList<>();
        for (String b : targets) {
            if (b.equals(home) || (home.equals("Sun") && b.equals("Moon"))) continue; // round the Sun: the planets only
            dests.add(new String[]{b, "plan:" + b});
        }
        if (!dests.isEmpty()) items.add(new String[]{planMenuOpen ? "Plan \u25B4" : "Plan \u25BE", "menu:plan"});
        // auto burn (Dec 5): with a node, anywhere you fly
        if (tel != null && tel.pilot() && (tel.nodeActive() || tel.auto() != 0))
            items.add(new String[]{tel.auto() == 0 ? "Auto burn" : "Auto burn off", "auto:" + (tel.auto() == 0 ? "on" : "off")});
        if (com.spacemod.client.space.OrbitView.ready()) {
            if (tel != null && tel.nodeActive()) items.add(new String[]{"Warp to node", "warp:node"});
            if (com.spacemod.client.space.OrbitView.warp() > 1.0001) items.add(new String[]{"Warp off", "warp:off"});
        }
        for (String[] it : items) {
            int w = font.width(it[0]) + 8;
            boolean warpBtn = it[1].startsWith("warp:");
            int edge = warpBtn ? 0xFFFFC040 : it[1].startsWith("auto:") ? 0xFFFF9030 : 0xFF9AE6A0;
            g.fill(x, y, x + w, y + 12, 0xC0202020);
            g.fill(x, y, x + w, y + 1, edge);
            g.fill(x, y + 11, x + w, y + 12, edge);
            g.fill(x, y, x + 1, y + 12, edge);
            g.fill(x + w - 1, y, x + w, y + 12, edge);
            g.drawString(font, it[0], x + 4, y + 2, edge, false);
            planButtons.add(new Object[]{new int[]{x, y, x + w, y + 12}, it[1]});
            x += w + 4;
        }

        double c = com.spacemod.client.space.OrbitView.clock(), wr = com.spacemod.client.space.OrbitView.warp();
        if (com.spacemod.client.space.OrbitView.ready() && (c >= 0.5 || wr > 1.0001)) {
            String s = (wr > 1.0001 ? "Time warp " + com.spacemod.space.TimeWarp.rateName(wr) + " · " : "") + "your clock: " + com.spacemod.space.TimeWarp.clockText(c);
            com.spacemod.client.flight.FlightHud.small(g, font, s, 7, y + 14, 0xFFFFC040, 0.65F);
        }
        // the open drop-down: one row per destination, under the Plan button, over everything else
        if (planMenuOpen && !dests.isEmpty()) {
            int mx0 = 6, my0 = y + 13, rowH = 12, mw = font.width("Plan to ") + 8;
            for (String[] d : dests) mw = Math.max(mw, font.width("Plan to " + d[0]) + 12);
            g.pose().pushPose();
            g.pose().translate(0, 0, 300);
            g.fill(mx0 - 1, my0 - 1, mx0 + mw + 1, my0 + dests.size() * rowH + 1, 0xFF9AE6A0);
            int ry = my0;
            for (String[] d : dests) {
                boolean over = lastMouseX >= mx0 && lastMouseX < mx0 + mw && lastMouseY >= ry && lastMouseY < ry + rowH;
                g.fill(mx0, ry, mx0 + mw, ry + rowH, over ? 0xF0304830 : 0xF0181C18);
                g.drawString(font, "Plan to " + d[0], mx0 + 5, ry + 2, over ? 0xFFFFFFFF : 0xFF9AE6A0, false);
                planButtons.add(0, new Object[]{new int[]{mx0, ry, mx0 + mw, ry + rowH}, d[1]}); // checked first: it lies on top
                ry += rowH;
            }
            g.pose().popPose();
        }
    }

    /** The Plan drop-down is open (Dec 8). */
    private static boolean planMenuOpen;
    private double lastMouseX = -1, lastMouseY = -1;

    private boolean clickPlan(double mx, double my) {
        boolean wasOpen = planMenuOpen;
        planMenuOpen = false; // any click closes the drop-down (a click on Plan opens it again below)
        for (Object[] b : planButtons) {
            int[] r = (int[]) b[0];
            if (mx < r[0] || mx >= r[2] || my < r[1] || my >= r[3]) continue;
            String what = (String) b[1];
            if (what.equals("menu:plan")) {
                planMenuOpen = !wasOpen;
            } else if (what.startsWith("plan:")) {
                net.neoforged.neoforge.network.PacketDistributor.sendToServer(new com.spacemod.space.TimeWarp.PlanRequest(what.substring(5).toLowerCase()));
            } else if (what.startsWith("auto:")) {
                net.neoforged.neoforge.network.PacketDistributor.sendToServer(new com.spacemod.flight.FlightNet.AutoBurn(what.equals("auto:on")));
            } else if (what.equals("warp:node")) {
                net.neoforged.neoforge.network.PacketDistributor.sendToServer(new com.spacemod.space.TimeWarp.Request(10000, "node"));
            } else {
                net.neoforged.neoforge.network.PacketDistributor.sendToServer(new com.spacemod.space.TimeWarp.Request(1, ""));
            }
            return true;
        }
        return false;
    }

    @Override
    public void tick() {
        planner.tick();
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!home()) {
            if (flying && giantView != null) { // round Jupiter or Saturn: the node editor and Plan buttons (Dec 6)
                if (button == 0 && clickPlan(mouseX, mouseY)) return true;
                if (button == 0 && com.spacemod.client.flight.FlightClient.mapClick(mouseX, mouseY)) return true;
                if (planner.mouseClicked(mouseX, mouseY, button)) return true;
            }
            if (button == 0 && clickBody(mouseX, mouseY)) return true;
            return super.mouseClicked(mouseX, mouseY, button);
        }
        if (flying && button == 0 && frameButton != null && mouseX >= frameButton[0] && mouseX < frameButton[2]
                && mouseY >= frameButton[1] && mouseY < frameButton[3]) {
            toggleFrame();
            return true;
        }
        if (flying && button == 0 && clickPlan(mouseX, mouseY)) return true;
        if (flying && button == 0 && com.spacemod.client.flight.FlightClient.mapClick(mouseX, mouseY)) return true;
        if (flying && planner.mouseClicked(mouseX, mouseY, button)) return true;
        if (button == 0 && clickBody(mouseX, mouseY)) return true;
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        planner.mouseReleased();
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        // the map fills the screen
    }

    /**
     * Latitude/longitude lines every 15 degrees (equator brighter), drawn as thin lines on top of
     * the map so they are crisp whatever stage of the image is showing.
     */
    private void drawGraticule(GuiGraphics g) {
        double[][] f = frameShown();
        double k = scale / radius;
        double cx = width / 2.0, cy = height / 2.0;
        for (int lat = -75; lat <= 75; lat += 15) {
            int colour = lat == 0 ? 0xB0FFE080 : 0x40FFFFFF;
            double[] prev = null;
            for (int lon = -180; lon <= 180; lon += 2) {
                double[] p = project(f, CubeSphere.fromLatLon(lat, lon), k);
                if (prev != null && p != null) line(g, cx + prev[0], cy + prev[1], cx + p[0], cy + p[1], lat == 0 ? 1.5F : 1F, colour);
                prev = p;
            }
        }
        for (int lon = -180; lon < 180; lon += 15) {
            double[] prev = null;
            for (int lat = -88; lat <= 88; lat += 2) {
                double[] p = project(f, CubeSphere.fromLatLon(lat, lon), k);
                if (prev != null && p != null) line(g, cx + prev[0], cy + prev[1], cx + p[0], cy + p[1], 1F, 0x40FFFFFF);
                prev = p;
            }
        }
    }

    /** Liang-Barsky: the part of a segment inside a rectangle, or null. */
    private static double[] clip(double x0, double y0, double x1, double y1, double xmin, double ymin, double xmax, double ymax) {
        double dx = x1 - x0, dy = y1 - y0, a = 0, b = 1;
        double[] p = {-dx, dx, -dy, dy}, q = {x0 - xmin, xmax - x0, y0 - ymin, ymax - y0};
        for (int i = 0; i < 4; i++) {
            if (p[i] == 0) {
                if (q[i] < 0) return null;
                continue;
            }
            double r = q[i] / p[i];
            if (p[i] < 0) a = Math.max(a, r);
            else b = Math.min(b, r);
            if (a > b) return null;
        }
        return new double[]{x0 + a * dx, y0 + a * dy, x0 + b * dx, y0 + b * dy};
    }

    /** A straight line of the given width (GUI px) as a thin turned rectangle. */
    private static void line(GuiGraphics g, double x1, double y1, double x2, double y2, float w, int argb) {
        double len = Math.hypot(x2 - x1, y2 - y1);
        if (len < 1e-6) return;
        g.pose().pushPose();
        g.pose().translate(x1, y1, 0);
        g.pose().mulPose(new org.joml.Quaternionf().rotateZ((float) Math.atan2(y2 - y1, x2 - x1)));
        g.pose().scale((float) (len + 0.5) / 64F, w / 64F, 1F);
        g.fill(0, -32, 64, 32, argb);
        g.pose().popPose();
    }

    /** White arrow at the player's real position, pointing where they face (true heading). */
    private void drawPlayer(GuiGraphics g) {
        TruePosition t = spaceMode ? null : com.spacemod.client.SpaceModClient.mapPosition();
        double[] at = here(); // in space: the point under you, no heading
        LocalPlayer player = Minecraft.getInstance().player;
        if (at == null || player == null) return;
        double[][] f = frameShown();
        double k = scale / radius;
        V3 here = CubeSphere.fromLatLon(at[0], at[1]);
        double[] s = project(f, here, k);
        if (s == null) return;
        double ax = 0, ay = -1; // arrow direction on screen; default up
        if (t != null && (t.northX() != 0 || t.northZ() != 0)) {
            // true heading -> a point a little way along it -> screen direction
            double yaw = Math.toRadians(player.getYRot());
            double fx = -Math.sin(yaw), fz = Math.cos(yaw);
            double nx = t.northX(), nz = t.northZ(), ex = -nz, ez = nx;
            double bearing = Math.atan2(fx * ex + fz * ez, fx * nx + fz * nz);
            double la = Math.toRadians(t.lat()), lo = Math.toRadians(t.lon());
            double[] north = {-Math.sin(la) * Math.cos(lo), Math.cos(la), -Math.sin(la) * Math.sin(lo)};
            double[] east = {-Math.sin(lo), 0, Math.cos(lo)};
            double d = 1e-3;
            V3 ahead = new V3(here.x() + d * (Math.cos(bearing) * north[0] + Math.sin(bearing) * east[0]),
                    here.y() + d * (Math.cos(bearing) * north[1] + Math.sin(bearing) * east[1]),
                    here.z() + d * (Math.cos(bearing) * north[2] + Math.sin(bearing) * east[2]));
            double[] s2 = project(f, ahead, k);
            if (s2 != null && Math.hypot(s2[0] - s[0], s2[1] - s[1]) > 1e-9) {
                double len = Math.hypot(s2[0] - s[0], s2[1] - s[1]);
                ax = (s2[0] - s[0]) / len;
                ay = (s2[1] - s[1]) / len;
            }
        }
        g.pose().pushPose();
        g.pose().translate(width / 2.0 + s[0], height / 2.0 + s[1], 0);
        g.pose().mulPose(new org.joml.Quaternionf().rotateZ((float) (Math.atan2(ay, ax) + Math.PI / 2)));
        g.fill(-4, -4, 5, 5, 0x80000000);
        for (int row = 0; row < 6; row++) g.fill(-row, -4 + row, row + 1, -3 + row, 0xFFFFFFFF);
        g.fill(0, -5, 1, -4, 0xFFFF4040);
        g.pose().popPose();
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dx, double dy) {
        if (!home()) {
            if (flying && giantView != null && planner.mouseDragged(mouseX, mouseY, dx, dy)) return true;
            double turn = Math.min(0.4, Math.toDegrees(scale / focusBody().radius)); // close in: slower
            sysLat = Math.max(-89.9, Math.min(89.9, sysLat + dy * turn));
            sysLon = ((sysLon - dx * turn) % 360.0 + 540.0) % 360.0 - 180.0;
            return true;
        }
        if (planner.mouseDragged(mouseX, mouseY, dx, dy)) return true;
        double deg = Math.min(0.4, Math.toDegrees(scale / radius)); // zoomed out: turn the view, not fling it
        lat0 = clampLat(lat0 + dy * deg);
        lon0 -= dx * deg / Math.max(0.05, Math.cos(Math.toRadians(lat0)));
        lon0 = ((lon0 + 540.0) % 360.0) - 180.0;
        version++;
        userVersion++;
        reanchor();
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        double before = scale;
        glide = false; // your own zoom wins
        // Shift: four times the step (Dec 10: from close in on a planet out to the whole system took
        // about 50 notches on the 4096 world)
        double notch = hasShiftDown() ? 0.4096 : 0.8;
        scale = Math.max(minScale(), Math.min(maxScale(), scale * Math.pow(notch, scrollY)));
        if (home()) rememberedScale = Math.min(scale, radius / (Math.min(width, height) * 0.42));
        if (scale != before) {
            version++;
            userVersion++;
        }
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if (planMenuOpen && key == GLFW.GLFW_KEY_ESCAPE) { // Esc closes the Plan drop-down first (Dec 8)
            planMenuOpen = false;
            return true;
        }
        if (key == GLFW.GLFW_KEY_TAB) {
            cycleFocus();
            return true;
        }
        if (!home() && key == GLFW.GLFW_KEY_C && !hasControlDown()) {
            setFocus(homeBody());
            scale = rememberedScale;
            centreOnPlayer();
            return true;
        }
        if (!home()) {
            if (flying && giantView != null && planner.keyPressed(key)) return true;
            if (Minimap.OPEN_MAP.matches(key, scan)) {
                onClose();
                return true;
            }
            return super.keyPressed(key, scan, modifiers);
        }
        if (flying && com.spacemod.client.flight.FlightClient.MAP_FRAME.matches(key, scan)) {
            toggleFrame();
            return true;
        }
        if (flying && planner.keyPressed(key)) return true;
        if (key == GLFW.GLFW_KEY_C && !hasControlDown()) {
            centreOnPlayer();
            reanchor();
            return true;
        }
        if (key == GLFW.GLFW_KEY_K && !hasControlDown()) {
            com.spacemod.client.weather.MapClouds.toggle();
            return true;
        }
        if (Minimap.OPEN_MAP.matches(key, scan)) {
            onClose();
            return true;
        }
        return super.keyPressed(key, scan, modifiers);
    }

    @Override
    public void resize(Minecraft mc, int w, int h) {
        super.resize(mc, w, h);
        scale = Math.min(scale, maxScale());
        version++;
        userVersion++;
    }

    /** Opens the map if the player is on a round planet. */
    public static void open() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.screen != null) return;
        Planet planet = Planets.round(mc.level.dimension());
        if (planet == null && com.spacemod.client.space.OrbitView.soiPlanet() != null) {
            mc.setScreen(new WorldMapScreen(com.spacemod.client.space.OrbitView.soiPlanet(), true));
            return;
        }
        if (planet == null) {
            if (mc.player != null) mc.player.displayClientMessage(Component.literal("The world map is only on round planets for now"), true);
            return;
        }
        mc.setScreen(new WorldMapScreen(planet));
    }
}
