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
        if (level == null) return false;
        String fx = level.effects().getClass().getName().replace("net.minecraft.client.renderer.", "") + " " + level.effects().skyType()
                + ", type effects " + level.dimensionType().effectsLocation();
        if (level.effects().skyType() != DimensionSpecialEffects.SkyType.NORMAL) { lastNote = "vanilla (" + fx + ")"; return false; }
        LocalSky.State st = LocalSky.get(pt);
        // in space, never vanilla's sky (blue, for a NORMAL sky type): black until the bubble is known
        if (st == null) return level.dimension().location().equals(com.spacemod.SpaceMod.id("space"));
        LevelRendererAccessor acc = (LevelRendererAccessor) renderer;
        VertexBuffer skyBuffer = acc.spacemod$skyBuffer(), starBuffer = acc.spacemod$starBuffer(), darkBuffer = acc.spacemod$darkBuffer();
        if (skyBuffer == null || starBuffer == null || darkBuffer == null) { lastNote = "vanilla (no sky buffers)"; return false; }

        fogSetup.run();
        if (foggy) { lastNote = "fog only (foggy here, " + fx + ")"; return true; }
        FogType fluid = camera.getFluidInCamera();
        if (fluid == FogType.POWDER_SNOW || fluid == FogType.LAVA || blinded(camera)) { lastNote = "none (in " + fluid + " or blinded)"; return true; }

        PoseStack pose = new PoseStack();
        pose.mulPose(frustum);
        // one pixel's angle this frame (Dec 10: far planets are drawn at least MIN_PX pixels wide, at any zoom)
        int winH = mc.getWindow().getHeight();
        if (winH > 0 && projection.m11() > 0) pixelAngle = 2.0 / (projection.m11() * winH);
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
        // stars first (Dec 6: high over the Nether by day, space 98%, there were none; drawn after the
        // Sun's ball they were lost, by night they showed): fixed in space (the planet's inertial
        // frame), so they turn with the planet; the Sun and the planets are drawn over them
        float stars = Math.max(level.getStarBrightness(pt) * clear, (float) st.space());
        if (stars > 0.0F) {
            RenderSystem.enableBlend();
            RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE,
                    GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            FogRenderer.setupNoFog();
            RenderSystem.disableCull();
            pose.pushPose();
            pose.last().pose().mul(new Matrix4f(starRotation(st)));
            // our own star field (Dec 6: none over the Nether, space 100% at night, while the
            // Overworld's showed; vanilla's star buffer is shared and something left it unusable
            // there): the same 1500 stars as vanilla's, drawn like the rings (position + colour)
            drawStarField(tess, pose.last().pose(), stars);
            pose.popPose();
            RenderSystem.enableCull();
            fogSetup.run();
            logStars(level, stars, starBuffer);
        }
        lastNote = String.format("drawn here (%s), stars %.2f", fx, stars);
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
        // every other body (Dec 10: only the paired one, e.g. the Moon from the Overworld, and the four
        // giants were drawn; Mars, the Nether, Pluto and every moon of a giant were missing), the
        // farthest first so the nearer is drawn over it: the paired body as before, the giants with
        // their bands and rings, the rest as lit balls from their maps or, too small to see as discs,
        // as points of light
        {
            com.spacemod.orbit.SolarSystem sys = Celestial.system();
            com.spacemod.orbit.SolarSystem.Body hb = Celestial.bodyOf(st.planet().dimension());
            com.spacemod.orbit.SolarSystem.Body other = Celestial.otherBodyOf(st.planet().dimension());
            D3 cam = cameraCanonical(st, hb);
            java.util.List<com.spacemod.orbit.SolarSystem.Body> all = new java.util.ArrayList<>();
            for (com.spacemod.orbit.SolarSystem.Body b : sys.bodies()) if (b != sys.sun && b != hb) all.add(b);
            all.sort(java.util.Comparator.comparingDouble(b -> -cam.sub(b.position(st.t())).length()));
            int shown = 0;
            for (com.spacemod.orbit.SolarSystem.Body b : all) {
                // the paired body the old way only when it is big in this sky (the Moon from the
                // Overworld, the Overworld from the Moon, Pluto and Charon): from Io the Overworld is
                // 0.15 deg, which drawOtherBody drew at its true size, about a pixel, so it was lost
                // (Dec 10) while the smaller Moon showed through drawPlanet
                boolean bigPair = b == other && b.radius / Math.max(1, cam.sub(b.position(st.t())).length()) > Math.sin(Math.toRadians(1.0));
                if (bigPair) drawOtherBody(tess, pose, st, level, clear, fogSetup);
                else if (com.spacemod.planet.GasGiant.is(b)) drawGasGiant(tess, pose, st, clear, fogSetup, b);
                else if (drawPlanet(tess, pose, st, clear, fogSetup, b, stars)) shown++;
            }
            lastBodies = shown;
        }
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

    /** How many bodies (besides the paired one and the giants) the last frame drew, for /spacemod test sky. */
    public static volatile int lastBodies;

    /** The camera's canonical (solar-system) position: home's centre plus the camera over it. */
    static D3 cameraCanonical(LocalSky.State st, com.spacemod.orbit.SolarSystem.Body hb) {
        double t = st.t();
        double[] upC = st.radialClient();
        com.spacemod.planet.CubeSphere.V3 upB = st.axes().toPlanet(upC[0], upC[1], upC[2]);
        double ul = Math.sqrt(upB.x() * upB.x() + upB.y() * upB.y() + upB.z() * upB.z());
        D3 at = new D3(upB.x(), upB.y(), upB.z()).scale((st.planet().radius() + st.height()) / ul);
        return hb.position(t).add(Celestial.bodyToCanonical(st.planet().dimension(), at, t));
    }

    /**
     * Smallest a body is drawn, in screen pixels of radius (Dec 10: far planets were flat coloured
     * points; the user wanted them drawn with their maps, so through a spyglass they show as
     * themselves): a smaller one is its own lit, mapped ball made this big, as the giants are.
     */
    public static final double MIN_PX = 1.6;

    /** The angle one screen pixel spans at the centre (radians), from the last frame's projection and window. */
    public static volatile double pixelAngle = Math.toRadians(0.065);

    /**
     * How a body looks from a camera (pure, Dec 10): its angular radius, the radius drawn (at least
     * minRadius), the lit share of its face (0 new, 1 full) and whether it is drawn bigger than it is.
     * toBody: camera to the body's centre; sunFromBody: unit, the body to the Sun.
     */
    public record Look(double alpha, double drawn, double lit, boolean scaledUp) {}

    public static Look look(D3 toBody, double R, D3 sunFromBody, double minRadius) {
        double dist = toBody.length();
        double alpha = Math.asin(Math.min(1, R / dist));
        double cosPhase = -toBody.scale(1 / dist).dot(sunFromBody); // the Sun and the camera on the same side: full
        double drawn = Math.max(alpha, minRadius);
        return new Look(alpha, drawn, 0.5 * (1 + cosPhase), drawn > alpha * 1.0001);
    }

    /**
     * A planet or moon with a surface (Dec 10), seen from anywhere: a ball in its true place, each
     * vertex an exact ray hit from the camera, coloured from its survey map (SkyTextures, the same
     * as the paired body) and lit by the Sun, with its air's rim; at its true size, or, smaller than
     * MIN_PX pixels, the same picture made that big with a faint halo in its colour so it still
     * shows. In space opaque; under air a true-size ball adds light like the Moon and a scaled-up one
     * shows with the stars only. Hidden below the horizon on a planet. True if anything was drawn.
     */
    private static boolean drawPlanet(Tesselator tess, PoseStack pose, LocalSky.State st, float clear, Runnable fogSetup,
                                      com.spacemod.orbit.SolarSystem.Body b, float stars) {
        com.spacemod.orbit.SolarSystem sys = Celestial.system();
        net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> here = st.planet().dimension();
        com.spacemod.orbit.SolarSystem.Body hb = Celestial.bodyOf(here);
        double t = st.t();
        com.spacemod.planet.GlobeFrame.Axes axes = st.axes();
        double[] upC = st.radialClient();
        D3 relCan = b.position(t).sub(cameraCanonical(st, hb));
        D3 rel = Celestial.canonicalToBody(here, relCan, t);
        double dist = rel.length(), R = b.radius;
        if (!(dist > R * 1.0005)) return false;
        D3 sunCan = sys.sun.position(t).sub(b.position(t)).normalize();
        Look lk = look(relCan, R, sunCan, MIN_PX * pixelAngle);
        D3 dB = rel.scale(1.0 / dist);
        double[] d = norm(axes.toClient(new com.spacemod.planet.CubeSphere.V3(dB.x(), dB.y(), dB.z())));
        double el = Math.asin(Math.max(-1, Math.min(1, d[0] * upC[0] + d[1] * upC[1] + d[2] * upC[2])));
        if (el + st.local().dip() < -lk.drawn() - Math.toRadians(2.0)) return false;
        int col = BodyColours.dot(b);
        float cr = (col >> 16 & 0xFF) / 255F, cg = (col >> 8 & 0xFF) / 255F, cb = (col & 0xFF) / 255F;
        boolean opaque = st.space() > 0.5;
        float a = opaque ? 1.0F : lk.scaledUp() ? stars * clear : clear;
        if (a <= 0.01F) return false;
        FogRenderer.setupNoFog();
        RenderSystem.disableCull();
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dim = com.spacemod.planet.Planets.dimensionNamed(b.name);
        SkyTextures.Tex tex = dim == null ? null : SkyTextures.get(dim);
        ResourceLocation texId = dim == null ? null : SkyTextures.texture(dim, tex, col & 0xFFFFFF);
        D3 sunB = Celestial.canonicalToBody(here, sunCan, t);
        double[] sc = axes.toClient(new com.spacemod.planet.CubeSphere.V3(sunB.x(), sunB.y(), sunB.z()));
        double[] e1 = cross(d, new double[]{0, 1, 0});
        if (len(e1) < 1e-4) e1 = cross(d, new double[]{1, 0, 0});
        e1 = norm(e1);
        double[] e2 = norm(cross(d, e1));
        double alpha = lk.alpha(), scaleUp = lk.drawn() / alpha; // a far one is drawn bigger, same picture
        double px = lk.drawn() / pixelAngle; // its radius on screen
        int rings = px < 6 ? 6 : px < 30 ? 12 : 24, sectors = px < 6 ? 16 : px < 30 ? 32 : 64, n = (rings + 1) * sectors;
        float[] pos = new float[n * 3], uvs = new float[n * 2], light = new float[n];
        double sinA = Math.sin(alpha);
        for (int i = 0; i <= rings; i++) {
            double th = Math.asin(Math.min(1.0, sinA * Math.sin(i / (double) rings * Math.PI / 2)));
            double ct = Math.cos(th), stt = Math.sin(th);
            double s = dist * ct - Math.sqrt(Math.max(0.0, R * R - dist * dist * stt * stt)); // the ray's hit
            double thDrawn = Math.min(Math.toRadians(88), th * scaleUp), cd = Math.cos(thDrawn), sd = Math.sin(thDrawn);
            for (int k = 0; k < sectors; k++) {
                double ph = 2 * Math.PI * k / sectors, cp = Math.cos(ph), sp = Math.sin(ph);
                double wx = ct * d[0] + stt * (cp * e1[0] + sp * e2[0]);
                double wy = ct * d[1] + stt * (cp * e1[1] + sp * e2[1]);
                double wz = ct * d[2] + stt * (cp * e1[2] + sp * e2[2]);
                double nx = (s * wx - dist * d[0]) / R, ny = (s * wy - dist * d[1]) / R, nz = (s * wz - dist * d[2]) / R;
                int idx = i * sectors + k;
                pos[idx * 3] = (float) (100.0 * (cd * d[0] + sd * (cp * e1[0] + sp * e2[0])));
                pos[idx * 3 + 1] = (float) (100.0 * (cd * d[1] + sd * (cp * e1[1] + sp * e2[1])));
                pos[idx * 3 + 2] = (float) (100.0 * (cd * d[2] + sd * (cp * e1[2] + sp * e2[2])));
                if (dim != null) {
                    com.spacemod.planet.CubeSphere.V3 nb = axes.toPlanet(nx, ny, nz);
                    D3 ob = Celestial.canonicalToBody(dim, Celestial.bodyToCanonical(here, new D3(nb.x(), nb.y(), nb.z()), t), t);
                    float[] uv = SkyTextures.uv(ob);
                    uvs[idx * 2] = uv[0];
                    uvs[idx * 2 + 1] = uv[1];
                }
                double lit = nx * sc[0] + ny * sc[1] + nz * sc[2];
                // the night side faintly lit (Dec 10: Callisto beside Jupiter, its back to the Sun, was a
                // black hole in the stars), as by light from its planet
                light[idx] = (float) (Math.max(0.0, Math.min(1.0, lit * 1.2 + 0.05)) * 1.0 + 0.08);
            }
        }
        // under air (Dec 10: the Nether from the Overworld by day, added onto the blue sky, was a
        // washed-out pink ball): blended over the sky instead, its lit side showing its colours, its
        // night side fading into the sky (the sky's own light is in front of it, as for the Moon by day)
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        Matrix4f m = pose.last().pose();
        if (texId != null) {
            RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
            RenderSystem.setShaderTexture(0, texId);
            BufferBuilder bb = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            float[] qu = new float[4];
            for (int i = 0; i < rings; i++) {
                for (int k = 0; k < sectors; k++) {
                    int[] q = quad(i, k, sectors);
                    float lo = 9, hi = -9;
                    for (int c = 0; c < 4; c++) { qu[c] = uvs[q[c] * 2]; lo = Math.min(lo, qu[c]); hi = Math.max(hi, qu[c]); }
                    if (hi - lo > 0.5F) for (int c = 0; c < 4; c++) if (qu[c] < 0.5F) qu[c] += 1.0F;
                    for (int c = 0; c < 4; c++) {
                        int v = q[c];
                        float l = Math.min(1.0F, light[v]);
                        float av = opaque ? a : a * Math.min(1.0F, l * 1.4F);
                        bb.addVertex(m, pos[v * 3], pos[v * 3 + 1], pos[v * 3 + 2]).setUv(qu[c], uvs[v * 2 + 1]).setColor(l, l, l, av);
                    }
                }
            }
            BufferUploader.drawWithShader(bb.buildOrThrow());
        } else { // no map yet: its colour, lit
            RenderSystem.setShader(GameRenderer::getPositionColorShader);
            BufferBuilder bb = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            for (int i = 0; i < rings; i++) {
                for (int k = 0; k < sectors; k++) {
                    for (int v : quad(i, k, sectors)) {
                        float l = Math.min(1.0F, light[v]);
                        float av = opaque ? a : a * Math.min(1.0F, l * 1.4F);
                        bb.addVertex(m, pos[v * 3], pos[v * 3 + 1], pos[v * 3 + 2]).setColor(cr * l, cg * l, cb * l, av);
                    }
                }
            }
            BufferUploader.drawWithShader(bb.buildOrThrow());
        }
        // made bigger than it is: a faint halo in its colour (lifted if dark, by its phase), so a
        // ball a few pixels wide still stands out from the stars
        if (lk.scaledUp()) {
            float mx = Math.max(cr, Math.max(cg, cb)), lift = mx < 0.75F ? 0.75F / Math.max(0.05F, mx) : 1.0F;
            float k = (float) (0.4 + 0.6 * lk.lit()) * lift;
            additive();
            RenderSystem.setShader(GameRenderer::getPositionColorShader);
            pose.pushPose();
            pose.mulPose(new Quaternionf().rotationTo(0.0F, 1.0F, 0.0F, (float) d[0], (float) d[1], (float) d[2]));
            float r0 = (float) (100.0 * Math.tan(lk.drawn()));
            ring(tess, pose.last().pose(), r0 * 0.9F, r0 * 2.6F, Math.min(1, cr * k), Math.min(1, cg * k), Math.min(1, cb * k), 0.3F * a, 0.0F);
            pose.popPose();
        }
        // its air: the rim, in the colour the globe gives it from space
        float[] air = dim == null || lk.scaledUp() ? null : com.spacemod.client.globe.GlobeRenderer.airColour(dim);
        if (air != null) {
            additive();
            RenderSystem.setShader(GameRenderer::getPositionColorShader);
            pose.pushPose();
            pose.mulPose(new Quaternionf().rotationTo(0.0F, 1.0F, 0.0F, (float) d[0], (float) d[1], (float) d[2]));
            float r0 = (float) (100.0 * Math.tan(Math.min(Math.toRadians(88), alpha * 0.97)));
            float r1 = (float) (100.0 * Math.tan(Math.min(Math.toRadians(89), alpha * 1.06)));
            ring(tess, pose.last().pose(), r0, r1, air[0], air[1], air[2], 0.35F * Math.min(1, air[3]) * clear, 0.0F);
            pose.popPose();
        }
        RenderSystem.enableCull();
        additive();
        fogSetup.run();
        return true;
    }

    /** Smallest Jupiter is drawn (radius): far away it is a bright point, not nothing. */
    private static final double GIANT_MIN_RADIUS = Math.toRadians(0.08);

    /**
     * Jupiter (Dec 6) as a ball in the sky, wherever you are: its true direction and size from the
     * camera (from the Overworld about 0.9 degrees across on a 16384 world; round it, most of the
     * sky). Each vertex is a ray from the camera hitting the sphere (exact, near or far), coloured
     * from its cloud bands (JupiterTexture) at that point of its spinning body, lit by the Sun from
     * Jupiter's side, with a faint glow of air round its edge. Hidden below the horizon on a planet.
     */
    private static void drawGasGiant(Tesselator tess, PoseStack pose, LocalSky.State st, float clear, Runnable fogSetup,
                                     com.spacemod.orbit.SolarSystem.Body j) {
        com.spacemod.orbit.SolarSystem sys = Celestial.system();
        boolean ringed = com.spacemod.planet.GasGiant.ringed(j);
        net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> here = st.planet().dimension();
        com.spacemod.orbit.SolarSystem.Body hb = Celestial.bodyOf(here);
        if (hb == null || hb == j) return;
        double t = st.t();
        com.spacemod.planet.GlobeFrame.Axes axes = st.axes();
        double[] upC = st.radialClient();
        com.spacemod.planet.CubeSphere.V3 upB = axes.toPlanet(upC[0], upC[1], upC[2]);
        double ul = Math.sqrt(upB.x() * upB.x() + upB.y() * upB.y() + upB.z() * upB.z());
        D3 at = new D3(upB.x(), upB.y(), upB.z()).scale((st.planet().radius() + st.height()) / ul);
        D3 rel = Celestial.canonicalToBody(here, j.position(t).sub(hb.position(t)), t).sub(at);
        double dist = rel.length(), R = j.radius;
        if (!(dist > R * 1.0005)) return;
        D3 dB = rel.scale(1.0 / dist);
        double[] d = norm(axes.toClient(new com.spacemod.planet.CubeSphere.V3(dB.x(), dB.y(), dB.z())));
        double alpha = Math.asin(Math.min(0.996, R / dist));
        double alphaDrawn = Math.max(alpha, GIANT_MIN_RADIUS);
        // below the horizon (on a planet's surface; in orbit the dip lowers it)
        double el = Math.asin(Math.max(-1, Math.min(1, d[0] * upC[0] + d[1] * upC[1] + d[2] * upC[2])));
        if (el + st.local().dip() < -alphaDrawn - Math.toRadians(2.0)) return;
        // the Sun as seen from Jupiter, in client axes
        D3 sunB = Celestial.canonicalToBody(here, sys.sun.position(t).sub(j.position(t)), t).normalize();
        double[] sc = axes.toClient(new com.spacemod.planet.CubeSphere.V3(sunB.x(), sunB.y(), sunB.z()));
        double[] e1 = cross(d, new double[]{0, 1, 0});
        if (len(e1) < 1e-4) e1 = cross(d, new double[]{1, 0, 0});
        e1 = norm(e1);
        double[] e2 = norm(cross(d, e1));
        // Saturn's rings (Dec 6): their plane, the Sun's direction from Saturn (canonical), the camera
        // to Saturn in the sky frame and the ring axes there
        D3 sunCan = sys.sun.position(t).sub(j.position(t)).normalize();
        D3 ringN = j.fromLocal(new D3(0, 1, 0));
        D3[] rp = com.spacemod.planet.GasGiant.ringPlane(j);
        D3 re1 = Celestial.canonicalToBody(here, rp[0], t), re2 = Celestial.canonicalToBody(here, rp[1], t);
        if (ringed) drawRings(tess, pose, st, j, rel, re1, re2, d, alphaDrawn, sunCan, ringN, rp, clear, true);
        int rings = 40, sectors = 96, n = (rings + 1) * sectors;
        float[] pos = new float[n * 3], uvs = new float[n * 2], light = new float[n];
        double sinA = Math.sin(alpha), scaleUp = alphaDrawn / alpha; // a far point is drawn bigger, same picture
        for (int i = 0; i <= rings; i++) {
            double th = Math.asin(Math.min(1.0, sinA * Math.sin(i / (double) rings * Math.PI / 2)));
            double ct = Math.cos(th), stt = Math.sin(th);
            // the ray's hit on the sphere (camera at the origin, centre at dist along d)
            double s = dist * ct - Math.sqrt(Math.max(0.0, R * R - dist * dist * stt * stt));
            double thDrawn = Math.min(Math.toRadians(88), th * scaleUp), cd = Math.cos(thDrawn), sd = Math.sin(thDrawn);
            for (int k = 0; k < sectors; k++) {
                double ph = 2 * Math.PI * k / sectors, cp = Math.cos(ph), sp = Math.sin(ph);
                double wx = ct * d[0] + stt * (cp * e1[0] + sp * e2[0]);
                double wy = ct * d[1] + stt * (cp * e1[1] + sp * e2[1]);
                double wz = ct * d[2] + stt * (cp * e1[2] + sp * e2[2]);
                double nx = (s * wx - dist * d[0]) / R, ny = (s * wy - dist * d[1]) / R, nz = (s * wz - dist * d[2]) / R;
                int idx = i * sectors + k;
                pos[idx * 3] = (float) (100.0 * (cd * d[0] + sd * (cp * e1[0] + sp * e2[0])));
                pos[idx * 3 + 1] = (float) (100.0 * (cd * d[1] + sd * (cp * e1[1] + sp * e2[1])));
                pos[idx * 3 + 2] = (float) (100.0 * (cd * d[2] + sd * (cp * e1[2] + sp * e2[2])));
                com.spacemod.planet.CubeSphere.V3 nb = axes.toPlanet(nx, ny, nz);
                D3 can = Celestial.bodyToCanonical(here, new D3(nb.x(), nb.y(), nb.z()), t);
                float[] uv = SkyTextures.uv(com.spacemod.planet.GasGiant.bodyFixed(j, can, t));
                uvs[idx * 2] = uv[0];
                uvs[idx * 2 + 1] = uv[1];
                double lit = nx * sc[0] + ny * sc[1] + nz * sc[2];
                double shade = 1.0;
                if (ringed) { // the rings' shadow across the clouds
                    D3 P = can.scale(R);
                    double sn = sunCan.dot(ringN);
                    if (Math.abs(sn) > 1e-4) {
                        double sh = -P.dot(ringN) / sn;
                        if (sh > 0) {
                            D3 Q = P.fma(sh, sunCan);
                            shade = 1.0 - 0.75 * com.spacemod.planet.GasGiant.ring(j.name, Q.length() / R, Math.atan2(Q.dot(rp[1]), Q.dot(rp[0])))[3];
                        }
                    }
                }
                light[idx] = (float) (Math.min(1.0, Math.max(0.0, Math.min(1.0, lit * 1.2 + 0.05)) * 1.05 + 0.02) * shade);
            }
        }
        boolean opaque = st.space() > 0.5;
        FogRenderer.setupNoFog();
        RenderSystem.disableCull();
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        float a;
        if (opaque) {
            RenderSystem.defaultBlendFunc();
            a = 1.0F;
        } else {
            additive();
            a = clear;
        }
        Matrix4f m = pose.last().pose();
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
        RenderSystem.setShaderTexture(0, JupiterTexture.get(j.name));
        BufferBuilder bb = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        float[] qu = new float[4];
        for (int i = 0; i < rings; i++) {
            for (int k = 0; k < sectors; k++) {
                int[] q = quad(i, k, sectors);
                float lo = 9, hi = -9;
                for (int c = 0; c < 4; c++) { qu[c] = uvs[q[c] * 2]; lo = Math.min(lo, qu[c]); hi = Math.max(hi, qu[c]); }
                if (hi - lo > 0.5F) for (int c = 0; c < 4; c++) if (qu[c] < 0.5F) qu[c] += 1.0F;
                for (int c = 0; c < 4; c++) {
                    int v = q[c];
                    float l = light[v];
                    bb.addVertex(m, pos[v * 3], pos[v * 3 + 1], pos[v * 3 + 2]).setUv(qu[c], uvs[v * 2 + 1]).setColor(l, l, l, a);
                }
            }
        }
        BufferUploader.drawWithShader(bb.buildOrThrow());
        // its air: a faint pale glow just round the edge
        if (alpha > Math.toRadians(0.3)) {
            additive();
            RenderSystem.setShader(GameRenderer::getPositionColorShader);
            pose.pushPose();
            pose.mulPose(new Quaternionf().rotationTo(0.0F, 1.0F, 0.0F, (float) d[0], (float) d[1], (float) d[2]));
            float r0 = (float) (100.0 * Math.tan(Math.min(Math.toRadians(88), alphaDrawn)));
            float r1 = (float) (100.0 * Math.tan(Math.min(Math.toRadians(89), alphaDrawn * 1.025 + Math.toRadians(0.05))));
            ring(tess, pose.last().pose(), r0, r1, 0.95F, 0.85F, 0.70F, 0.30F * clear, 0.0F);
            pose.popPose();
        }
        if (ringed) drawRings(tess, pose, st, j, rel, re1, re2, d, alphaDrawn, sunCan, ringN, rp, clear, false);
        RenderSystem.enableCull();
        additive();
        fogSetup.run();
    }

    /**
     * Saturn's rings (Dec 6, look only): a flat annulus in its equator, each mesh point placed in
     * the sky in its true direction from the camera (exact near or far), coloured and see-through
     * by GasGiant.ring, lit on the Sun's side (dimmer seen from the unlit side), dark in Saturn's
     * shadow. Drawn in two halves round the ball: the far half (beyond Saturn's centre, not where
     * the ball covers it) before it, the near half after it. rel: camera to Saturn, sky frame; e1, e2:
     * the ring plane's axes, sky frame; d: the direction to Saturn, client axes.
     */
    private static void drawRings(Tesselator tess, PoseStack pose, LocalSky.State st, com.spacemod.orbit.SolarSystem.Body j,
                                  D3 rel, D3 e1, D3 e2, double[] d, double alphaBall, D3 sunCan, D3 ringN, D3[] rpCan,
                                  float clear, boolean far) {
        double R = j.radius, dist = rel.length();
        double ro = com.spacemod.planet.GasGiant.ringOuter(j);
        double[] rows = com.spacemod.planet.GasGiant.ringSamples(j, 72); // Uranus (Dec 6): clustered on its narrow rings
        // too small to see: nothing (the ball's bright point is enough)
        if (Math.asin(Math.min(1.0, ro * R / dist)) < Math.toRadians(0.05)) return;
        com.spacemod.planet.GlobeFrame.Axes axes = st.axes();
        int nr = rows.length - 1, ns = 360;
        float[] pos = new float[(nr + 1) * ns * 3], col = new float[(nr + 1) * ns * 4];
        double[] depth = new double[(nr + 1) * ns];
        boolean[] ok = new boolean[(nr + 1) * ns];
        // which face of the rings the camera sees, against the lit one
        D3 nSky = e1.cross(e2); // the ring normal in the sky frame (sign as e1 x e2)
        D3 nCan = rpCan[0].cross(rpCan[1]);
        boolean litSide = Math.signum(-rel.dot(nSky)) == Math.signum(sunCan.dot(nCan)); // camera on the Sun's side
        double tilt = Math.abs(sunCan.dot(nCan));
        double sunLight = (litSide ? 0.35 + 0.65 * Math.min(1.0, tilt * 4) : 0.25 + 0.25 * Math.min(1.0, tilt * 4));
        for (int i = 0; i <= nr; i++) {
            double rr = rows[i];
            float[] c0 = com.spacemod.planet.GasGiant.ring(j.name, rr);
            boolean arcs = com.spacemod.planet.GasGiant.NEPTUNE.equals(j.name); // Neptune's arcs vary round the ring
            for (int k = 0; k < ns; k++) {
                double ph = 2 * Math.PI * k / ns, cp = Math.cos(ph), sp = Math.sin(ph);
                float[] c = arcs ? com.spacemod.planet.GasGiant.ring(j.name, rr, ph) : c0;
                D3 off = e1.scale(cp * rr * R).add(e2.scale(sp * rr * R));
                D3 p = rel.add(off);
                double pl = p.length();
                int idx = i * ns + k;
                depth[idx] = pl * pl - dist * dist; // < 0: nearer than Saturn's centre
                if (pl < 1e-3) continue;
                D3 u = p.scale(1.0 / pl);
                double[] uc = axes.toClient(new com.spacemod.planet.CubeSphere.V3(u.x(), u.y(), u.z()));
                pos[idx * 3] = (float) (100.0 * uc[0]);
                pos[idx * 3 + 1] = (float) (100.0 * uc[1]);
                pos[idx * 3 + 2] = (float) (100.0 * uc[2]);
                ok[idx] = true;
                // Saturn's shadow: the ring point (canonical, from Saturn) with the Sun behind the ball
                D3 pc = rpCan[0].scale(cp * rr * R).add(rpCan[1].scale(sp * rr * R));
                double along = pc.dot(sunCan);
                double shadow = along < 0 ? 0.08 + 0.92 * com.spacemod.client.map.WorldMapScreen.softEdge((pc.sub(sunCan.scale(along)).length() - R) / (0.12 * R)) : 1.0;
                double l = sunLight * shadow;
                col[idx * 4] = (float) (c[0] * l);
                col[idx * 4 + 1] = (float) (c[1] * l);
                col[idx * 4 + 2] = (float) (c[2] * l);
                col[idx * 4 + 3] = c[3] * (litSide ? 1.0F : 0.8F);
            }
        }
        boolean opaque = st.space() > 0.5;
        FogRenderer.setupNoFog();
        RenderSystem.disableCull();
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        float a = opaque ? 1.0F : clear;
        if (opaque) RenderSystem.defaultBlendFunc();
        else additive();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        Matrix4f m = pose.last().pose();
        BufferBuilder bb = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        int drawn = 0;
        double cosBall = Math.cos(alphaBall), cosSpan = Math.cos(Math.toRadians(25));
        for (int i = 0; i < nr; i++) {
            for (int k = 0; k < ns; k++) {
                int[] q = quad(i, k, ns);
                if (!ok[q[0]] || !ok[q[1]] || !ok[q[2]] || !ok[q[3]]) continue;
                double dep = depth[q[0]] + depth[q[1]] + depth[q[2]] + depth[q[3]];
                if (far != (dep > 0)) continue;
                if (col[q[0] * 4 + 3] + col[q[1] * 4 + 3] + col[q[2] * 4 + 3] + col[q[3] * 4 + 3] < 0.01F) continue;
                // a quad stretched across the sky (the camera close to the ring plane): skip it
                double span = (pos[q[0] * 3] * pos[q[2] * 3] + pos[q[0] * 3 + 1] * pos[q[2] * 3 + 1] + pos[q[0] * 3 + 2] * pos[q[2] * 3 + 2]) / 1e4;
                if (span < cosSpan) continue;
                if (far) { // the far half where the ball covers it is not drawn (the ball may be see-through)
                    double mx = (pos[q[0] * 3] + pos[q[2] * 3]) / 200.0, my = (pos[q[0] * 3 + 1] + pos[q[2] * 3 + 1]) / 200.0,
                            mz = (pos[q[0] * 3 + 2] + pos[q[2] * 3 + 2]) / 200.0;
                    double ml = Math.sqrt(mx * mx + my * my + mz * mz);
                    if ((mx * d[0] + my * d[1] + mz * d[2]) / ml > cosBall) continue;
                }
                for (int c = 0; c < 4; c++) {
                    int v = q[c];
                    bb.addVertex(m, pos[v * 3], pos[v * 3 + 1], pos[v * 3 + 2]).setColor(col[v * 4], col[v * 4 + 1], col[v * 4 + 2], col[v * 4 + 3] * a);
                }
                drawn++;
            }
        }
        if (drawn > 0) BufferUploader.drawWithShader(bb.buildOrThrow());
        else bb.build();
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
    /** Vanilla's star positions (its seed and rules), unit-free directions times 100, and sizes. */
    private static float[] starField;

    private static float[] starField() {
        if (starField != null) return starField;
        net.minecraft.util.RandomSource rnd = net.minecraft.util.RandomSource.create(10842L);
        java.util.List<float[]> quads = new java.util.ArrayList<>();
        for (int j = 0; j < 1500; j++) {
            float x = rnd.nextFloat() * 2.0F - 1.0F, y = rnd.nextFloat() * 2.0F - 1.0F, z = rnd.nextFloat() * 2.0F - 1.0F;
            float size = 0.15F + rnd.nextFloat() * 0.1F;
            float l2 = x * x + y * y + z * z;
            if (l2 <= 0.010000001F || l2 >= 1.0F) continue;
            org.joml.Vector3f c = new org.joml.Vector3f(x, y, z).normalize(100.0F);
            float spin = (float) (rnd.nextDouble() * Math.PI * 2.0);
            Quaternionf q = new Quaternionf().rotateTo(new org.joml.Vector3f(0.0F, 0.0F, -1.0F), c).rotateZ(spin);
            float[] quad = new float[12];
            float[][] corners = {{size, -size}, {size, size}, {-size, size}, {-size, -size}};
            for (int k = 0; k < 4; k++) {
                org.joml.Vector3f v = new org.joml.Vector3f(corners[k][0], corners[k][1], 0.0F).rotate(q).add(c);
                quad[k * 3] = v.x;
                quad[k * 3 + 1] = v.y;
                quad[k * 3 + 2] = v.z;
            }
            quads.add(quad);
        }
        float[] out = new float[quads.size() * 12];
        for (int i = 0; i < quads.size(); i++) System.arraycopy(quads.get(i), 0, out, i * 12, 12);
        starField = out;
        return out;
    }

    private static void drawStarField(Tesselator tess, Matrix4f m, float brightness) {
        float[] f = starField();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        BufferBuilder bb = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i < f.length; i += 3) bb.addVertex(m, f[i], f[i + 1], f[i + 2]).setColor(brightness, brightness, brightness, brightness);
        BufferUploader.drawWithShader(bb.buildOrThrow());
    }

    private static long lastStarLog;
    private static String lastStarDim = "";
    /** How the sky was last drawn, for /spacemod sky (Dec 6: stars missing over the Nether). */
    public static volatile String lastNote = "not drawn yet";

    /** Once a minute while stars should show: what was drawn, and the GL state around it. */
    private static void logStars(ClientLevel level, float stars, VertexBuffer vanilla) {
        long now = System.currentTimeMillis();
        String d = level.dimension().location().toString();
        if ((now - lastStarLog < 60_000 && d.equals(lastStarDim)) || stars < 0.3F) return;
        lastStarLog = now;
        lastStarDim = d;
        com.spacemod.SpaceMod.LOGGER.info("[sky] stars {} in {} ({} quads of our own); vanilla star buffer format {}; blend {}, depth test {}, depth func {}, colour mask {}",
                String.format("%.2f", stars), level.dimension().location(), starField().length / 12, vanilla.getFormat(),
                org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_BLEND), org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_DEPTH_TEST),
                org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_DEPTH_FUNC), colourMask());
    }

    private static String colourMask() {
        try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
            java.nio.ByteBuffer b = stack.malloc(4);
            org.lwjgl.opengl.GL11.glGetBooleanv(org.lwjgl.opengl.GL11.GL_COLOR_WRITEMASK, b);
            return b.get(0) + "," + b.get(1) + "," + b.get(2) + "," + b.get(3);
        }
    }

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
