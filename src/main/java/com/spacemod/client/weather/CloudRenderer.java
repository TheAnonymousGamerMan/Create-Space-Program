package com.spacemod.client.weather;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.spacemod.SpaceMod;
import com.spacemod.client.sky.LocalSky;
import com.spacemod.planet.Chart;
import com.spacemod.planet.CubeGrid;
import com.spacemod.planet.CubeSphere.V3;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.weather.CloudField;
import com.spacemod.weather.WeatherConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.FogType;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix4f;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The blocky weather clouds near you, from CloudField (the shared cloud model).
 *
 * <p>Around the camera, out to the configured distance, the cloud layer is cut into cloud blocks
 * (voxelSize wide, 4 high); a block is cloud where CloudField's density is over 0.5. The exposed
 * faces are meshed on a background thread every rebuildSeconds (or when you move far), from the
 * weather blended between the last two snapshots, and swapped in on the render thread. They are
 * drawn in vanilla's cloud pass with vanilla's cloud shader, which carries the planet curve and the
 * corner fan (ShaderPatch), so the clouds bend exactly like the terrain. Faces are kept in six
 * buffers by direction and each is tinted for the real local Sun (LocalSky): sunlit sides bright,
 * shaded and lower sides darker, warm at sunrise and sunset, dim at night. Storm and rain clouds
 * are darker in their vertex colours. Like vanilla's fancy clouds, a depth-only pass first leaves
 * only the nearest faces to be coloured.
 *
 * <p>Inside a cloud: fog (and a veil over the sky) that follows the cloud density at the camera,
 * eased in and out, never closer than a few blocks.
 */
public final class CloudRenderer {
    private CloudRenderer() {}

    private static final int VOXEL_H = 4;
    private static final Direction[] DIRS = Direction.values();

    /** Face directions: normal, and the base shade of that side under an even sky. */
    enum Direction {
        DOWN(0, -1, 0, 0.55f), UP(0, 1, 0, 1.0f), NORTH(0, 0, -1, 0.8f), SOUTH(0, 0, 1, 0.8f), WEST(-1, 0, 0, 0.8f), EAST(1, 0, 0, 0.8f);
        final int x, y, z;
        final float ambient;
        Direction(int x, int y, int z, float ambient) { this.x = x; this.y = y; this.z = z; this.ambient = ambient; }
    }

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "spacemod clouds");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });

    /** A built mesh: six direction buffers' data, where it is, and stats. */
    private record Built(MeshData[] meshes, ByteBufferBuilder[] memory, double ox, double oz, int voxel, int distance,
                         int voxels, int quads, double buildMs, String dim, int far, int farVoxels) {}

    @Nullable private static Future<Built> job;
    /** Six cloud buffers by face direction, then six fog buffers (fog fades out as you enter it). */
    private static final VertexBuffer[] BUFFERS = new VertexBuffer[12];
    private static final boolean[] HAS = new boolean[12];
    private static double meshX = Double.NaN, meshZ = Double.NaN;
    private static int meshVoxel, meshDistance, meshFar;
    private static int lastFarVoxels;
    private static String meshDim = "";
    private static long lastStart;
    private static ResourceLocation white;

    // stats (render thread unless noted)
    private static volatile double lastBuildMs;
    private static int lastVoxels, lastQuads, builds;
    private static double lastUploadMs;
    private static long drawNanos, drawFrames, vanillaSkipped;
    private static long lastDrawMillis;

    // the latest fields (for fog and the test)
    @Nullable private static CloudField.Fields fields;
    private static final CloudField.Column CAM = new CloudField.Column();

    public static void init() {
        // last, and also after other mods' (and GlobeRenderer's) changes: they cancel RenderFog to apply theirs
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, ViewportEvent.ComputeFogColor.class, CloudRenderer::onFogColour);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, ViewportEvent.RenderFog.class, CloudRenderer::onFog);
        NeoForge.EVENT_BUS.addListener(RenderLevelStageEvent.class, CloudRenderer::onStage);
        CloudShell.init();
    }

    // ------------------------------------------------------------------ the shared model's inputs

    public static CloudField.Layer layer() {
        try {
            return new CloudField.Layer(WeatherConfig.CLOUD_BASE.get(), WeatherConfig.CLOUD_TOP.get(), WeatherConfig.STORM_TOP.get(),
                    WeatherConfig.CLOUD_BASE_PER_DEGREE.get());
        } catch (IllegalStateException e) {
            return new CloudField.Layer(192, 260, 300);
        }
    }

    /** Seed for a planet's cloud detail: from its dimension name, the same in every game. */
    static long seed(String dim) {
        long h = 1125899906842597L;
        for (int i = 0; i < dim.length(); i++) h = 31 * h + dim.charAt(i);
        return h ^ 0xC10D5EEDL;
    }

    /** The cloud model's fields from the weather this game has, blended between the last two snapshots (or one, if blend < 0). */
    @Nullable
    static CloudField.Fields fieldsNow(Level level, boolean blended) {
        WeatherClient.Snap s = WeatherClient.forLevel(level);
        if (s == null) return null;
        return fieldsFrom(s, blended ? WeatherClient.prev : null, blended ? WeatherClient.blend() : 1, level.getSeaLevel());
    }

    /** The cloud model's fields from a snapshot, blended from p by a (p null or a >= 1: s alone). */
    static CloudField.Fields fieldsFrom(WeatherClient.Snap s, @Nullable WeatherClient.Snap p, double a, double seaLevel) {
        if (p == null || p.n != s.n || !p.dim.equals(s.dim) || a >= 1) p = null;
        int n = s.g.cells;
        float[] cover = new float[n], rain = new float[n], th = new float[n], wx = new float[n], wy = new float[n], wz = new float[n];
        for (int k = 0; k < n; k++) {
            if (p == null) {
                cover[k] = s.cloud[k]; rain[k] = s.rain[k] / 1.5f; th[k] = s.thunder[k];
                wx[k] = s.wx[k]; wy[k] = s.wy[k]; wz[k] = s.wz[k];
            } else {
                float t = (float) a;
                cover[k] = p.cloud[k] + (s.cloud[k] - p.cloud[k]) * t;
                rain[k] = (p.rain[k] + (s.rain[k] - p.rain[k]) * t) / 1.5f;
                th[k] = p.thunder[k] + (s.thunder[k] - p.thunder[k]) * t;
                wx[k] = p.wx[k] + (s.wx[k] - p.wx[k]) * t;
                wy[k] = p.wy[k] + (s.wy[k] - p.wy[k]) * t;
                wz[k] = p.wz[k] + (s.wz[k] - p.wz[k]) * t;
            }
        }
        // humidity and fog: blended too; the ground and fog depth from the newer snapshot
        float[] temp = new float[n], dew = new float[n], fog = new float[n];
        for (int k = 0; k < n; k++) {
            if (p == null || p.dew == null) { temp[k] = s.temp[k]; dew[k] = s.dew[k]; fog[k] = s.fog[k]; }
            else {
                float t = (float) a;
                temp[k] = p.temp[k] + (s.temp[k] - p.temp[k]) * t;
                dew[k] = p.dew[k] + (s.dew[k] - p.dew[k]) * t;
                fog[k] = p.fog[k] + (s.fog[k] - p.fog[k]) * t;
            }
        }
        return new CloudField.Fields(s.g, cover, rain, th, wx, wy, wz, s.radius, seaLevel, seed(s.dim), temp, dew, fog, s.fogDepth, s.ground);
    }

    /** Whether the 3D clouds were drawn in the last second and a half. */
    static boolean drawnLately() {
        return System.currentTimeMillis() - lastDrawMillis < 1500;
    }

    static double seconds(Level level, float pt) {
        return (level.getGameTime() + pt) / 20.0;
    }

    // ------------------------------------------------------------------ drawing (LevelRendererMixin, in vanilla's cloud pass)

    /** Draws the weather clouds; true = done (vanilla's clouds are skipped), false = not a weather planet, leave vanilla's. */
    public static boolean render(PoseStack pose, Matrix4f frustum, Matrix4f projection, float pt, double camX, double camY, double camZ) {
        Minecraft mc = Minecraft.getInstance();
        Level level = mc.level;
        if (level == null) return false;
        Planet planet = Planets.round(level.dimension());
        if (planet == null || !com.spacemod.weather.WeatherLocal.applies(level)) return false;
        if (WeatherClient.forLevel(level) == null) { vanillaSkipped++; return true; } // weather not here yet: no flat vanilla clouds either
        vanillaSkipped++;
        if (!CloudConfig.ENABLED.get()) return true;
        int voxel = CloudConfig.VOXEL.get(), dist = CloudConfig.DISTANCE.get(), far = farDistance();
        String dim = level.dimension().location().toString();
        collect();
        // start a rebuild: on the timer, after moving a quarter of the way to the edge, or on a settings/planet change
        long now = System.nanoTime();
        boolean moved = Double.isNaN(meshX) || Math.hypot(camX - meshX, camZ - meshZ) > Math.max(voxel * 4, dist * 0.25);
        var cv = com.spacemod.client.corner.CornerRender.active ? com.spacemod.client.corner.CornerRender.view : null;
        String gk = gapKey(cv == null ? null : new double[]{cv.apexX(), cv.apexZ(), cv.gapX(), cv.gapZ()});
        boolean changed = voxel != meshVoxel || dist != meshDistance || far != meshFar || !dim.equals(meshDim) || !gk.equals(lastGapKey);
        if (job == null && (moved || changed || now - lastStart > CloudConfig.REBUILD_SECONDS.get() * 1e9)) start(level, planet, camX, camZ, voxel, dist, pt);
        if (Double.isNaN(meshX) || !dim.equals(meshDim)) return true;
        draw(pose, frustum, projection, pt, camX, camY, camZ);
        return true;
    }

    /** How far the far (bigger-block) clouds reach, or 0 for none. */
    static int farDistance() {
        try {
            int f = CloudConfig.FAR_DISTANCE.get();
            return f > CloudConfig.DISTANCE.get() ? f : 0;
        } catch (IllegalStateException e) {
            return 0;
        }
    }

    /** How far 3D clouds reach in all (the flat layer's hole round you). */
    static int reach() {
        return Math.max(CloudConfig.DISTANCE.get(), farDistance());
    }

    private static void start(Level level, Planet planet, double camX, double camZ, int voxel, int dist, float pt) {
        CloudField.Fields f = fieldsNow(level, true);
        if (f == null) return;
        fields = f;
        CloudField.Layer layer = layer();
        Chart chart = ClientPlanet.chart(planet);
        double ox = Math.floor(camX / voxel) * voxel, oz = Math.floor(camZ / voxel) * voxel;
        double secs = seconds(level, pt) + CloudConfig.REBUILD_SECONDS.get() * 0.5; // the middle of the time it will be shown
        String dim = level.dimension().location().toString();
        lastStart = System.nanoTime();
        int far = farDistance(), farVoxel = CloudConfig.FAR_VOXEL.get();
        var v = com.spacemod.client.corner.CornerRender.active ? com.spacemod.client.corner.CornerRender.view : null;
        final double[] gap = v == null ? null : new double[]{v.apexX(), v.apexZ(), v.gapX(), v.gapZ()};
        lastGapKey = gapKey(gap);
        job = EXEC.submit(() -> { buildGap = gap; return build(f, layer, planet, chart, ox, oz, voxel, dist, far, farVoxel, secs, dim); });
    }

    /** Takes a finished mesh and uploads it (render thread). */
    private static void collect() {
        if (job == null || !job.isDone()) return;
        Built b;
        try {
            b = job.get();
        } catch (Exception e) {
            SpaceMod.LOGGER.warn("[clouds] build failed: {}", e.toString());
            job = null;
            return;
        }
        job = null;
        long t0 = System.nanoTime();
        for (int i = 0; i < 12; i++) {
            MeshData m = b.meshes()[i];
            if (m != null) {
                if (BUFFERS[i] == null) BUFFERS[i] = new VertexBuffer(VertexBuffer.Usage.STATIC);
                BUFFERS[i].bind();
                BUFFERS[i].upload(m); // closes the mesh data
                VertexBuffer.unbind();
                HAS[i] = true;
            } else HAS[i] = false;
            b.memory()[i].close();
        }
        lastUploadMs = (System.nanoTime() - t0) / 1e6;
        meshX = b.ox();
        meshZ = b.oz();
        meshVoxel = b.voxel();
        meshDistance = b.distance();
        meshFar = b.far();
        lastFarVoxels = b.farVoxels();
        meshDim = b.dim();
        lastBuildMs = b.buildMs();
        lastVoxels = b.voxels();
        lastQuads = b.quads();
        builds++;
    }

    private static void draw(PoseStack pose, Matrix4f frustum, Matrix4f projection, float pt, double camX, double camY, double camZ) {
        long t0 = System.nanoTime();
        LocalSky.State sky = LocalSky.get(pt);
        // high up the blocky clouds hand over to the flat layer round the globe (CloudShell), over the
        // same heights that layer fades in (256 to 512 above the storm tops): from orbit the block
        // clouds were a patch of grey slabs cut off at their reach, on an otherwise clear planet (Nov 30)
        double viewY = sky != null && sky.inSpace() ? sky.virtualY() : camY;
        double top = layer().stormTop();
        float handOver = (float) (1 - smooth(top + 256, top + 512, viewY));
        if (handOver <= 0.02f) return;
        float[][] tint = tints(pt);
        FogRenderer.levelFogColor();
        // high up the fog colour fades to black with the sky: distance fog would shade the clouds
        // toward black instead of the air; there it eases off with the sky's darkening
        float fogStart = RenderSystem.getShaderFogStart(), fogEnd = RenderSystem.getShaderFogEnd();
        double space = sky == null ? 0 : sky.space();
        if (space > 0.01) {
            float k = (float) Math.min(1, space * 1.5);
            RenderSystem.setShaderFogStart(fogStart + (1e6f - fogStart) * k);
            RenderSystem.setShaderFogEnd(fogEnd + (1e6f - fogEnd) * k);
        } else if (meshFar > 0 && fogEnd >= Minecraft.getInstance().gameRenderer.getRenderDistance() * 0.8f) {
            // ordinary distance fog (not inside a cloud or fog bank): the clouds reach past the render
            // distance, out to about the horizon, and fade into the sky only near their far edge
            RenderSystem.setShaderFogStart(Math.max(fogStart, meshFar * 0.4f));
            RenderSystem.setShaderFogEnd(Math.max(fogEnd, meshFar * 1.0f));
        }
        pose.pushPose();
        pose.mulPose(frustum);
        pose.translate((float) (meshX - camX), (float) -camY, (float) (meshZ - camZ));
        Matrix4f m = pose.last().pose();
        ResourceLocation tex = white();
        boolean soft = SoftDepth.prepare(projection);
        float opacity;
        try { opacity = CloudConfig.OPACITY.get().floatValue(); } catch (IllegalStateException ex) { opacity = 0.8f; }
        int[] drawn = new int[2];
        int seeThrough = 0;
        for (int pass = 0; pass < 2; pass++) {
            RenderType type = pass == 0 ? RenderType.cloudsDepthOnly() : RenderType.clouds();
            type.setupRenderState();
            // only the faces turned towards you (Nov 30): vanilla's cloud state draws both sides, so
            // through a near face faded see-through (nearFade) the far side of the whole bank showed,
            // far off and solid, and the bank still looked like a wall
            RenderSystem.enableCull();
            RenderSystem.setShaderTexture(0, tex);
            ShaderInstance shader = RenderSystem.getShader();
            SoftDepth.bind(shader, soft);
            SoftDepth.bindNear(shader, pass == 0);
            SoftDepth.drawing = true;
            SoftDepth.soft = soft;
            SoftDepth.depthPass = pass == 0;
            for (int i = 0; i < 12; i++) {
                if (!HAS[i] || BUFFERS[i] == null) continue;
                float a = handOver;
                if (handOver < 0.98f && pass == 0) { seeThrough++; continue; } // see-through while handing over: not in the depth pass
                if (i >= 6) { // fog and ground-hugging cloud: hidden underwater (fading in and out of the water)
                    if (fogFade < 0.02) continue;
                    if (fogFade < 0.98) {
                        if (pass == 0) { seeThrough++; continue; } // see-through while fading: not in the depth pass
                        a *= (float) fogFade;
                    }
                }
                // in the fog or cloud yourself (visual range under about 240 blocks, gone by 120): its
                // blocks give way to the fog round you, which shows them instead (Nov 30: from inside
                // a bank its farther blocks still stood as grey walls in the fog)
                float inside = (float) smooth(0.5, 1.0, fogK);
                if (inside > 0.02f) {
                    if (inside > 0.98f) continue;
                    // still in the depth pass (Nov 30): without it every face of the bank blended
                    // through every other, in draw order
                    a *= 1f - inside;
                }
                float[] t = tint[i % 6];
                RenderSystem.setShaderColor(t[0], t[1], t[2], a * opacity);
                BUFFERS[i].bind();
                BUFFERS[i].drawWithShader(m, projection, shader);
                drawn[pass]++;
            }
            VertexBuffer.unbind();
            RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
            SoftDepth.drawing = false;
            SoftDepth.bind(shader, false);
            SoftDepth.bindNear(shader, false, true);
            type.clearRenderState();
        }
        pose.popPose();
        // buffers drawn without their depth (for the test): their farther faces show through the near ones
        if (drawn[1] - drawn[0] > seeThrough) noDepthFrames++;
        depthFrames++;
        RenderSystem.setShaderFogStart(fogStart);
        RenderSystem.setShaderFogEnd(fogEnd);
        drawNanos += System.nanoTime() - t0;
        drawFrames++;
        lastDrawMillis = System.currentTimeMillis();
    }

    /**
     * Blocks have priority where clouds run into them (user, Nov 30): the depth of everything drawn
     * before the clouds is copied each frame, and the cloud shader (ShaderPatch.patchCloudFragment)
     * fades a cloud out where a block lies just behind it, fully gone where they meet, fully there
     * blockFade blocks in front of the block. Nothing else draws before the clouds' own depth, so
     * the copy is the world's.
     */
    public static final class SoftDepth {
        private static com.mojang.blaze3d.pipeline.TextureTarget copy;
        private static float near = 0.05f, far = 1000f, fade = 8f;
        private static int ok = -1;

        /** Copies the depth drawn so far; false if the soft edge is off or can't be done. */
        static boolean prepare(Matrix4f projection) {
            // near and far planes first: the near fade (bindNear) needs them even with the soft edge off
            float m22p = projection.m22(), m32p = projection.m32();
            float n0 = m32p / (m22p - 1f), f0 = m32p / (m22p + 1f);
            if (n0 > 0 && f0 > n0) { near = n0; far = f0; }
            try { fade = CloudConfig.BLOCK_FADE.get().floatValue(); } catch (IllegalStateException e) { fade = 0; }
            if (fade <= 0 || ok == 0) return false;
            try {
                var main = Minecraft.getInstance().getMainRenderTarget();
                int w = main.width, h = main.height;
                if (copy == null || copy.width != w || copy.height != h) {
                    if (copy != null) copy.destroyBuffers();
                    copy = new com.mojang.blaze3d.pipeline.TextureTarget(w, h, true, Minecraft.ON_OSX);
                    if (main.isStencilEnabled()) copy.enableStencil();
                }
                int bound = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER_BINDING);
                com.mojang.blaze3d.platform.GlStateManager._glBindFramebuffer(org.lwjgl.opengl.GL30.GL_READ_FRAMEBUFFER, bound);
                com.mojang.blaze3d.platform.GlStateManager._glBindFramebuffer(org.lwjgl.opengl.GL30.GL_DRAW_FRAMEBUFFER, copy.frameBufferId);
                com.mojang.blaze3d.platform.GlStateManager._glBlitFrameBuffer(0, 0, w, h, 0, 0, w, h, org.lwjgl.opengl.GL11.GL_DEPTH_BUFFER_BIT, org.lwjgl.opengl.GL11.GL_NEAREST);
                com.mojang.blaze3d.platform.GlStateManager._glBindFramebuffer(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER, bound);
                // near and far planes of the projection (OpenGL convention)
                float m22 = projection.m22(), m32 = projection.m32();
                near = m32 / (m22 - 1f);
                far = m32 / (m22 + 1f);
                if (!(near > 0 && far > near)) return false;
                ok = 1;
                return true;
            } catch (Throwable t) {
                ok = 0;
                SpaceMod.LOGGER.warn("[clouds] soft edge against blocks off: {}", t.toString());
                return false;
            }
        }

        /** Sets the cloud shader's soft-edge uniforms (and the depth copy on texture unit 7), or switches it off. */
        static void bind(@Nullable ShaderInstance shader, boolean on) {
            if (shader == null) return;
            int prog = shader.getId();
            int locTex = org.lwjgl.opengl.GL20.glGetUniformLocation(prog, "SmSceneDepth");
            int locSoft = org.lwjgl.opengl.GL20.glGetUniformLocation(prog, "SmSoft");
            if (locSoft < 0) return; // not patched (a shader pack's own clouds shader)
            com.mojang.blaze3d.platform.GlStateManager._glUseProgram(prog);
            if (on && copy != null) {
                RenderSystem.activeTexture(org.lwjgl.opengl.GL13.GL_TEXTURE7);
                RenderSystem.bindTexture(copy.getDepthTextureId());
                RenderSystem.activeTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0);
                if (locTex >= 0) org.lwjgl.opengl.GL20.glUniform1i(locTex, 7);
                org.lwjgl.opengl.GL20.glUniform4f(locSoft, 1f, fade, near, far);
            } else {
                org.lwjgl.opengl.GL20.glUniform4f(locSoft, 0f, 1f, near, far);
            }
        }

        /**
         * Cloud and fog blocks close to you see-through (Nov 30, user: fog blocks transparent when you
         * step close, a smoother way in): from clear at the near start to full at the near end
         * (CloudConfig nearFade). In the depth-only pass faded parts write no depth, so the cloud
         * behind them still shows through.
         */
        static void bindNear(@Nullable ShaderInstance shader, boolean depthPass) {
            bindNear(shader, depthPass, false);
        }

        static void bindNear(@Nullable ShaderInstance shader, boolean depthPass, boolean off) {
            if (shader == null) return;
            int loc = org.lwjgl.opengl.GL20.glGetUniformLocation(shader.getId(), "SmNear");
            if (loc < 0) return;
            float end;
            try { end = CloudConfig.NEAR_FADE.get().floatValue(); } catch (IllegalStateException e) { end = 0; }
            com.mojang.blaze3d.platform.GlStateManager._glUseProgram(shader.getId());
            if (off || end <= 0) org.lwjgl.opengl.GL20.glUniform4f(loc, 0f, 0f, 0f, 0f);
            else org.lwjgl.opengl.GL20.glUniform4f(loc, Math.min(4f, end * 0.1f), end, depthPass ? 1f : 0f, 0f);
            if (!off && !nearLogged) {
                nearLogged = true;
                SpaceMod.LOGGER.info("[clouds] near fade on: clear within {} blocks, full from {} (program {}, uniform {}; depth planes {} .. {})",
                        Math.min(4f, end * 0.1f), end, shader.getId(), loc, near, far);
            }
        }

        private static boolean nearLogged;

        /** While our clouds draw: what afterApply puts into the program actually in use. */
        static volatile boolean drawing, soft, depthPass;
        private static boolean programLogged;

        /**
         * Called at the end of every ShaderInstance.apply (FanUniforms): while our clouds draw, the
         * soft-edge and near-fade values go into the program GL really has bound now, after vanilla
         * (and Veil) set it up (Nov 30: the near fade showed no effect though its uniform was set
         * on the shader's program before the draw).
         */
        public static void afterApply(ShaderInstance shader) {
            if (!drawing || shader == null) return;
            int prog = org.lwjgl.opengl.GL20.glGetInteger(org.lwjgl.opengl.GL20.GL_CURRENT_PROGRAM);
            if (prog == 0) return;
            int locSoft = org.lwjgl.opengl.GL20.glGetUniformLocation(prog, "SmSoft");
            int locNear = org.lwjgl.opengl.GL20.glGetUniformLocation(prog, "SmNear");
            int locTex = org.lwjgl.opengl.GL20.glGetUniformLocation(prog, "SmSceneDepth");
            if (!programLogged) {
                programLogged = true;
                SpaceMod.LOGGER.info("[clouds] GL state at the cloud draw: cull {} (mode {}), front face {} (CCW is {}), depth test {}, blend {}",
                        org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_CULL_FACE), org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_CULL_FACE_MODE),
                        org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_FRONT_FACE), org.lwjgl.opengl.GL11.GL_CCW,
                        org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_DEPTH_TEST), org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_BLEND));
                SpaceMod.LOGGER.info("[clouds] drawing with program {} (shader {} says {}): SmSoft {}, SmNear {}, SmSceneDepth {}",
                        prog, shader.getName(), shader.getId(), locSoft, locNear, locTex);
            }
            if (locSoft >= 0) {
                if (soft && copy != null) {
                    RenderSystem.activeTexture(org.lwjgl.opengl.GL13.GL_TEXTURE7);
                    RenderSystem.bindTexture(copy.getDepthTextureId());
                    RenderSystem.activeTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0);
                    if (locTex >= 0) org.lwjgl.opengl.GL20.glUniform1i(locTex, 7);
                    org.lwjgl.opengl.GL20.glUniform4f(locSoft, 1f, fade, near, far);
                } else {
                    org.lwjgl.opengl.GL20.glUniform4f(locSoft, 0f, 1f, near, far);
                }
            }
            if (locNear >= 0) {
                float end;
                try { end = CloudConfig.NEAR_FADE.get().floatValue(); } catch (IllegalStateException e) { end = 0; }
                if (end <= 0) org.lwjgl.opengl.GL20.glUniform4f(locNear, 0f, 0f, 0f, 0f);
                else org.lwjgl.opengl.GL20.glUniform4f(locNear, Math.min(4f, end * 0.1f), end, depthPass ? 1f : 0f, 0f);
            }
        }

        static String state() {
            return ok == 0 ? "unavailable" : copy == null ? "not used yet" : String.format("on (fades over %.0f blocks; near %.2f, far %.0f)", fade, near, far);
        }
    }

    /** Per face direction: the colour multiplier for the real Sun where you are. */
    static float[][] tints(float pt) {
        double sx = 0, sy = 1, sz = 0;
        LocalSky.State st = LocalSky.get(pt);
        if (st != null) { double[] s = st.local().sun(); sx = s[0]; sy = s[1]; sz = s[2]; }
        double day = smooth(-0.12, 0.18, sy);
        double low = day * (1 - smooth(0.02, 0.35, sy)); // sunrise / sunset warmth
        float[][] out = new float[6][3];
        for (int i = 0; i < 6; i++) {
            Direction d = DIRS[i];
            double lambert = Math.max(0, d.x * sx + d.y * sy + d.z * sz);
            double lit = d.ambient * 0.62 + 0.42 * lambert;
            double b = day * lit + (1 - day) * 0.13 * d.ambient;
            out[i][0] = (float) Math.min(1, b * (1 + 0.08 * low));
            out[i][1] = (float) Math.min(1, b * (1 - 0.18 * low * lambert) * (1 - 0.02 * (1 - day)));
            out[i][2] = (float) Math.min(1, b * (1 - 0.38 * low * lambert) + 0.04 * (1 - day));
        }
        return out;
    }

    private static ResourceLocation white() {
        if (white == null) {
            NativeImage img = new NativeImage(1, 1, false);
            img.setPixelRGBA(0, 0, 0xFFFFFFFF);
            white = SpaceMod.id("cloud_white");
            Minecraft.getInstance().getTextureManager().register(white, new DynamicTexture(img));
        }
        return white;
    }

    // ------------------------------------------------------------------ meshing (background thread)

    /**
     * Near a cube corner the world is drawn fanned out (CornerFan, ShaderPatch): one quadrant past
     * the corner (the gap) isn't drawn at all, and everything round it is turned by an angle that
     * changes across it. Terrain in the gap is hidden by section; cloud blocks in or touching it were
     * still drawn, their corners turned apart into tall thin fins (Nov 30, "flat clouds at corner").
     * Cells in or within a cell of the gap quadrant are left out. {apexX, apexZ, gapX, gapZ}, or null.
     */
    private static volatile double[] buildGap;
    private static String lastGapKey = "";

    private static String gapKey(@Nullable double[] g) {
        return g == null ? "" : Math.round(g[0]) + "," + Math.round(g[1]) + "," + (int) g[2] + "," + (int) g[3];
    }

    /** True if the box x0..x1, z0..z1 (world) comes within margin of the gap quadrant. */
    private static boolean nearGap(@Nullable double[] g, double x0, double x1, double z0, double z1, double margin) {
        if (g == null) return false;
        boolean xIn = g[2] > 0 ? x1 > g[0] - margin : x0 < g[0] + margin;
        boolean zIn = g[3] > 0 ? z1 > g[1] - margin : z0 < g[1] + margin;
        return xIn && zIn;
    }

    private static Built build(CloudField.Fields f, CloudField.Layer layer, Planet planet, @Nullable Chart chart,
                               double ox, double oz, int voxel, int dist, int far, int farVoxel, double secs, String dim) {
        long t0 = System.nanoTime();
        int r = Math.max(1, dist / voxel);
        int nx = 2 * r;
        int y0 = (int) Math.floor((f.seaLevel() - 8) / VOXEL_H) * VOXEL_H; // fog and low cloud reach the ground
        int ny = (int) Math.ceil((layer.stormTop() - y0) / (double) VOXEL_H) + 1;
        byte[] cell = new byte[nx * nx * ny]; // 0 = empty, else 1 + darkness * 254
        java.util.BitSet fogCell = new java.util.BitSet(nx * nx * ny); // which of them are fog
        CloudField.Column c = new CloudField.Column();
        double[] cf = new double[2];
        int voxels = 0;
        for (int i = 0; i < nx; i++) {
            for (int j = 0; j < nx; j++) {
                double di = i - r + 0.5, dj = j - r + 0.5;
                if (di * di + dj * dj > (double) r * r) continue;
                double cx0 = ox + (i - r) * voxel, cz0 = oz + (j - r) * voxel;
                if (nearGap(buildGap, cx0, cx0 + voxel, cz0, cz0 + voxel, voxel)) continue;
                double x = ox + di * voxel, z = oz + dj * voxel;
                V3 d = ClientPlanet.direction(planet, chart, x, z);
                CloudField.column(f, d, layer, c);
                if (!c.any) continue;
                // fog reaches a little below the cell's mean ground (valleys), but never under the sea's surface
                double fogBottom = c.ground > f.seaLevel() + 1 ? c.ground - 4 : f.seaLevel();
                double bottom = c.fog > 0.02 ? Math.min(c.base, fogBottom) : c.base;
                double topY = c.cover > 0.02 ? c.top : c.fogTop;
                int lo = Math.max(0, (int) Math.floor((bottom - y0) / VOXEL_H));
                int hi = Math.min(ny - 1, (int) Math.ceil((topY - y0) / VOXEL_H));
                for (int l = lo; l <= hi; l++) {
                    double y = y0 + (l + 0.5) * VOXEL_H;
                    if (y < f.seaLevel()) continue;
                    CloudField.densities(f, c, d, y, secs, cf);
                    if (Math.max(cf[0], cf[1]) > 0.5) {
                        // fog, and any cloud hugging the ground (within 20 blocks of it), go in the set
                        // that fades out when you are among it
                        boolean isFog = cf[1] > cf[0] || y < c.ground + 20;
                        double dark = cf[1] > cf[0] ? 0.06 : CloudField.darkness(c, y); // fog is pale
                        cell[(i * nx + j) * ny + l] = (byte) (1 + (int) Math.round(dark * 254));
                        if (isFog) fogCell.set((i * nx + j) * ny + l);
                        voxels++;
                    }
                }
            }
        }
        ByteBufferBuilder[] mem = new ByteBufferBuilder[12];
        BufferBuilder[] bb = new BufferBuilder[12];
        int[] count = new int[12];
        for (int k = 0; k < 12; k++) {
            mem[k] = new ByteBufferBuilder(Math.max(4096, voxels * 4 * 36 / 3));
            bb[k] = new BufferBuilder(mem[k], VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR_NORMAL);
        }
        int quads = 0;
        for (int i = 0; i < nx; i++) {
            for (int j = 0; j < nx; j++) {
                for (int l = 0; l < ny; l++) {
                    int idx = (i * nx + j) * ny + l;
                    int v = cell[idx] & 0xFF;
                    if (v == 0) continue;
                    boolean isFog = fogCell.get(idx);
                    float dark = (v - 1) / 254f;
                    float shade = 1f - 0.72f * dark;
                    int col = (int) (shade * 255);
                    // opaque: where a cloud runs into terrain the cloud is what shows, not both; and each
                    // face sits a fiftieth of a block outside the block grid, so it never shares a plane
                    // with a block face (they flickered through each other, Nov 29)
                    int alpha = 255;
                    // faces exactly on the block grid (Nov 30): the old fiftieth-of-a-block offset left
                    // cracks along the edges once faces stopped overlapping (seen through faded blocks);
                    // where a face meets a block face the soft edge (SoftDepth) fades it out anyway
                    final float e = 0f;
                    float x0 = (i - r) * voxel - e, x1 = (i - r) * voxel + voxel + e, z0 = (j - r) * voxel - e, z1 = (j - r) * voxel + voxel + e;
                    float yb = y0 + l * VOXEL_H - e, yt = y0 + l * VOXEL_H + VOXEL_H + e;
                    for (int k = 0; k < 6; k++) {
                        Direction d = DIRS[k];
                        int ni = i + d.x, nj = j + d.z, nl = l + d.y;
                        // a cloud face shows unless cloud is next to it (fog next to it may be faded out);
                        // a fog face shows only into empty air
                        boolean outside = ni < 0 || nj < 0 || nl < 0 || ni >= nx || nj >= nx || nl >= ny;
                        int nIdx = outside ? -1 : (ni * nx + nj) * ny + nl;
                        boolean open = outside || cell[nIdx] == 0 || (!isFog && fogCell.get(nIdx));
                        if (!open) continue;
                        int b2 = isFog ? k + 6 : k;
                        face(bb[b2], d, x0, x1, yb, yt, z0, z1, col, alpha);
                        count[b2]++;
                        quads++;
                    }
                }
            }
        }
        int farVoxels = far > 0 ? farRing(f, layer, planet, chart, ox, oz, dist, far, farVoxel, secs, bb, count) : 0;
        MeshData[] meshes = new MeshData[12];
        for (int k = 0; k < 12; k++) meshes[k] = count[k] > 0 ? bb[k].build() : null;
        int allQuads = 0;
        for (int k = 0; k < 12; k++) allQuads += count[k];
        return new Built(meshes, mem, ox, oz, voxel, dist, voxels + farVoxels, allQuads, (System.nanoTime() - t0) / 1e6, dim, far, farVoxels);
    }

    /**
     * The far clouds: from the near clouds' edge out to far, in blocks farVoxel wide and a quarter of that high (at least 4) on a
     * grid fixed to the world (so they don't shift as you move), cloud only (fog and ground-hugging
     * cloud stay near). Added to the cloud buffers, in the same coordinates (from ox, oz). Returns
     * the number of far cloud blocks.
     */
    private static int farRing(CloudField.Fields f, CloudField.Layer layer, Planet planet, @Nullable Chart chart, double ox, double oz,
                               int dist, int far, int fv, double secs, BufferBuilder[] bb, int[] count) {
        final int fh = Math.max(4, fv / 4); // as flat as the near blocks (8 x 4)
        int fr = (int) Math.ceil(far / (double) fv) + 1;
        int fnx = 2 * fr;
        double gx0 = Math.floor(ox / fv) * fv - fr * fv, gz0 = Math.floor(oz / fv) * fv - fr * fv; // world corner of the far grid
        int y0 = (int) Math.floor(layer.base() * 0.5 / fh) * fh;
        int ny = (int) Math.ceil((layer.stormTop() - y0) / (double) fh) + 1;
        byte[] cell = new byte[fnx * fnx * ny];
        CloudField.Column c = new CloudField.Column();
        double[] cf = new double[2];
        int n = 0;
        double inner = dist - fv * 0.25;
        for (int i = 0; i < fnx; i++) {
            for (int j = 0; j < fnx; j++) {
                double x = gx0 + (i + 0.5) * fv, z = gz0 + (j + 0.5) * fv;
                double rr = Math.hypot(x - ox, z - oz);
                if (rr < inner || rr > far) continue;
                double fx0 = gx0 + i * fv + 4, fz0 = gz0 + j * fv + 4; // the far grid is drawn shifted by 4 (see below)
                if (nearGap(buildGap, fx0, fx0 + fv, fz0, fz0 + fv, fv)) continue;
                V3 d = ClientPlanet.direction(planet, chart, x, z);
                CloudField.column(f, d, layer, c);
                if (!c.any || c.cover <= 0.02) continue;
                int lo = Math.max(0, (int) Math.floor((c.base - y0) / fh)), hi = Math.min(ny - 1, (int) Math.ceil((c.top - y0) / fh));
                for (int l = lo; l <= hi; l++) {
                    double y = y0 + (l + 0.5) * fh;
                    if (y < c.ground + 20 || y < f.seaLevel()) continue;
                    CloudField.densities(f, c, d, y, secs, cf);
                    if (cf[0] > 0.5 && cf[0] >= cf[1]) {
                        cell[(i * fnx + j) * ny + l] = (byte) (1 + (int) Math.round(CloudField.darkness(c, y) * 254));
                        n++;
                    }
                }
            }
        }
        // The far grid is shifted half a near block sideways and half a block up from the near grid, so
        // no far face lies in a plane of a near face. Where the two overlap at the ring's inner edge
        // their faces were in the same planes and fought through each other in stripes and checks
        // (Nov 30); at 400 blocks the depth buffer only tells apart about a fifth of a block. (Shrinking
        // the far blocks instead would open slits between neighbours, whose shared faces aren't drawn.)
        final float e = 0f, sh = 4f, shy = 2f;
        for (int i = 0; i < fnx; i++) for (int j = 0; j < fnx; j++) for (int l = 0; l < ny; l++) {
            int v = cell[(i * fnx + j) * ny + l] & 0xFF;
            if (v == 0) continue;
            int col = (int) ((1f - 0.72f * (v - 1) / 254f) * 255);
            float x0 = (float) (gx0 + i * fv - ox) + sh - e, x1 = (float) (gx0 + (i + 1) * fv - ox) + sh + e;
            float z0 = (float) (gz0 + j * fv - oz) + sh - e, z1 = (float) (gz0 + (j + 1) * fv - oz) + sh + e;
            float yb = y0 + l * fh + shy - e, yt = y0 + (l + 1) * fh + shy + e;
            for (int k = 0; k < 6; k++) {
                Direction d = DIRS[k];
                int ni = i + d.x, nj = j + d.z, nl = l + d.y;
                boolean outside = ni < 0 || nj < 0 || nl < 0 || ni >= fnx || nj >= fnx || nl >= ny;
                if (!outside && cell[(ni * fnx + nj) * ny + nl] != 0) continue;
                face(bb[k], d, x0, x1, yb, yt, z0, z1, col, 255);
                count[k]++;
            }
        }
        return n;
    }

    /**
     * One face of a block whose box was grown by EDGE on every side (so the face sits that far out
     * of the block grid, off any block face). Along the face's own plane it is pulled back to the
     * grid: grown there too, neighbouring faces in one plane overlapped by a thin strip that was
     * blended twice and showed as seams between the blocks (Nov 30, fog seen from above).
     */
    private static final float EDGE = 0f;

    private static void face(BufferBuilder b, Direction d, float x0, float x1, float y0, float y1, float z0, float z1, int c, int a) {
        if (d.x == 0) { x0 += EDGE; x1 -= EDGE; }
        if (d.y == 0) { y0 += EDGE; y1 -= EDGE; }
        if (d.z == 0) { z0 += EDGE; z1 -= EDGE; }
        float[][] q = switch (d) {
            case DOWN -> new float[][]{{x0, y0, z0}, {x1, y0, z0}, {x1, y0, z1}, {x0, y0, z1}};
            case UP -> new float[][]{{x0, y1, z1}, {x1, y1, z1}, {x1, y1, z0}, {x0, y1, z0}};
            case NORTH -> new float[][]{{x0, y0, z0}, {x0, y1, z0}, {x1, y1, z0}, {x1, y0, z0}};
            case SOUTH -> new float[][]{{x1, y0, z1}, {x1, y1, z1}, {x0, y1, z1}, {x0, y0, z1}};
            case WEST -> new float[][]{{x0, y0, z1}, {x0, y1, z1}, {x0, y1, z0}, {x0, y0, z0}};
            case EAST -> new float[][]{{x1, y0, z0}, {x1, y1, z0}, {x1, y1, z1}, {x1, y0, z1}};
        };
        for (float[] p : q) b.addVertex(p[0], p[1], p[2]).setUv(0.5f, 0.5f).setColor(c, c, c, a).setNormal(d.x, d.y, d.z);
    }

    // ------------------------------------------------------------------ inside a cloud: fog

    // One visibility for cloud and fog: each gives an extinction (about 3 / visual range); the
    // larger is used, so where fog and cloud overlap they never count twice. Eased over about a
    // third of a second in and out. Visual ranges come from the visibility preset (standard: dense
    // storm cloud 5 blocks, ordinary cloud 15, thick fog 24, thin fog 60-100); 5 blocks only deep
    // inside dense storm cloud.
    private static double ext, fogK, fogDark, fogShare;
    /** How much of the blocky fog shows: all of it from well above or outside a bank, none once you are in it. */
    private static double fogFade = 1;
    /** The first of the two easings (see ease). */
    private static double extLead, darkLead, shareLead;
    private static double[] lastCamera = new double[5];
    private static long fogAt;
    private static float lastFar = -1;

    /** Visual ranges (blocks) of the preset: {dense storm cloud, ordinary cloud, thick fog}. */
    static double[] ranges() {
        String p;
        try { p = CloudConfig.VISIBILITY.get(); } catch (IllegalStateException e) { p = "standard"; }
        return switch (p) {
            case "mild" -> new double[]{10, 30, 48};
            case "harsh" -> new double[]{3, 8, 12};
            default -> new double[]{5, 15, 24};
        };
    }

    /** At the camera now: {cloud density, fog density, darkness, storm, the column's fog amount}, from the latest fields. */
    @Nullable
    static double[] atCamera(float pt) {
        Minecraft mc = Minecraft.getInstance();
        Level level = mc.level;
        CloudField.Fields f = fields;
        if (level == null || f == null) return null;
        Planet planet = Planets.round(level.dimension());
        if (planet == null) return null;
        var cam = mc.gameRenderer.getMainCamera().getPosition();
        V3 d = ClientPlanet.direction(planet, cam.x, cam.z);
        CloudField.column(f, d, layer(), CAM);
        double[] cf = new double[2];
        CloudField.densities(f, CAM, d, cam.y, seconds(level, pt), cf);
        // fog for seeing: the smooth fog field and how deep in its layer you are, not the blocky
        // detail, so walking into a bank thickens it gradually over tens of blocks
        double fogSmooth = 0;
        if (CAM.fog > 0.02 && cam.y < CAM.fogTop && cam.y > CAM.ground - 12) {
            double depth = Math.max(3, CAM.fogTop - CAM.ground);
            fogSmooth = CAM.fog * smooth(0.0, 1.0, (CAM.fogTop - cam.y) / Math.max(3, depth * 0.35));
        }
        double[] near = nearBlocks(f, planet, level, cam.x, cam.y, cam.z, pt);
        return new double[]{cf[0], fogSmooth, CloudField.darkness(CAM, cam.y), CAM.storm, CAM.fog, CAM.fogTop, cam.y,
                CAM.ground, CAM.cover > 0.05 ? CAM.base : 1e9, near[0], near[1]};
    }

    private static long nearAt;
    private static double[] nearCache = {0, 0};
    private static final CloudField.Column NEAR = new CloudField.Column();

    /**
     * How much of the drawn cloud and fog blocks are round the camera (0..1), and the share of it
     * that is fog: the same test the blocks are made with (density over 0.5), averaged over points a
     * cloud block apart round you. So the view thickens over the last cloud block or so before you
     * reach a block's face, and is thick by the time you are inside it, instead of everything
     * changing at the face (Nov 30). At most 20 times a second.
     */
    private static double[] nearBlocks(CloudField.Fields f, Planet planet, Level level, double x, double y, double z, float pt) {
        long now = System.nanoTime();
        if (now - nearAt < 50_000_000L) return nearCache;
        nearAt = now;
        double v;
        try { v = CloudConfig.VOXEL.get(); } catch (IllegalStateException e) { v = 8; }
        double secs = seconds(level, pt), sum = 0, fog = 0, w = 0;
        double[] cf = new double[2];
        for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) {
            V3 d = ClientPlanet.direction(planet, x + i * v, z + j * v);
            CloudField.column(f, d, layer(), NEAR);
            for (int k = -1; k <= 1; k++) {
                double wt = (i == 0 ? 2 : 1) * (j == 0 ? 2 : 1) * (k == 0 ? 2 : 1);
                w += wt;
                double yy = y + k * VOXEL_H;
                if (!NEAR.any || yy < f.seaLevel()) continue;
                CloudField.densities(f, NEAR, d, yy, secs, cf);
                double m = smooth(0.4, 0.6, Math.max(cf[0], cf[1]));
                sum += wt * m;
                if (cf[1] > cf[0] || yy < NEAR.ground + 20) fog += wt * m;
            }
        }
        nearCache = new double[]{sum / w, sum > 0 ? fog / sum : 0};
        return nearCache;
    }

    /** Extinction (per block) for camera values a; [0] total, [1] the share from fog. */
    static double[] extinction(double[] a, double[] r, double strength) {
        double kc = smooth(0.3, 0.75, a[0]);
        double stormDense = smooth(0.6, 0.9, a[3]) * smooth(0.75, 1.0, a[0]);
        double vCloud = r[1] + (r[0] - r[1]) * stormDense;
        double bc = kc * 3.0 / vCloud;
        double kf = smooth(0.05, 0.6, a[1]);
        double vFog = r[2] / Math.max(0.25, a[4]); // thick fog: r[2]; thin fog (0.3): about 3x as far
        double bf = kf * 3.0 / vFog;
        // the drawn blocks round you (see nearBlocks): as thick as the cloud or fog they show
        double kb = a.length > 9 ? smooth(0.0, 0.85, a[9]) : 0;
        double fogPart = a.length > 10 ? a[10] : 0;
        double vBlocks = r[1] + (r[2] / Math.max(0.25, Math.max(0.6, a[4])) - r[1]) * fogPart;
        double bb = kb * 3.0 / vBlocks;
        double b = Math.max(Math.max(bc, bf), bb) * strength;
        return new double[]{b, (bf >= bc && bf > 0) || (bb > bc && fogPart > 0.5) ? 1 : 0};
    }

    private static void ease(float pt) {
        long now = System.nanoTime();
        double dt = fogAt == 0 ? 0.05 : Math.min(0.5, (now - fogAt) / 1e9);
        fogAt = now;
        double target = 0, dark = 0, share = fogShare, fadeTarget = 1;
        Minecraft mc = Minecraft.getInstance();
        boolean on;
        double strength;
        try { on = CloudConfig.FOG.get() && CloudConfig.ENABLED.get(); strength = CloudConfig.FOG_STRENGTH.get(); } catch (IllegalStateException e) { on = false; strength = 1; }
        // only where there is weather (an atmosphere): the clouds' fields stay from the last planet you
        // were on, so on the Moon you stood in the Overworld's cloud and fog (Nov 30)
        if (on && mc.level != null && Planets.round(mc.level.dimension()) != null
                && com.spacemod.weather.WeatherLocal.applies(mc.level) && WeatherClient.forLevel(mc.level) != null
                && mc.level.dimension().location().toString().equals(meshDim)) {
            double[] a = atCamera(pt);
            if (a != null) {
                lastCamera = a;
                double[] e = extinction(a, ranges(), strength);
                target = e[0];
                share = e[1];
                // fog and ground-hugging cloud stay in view close up; only hidden underwater
                if (mc.gameRenderer.getMainCamera().getFluidInCamera() != FogType.NONE) fadeTarget = 0;
                dark = e[1] > 0 ? 0 : Math.max(a[2], a[3]);
            }
        }
        // two easings one after the other (Nov 30, smoother than one): the change starts gently,
        // runs, and settles gently, about a second and a half in or out of cloud or fog
        double k = 1 - Math.exp(-dt / 0.45);
        extLead += (target - extLead) * k;
        ext += (extLead - ext) * k;
        darkLead += (dark - darkLead) * k;
        fogDark += (darkLead - fogDark) * k;
        shareLead += (share - shareLead) * k;
        fogShare += (shareLead - fogShare) * k;
        fogFade += (fadeTarget - fogFade) * (1 - Math.exp(-dt / 0.6));
        if (ext < 1e-5 && extLead < 1e-5) { ext = 0; extLead = 0; }
        fogK = smooth(0, 3.0 / 120.0, ext); // colour and sky veil: full by 120 blocks of visual range
    }

    /** The visual range now (blocks), or infinite. */
    static double visualRange() {
        return ext <= 0 ? Double.POSITIVE_INFINITY : 3.0 / ext;
    }

    private static void onFogColour(ViewportEvent.ComputeFogColor e) {
        ease((float) e.getPartialTick());
        if (fogK <= 0) return;
        float[] c = cloudColour((float) e.getPartialTick());
        float k = (float) Math.min(1, fogK);
        e.setRed(e.getRed() + (c[0] - e.getRed()) * k);
        e.setGreen(e.getGreen() + (c[1] - e.getGreen()) * k);
        e.setBlue(e.getBlue() + (c[2] - e.getBlue()) * k);
    }

    /** Inside: lit grey-white by day (cloud darker in storms; fog pale), near black at night. */
    private static float[] cloudColour(float pt) {
        float[] up = tints(pt)[Direction.UP.ordinal()];
        double s = 0.82 * (1 - 0.62 * fogDark) * (1 - fogShare) + 0.9 * fogShare;
        return new float[]{(float) (up[0] * s + 0.03), (float) (up[1] * s + 0.035), (float) (up[2] * s + 0.05)};
    }

    private static void onFog(ViewportEvent.RenderFog e) {
        if (ext <= 0 || e.getCamera().getFluidInCamera() != FogType.NONE) return;
        if (e.getMode() != FogRenderer.FogMode.FOG_TERRAIN && e.getMode() != FogRenderer.FogMode.FOG_SKY) return;
        float far = e.getFarPlaneDistance(), near = e.getNearPlaneDistance();
        float vis = (float) visualRange();
        if (vis >= far) return;
        // the scene fades out toward the visual range (a range, not a wall); the first 2.5 blocks
        // (cockpit, controls) always stay clear
        float newNear = Math.min(near, Math.max(2.5f, vis * 0.12f));
        e.setFarPlaneDistance(vis);
        e.setNearPlaneDistance(Math.min(newNear, vis - 0.5f));
        e.setCanceled(true);
        if (e.getMode() == FogRenderer.FogMode.FOG_TERRAIN) lastFar = vis;
    }

    /** After the sky: a veil in the fog colour over it, as thick as the cloud you are in (the sky has no fog of its own here). */
    private static void onStage(RenderLevelStageEvent e) {
        if (e.getStage() != RenderLevelStageEvent.Stage.AFTER_SKY || fogK <= 0.002) return;
        float[] fc = RenderSystem.getShaderFogColor();
        float a = (float) Math.min(0.97, fogK);
        Matrix4f proj = new Matrix4f().setOrtho(0, 1, 1, 0, -1, 1);
        RenderSystem.backupProjectionMatrix();
        RenderSystem.setProjectionMatrix(proj, VertexSorting.ORTHOGRAPHIC_Z);
        var mv = RenderSystem.getModelViewStack();
        mv.pushMatrix();
        mv.identity();
        RenderSystem.applyModelViewMatrix();
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        BufferBuilder b = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        b.addVertex(0, 0, 0).setColor(fc[0], fc[1], fc[2], a);
        b.addVertex(0, 1, 0).setColor(fc[0], fc[1], fc[2], a);
        b.addVertex(1, 1, 0).setColor(fc[0], fc[1], fc[2], a);
        b.addVertex(1, 0, 0).setColor(fc[0], fc[1], fc[2], a);
        BufferUploader.drawWithShader(b.buildOrThrow());
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
        mv.popMatrix();
        RenderSystem.applyModelViewMatrix();
        RenderSystem.restoreProjectionMatrix();
    }

    // ------------------------------------------------------------------ the test (/spacemod test clouds, client)

    /** Frames drawn, and of them frames where some cloud buffer was drawn without its depth pass (no reason to be see-through). */
    private static int depthFrames, noDepthFrames;

    public static int test(java.util.function.Consumer<Component> out) {
        Minecraft mc = Minecraft.getInstance();
        List<String> problems = new ArrayList<>();
        java.util.function.Consumer<String> say = s -> {
            out.accept(Component.literal(s));
            SpaceMod.LOGGER.info("[clouds] {}", s);
        };
        say.accept("Cloud test:");
        Level level = mc.level;
        Planet planet = level == null ? null : Planets.round(level.dimension());
        CloudField.Fields f = level == null ? null : fieldsNow(level, false);
        if (planet == null || f == null) {
            say.accept("  no weather here (not a round planet with air, or no snapshot yet)");
            say.accept("Cloud test: 1 problem(s):");
            say.accept("  - nothing to test here");
            return 0;
        }
        CloudField.Layer layer = layer();
        CubeGrid g = f.g();
        // 1. the same clouds for everyone: a checksum over fixed places at the snapshot's own time
        WeatherClient.Snap s = WeatherClient.forLevel(level);
        double t = s.time * 50.0;
        CloudField.Column c = new CloudField.Column();
        long sum = 0;
        java.util.Random fixed = new java.util.Random(7);
        for (int i = 0; i < 600; i++) {
            V3 d = new V3(fixed.nextGaussian(), fixed.nextGaussian(), fixed.nextGaussian()).normalize();
            CloudField.column(f, d, layer, c);
            // through each column's own cloud (bases follow the humidity) and its fog
            for (int i2 = 0; i2 < 9; i2++) {
                double y = c.cover > 0.02 ? c.base + (c.top - c.base) * (i2 + 0.5) / 9 : c.ground + 2 + i2 * 4;
                sum = sum * 31 + Math.round(CloudField.density(f, c, d, y, t) * 1000);
            }
        }
        say.accept(String.format("  1. cloud checksum for weather hour %.1f: %016x (another player's game on the same step must show the same)", s.time, sum));
        // 2. no seams: density along paths through every cube corner vs ordinary places
        double corner = 0, ordinary = 0;
        for (int sx = -1; sx <= 1; sx += 2) for (int sy = -1; sy <= 1; sy += 2) for (int sz = -1; sz <= 1; sz += 2)
            corner = Math.max(corner, path(f, layer, new V3(sx, sy, sz).normalize(), t));
        for (int i = 0; i < 24; i++) ordinary = Math.max(ordinary, path(f, layer, new V3(fixed.nextGaussian(), fixed.nextGaussian(), fixed.nextGaussian()).normalize(), t));
        say.accept(String.format("  2. largest density change per half block: through the cube corners %.3f, through ordinary places %.3f", corner, ordinary));
        if (corner > 1.25 * ordinary + 0.05) problems.add("density jumps at the cube corners (a seam)");
        // 3. rain implies cloud, checked with the rain players actually get (the same lookup as rain
        // drawing and isRainingAt), at the cell centres and 3000 places in between
        int wet = 0, bad = 0, withCloud = 0;
        java.util.Random rp = new java.util.Random(11);
        for (int i = 0; i < g.cells + 3000; i++) {
            V3 d = i < g.cells ? g.centre(i) : new V3(rp.nextGaussian(), rp.nextGaussian(), rp.nextGaussian()).normalize();
            com.spacemod.weather.WeatherLocal l = WeatherClient.sample(s, d);
            if (!l.wet()) continue;
            wet++;
            CloudField.column(f, d, layer, c);
            if (c.cover < Math.min(1, l.rain() * 1.3) - 1e-6) bad++;
            boolean any = false;
            for (double y = c.base; y < c.top && !any; y += 2) any = CloudField.density(f, c, d, y, t) > 0.5;
            if (any) withCloud++;
        }
        say.accept(String.format("  3. places where it rains or snows: %d; with less cloud cover than rain: %d; with cloud straight overhead: %d (%.0f%%)",
                wet, bad, withCloud, wet == 0 ? 100.0 : 100.0 * withCloud / wet));
        if (bad > 0) problems.add(bad + " rainy places with less cloud cover than rain");
        if (wet > 0 && withCloud < wet * 0.8) problems.add("only " + withCloud + " of " + wet + " rainy places have cloud overhead");
        // 4. fog
        double[] cam = atCamera(0);
        com.spacemod.weather.Surface sf = mc.player == null ? null : WeatherClient.surface(level, mc.player.getX(), mc.player.getZ());
        say.accept(String.format("  4. at the camera: cloud density %.2f, fog density %.2f (column fog %.2f), drawn blocks round you %.0f%%, darkness %.2f; visual range now %s (%s preset), far fog %s",
                cam == null ? 0 : cam[0], cam == null ? 0 : cam[1], cam == null ? 0 : cam[4], cam == null ? 0 : cam[9] * 100, cam == null ? 0 : cam[2],
                Double.isInfinite(visualRange()) ? "clear" : String.format("%.0f blocks", visualRange()), CloudConfig.VISIBILITY.get(),
                lastFar < 0 ? "vanilla" : String.format("%.0f blocks", lastFar)));
        if (sf != null) say.accept(String.format("     here at ground level: air %.1f C, dewpoint %.1f C (spread %.1f), surface %.1f C, fog %.2f (%s, top Y %.0f, cell ground Y %.0f), estimated visibility %s",
                sf.airT(), sf.dewpoint(), sf.spread(), sf.surfaceT(), sf.fog(), sf.kindName(), sf.fogTopY(), sf.groundY(),
                sf.visibility() >= com.spacemod.weather.Surface.CLEAR ? "unlimited" : String.format("%.0f blocks", sf.visibility())));
        // 5. mesh and drawing
        boolean enabled = CloudConfig.ENABLED.get();
        say.accept(String.format("  5. %s; voxel %d, distance %d, far clouds %s (%d far blocks); last build %.1f ms in the background (%d builds), %d cloud blocks, %d faces (%.1f MB), upload %.2f ms; drawing %.3f ms a frame on average (%d frames), last drawn %s",
                enabled ? "on" : "OFF in the config", CloudConfig.VOXEL.get(), CloudConfig.DISTANCE.get(),
                meshFar > 0 ? String.format("to %d in %d-wide blocks", meshFar, CloudConfig.FAR_VOXEL.get()) : "off", lastFarVoxels, lastBuildMs, builds, lastVoxels, lastQuads,
                lastQuads * 4 * 36 / 1048576.0, lastUploadMs, drawFrames > 0 ? drawNanos / 1e6 / drawFrames : 0.0, drawFrames,
                lastDrawMillis == 0 ? "never" : String.format("%.1f s ago", (System.currentTimeMillis() - lastDrawMillis) / 1000.0)));
        if (enabled && builds == 0) problems.add("no cloud mesh was built (are clouds off in Video Settings? vanilla's cloud pass draws them)");
        if (enabled && builds > 0 && System.currentTimeMillis() - lastDrawMillis > 2000) problems.add("the clouds weren't drawn in the last 2 s");
        if (lastBuildMs > CloudConfig.REBUILD_SECONDS.get() * 1000) problems.add(String.format("a build takes %.0f ms, longer than rebuildSeconds", lastBuildMs));
        say.accept(String.format("     vanilla's flat clouds skipped on this planet %d times", vanillaSkipped));
        say.accept("     opacity " + CloudConfig.OPACITY.get() + "; blocks over clouds where they meet: " + SoftDepth.state());
        drawNanos = 0;
        drawFrames = 0;
        // 6. shader packs
        boolean iris = net.neoforged.fml.ModList.get().isLoaded("iris") || net.neoforged.fml.ModList.get().isLoaded("oculus");
        String pack = "no shader-pack mod installed";
        if (iris) {
            try {
                Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                Object inst = api.getMethod("getInstance").invoke(null);
                boolean inUse = (boolean) api.getMethod("isShaderPackInUse").invoke(inst);
                pack = inUse ? "a shader pack is IN USE: the curve and these clouds are not verified with it yet (C4)" : "Iris installed, no pack in use";
            } catch (Exception ex) {
                pack = "Iris installed, couldn't ask it (" + ex.getClass().getSimpleName() + ")";
            }
        }
        say.accept("  6. shader packs: " + pack);
        CloudShell.test(say, problems, f);
        say.accept("  8. map clouds: " + MapClouds.stats());
        // 9. only the nearest cloud surface draws (Nov 30: faces deep in a bank showed through the near,
        // faded one as dark squares and triangles)
        boolean shaderOk = !com.spacemod.client.corner.ShaderPatch.CLOUD_TAIL.contains("SmNear.z > 0.5");
        say.accept(String.format("  9. one cloud surface at a time: near-faded faces %s depth; %d of %d frames since the last test drew cloud without its depth",
                shaderOk ? "write" : "DON'T write", noDepthFrames, depthFrames));
        if (!shaderOk) problems.add("near-faded cloud faces write no depth, so the faces behind them show through");
        if (noDepthFrames > 0) problems.add(noDepthFrames + " frame(s) drew cloud faces without depth (farther faces show through)");
        depthFrames = 0;
        noDepthFrames = 0;
        if (problems.isEmpty()) say.accept("Cloud test PASSED.");
        else {
            say.accept("Cloud test: " + problems.size() + " problem(s):");
            for (String p : problems) say.accept("  - " + p);
        }
        return problems.isEmpty() ? 1 : 0;
    }

    private static double path(CloudField.Fields f, CloudField.Layer layer, V3 through, double t) {
        V3 axis = through.cross(new V3(0.3, 0.9, 0.31)).normalize();
        double step = 0.5 / f.radius(), worst = 0;
        CloudField.Column c = new CloudField.Column();
        for (double frac : new double[]{0.3, 0.5, 0.7}) { // heights within each column's own cloud (continuous along the path)
            double prev = Double.NaN;
            for (int i = -300; i <= 300; i++) {
                double a = i * step;
                V3 p = through.scale(Math.cos(a)).add(axis.cross(through).scale(Math.sin(a)));
                CloudField.column(f, p, layer, c);
                double y = c.base + (c.top - c.base) * frac;
                double v = CloudField.density(f, c, p, y, t);
                if (!Double.isNaN(prev)) worst = Math.max(worst, Math.abs(v - prev));
                prev = v;
            }
        }
        return worst;
    }

    static double smooth(double a, double b, double x) {
        double t = Math.max(0, Math.min(1, (x - a) / (b - a)));
        return t * t * (3 - 2 * t);
    }
}
