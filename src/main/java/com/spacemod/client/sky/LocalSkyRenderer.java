package com.spacemod.client.sky;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.spacemod.mixin.client.LevelRendererAccessor;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

/**
 * Replaces vanilla's overworld sky on round planets (LevelRenderer.renderSky, see
 * LevelRendererMixin) with the same pieces drawn for where the camera is:
 *  - the sky dome in vanilla's sky colour (which already follows the local sun through
 *    ClientLevel.getTimeOfDay), fading to black above the atmosphere;
 *  - the sunrise/sunset glow on the horizon below the sun (vanilla always puts it due east/west);
 *  - the sun at its true direction (any azimuth and elevation, e.g. low in the south at high
 *    northern latitudes), shown while it is above the true horizon (which dips with height);
 *  - the other planet (the Moon, or the Overworld from the Moon) as a lit sphere of its true
 *    size, coloured from its survey map, its phase from the sunlight;
 *  - the stars fixed in space, turning with the planet; in space visible by day too.
 * With localSky off, or off round planets, vanilla's sky is drawn.
 */
public final class LocalSkyRenderer {
    private LocalSkyRenderer() {}

    private static final ResourceLocation SUN = ResourceLocation.withDefaultNamespace("textures/environment/sun.png");

    public static void init() {
        NeoForge.EVENT_BUS.addListener(ViewportEvent.ComputeFogColor.class, LocalSkyRenderer::onFogColour);
    }

    /** @return true if the sky was drawn here (vanilla's is skipped). */
    public static boolean render(LevelRenderer renderer, Matrix4f frustum, Matrix4f projection, float pt, Camera camera,
                                 boolean foggy, Runnable fogSetup) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || level.effects().skyType() != DimensionSpecialEffects.SkyType.NORMAL) return false;
        LocalSky.State st = LocalSky.get(pt);
        // in space, never vanilla's sky (blue, for a NORMAL sky type): black until the bubble is known
        if (st == null) return level.dimension().location().equals(com.spacemod.SpaceMod.id("space"));
        LevelRendererAccessor acc = (LevelRendererAccessor) renderer;
        VertexBuffer skyBuffer = acc.spacemod$skyBuffer(), starBuffer = acc.spacemod$starBuffer(), darkBuffer = acc.spacemod$darkBuffer();
        if (skyBuffer == null || starBuffer == null || darkBuffer == null) return false;

        fogSetup.run();
        if (foggy) return true;
        FogType fluid = camera.getFluidInCamera();
        if (fluid == FogType.POWDER_SNOW || fluid == FogType.LAVA || blinded(camera)) return true;

        PoseStack pose = new PoseStack();
        pose.mulPose(frustum);
        float dim = (float) (1.0 - st.space());
        Vec3 sky = level.getSkyColor(camera.getPosition(), pt);
        FogRenderer.levelFogColor();
        Tesselator tess = Tesselator.getInstance();
        RenderSystem.depthMask(false);
        RenderSystem.setShader(GameRenderer::getPositionShader);
        RenderSystem.setShaderColor((float) sky.x * dim, (float) sky.y * dim, (float) sky.z * dim, 1.0F);
        skyBuffer.bind();
        skyBuffer.drawWithShader(pose.last().pose(), projection, GameRenderer.getPositionShader());
        VertexBuffer.unbind();
        RenderSystem.enableBlend();

        double[] sun = st.local().sun();
        // horizon glow below the sun
        float[] glow = level.effects().getSunriseColor(level.getTimeOfDay(pt), pt);
        double hx = sun[0], hz = sun[2], hl = Math.hypot(hx, hz);
        if (glow != null && hl > 1e-3 && dim > 0) {
            RenderSystem.setShader(GameRenderer::getPositionColorShader);
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            float ux = (float) (hx / hl), uz = (float) (hz / hl); // towards the sun, horizontal
            float vx = -uz, vz = ux;                             // along the horizon
            Matrix4f m = pose.last().pose();
            BufferBuilder bb = tess.begin(VertexFormat.Mode.TRIANGLE_FAN, DefaultVertexFormat.POSITION_COLOR);
            float a = glow[3] * dim;
            bb.addVertex(m, ux * 100.0F, 0.0F, uz * 100.0F).setColor(glow[0], glow[1], glow[2], a);
            for (int i = 0; i <= 16; i++) {
                float ang = i * (float) (Math.PI * 2) / 16.0F;
                float s = (float) Math.sin(ang), c = (float) Math.cos(ang);
                bb.addVertex(m, ux * 100.0F + vx * s * 120.0F, c * 40.0F * glow[3], uz * 100.0F + vz * s * 120.0F)
                        .setColor(glow[0], glow[1], glow[2], 0.0F);
            }
            BufferUploader.drawWithShader(bb.buildOrThrow());
        }

        RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE,
                GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
        float clear = 1.0F - level.getRainLevel(pt) * dim; // rain hides them only inside the atmosphere
        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        // sun: shown while above the true horizon (it can be below horizontal when high up)
        // not over the Sun itself (Nov 30): there it is the ground, or the globe below
        boolean onTheSun = !st.inSpace() && com.spacemod.planet.Planets.isSun(st.planet().dimension());
        // in space no horizon test: the planet's globe, drawn after the sky, hides the Sun behind it
        if ((st.inSpace() || st.local().apparentElevation() > -Math.toRadians(2.0)) && !onTheSun) {
            // the Sun as a body (Dec 5), from the ground as from space: a round glowing ball at its
            // true size and place, showing its own surface map (was vanilla's square sprite on the ground)
            drawTrueSun(tess, pose, sun, st, clear);
            RenderSystem.setShader(GameRenderer::getPositionTexShader);
            fogSetup.run();
        }
        // stars: fixed in space (the planet's inertial frame), so they turn with the planet
        float stars = Math.max(level.getStarBrightness(pt) * clear, (float) st.space());
        if (stars > 0.0F) {
            RenderSystem.setShaderColor(stars, stars, stars, stars);
            FogRenderer.setupNoFog();
            pose.pushPose();
            pose.last().pose().mul(new Matrix4f(starRotation(st)));
            starBuffer.bind();
            starBuffer.drawWithShader(pose.last().pose(), projection, GameRenderer.getPositionShader());
            VertexBuffer.unbind();
            pose.popPose();
            fogSetup.run();
        }
        // the other planet (the Moon, or the Overworld from the Moon): a lit sphere of its true size
        drawOtherBody(tess, pose, st, level, clear, fogSetup);
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        RenderSystem.disableBlend();
        RenderSystem.defaultBlendFunc();

        // below the horizon, as vanilla: the dark lower half when the eye is under the horizon height
        if (!st.inSpace() && mc.player != null && mc.player.getEyePosition(pt).y - level.getLevelData().getHorizonHeight(level) < 0.0) {
            pose.pushPose();
            pose.translate(0.0F, 12.0F, 0.0F);
            RenderSystem.setShaderColor(0.0F, 0.0F, 0.0F, 1.0F);
            darkBuffer.bind();
            darkBuffer.drawWithShader(pose.last().pose(), projection, GameRenderer.getPositionShader());
            VertexBuffer.unbind();
            pose.popPose();
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        }
        RenderSystem.depthMask(true);
        return true;
    }

    private static final int RINGS = 32, SECTORS = 96;

    /**
     * The other big body as a sphere 100 blocks out at its true angular size: each vertex is a
     * point on its visible hemisphere, coloured from that planet's survey map (SkyTextures) where
     * that point really is on it (both planets turn), and lit by the Sun, so the phase and the
     * terminator come out of the geometry. In an airless or space sky it is opaque (covers the
     * stars, dark side black); under an atmosphere it adds light like vanilla's moon, so the dark
     * side shows the sky through it.
     */
    private static void drawOtherBody(Tesselator tess, PoseStack pose, LocalSky.State st, ClientLevel level, float clear, Runnable fogSetup) {
        net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> here = st.planet().dimension(); // in space: the planet the bubble orbits
        net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> other = Celestial.otherDimension(here);
        double t = st.t();
        double alpha = st.otherRadius(); // from where you are (Celestial.otherFrom)
        double[] d = st.local().moon();
        double[] up = st.radialClient(); // local vertical (client +Y on the planet itself)
        double el = Math.asin(Math.max(-1, Math.min(1, d[0] * up[0] + d[1] * up[1] + d[2] * up[2])));
        if (el + st.local().dip() < -alpha - Math.toRadians(2.0)) return;
        double[] s = st.local().sun();
        // basis across the line of sight
        double[] e1 = cross(d, new double[]{0, 1, 0});
        if (len(e1) < 1e-4) e1 = cross(d, new double[]{1, 0, 0});
        e1 = norm(e1);
        double[] e2 = norm(cross(d, e1));
        boolean overworld = other.equals(net.minecraft.world.level.Level.OVERWORLD);
        SkyTextures.Tex tex = SkyTextures.get(other);
        int fallback = overworld ? 0x3C64B4 : 0x9C9B97;
        double rad = 100.0 * Math.tan(alpha);
        com.spacemod.planet.GlobeFrame.Axes axes = st.axes();
        boolean opaque = st.space() > 0.5;

        int n = (RINGS + 1) * SECTORS;
        float[] pos = new float[n * 3], col = new float[n * 3];
        // with the picture as a texture: per point its place on the map (uv), the sunlight (lit),
        // and for the Overworld its blue haze, added in a second pass (haze)
        ResourceLocation texId = SkyTextures.texture(other, tex, fallback);
        float[] uvs = new float[n * 2], lightOf = new float[n], hazeOf = new float[n];
        for (int i = 0; i <= RINGS; i++) {
            double rho = Math.sin(i / (double) RINGS * Math.PI / 2), nz = Math.sqrt(Math.max(0, 1 - rho * rho));
            for (int j = 0; j < SECTORS; j++) {
                double phi = 2 * Math.PI * j / SECTORS;
                double u = rho * Math.cos(phi), v = rho * Math.sin(phi);
                double nx = -d[0] * nz + e1[0] * u + e2[0] * v;
                double ny = -d[1] * nz + e1[1] * u + e2[1] * v;
                double nzc = -d[2] * nz + e1[2] * u + e2[2] * v;
                int k = (i * SECTORS + j) * 3;
                pos[k] = (float) (100.0 * d[0] + rad * (e1[0] * u + e2[0] * v));
                pos[k + 1] = (float) (100.0 * d[1] + rad * (e1[1] * u + e2[1] * v));
                pos[k + 2] = (float) (100.0 * d[2] + rad * (e1[2] * u + e2[2] * v));
                // where this point is on the other planet: client -> this planet's body frame ->
                // solar system -> the other planet's body frame
                com.spacemod.planet.CubeSphere.V3 hb = axes.toPlanet(nx, ny, nzc);
                D3 ob = Celestial.canonicalToBody(other, Celestial.bodyToCanonical(here, new D3(hb.x(), hb.y(), hb.z()), t), t);
                double lit = nx * s[0] + ny * s[1] + nzc * s[2];
                double light = Math.max(0.0, Math.min(1.0, lit * 1.2 + 0.05)) * 1.1 + 0.015;
                double h = overworld ? 0.15 + 0.45 * (1 - nz) : 0.0; // air: a blue haze, thicker towards the limb
                float[] uv = SkyTextures.uv(ob);
                uvs[(i * SECTORS + j) * 2] = uv[0];
                uvs[(i * SECTORS + j) * 2 + 1] = uv[1];
                lightOf[i * SECTORS + j] = (float) light;
                hazeOf[i * SECTORS + j] = (float) h;
                if (texId != null) continue;
                int c = SkyTextures.sample(tex, ob, fallback);
                double r = (c >> 16 & 0xFF) / 255.0, g = (c >> 8 & 0xFF) / 255.0, b = (c & 0xFF) / 255.0;
                r += (0.55 - r) * h;
                g += (0.72 - g) * h;
                b += (1.00 - b) * h;
                col[k] = (float) Math.min(1, r * light);
                col[k + 1] = (float) Math.min(1, g * light);
                col[k + 2] = (float) Math.min(1, b * light);
            }
        }

        FogRenderer.setupNoFog();
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        float a;
        if (opaque) {
            RenderSystem.defaultBlendFunc();
            a = 1.0F;
        } else {
            RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE,
                    GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
            a = clear;
        }
        Matrix4f m = pose.last().pose();
        if (texId == null) { // no map yet: one colour per point
            BufferBuilder bb = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            for (int i = 0; i < RINGS; i++) {
                for (int j = 0; j < SECTORS; j++) {
                    int j1 = (j + 1) % SECTORS;
                    int[] q = {i * SECTORS + j, i * SECTORS + j1, (i + 1) * SECTORS + j1, (i + 1) * SECTORS + j};
                    for (int v : q) bb.addVertex(m, pos[v * 3], pos[v * 3 + 1], pos[v * 3 + 2]).setColor(col[v * 3], col[v * 3 + 1], col[v * 3 + 2], a);
                }
            }
            BufferUploader.drawWithShader(bb.buildOrThrow());
        } else {
            // the map, lit by the Sun and dimmed where the haze covers it ...
            RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
            RenderSystem.setShaderTexture(0, texId);
            BufferBuilder bb = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            float[] qu = new float[4];
            for (int i = 0; i < RINGS; i++) {
                for (int j = 0; j < SECTORS; j++) {
                    int j1 = (j + 1) % SECTORS;
                    int[] q = {i * SECTORS + j, i * SECTORS + j1, (i + 1) * SECTORS + j1, (i + 1) * SECTORS + j};
                    // a quad across the map's date line: take its u round the same way (the texture repeats)
                    float lo = 9, hi = -9;
                    for (int k = 0; k < 4; k++) { qu[k] = uvs[q[k] * 2]; lo = Math.min(lo, qu[k]); hi = Math.max(hi, qu[k]); }
                    if (hi - lo > 0.5F) for (int k = 0; k < 4; k++) if (qu[k] < 0.5F) qu[k] += 1.0F;
                    for (int k = 0; k < 4; k++) {
                        int v = q[k];
                        float l = Math.min(1.0F, lightOf[v]) * (1.0F - hazeOf[v]);
                        bb.addVertex(m, pos[v * 3], pos[v * 3 + 1], pos[v * 3 + 2]).setUv(qu[k], uvs[v * 2 + 1]).setColor(l, l, l, a);
                    }
                }
            }
            BufferUploader.drawWithShader(bb.buildOrThrow());
            if (overworld) { // ... and the haze's own blue, added on top
                RenderSystem.setShader(GameRenderer::getPositionColorShader);
                RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE,
                        GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
                BufferBuilder hb = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
                for (int i = 0; i < RINGS; i++) {
                    for (int j = 0; j < SECTORS; j++) {
                        int j1 = (j + 1) % SECTORS;
                        int[] q = {i * SECTORS + j, i * SECTORS + j1, (i + 1) * SECTORS + j1, (i + 1) * SECTORS + j};
                        for (int v : q) {
                            float k = Math.min(1.0F, lightOf[v]) * hazeOf[v];
                            hb.addVertex(m, pos[v * 3], pos[v * 3 + 1], pos[v * 3 + 2]).setColor(0.55F * k, 0.72F * k, 1.00F * k, a);
                        }
                    }
                }
                BufferUploader.drawWithShader(hb.buildOrThrow());
            }
        }
        RenderSystem.enableCull();
        RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE,
                GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
        fogSetup.run();
    }

    private static double[] cross(double[] a, double[] b) {
        return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }

    private static double len(double[] a) {
        return Math.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]);
    }

    private static double[] norm(double[] a) {
        double l = len(a);
        return new double[]{a[0] / l, a[1] / l, a[2] / l};
    }

    /**
     * The Sun as a body (Dec 5), from a planet's surface as well as from space: a ball at its true
     * angular size (SunLook, about 2.8 degrees across from the Overworld), round instead of
     * vanilla's square sprite, showing the Sun's own surface from its survey map (SkyTextures, the
     * pregenerated map) where each point really is on it, brightened into a glowing photosphere
     * with darker orange limbs, inside a soft glow. Where no map has come yet it is the plain
     * photosphere colour. Under an atmosphere it adds light (like vanilla's sun); in space it is
     * opaque over the stars. Not drawn when the view is about the Sun itself (it is the globe below).
     */
    private static void drawTrueSun(Tesselator tess, PoseStack pose, double[] d, LocalSky.State st, float clear) {
        com.spacemod.orbit.SolarSystem sys = Celestial.system();
        net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> here = st.planet().dimension();
        com.spacemod.orbit.SolarSystem.Body b = Celestial.bodyOf(here);
        if (b == null || b == sys.sun) return;
        double t = st.t();
        double dist = b.position(t).sub(sys.sun.position(t)).length();
        double alpha = com.spacemod.orbit.SunLook.angularRadius(sys.sun.radius, dist);
        float rDisc = (float) (100.0 * Math.tan(alpha));
        float rGlow = (float) (100.0 * Math.tan(com.spacemod.orbit.SunLook.glowRadius(alpha)));
        boolean opaque = st.inSpace() || st.space() > 0.5;
        FogRenderer.setupNoFog();
        RenderSystem.disableCull();
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        additive();
        pose.pushPose();
        pose.mulPose(new Quaternionf().rotationTo(0.0F, 1.0F, 0.0F, (float) d[0], (float) d[1], (float) d[2]));
        Matrix4f m = pose.last().pose();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        // glow: from the disc's edge out to nothing
        ring(tess, m, rDisc * 0.95F, rGlow, 1.0F, 0.80F, 0.40F, 0.5F * clear, 0.0F);
        pose.popPose();

        // the ball: points of its visible half, in client space (the same build as drawOtherBody)
        double[] e1 = cross(d, new double[]{0, 1, 0});
        if (len(e1) < 1e-4) e1 = cross(d, new double[]{1, 0, 0});
        e1 = norm(e1);
        double[] e2 = norm(cross(d, e1));
        var sunDim = com.spacemod.planet.Planets.SUN.dimension();
        SkyTextures.Tex tex = SkyTextures.get(sunDim);
        ResourceLocation texId = SkyTextures.texture(sunDim, tex, 0xC04010);
        com.spacemod.planet.GlobeFrame.Axes axes = st.axes();
        int rings = 16, sectors = 48, n = (rings + 1) * sectors;
        float[] pos = new float[n * 3], uvs = new float[n * 2], glow = new float[n * 3], shade = new float[n];
        for (int i = 0; i <= rings; i++) {
            double rho = Math.sin(i / (double) rings * Math.PI / 2), nz = Math.sqrt(Math.max(0, 1 - rho * rho));
            for (int j = 0; j < sectors; j++) {
                double phi = 2 * Math.PI * j / sectors, u = rho * Math.cos(phi), v = rho * Math.sin(phi);
                int idx = i * sectors + j, k3 = idx * 3;
                pos[k3] = (float) (100.0 * d[0] + rDisc * (e1[0] * u + e2[0] * v));
                pos[k3 + 1] = (float) (100.0 * d[1] + rDisc * (e1[1] * u + e2[1] * v));
                pos[k3 + 2] = (float) (100.0 * d[2] + rDisc * (e1[2] * u + e2[2] * v));
                // this point's place on the Sun: client -> this planet's body frame -> solar system -> the Sun's body frame
                double nx = -d[0] * nz + e1[0] * u + e2[0] * v, ny = -d[1] * nz + e1[1] * u + e2[1] * v, nzc = -d[2] * nz + e1[2] * u + e2[2] * v;
                com.spacemod.planet.CubeSphere.V3 hb = axes.toPlanet(nx, ny, nzc);
                D3 ob = Celestial.canonicalToBody(sunDim, Celestial.bodyToCanonical(here, new D3(hb.x(), hb.y(), hb.z()), t), t);
                float[] uv = SkyTextures.uv(ob);
                uvs[idx * 2] = uv[0];
                uvs[idx * 2 + 1] = uv[1];
                // the photosphere's own colour (limb darkened), at full strength without a map, else
                // added over the map to lighten it
                int c = com.spacemod.orbit.SunLook.globeColour(0, 0, 0, nz);
                float w = texId == null ? 1.0F : 0.55F;
                glow[k3] = w * (c >> 16 & 0xFF) / 255F;
                glow[k3 + 1] = w * (c >> 8 & 0xFF) / 255F;
                glow[k3 + 2] = w * (c & 0xFF) / 255F;
                shade[idx] = (float) (0.55 + 0.45 * Math.sqrt(nz)); // the map, darker at the limb
            }
        }
        if (opaque) RenderSystem.defaultBlendFunc(); else additive();
        if (texId != null) { // the Sun's real surface, its lava bright and its crust darker
            RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
            RenderSystem.setShaderTexture(0, texId);
            BufferBuilder bb = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            float[] qu = new float[4];
            for (int i = 0; i < rings; i++) {
                for (int j = 0; j < sectors; j++) {
                    int[] q = quad(i, j, sectors);
                    float lo = 9, hi = -9;
                    for (int k = 0; k < 4; k++) { qu[k] = uvs[q[k] * 2]; lo = Math.min(lo, qu[k]); hi = Math.max(hi, qu[k]); }
                    if (hi - lo > 0.5F) for (int k = 0; k < 4; k++) if (qu[k] < 0.5F) qu[k] += 1.0F;
                    for (int k = 0; k < 4; k++) {
                        int v = q[k];
                        float l = shade[v];
                        bb.addVertex(m0(pose), pos[v * 3], pos[v * 3 + 1], pos[v * 3 + 2]).setUv(qu[k], uvs[v * 2 + 1]).setColor(l, l * 0.92F, l * 0.85F, clear);
                    }
                }
            }
            BufferUploader.drawWithShader(bb.buildOrThrow());
            additive(); // the glow added on top: lighter
        }
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        BufferBuilder gb = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i < rings; i++) {
            for (int j = 0; j < sectors; j++) {
                for (int v : quad(i, j, sectors)) gb.addVertex(m0(pose), pos[v * 3], pos[v * 3 + 1], pos[v * 3 + 2]).setColor(glow[v * 3], glow[v * 3 + 1], glow[v * 3 + 2], clear);
            }
        }
        BufferUploader.drawWithShader(gb.buildOrThrow());
        additive();
        RenderSystem.enableCull();
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
    }

    private static Matrix4f m0(PoseStack pose) {
        return pose.last().pose();
    }

    private static int[] quad(int i, int j, int sectors) {
        int j1 = (j + 1) % sectors;
        return new int[]{i * sectors + j, i * sectors + j1, (i + 1) * sectors + j1, (i + 1) * sectors + j};
    }

    /** The sky's light-adding blend (as for the sun and stars). */
    private static void additive() {
        RenderSystem.enableBlend();
        RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE,
                GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
    }

    /** A flat ring 100 blocks out (in the pose's +Y), its colour fading from a0 at r0 to a1 at r1. */
    private static void ring(Tesselator tess, Matrix4f m, float r0, float r1, float r, float g, float b, float a0, float a1) {
        BufferBuilder bb = tess.begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i <= 48; i++) {
            double a = i * Math.PI * 2 / 48;
            float c = (float) Math.cos(a), s = (float) Math.sin(a);
            bb.addVertex(m, c * r0, 100.0F, s * r0).setColor(r, g, b, a0);
            bb.addVertex(m, c * r1, 100.0F, s * r1).setColor(r, g, b, a1);
        }
        BufferUploader.drawWithShader(bb.buildOrThrow());
    }

    /** A textured square 100 blocks out in direction d (client space), facing the camera. */
    private static void disc(Tesselator tess, PoseStack pose, double[] d, float size, float u0, float v0, float u1, float v1) {
        pose.pushPose();
        pose.mulPose(new Quaternionf().rotationTo(0.0F, 1.0F, 0.0F, (float) d[0], (float) d[1], (float) d[2]));
        Matrix4f m = pose.last().pose();
        BufferBuilder bb = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
        bb.addVertex(m, -size, 100.0F, -size).setUv(u0, v0);
        bb.addVertex(m, size, 100.0F, -size).setUv(u1, v0);
        bb.addVertex(m, size, 100.0F, size).setUv(u1, v1);
        bb.addVertex(m, -size, 100.0F, size).setUv(u0, v1);
        BufferUploader.drawWithShader(bb.buildOrThrow());
        pose.popPose();
    }

    /**
     * Star field orientation: the field is fixed in the planet's inertial frame; this maps it into
     * client space (inertial -> body-fixed by the rotation, -> client by the local axes). The
     * flat world is mirrored onto the sphere, so one axis of the (random) field is flipped to keep
     * the transform a rotation.
     */
    private static Matrix3f starRotation(LocalSky.State st) {
        Matrix3f m = new Matrix3f();
        D3[] e = {new D3(1, 0, 0), new D3(0, 1, 0), new D3(0, 0, -1)};
        for (int c = 0; c < 3; c++) {
            D3 body = Celestial.canonicalToBody(st.planet().dimension(), e[c], st.t());
            double[] v = st.axes().toClient(new com.spacemod.planet.CubeSphere.V3(body.x(), body.y(), body.z()));
            m.setColumn(c, (float) v[0], (float) v[1], (float) v[2]);
        }
        return m;
    }

    private static boolean blinded(Camera camera) {
        return camera.getEntity() instanceof LivingEntity living
                && (living.hasEffect(MobEffects.BLINDNESS) || living.hasEffect(MobEffects.DARKNESS));
    }

    /** Above the atmosphere the fog colour (the sky near the horizon) fades to black with the sky. */
    private static void onFogColour(ViewportEvent.ComputeFogColor e) {
        LocalSky.State st = LocalSky.get((float) e.getPartialTick());
        if (st == null || st.space() <= 0) return;
        // the horizon keeps its blue longer than the zenith as you climb (looking through more air
        // sideways), so the sky darkens from the top down
        float k = (float) (1.0 - Math.pow(st.space(), 2.2));
        e.setRed(e.getRed() * k);
        e.setGreen(e.getGreen() * k);
        e.setBlue(e.getBlue() * k);
    }
}
