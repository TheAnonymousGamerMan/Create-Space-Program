package com.spacemod.client.weather;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.spacemod.SpaceMod;
import com.spacemod.client.sky.LocalSky;
import com.spacemod.planet.CubeSphere.V3;
import com.spacemod.planet.GlobeFrame;
import com.spacemod.planet.Planet;
import com.spacemod.weather.CloudField;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import javax.annotation.Nullable;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The cheap distant cloud layer: a shell round the planet at the clouds' middle height, seen from
 * orbit and high up (drawn with the globe, GlobeRenderer) and beyond the 3D clouds' reach from
 * lower down (drawn on its own, after the sky).
 *
 * <p>One texture per face of its own equiangular cube map, made from CloudField on a background
 * thread: per texel, how cloudy that column is (where the 3D clouds would have any cloud block) and
 * how dark. Texels are placed so the first and last sit exactly on the face edges, and textures are
 * clamped and filtered linearly, so two faces sample the very same directions along their shared
 * edge: no seams at cube edges or corners. Each vertex is lit by the real Sun (day side bright,
 * warm along the terminator, dark at night). Round you, where the 3D clouds are drawn, the shell
 * fades out over the last quarter of their distance, so the two meet without doubling; and wherever
 * the planet is in the way the shell isn't drawn.
 */
public final class CloudShell {
    private CloudShell() {}

    private static final int MESH = 48; // quads per face edge
    /** Face frames of the shell's own cube map: forward, u axis, v axis. */
    private static final double[][][] FACES = {
            {{1, 0, 0}, {0, 0, -1}, {0, 1, 0}}, {{-1, 0, 0}, {0, 0, 1}, {0, 1, 0}},
            {{0, 1, 0}, {1, 0, 0}, {0, 0, -1}}, {{0, -1, 0}, {1, 0, 0}, {0, 0, 1}},
            {{0, 0, 1}, {1, 0, 0}, {0, 1, 0}}, {{0, 0, -1}, {-1, 0, 0}, {0, 1, 0}}};

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "spacemod cloud shell");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });

    private record Built(byte[][] rgba, int res, String dim, double ms, double seconds) {}

    @Nullable private static Future<Built> job;
    @Nullable private static Built shown;
    private static final DynamicTexture[] TEX = new DynamicTexture[6];
    private static final ResourceLocation[] IDS = new ResourceLocation[6];
    private static long lastStart;
    private static double lastDrawMs;
    private static long frames, framesInGlobe;
    private static long lastDrawMillis;

    public static void init() {
        NeoForge.EVENT_BUS.addListener(EventPriority.LOW, RenderLevelStageEvent.class, CloudShell::onStage);
    }

    static boolean enabled() {
        try { return CloudConfig.ENABLED.get() && CloudConfig.ORBIT.get(); } catch (IllegalStateException e) { return false; }
    }

    // ------------------------------------------------------------------ the cube map

    static V3 dir(int f, double a, double b) {
        double[][] F = FACES[f];
        double ta = Math.tan(a), tb = Math.tan(b);
        return new V3(F[0][0] + ta * F[1][0] + tb * F[2][0], F[0][1] + ta * F[1][1] + tb * F[2][1], F[0][2] + ta * F[1][2] + tb * F[2][2]).normalize();
    }

    /** Face and angles (a, b) of a direction, or null if it isn't on that face. */
    @Nullable
    static double[] onFace(int f, V3 d) {
        double[][] F = FACES[f];
        double fw = d.x() * F[0][0] + d.y() * F[0][1] + d.z() * F[0][2];
        if (fw <= 1e-9) return null;
        double u = (d.x() * F[1][0] + d.y() * F[1][1] + d.z() * F[1][2]) / fw;
        double v = (d.x() * F[2][0] + d.y() * F[2][1] + d.z() * F[2][2]) / fw;
        if (Math.abs(u) > 1 + 1e-9 || Math.abs(v) > 1 + 1e-9) return null;
        return new double[]{Math.atan(u), Math.atan(v)};
    }

    /** How cloudy a column is from orbit (0..1) and how dark, as the 3D clouds would draw it. */
    static double[] opacity(CloudField.Fields f, CloudField.Layer layer, CloudField.Column c, V3 d, double seconds) {
        CloudField.column(f, d, layer, c);
        if (!c.any) return new double[]{0, 0};
        double best = 0;
        for (int i = 0; i < 8 && c.cover > 0.02; i++) {
            double y = c.base + (c.top - c.base) * (i + 0.5) / 8;
            best = Math.max(best, CloudField.density(f, c, d, y, seconds));
        }
        double dark = CloudField.darkness(c, (c.base + c.top) * 0.5);
        if (c.fog > 0.02) { // fog banks show from above too (pale)
            double[] cf = new double[2];
            CloudField.densities(f, c, d, c.ground + (c.fogTop - c.ground) * 0.4, seconds, cf);
            if (cf[1] > best) { best = cf[1]; dark = Math.min(dark, 0.05); }
        }
        return new double[]{smooth(0.38, 0.62, best), dark};
    }

    // ------------------------------------------------------------------ building

    private static void maybeStart(Minecraft mc, Planet planet) {
        if (job != null || mc.level == null) return;
        double every;
        try { every = CloudConfig.ORBIT_REBUILD_SECONDS.get(); } catch (IllegalStateException e) { every = 3; }
        String dim = planet.dimension().location().toString();
        if (shown != null && shown.dim().equals(dim) && System.nanoTime() - lastStart < every * 1e9) return;
        WeatherClient.Snap s = WeatherClient.latest(dim);
        if (s == null) return;
        CloudField.Fields f = CloudRenderer.fieldsFrom(s, mc.level.dimension().equals(planet.dimension()) ? WeatherClient.prev : null,
                WeatherClient.blend(), mc.level.dimension().equals(planet.dimension()) ? mc.level.getSeaLevel() : 63);
        CloudField.Layer layer = CloudRenderer.layer();
        int res = CloudConfig.ORBIT_RESOLUTION.get();
        double secs = CloudRenderer.seconds(mc.level, 0) + every * 0.5;
        lastStart = System.nanoTime();
        job = EXEC.submit(() -> build(f, layer, res, dim, secs));
    }

    private static Built build(CloudField.Fields f, CloudField.Layer layer, int res, String dim, double secs) {
        long t0 = System.nanoTime();
        byte[][] out = new byte[6][res * res * 4];
        CloudField.Column c = new CloudField.Column();
        double q = Math.PI / 4;
        for (int face = 0; face < 6; face++) {
            byte[] px = out[face];
            for (int j = 0; j < res; j++) {
                double b = -q + 2 * q * j / (res - 1);
                for (int i = 0; i < res; i++) {
                    double a = -q + 2 * q * i / (res - 1);
                    double[] o = opacity(f, layer, c, dir(face, a, b), secs);
                    int k = (j * res + i) * 4;
                    int shade = (int) Math.round((1 - 0.62 * o[1]) * 255);
                    px[k] = (byte) shade;
                    px[k + 1] = (byte) shade;
                    px[k + 2] = (byte) Math.min(255, shade + 6);
                    px[k + 3] = (byte) Math.round(o[0] * 255);
                }
            }
        }
        return new Built(out, res, dim, (System.nanoTime() - t0) / 1e6, secs);
    }

    private static void collect() {
        if (job == null || !job.isDone()) return;
        try {
            Built b = job.get();
            for (int f = 0; f < 6; f++) {
                if (TEX[f] == null || TEX[f].getPixels() == null || TEX[f].getPixels().getWidth() != b.res()) {
                    if (TEX[f] != null) TEX[f].close();
                    TEX[f] = new DynamicTexture(new NativeImage(b.res(), b.res(), false));
                    IDS[f] = SpaceMod.id("cloud_shell_" + f);
                    Minecraft.getInstance().getTextureManager().register(IDS[f], TEX[f]);
                }
                NativeImage img = TEX[f].getPixels();
                byte[] px = b.rgba()[f];
                for (int j = 0; j < b.res(); j++) for (int i = 0; i < b.res(); i++) {
                    int k = (j * b.res() + i) * 4;
                    int r = px[k] & 255, g = px[k + 1] & 255, bl = px[k + 2] & 255, a = px[k + 3] & 255;
                    img.setPixelRGBA(i, j, (a << 24) | (bl << 16) | (g << 8) | r);
                }
                TEX[f].upload();
                TEX[f].setFilter(true, false);
                RenderSystem.texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
                RenderSystem.texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            }
            shown = b;
        } catch (Exception e) {
            SpaceMod.LOGGER.warn("[clouds] shell build failed: {}", e.toString());
        }
        job = null;
    }

    // ------------------------------------------------------------------ drawing

    /**
     * Draws the shell in the globe's space: modelView takes body-fixed points in planet radii to the
     * view (GlobeRenderer's). Called by GlobeRenderer between the globe and its air glow, while the
     * globe's depth is still there to hide the far side; otherwise by onStage.
     */
    public static void draw(Matrix4f modelView, Matrix4f projection, Planet planet, V3 sunBody, V3 camBody, double toCentre, float alpha, boolean inGlobe) {
        if (!enabled() || alpha <= 0) return;
        Minecraft mc = Minecraft.getInstance();
        collect();
        maybeStart(mc, planet);
        Built b = shown;
        if (b == null || !b.dim().equals(planet.dimension().location().toString()) || IDS[0] == null) return;
        // with the far 3D clouds out to the horizon, the flat layer is only for high up and orbit: it
        // fades in from 256 to 512 blocks above the storm tops (it showed as flat textured slabs
        // past the 3D clouds from the ground, drawn with the globe at the edge of render distance)
        if (CloudRenderer.farDistance() > 0 && mc.level != null && mc.level.dimension().equals(planet.dimension())) {
            double camY = toCentre - planet.radius() + 63, top = CloudRenderer.layer().stormTop();
            alpha *= (float) smooth(top + 256, top + 512, camY);
            if (alpha <= 0.002f) return;
        }
        long t0 = System.nanoTime();
        double R = planet.radius();
        CloudField.Layer layer = CloudRenderer.layer();
        double sea = 63;
        double shellR = 1 + ((layer.base() + layer.top()) * 0.5 - sea) / R; // in planet radii
        // the 3D clouds round you (same planet, drawn lately): hole of their distance
        boolean near3d = mc.level != null && mc.level.dimension().equals(planet.dimension()) && CloudRenderer.drawnLately();
        double hole = near3d ? CloudRenderer.reach() : 0;
        // where the camera is, in the shell's own (body, planet-radii) coordinates: straight from the
        // matrix it is drawn with, so it always agrees with what is on screen (in space the sky's
        // frame gave the opposite side: only the far side's clouds showed, Nov 29)
        Matrix4f inv = new Matrix4f(modelView).invert();
        org.joml.Vector3f cp = inv.transformPosition(new org.joml.Vector3f(0, 0, 0));
        V3 cam = new V3(cp.x(), cp.y(), cp.z()).scale(R); // blocks from the centre
        if (!(cam.length() > R * 0.5)) cam = camBody.normalize().scale(toCentre);
        V3 sun = sunBody.normalize();
        // colours (sunlight, the hole round you, what the planet hides) change slowly: remade at most
        // 10 times a second, or when you have moved far; the shape never changes
        long now = System.nanoTime();
        if (now - lastColours > 100_000_000L || colourRes != b.res() || cam.add(lastCam.scale(-1)).length() > 24 || hole != lastHole) {
            lastColours = now;
            lastCam = cam;
            lastHole = hole;
            colourRes = b.res();
            rebuildBuffers(b.res(), shellR, R, cam, sun, hole);
        }
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableCull();
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        RenderSystem.depthMask(false);
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
        RenderSystem.setShaderColor(1f, 1f, 1f, alpha);
        net.minecraft.client.renderer.ShaderInstance shader = RenderSystem.getShader();
        for (int f = 0; f < 6; f++) {
            if (VBO[f] == null) continue;
            RenderSystem.setShaderTexture(0, IDS[f]);
            VBO[f].bind();
            VBO[f].drawWithShader(modelView, projection, shader);
        }
        com.mojang.blaze3d.vertex.VertexBuffer.unbind();
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        frames++;
        if (inGlobe) framesInGlobe++;
        lastDrawMs = (System.nanoTime() - t0) / 1e6;
        lastDrawMillis = System.currentTimeMillis();
    }

    private static final com.mojang.blaze3d.vertex.VertexBuffer[] VBO = new com.mojang.blaze3d.vertex.VertexBuffer[6];
    private static long lastColours;
    private static V3 lastCam = new V3(0, 0, 0);
    private static double lastHole = -1;
    private static int colourRes = -1;
    /** Per face, the mesh's grid points: unit directions and texture coordinates (fixed). */
    private static V3[][] GRID;
    private static float[][] GRID_U, GRID_V;
    private static int gridRes = -1;

    private static void rebuildBuffers(int res, double shellR, double R, V3 cam, V3 sun, double hole) {
        double q = Math.PI / 4;
        int m = MESH + 1;
        if (GRID == null || gridRes != res) {
            GRID = new V3[6][m * m];
            GRID_U = new float[6][m * m];
            GRID_V = new float[6][m * m];
            for (int f = 0; f < 6; f++) for (int j = 0; j < m; j++) for (int i = 0; i < m; i++) {
                double a = -q + 2 * q * i / MESH, b = -q + 2 * q * j / MESH;
                GRID[f][j * m + i] = dir(f, a, b);
                // texel centres sit on the face's corner-aligned grid: angle -> (k + 0.5) / res
                GRID_U[f][j * m + i] = (float) (((a + q) / (2 * q) * (res - 1) + 0.5) / res);
                GRID_V[f][j * m + i] = (float) (((b + q) / (2 * q) * (res - 1) + 0.5) / res);
            }
            gridRes = res;
        }
        float[] col = new float[m * m * 4];
        for (int f = 0; f < 6; f++) {
            for (int k = 0; k < m * m; k++) colour(GRID[f][k], shellR, R, cam, sun, hole, col, k * 4);
            com.mojang.blaze3d.vertex.ByteBufferBuilder mem = new com.mojang.blaze3d.vertex.ByteBufferBuilder(MESH * MESH * 4 * 24);
            BufferBuilder bb = new BufferBuilder(mem, VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            float sr = (float) shellR;
            for (int j = 0; j < MESH; j++) for (int i = 0; i < MESH; i++) {
                int[] ks = {j * m + i, (j + 1) * m + i, (j + 1) * m + i + 1, j * m + i + 1};
                for (int k : ks) {
                    V3 n = GRID[f][k];
                    bb.addVertex((float) n.x() * sr, (float) n.y() * sr, (float) n.z() * sr).setUv(GRID_U[f][k], GRID_V[f][k])
                            .setColor(col[k * 4], col[k * 4 + 1], col[k * 4 + 2], col[k * 4 + 3]);
                }
            }
            if (VBO[f] == null) VBO[f] = new com.mojang.blaze3d.vertex.VertexBuffer(com.mojang.blaze3d.vertex.VertexBuffer.Usage.DYNAMIC);
            VBO[f].bind();
            VBO[f].upload(bb.buildOrThrow());
            com.mojang.blaze3d.vertex.VertexBuffer.unbind();
            mem.close();
        }
    }

    /** One grid point's colour: sunlight, and how much shows (not behind the planet, not off its edge, not in the hole round you). */
    private static void colour(V3 n, double shellR, double R, V3 cam, V3 sun, double hole, float[] out, int o) {
        double ns = n.dot(sun);
        double day = smooth(-0.08, 0.16, ns);
        double warm = day * (1 - smooth(0.0, 0.3, ns));
        double lit = day * (0.6 + 0.4 * Math.max(0, ns)) + (1 - day) * 0.11;
        V3 p = n.scale(shellR * R);
        V3 d = p.add(cam.scale(-1));
        double dd = Math.max(1e-9, d.dot(d));
        // hidden where the planet is between: the segment camera -> point passes under sea level
        double tSeg = Math.max(0, Math.min(1, -cam.dot(d) / dd));
        double show = smooth(R * 0.985, R, cam.add(d.scale(tSeg)).length());
        // only over the planet: the sight line, carried on past the cloud, must meet the ground (the
        // layer is far higher above this small planet than real clouds are, and would otherwise stand
        // out past the planet's edge against space); it fades out just beyond the edge
        // (only seen from well above the layer: from below or just over the cloud tops the layer
        // runs on to the horizon, as clouds would)
        double above = cam.length() - shellR * R;
        double tRay = Math.max(1, -cam.dot(d) / dd);
        show *= 1 - smooth(0.05 * R, 0.4 * R, above) * smooth(R * 0.995, R * 1.035, cam.add(d.scale(tRay)).length());
        if (hole > 0) {
            double ground = Math.acos(Math.max(-1, Math.min(1, n.dot(cam.normalize())))) * R;
            show *= smooth(hole * 0.75, hole, ground);
        }
        out[o] = (float) Math.min(1, lit * (1 + 0.1 * warm));
        out[o + 1] = (float) (lit * (1 - 0.15 * warm));
        out[o + 2] = (float) (lit * (1 - 0.35 * warm) + 0.06 * (1 - day));
        // night clouds are a faint veil, not black shapes over the stars and the planet's glow
        out[o + 3] = (float) (show * (0.4 + 0.6 * day));
    }

    /** When the globe isn't drawn (lower down): the shell on its own, placed exactly as the globe would be. */
    private static void onStage(RenderLevelStageEvent e) {
        if (e.getStage() != RenderLevelStageEvent.Stage.AFTER_SKY || !enabled()) return;
        if (com.spacemod.client.globe.GlobeRenderer.drewThisFrame()) return; // drawn inside the globe already
        Minecraft mc = Minecraft.getInstance();
        // with far 3D clouds out to the horizon the flat layer isn't needed down here: only from high up
        if (CloudRenderer.farDistance() > 0 && mc.level != null && !mc.level.dimension().equals(com.spacemod.space.SpaceBubbles.SPACE)
                && e.getCamera().getPosition().y < CloudRenderer.layer().stormTop() + 256) return;
        float pt = e.getPartialTick().getGameTimeDeltaPartialTick(false);
        LocalSky.State sky = LocalSky.get(pt);
        if (sky == null || sky.planet() == null || mc.level == null) return;
        Planet planet = sky.planet();
        if (!com.spacemod.planet.Atmosphere.of(planet.dimension()).any() || !com.spacemod.planet.Planets.hasWeather(planet.dimension())) return;
        GlobeFrame.Axes axes = sky.axes();
        if (axes == null) return;
        double camY = sky.inSpace() ? sky.virtualY() : e.getCamera().getPosition().y;
        double radius = planet.radius(), toCentre = radius + camY - 63.0;
        double scale = 64.0 / (toCentre + radius);
        double[] down = sky.radialClient();
        Matrix3f a = new Matrix3f()
                .setRow(0, (float) axes.x().x(), (float) axes.x().y(), (float) axes.x().z())
                .setRow(1, (float) axes.up().x(), (float) axes.up().y(), (float) axes.up().z())
                .setRow(2, (float) axes.z().x(), (float) axes.z().y(), (float) axes.z().z());
        Matrix4f mv = new Matrix4f(e.getModelViewMatrix())
                .translate((float) (-toCentre * scale * down[0]), (float) (-toCentre * scale * down[1]), (float) (-toCentre * scale * down[2]))
                .scale((float) (radius * scale))
                .mul(new Matrix4f(a));
        V3 camBody = axes.toPlanet(down[0], down[1], down[2]);
        V3 sun = new V3(sky.sunBody().x(), sky.sunBody().y(), sky.sunBody().z());
        draw(mv, e.getProjectionMatrix(), planet, sun, camBody, toCentre, 1f, false);
        RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX); // the real world draws over it
    }

    // ------------------------------------------------------------------ for the map (MapClouds)

    /** Takes a finished build and starts the next one when due, also while nothing else draws the shell. */
    static void prepare(Planet planet) {
        if (!enabled()) return;
        collect();
        maybeStart(Minecraft.getInstance(), planet);
    }

    static boolean ready(Planet planet) {
        Built b = shown;
        return b != null && IDS[0] != null && b.dim().equals(planet.dimension().location().toString());
    }

    static int resolution() {
        Built b = shown;
        return b == null ? 1 : b.res();
    }

    static ResourceLocation texture(int f) {
        return IDS[f];
    }

    // ------------------------------------------------------------------ test

    /** Bilinear sample of the shown shell's opacity at a direction from one face, or NaN off that face. */
    static double sample(int f, V3 d) {
        Built b = shown;
        double[] ab = onFace(f, d);
        if (b == null || ab == null) return Double.NaN;
        double q = Math.PI / 4;
        double x = (ab[0] + q) / (2 * q) * (b.res() - 1), y = (ab[1] + q) / (2 * q) * (b.res() - 1);
        int x0 = Math.max(0, Math.min(b.res() - 2, (int) Math.floor(x))), y0 = Math.max(0, Math.min(b.res() - 2, (int) Math.floor(y)));
        double tx = Math.max(0, Math.min(1, x - x0)), ty = Math.max(0, Math.min(1, y - y0));
        byte[] px = b.rgba()[f];
        java.util.function.IntBinaryOperator at = (i, j) -> px[(j * b.res() + i) * 4 + 3] & 255;
        double v0 = at.applyAsInt(x0, y0) + (at.applyAsInt(x0 + 1, y0) - at.applyAsInt(x0, y0)) * tx;
        double v1 = at.applyAsInt(x0, y0 + 1) + (at.applyAsInt(x0 + 1, y0 + 1) - at.applyAsInt(x0, y0 + 1)) * tx;
        return (v0 + (v1 - v0) * ty) / 255.0;
    }

    static void test(java.util.function.Consumer<String> say, List<String> problems, @Nullable CloudField.Fields f) {
        Built b = shown;
        boolean on = enabled();
        if (!on) { say.accept("  7. orbit layer: off in the config"); return; }
        if (b == null) {
            say.accept("  7. orbit layer: not built yet (it builds when first drawn: fly up until the globe shows, or look at the horizon)");
            return;
        }
        // seams: along every edge of the shell's cube map, the two faces must give the same opacity
        double worst = 0;
        int edges = 0;
        for (int fa = 0; fa < 6; fa++) for (int fb = fa + 1; fb < 6; fb++) {
            double[] A = FACES[fa][0], B = FACES[fb][0];
            if (Math.abs(A[0] * B[0] + A[1] * B[1] + A[2] * B[2]) > 0.5) continue; // opposite faces
            edges++;
            V3 mid = new V3(A[0] + B[0], A[1] + B[1], A[2] + B[2]).normalize();
            V3 along = new V3(A[1] * B[2] - A[2] * B[1], A[2] * B[0] - A[0] * B[2], A[0] * B[1] - A[1] * B[0]);
            for (int k = -40; k <= 40; k++) {
                double s = Math.tan(k / 40.0 * Math.PI / 4);
                V3 d = new V3(A[0] + B[0] + along.x() * s, A[1] + B[1] + along.y() * s, A[2] + B[2] + along.z() * s).normalize();
                double va = sample(fa, d), vb = sample(fb, d);
                if (!Double.isNaN(va) && !Double.isNaN(vb)) worst = Math.max(worst, Math.abs(va - vb));
            }
        }
        // agreement with the cloud model the 3D clouds use (at the time it was built for)
        double diff = 0;
        int n = 0;
        if (f != null) {
            java.util.Random r = new java.util.Random(5);
            CloudField.Column c = new CloudField.Column();
            CloudField.Layer layer = CloudRenderer.layer();
            for (int i = 0; i < 1500; i++) {
                V3 d = new V3(r.nextGaussian(), r.nextGaussian(), r.nextGaussian()).normalize();
                double s = Double.NaN;
                for (int face = 0; face < 6 && Double.isNaN(s); face++) s = sample(face, d);
                diff += Math.abs(s - opacity(f, layer, c, d, b.seconds())[0]);
                n++;
            }
        }
        say.accept(String.format("  7. orbit layer: %d x %d per face, built in %.0f ms; along the %d cube-map edges the two faces differ by at most %.4f; average difference from the cloud model %.3f; drawn %d frames (%d with the globe), last %.2f ms",
                b.res(), b.res(), b.ms(), edges, worst, n == 0 ? 0 : diff / n, frames, framesInGlobe, lastDrawMs));
        if (worst > 2.5 / 255) problems.add(String.format("the orbit layer has a seam (faces differ by %.3f along an edge)", worst));
        if (n > 0 && diff / n > 0.12) problems.add(String.format("the orbit layer differs from the cloud model by %.2f on average", diff / n));
    }

    static double smooth(double a, double b, double x) {
        double t = Math.max(0, Math.min(1, (x - a) / (b - a)));
        return t * t * (3 - 2 * t);
    }
}
