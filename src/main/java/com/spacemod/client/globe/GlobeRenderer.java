package com.spacemod.client.globe;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.spacemod.SpaceMod;
import com.spacemod.planet.Atlas;
import com.spacemod.planet.Chart;
import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.CubeSphere.Face;
import com.spacemod.planet.CubeSphere.V3;
import com.spacemod.planet.GlobeFrame;
import com.spacemod.planet.Planet;
import com.spacemod.planet.TruePosition;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;

/**
 * Draws the planet as a globe below the camera, behind everything else (sky pass).
 *
 * Geometry: a cube-sphere mesh, meshDetail x meshDetail quads per face, built from the same face
 * geometry as the world (CubeSphere.point), so neighbouring faces share their edge and corner
 * vertices exactly. Each face is textured with its own face texture (GlobeClient), clamped at the
 * edges. Vertex colours carry the sunlight from the shared celestial model (Celestial, through
 * LocalSky: the same sun the sky shows), rebuilt when the sun has moved by a degree.
 *
 * Placement: the centre is straight below the camera at the true radius (sea level, Y 63, is
 * radius R), oriented by the local axes under the camera (GlobeFrame). The whole globe is scaled
 * down about the camera so it fits inside the depth range; that changes nothing on screen. It is
 * drawn with its own depth test (so its far side is hidden) and the depth buffer is cleared again
 * afterwards, so every real chunk, entity and ship is drawn over it: real terrain always wins
 * where it exists, and the globe shows where nothing is drawn.
 */
public final class GlobeRenderer {
    private GlobeRenderer() {}

    private static final VertexBuffer[] VBOS = new VertexBuffer[6];
    private static int builtDetail = -1, builtCircumference = -1;
    private static V3 builtSun;
    private static double builtNight = -1;
    private static float[][] points; // per face: surface points (unit sphere = sea level), (detail + 1)^2 x 3
    private static float[][] normals; // per face: terrain normals, (detail + 1)^2 x 3
    private static int builtReceived = -1;
    private static boolean builtRelief;
    private static GlobeFrame.Axes lastAxes;
    static float lastAlpha;
    private static double lastAltitude;

    // timing (for /spacemod_globe stats and the log)
    private static long frames;
    private static double sumMs, maxMs, rebuildMs;
    private static long windowStart;

    public static void init() {
        NeoForge.EVENT_BUS.addListener(RenderLevelStageEvent.class, GlobeRenderer::onStage);
        NeoForge.EVENT_BUS.addListener(ViewportEvent.RenderFog.class, GlobeRenderer::onFog);
    }

    /** Called when the world or planet changes. */
    static void forget() {
        for (int f = 0; f < 6; f++) {
            if (VBOS[f] != null) {
                VBOS[f].close();
                VBOS[f] = null;
            }
        }
        if (underlay != null) {
            underlay.close();
            underlay = null;
        }
        builtDetail = -1;
        builtSun = null;
        lastAxes = null;
        lastAlpha = 0;
    }

    /** True while the globe shows and the camera is above the cloud layer (LevelRendererMixin). */
    public static boolean hidesClouds() {
        Minecraft mc = Minecraft.getInstance();
        if (lastAlpha <= 0 || mc.level == null) return false;
        float clouds = mc.level.effects().getCloudHeight();
        return !Float.isNaN(clouds) && mc.gameRenderer.getMainCamera().getPosition().y > clouds + 4.0;
    }

    /** Whether the globe was drawn this frame (read after its AFTER_SKY step). */
    public static boolean drewThisFrame() {
        return lastAlpha > 0;
    }

    static float alpha(double cameraY) {
        double a = GlobeConfig.FADE_START_Y.get(), b = Math.max(a + 1, GlobeConfig.FADE_END_Y.get());
        double t = Math.max(0.0, Math.min(1.0, (cameraY - a) / (b - a)));
        return (float) (t * t * (3 - 2 * t));
    }

    private static long spaceLog;

    private static void onStage(RenderLevelStageEvent e) {
        if (e.getStage() != RenderLevelStageEvent.Stage.AFTER_SKY) return;
        lastAlpha = 0;
        lastOcclusion = "none";
        java.util.Arrays.fill(TERRAIN_DARK, 0f);
        if (!GlobeConfig.ENABLED.get()) return;
        Planet planet = GlobeClient.planet();
        if (planet == null || !GlobeClient.anyTexture()) return;
        Vec3 cam = e.getCamera().getPosition();
        Minecraft mc = Minecraft.getInstance();
        float pt = e.getPartialTick().getGameTimeDeltaPartialTick(false);
        // one celestial model for the sky and the globe (LocalSky / Celestial)
        com.spacemod.client.sky.LocalSky.State sky = com.spacemod.client.sky.LocalSky.get(pt);
        // in space there is no planet below in Minecraft terms: the sky state gives the height the
        // camera would have over this planet, and which way (in client axes) its centre lies
        boolean inSpace = sky != null && sky.inSpace();
        if (inSpace && !sky.planet().dimension().equals(planet.dimension())) return; // the globe holds another planet
        // round Jupiter or Saturn (Dec 6): a moon behind the giant isn't drawn over it
        if (inSpace && com.spacemod.client.space.OrbitView.hiddenByGiant(com.spacemod.orbit.Celestial.bodyOf(planet.dimension()))) return;
        double camY = sky != null && inSpace ? sky.virtualY() : cam.y;
        float alpha = inSpace ? 1.0F : alpha(camY);
        if (alpha <= 0) return;
        long t0 = System.nanoTime();

        Atlas atlas = Atlas.of(planet.circumference());
        GlobeFrame.Axes axes = sky != null ? sky.axes() : axes(atlas, cam.x, cam.z);
        if (axes == null) return;
        com.spacemod.orbit.D3 sunBody = sky != null ? sky.sunBody()
                : com.spacemod.orbit.Celestial.sunBody(mc.level.dimension(), com.spacemod.orbit.Celestial.time(mc.level.getGameTime(), pt) + com.spacemod.client.sky.LocalSky.offsetSeconds);
        V3 sun = new V3(sunBody.x(), sunBody.y(), sunBody.z());
        selfLit = com.spacemod.planet.Planets.isSun(planet.dimension()); // the Sun shines by itself (Nov 30)
        ensureMesh(atlas, sun);
        lastAlpha = alpha;
        lastAltitude = camY - 63.0;

        double radius = planet.radius();
        double toCentre = radius + camY - 63.0;
        double scale = 64.0 / (toCentre + radius); // the far limb ends up about 64 blocks away
        // unit vector from the planet's centre to the camera, in client axes: straight up on the
        // planet itself; in space wherever the orbit puts it
        double[] down = sky != null ? sky.radialClient() : new double[]{0, 1, 0};
        if (inSpace && System.currentTimeMillis() - spaceLog > 5000) {
            spaceLog = System.currentTimeMillis();
            com.spacemod.SpaceMod.LOGGER.info("[globe] in space: camera Y {} (virtual), toCentre {}, radius {}, centre direction {} {} {} (length {}), angular radius {} deg",
                    Math.round(camY), Math.round(toCentre), Math.round(radius), String.format("%.2f", down[0]), String.format("%.2f", down[1]), String.format("%.2f", down[2]),
                    String.format("%.3f", Math.sqrt(down[0] * down[0] + down[1] * down[1] + down[2] * down[2])), String.format("%.1f", Math.toDegrees(Math.asin(Math.min(1, radius / toCentre)))));
        }
        Matrix3f a = new Matrix3f()
                .setRow(0, (float) axes.x().x(), (float) axes.x().y(), (float) axes.x().z())
                .setRow(1, (float) axes.up().x(), (float) axes.up().y(), (float) axes.up().z())
                .setRow(2, (float) axes.z().x(), (float) axes.z().y(), (float) axes.z().z());
        Matrix4f modelView = new Matrix4f(e.getModelViewMatrix())
                .translate((float) (-toCentre * scale * down[0]), (float) (-toCentre * scale * down[1]), (float) (-toCentre * scale * down[2]))
                .scale((float) (radius * scale))
                .mul(new Matrix4f(a));
        // The flat world lands on the sphere mirrored (det A = -1): outward faces turn clockwise.
        boolean mirrored = a.determinant() < 0;

        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        // a giant in front of part of this moon (Dec 10: a moon partly behind Jupiter was drawn whole
        // over it): the giant's near side into the depth buffer first, so that part of the moon is hidden
        if (inSpace) occludeByGiants(e, sky, planet, axes, down, toCentre, scale);
        if (mirrored) GL11.glFrontFace(GL11.GL_CW);
        float[] match = lightMatch(mc, axes, sun, camY, e.getPartialTick().getGameTimeDeltaPartialTick(false));
        RenderSystem.setShaderColor(match[0], match[1], match[2], alpha);
        ShaderInstance shader = GameRenderer.getPositionTexColorShader();
        RenderSystem.setShader(() -> shader);
        for (int f = 0; f < 6; f++) {
            GlobeClient.FaceTexture t = GlobeClient.TEXTURES[f];
            if (t == null || VBOS[f] == null) continue;
            RenderSystem.setShaderTexture(0, t.id);
            VBOS[f].bind();
            VBOS[f].drawWithShader(modelView, e.getProjectionMatrix(), shader);
        }
        VertexBuffer.unbind();
        if (mirrored) GL11.glFrontFace(GL11.GL_CCW);
        // no water underlay on a world without water (the Moon: its terrain settings' fluid is air)
        boolean waterWorld = !com.spacemod.planet.Planets.dry(planet.dimension());
        float under = !inSpace && waterWorld && GlobeConfig.WATER_UNDERLAY.get() ? alpha * underlayFade(mc, cam.y) : 0.0F;
        RenderSystem.setShaderColor(match[0], match[1], match[2], 1.0F); // the underlay carries its own alpha
        if (under > 0) drawUnderlay(mc, modelView, e.getProjectionMatrix(), axes, sun, radius, cam, under);
        // the distant cloud layer, on the globe (its depth hides the far side)
        com.spacemod.client.weather.CloudShell.draw(modelView, e.getProjectionMatrix(), planet, sun, axes.toPlanet(down[0], down[1], down[2]), toCentre, alpha, true);
        // the air round the planet: a sunlit rim (worlds with air only: Dec 5 the Nether and Mars
        // too, which have air but no water; each its own colour)
        float[] air = airColour(planet.dimension());
        if (air != null && GlobeConfig.ATMOSPHERE.get()) {
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            double[] sc = axes.toClient(sun.normalize());
            drawAtmosphere(e.getModelViewMatrix(), e.getProjectionMatrix(), down, toCentre * scale, radius * scale, sc, alpha, air);
        }
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        RenderSystem.disableBlend();
        // everything real is drawn over the globe
        RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);

        double ms = (System.nanoTime() - t0) / 1e6;
        frames++;
        sumMs += ms;
        maxMs = Math.max(maxMs, ms);
        long now = System.currentTimeMillis();
        if (windowStart == 0) windowStart = now;
        if (now - windowStart > 30_000 && !GlobeConfig.DIAGNOSTIC_LOGS.get()) {
            windowStart = now;
            frames = 0;
            sumMs = maxMs = rebuildMs = 0;
        } else if (now - windowStart > 30_000) {
            SpaceMod.LOGGER.info("[globe] last {} s: drawn {} frames at altitude {} m (alpha {}), {} ms per frame on average, {} ms worst (mesh rebuilds {} ms) | {}",
                    (now - windowStart) / 1000, frames, String.format("%.0f", lastAltitude), String.format("%.2f", alpha),
                    String.format("%.3f", sumMs / frames), String.format("%.2f", maxMs), String.format("%.1f", rebuildMs), GlobeClient.stats());
            windowStart = now;
            frames = 0;
            sumMs = maxMs = rebuildMs = 0;
        }
    }

    /**
     * The near side of each gas giant that is nearer than this moon's centre and overlaps it on the
     * sky, written into the depth buffer only (no colour), at the globe's scale and place: the
     * giant itself is already in the sky behind, so where it is in front the moon's globe fails the
     * depth test and the giant shows. The cap is the part of the giant's sphere seen from the
     * camera, out to its limb.
     */
    private static void occludeByGiants(RenderLevelStageEvent e, com.spacemod.client.sky.LocalSky.State sky, Planet planet,
                                        GlobeFrame.Axes axes, double[] down, double toCentre, double scale) {
        com.spacemod.orbit.SolarSystem sys = com.spacemod.orbit.Celestial.system();
        com.spacemod.orbit.SolarSystem.Body mb = com.spacemod.orbit.Celestial.bodyOf(planet.dimension());
        if (mb == null) return;
        String seen = "none";
        double t = sky.t();
        V3 upB = axes.toPlanet(down[0], down[1], down[2]);
        double ul = Math.sqrt(upB.x() * upB.x() + upB.y() * upB.y() + upB.z() * upB.z());
        com.spacemod.orbit.D3 at = new com.spacemod.orbit.D3(upB.x(), upB.y(), upB.z()).scale(toCentre / ul); // camera, moon's body frame
        double rm = Math.asin(Math.min(1, planet.radius() / toCentre));
        for (com.spacemod.orbit.SolarSystem.Body g : new com.spacemod.orbit.SolarSystem.Body[]{sys.jupiter, sys.saturn, sys.uranus, sys.neptune}) {
            if (g == null || g == mb) continue;
            com.spacemod.orbit.D3 rel = com.spacemod.orbit.Celestial.canonicalToBody(planet.dimension(), g.position(t).sub(mb.position(t)), t).sub(at);
            double lg = rel.length(), R = g.radius;
            if (!(lg > R * 1.0005) || lg >= toCentre) continue; // behind the moon's centre: the moon is in front
            double sep = Math.acos(Math.max(-1, Math.min(1, -rel.dot(at) / (lg * toCentre))));
            if (sep > Math.asin(Math.min(1, R / lg)) + rm) continue; // not over the moon
            double[] dc = axes.toClient(new V3(rel.x() / lg, rel.y() / lg, rel.z() / lg));
            double dl = Math.sqrt(dc[0] * dc[0] + dc[1] * dc[1] + dc[2] * dc[2]);
            double[] d = {dc[0] / dl, dc[1] / dl, dc[2] / dl};
            drawDepthCap(e, d, lg * scale, R * scale);
            seen = String.format("%s partly behind %s (%.1f deg apart, %s %.2f deg, %s %.2f deg across)", mb.name, g.name,
                    Math.toDegrees(sep), g.name, Math.toDegrees(2 * Math.asin(Math.min(1, R / lg))), mb.name, Math.toDegrees(2 * rm));
        }
        lastOcclusion = seen;
    }

    /** Two unit vectors across the unit direction d (for a cap facing the camera along d). */
    public static double[][] across(double[] d) {
        double[] e1 = {-d[2], 0, d[0]}; // d x (0,1,0)
        double l1 = Math.sqrt(e1[0] * e1[0] + e1[2] * e1[2]);
        if (l1 < 1e-4) { e1 = new double[]{0, d[2], -d[1]}; l1 = Math.sqrt(e1[1] * e1[1] + e1[2] * e1[2]); } // d x (1,0,0)
        e1 = new double[]{e1[0] / l1, e1[1] / l1, e1[2] / l1};
        double[] e2 = {d[1] * e1[2] - d[2] * e1[1], d[2] * e1[0] - d[0] * e1[2], d[0] * e1[1] - d[1] * e1[0]};
        return new double[][]{e1, e2};
    }

    /** Angle from the point nearest the camera to the limb, for a sphere of radius r whose centre is dist away. */
    public static double limbAngle(double dist, double r) {
        return Math.acos(Math.min(1, r / dist));
    }

    /** A point of the cap: centre + r (-d cos th + (e1 cos ph + e2 sin ph) sin th), from the camera. */
    public static double[] capPoint(double[] d, double[][] e, double dist, double r, double th, double ph) {
        double ct = Math.cos(th), st = Math.sin(th), cp = Math.cos(ph), sp = Math.sin(ph);
        double[] p = new double[3];
        for (int k = 0; k < 3; k++) p[k] = d[k] * dist + r * (-d[k] * ct + (e[0][k] * cp + e[1][k] * sp) * st);
        return p;
    }

    /** What the last frame hid behind a giant, for /spacemod test sky. */
    public static volatile String lastOcclusion = "none";

    /** The cap of a sphere (centre dist along unit d from the camera, radius r) seen from the camera, depth only. */
    private static void drawDepthCap(RenderLevelStageEvent e, double[] d, double dist, double r) {
        double[][] ac = across(d);
        double limb = limbAngle(dist, r);
        int rings = 24, sectors = 64;
        Matrix4f m = e.getModelViewMatrix();
        RenderSystem.colorMask(false, false, false, false);
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionShader);
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION);
        float[][] ring0 = null;
        for (int i = 0; i <= rings; i++) {
            double th = limb * i / rings;
            float[][] ring = new float[sectors][3];
            for (int j = 0; j < sectors; j++) {
                double[] p = capPoint(d, ac, dist, r, th, 2 * Math.PI * j / sectors);
                ring[j] = new float[]{(float) p[0], (float) p[1], (float) p[2]};
            }
            if (ring0 != null) for (int j = 0; j < sectors; j++) {
                int j1 = (j + 1) % sectors;
                bb.addVertex(m, ring0[j][0], ring0[j][1], ring0[j][2]);
                bb.addVertex(m, ring0[j1][0], ring0[j1][1], ring0[j1][2]);
                bb.addVertex(m, ring[j1][0], ring[j1][1], ring[j1][2]);
                bb.addVertex(m, ring[j][0], ring[j][1], ring[j][2]);
            }
            ring0 = ring;
        }
        BufferUploader.drawWithShader(bb.buildOrThrow());
        RenderSystem.colorMask(true, true, true, true);
        RenderSystem.enableCull();
    }

    /** Thickness of the visible air layer, as a fraction of the planet's radius. */
    private static final double AIR = 0.07;

    /**
     * The sunlit air's colour seen from space {r, g, b, strength}, or null for an airless world: the
     * Overworld blue; the Nether (Dec 5) a hazy smoky red, like its fog; Mars a faint dusty tan (its
     * air is a fifth as dense).
     */
    @javax.annotation.Nullable
    public static float[] airColour(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dim) {
        if (!com.spacemod.planet.Planets.hasAir(dim)) return null;
        if (com.spacemod.planet.Planets.isNether(dim)) return new float[]{1.00F, 0.38F, 0.22F, 1.0F};
        if (dim.equals(com.spacemod.planet.Planets.MARS.dimension())) return new float[]{0.85F, 0.62F, 0.45F, 0.45F};
        if (com.spacemod.planet.Planets.isTitan(dim)) return new float[]{0.95F, 0.62F, 0.25F, 1.2F}; // Titan's thick orange haze (Dec 6)
        return new float[]{0.30F, 0.55F, 1.00F, 1.0F};
    }

    /**
     * The atmosphere seen from above: a glow ring hugging the planet's limb, drawn facing the
     * camera. It fades from the limb out to AIR radii above it (outer band) and a little way in over
     * the disc (inner haze, the blue rim on the planet's edge). Each point round the ring takes its
     * light from the Sun at the limb point under it: blue where the air is sunlit, orange along the
     * terminator, nothing on the night side. Additive, over the globe (no depth), scaled by the
     * globe's own fade-in.
     *
     * c = camera -> planet centre (scaled units), rs = scaled radius, sun = unit Sun direction in
     * client axes.
     */
    private static void drawAtmosphere(Matrix4f view, Matrix4f projection, double[] down, double dist, double rs, double[] sun, float alpha, float[] air) {
        double[] ch = {-down[0], -down[1], -down[2]}; // unit, camera -> centre
        double cl = Math.sqrt(ch[0] * ch[0] + ch[1] * ch[1] + ch[2] * ch[2]);
        if (cl < 1e-9 || dist <= rs * 1.0005) return;
        for (int i = 0; i < 3; i++) ch[i] /= cl;
        double limb = Math.asin(Math.min(1.0, rs / dist));
        double outer = Math.asin(Math.min(1.0, rs * (1 + AIR) / dist));
        if (dist <= rs * (1 + AIR)) outer = Math.min(Math.PI / 2, limb + AIR * 2.0); // inside the air: a broad band
        double inner = Math.max(0.0, limb - (outer - limb) * 0.6);
        // a basis round the centre direction
        double[] t = Math.abs(ch[1]) < 0.9 ? new double[]{0, 1, 0} : new double[]{1, 0, 0};
        double[] e1 = norm(cross(ch, t)), e2 = cross(ch, e1);
        double far = dist; // drawn at about the planet's distance
        int n = 96;
        RenderSystem.disableDepthTest();
        RenderSystem.disableCull();
        RenderSystem.enableBlend();
        RenderSystem.blendFunc(com.mojang.blaze3d.platform.GlStateManager.SourceFactor.SRC_ALPHA, com.mojang.blaze3d.platform.GlStateManager.DestFactor.ONE);
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR);
        float[][] ring = new float[n + 1][];
        for (int k = 0; k <= n; k++) {
            double th = 2 * Math.PI * k / n;
            double[] d = {Math.cos(th) * e1[0] + Math.sin(th) * e2[0], Math.cos(th) * e1[1] + Math.sin(th) * e2[1], Math.cos(th) * e1[2] + Math.sin(th) * e2[2]};
            // the limb point's outward normal: tangent point minus centre, over rs
            double[] tp = dir(ch, d, limb, Math.sqrt(Math.max(0, dist * dist - rs * rs)));
            double[] nrm = {(tp[0] - ch[0] * dist) / rs, (tp[1] - ch[1] * dist) / rs, (tp[2] - ch[2] * dist) / rs};
            double lit = nrm[0] * sun[0] + nrm[1] * sun[1] + nrm[2] * sun[2];
            double day = smooth(-0.15, 0.35, lit);
            double dusk = Math.max(0.0, 1.0 - Math.abs(lit - 0.02) / 0.22) * 0.9;
            float r = (float) (air[0] * day + 1.00 * dusk), g = (float) (air[1] * day + 0.45 * dusk), b = (float) (air[2] * day + 0.20 * dusk);
            float a = (float) Math.min(1.0, day * 0.85 + dusk * 0.8) * alpha * air[3];
            ring[k] = new float[]{r, g, b, a, (float) d[0], (float) d[1], (float) d[2]};
        }
        // inner haze: inner -> limb
        for (int k = 0; k <= n; k++) {
            float[] q = ring[k];
            double[] d = {q[4], q[5], q[6]};
            vertex(bb, view, dir(ch, d, inner, far), q, 0.0F);
            vertex(bb, view, dir(ch, d, limb, far), q, q[3] * 0.55F);
        }
        BufferUploader.drawWithShader(bb.buildOrThrow());
        // outer band: limb -> top of the air
        bb = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR);
        for (int k = 0; k <= n; k++) {
            float[] q = ring[k];
            double[] d = {q[4], q[5], q[6]};
            vertex(bb, view, dir(ch, d, limb, far), q, q[3]);
            vertex(bb, view, dir(ch, d, outer, far), q, 0.0F);
        }
        BufferUploader.drawWithShader(bb.buildOrThrow());
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
    }

    /** The point at distance len along the direction angle beta off ch, towards d. */
    private static double[] dir(double[] ch, double[] d, double beta, double len) {
        double c = Math.cos(beta), s = Math.sin(beta);
        return new double[]{(ch[0] * c + d[0] * s) * len, (ch[1] * c + d[1] * s) * len, (ch[2] * c + d[2] * s) * len};
    }

    private static void vertex(BufferBuilder bb, Matrix4f view, double[] p, float[] q, float a) {
        bb.addVertex(view, (float) p[0], (float) p[1], (float) p[2]).setColor(q[0], q[1], q[2], a);
    }

    private static double smooth(double a, double b, double x) {
        double t = Math.max(0.0, Math.min(1.0, (x - a) / (b - a)));
        return t * t * (3 - 2 * t);
    }

    private static double[] cross(double[] a, double[] b) {
        return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }

    private static double[] norm(double[] a) {
        double l = Math.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]);
        return l < 1e-12 ? a : new double[]{a[0] / l, a[1] / l, a[2] / l};
    }

    /**
     * Colour multiplier so the globe right under the camera is as bright, and tinted, as vanilla
     * lights the real terrain there (full skylight through the lightmap: sky darkness from the
     * local time of day, the bluish night tint, the brightness setting). Without it, at night the
     * real terrain around you showed as a lighter square on a darker globe. The globe keeps its
     * own sun shading elsewhere (only scaled), and the match fades out between Y 300 and 450,
     * above which no real terrain is drawn, so the night side from orbit stays properly dark.
     */
    /**
     * How much to darken the real terrain (per channel, 0 = not at all), for the terrain fragment
     * shaders (ShaderPatch, SmDark): high up at night the real chunks below are brought down to the
     * globe's own night instead of the globe being lifted to them (Nov 29: above Y 450 the real
     * chunks were a lighter spot on the dark night side). Set each frame the globe is drawn.
     */
    public static final float[] TERRAIN_DARK = new float[3];

    private static float[] lightMatch(Minecraft mc, GlobeFrame.Axes axes, V3 sun, double camY, float pt) {
        // w: 1 low down (the globe matches the real terrain), 0 high up (the terrain matches the
        // globe); in between both meet at one brightness, so they always agree
        double w = Math.max(0.0, Math.min(1.0, (450.0 - camY) / 150.0));
        java.util.Arrays.fill(TERRAIN_DARK, 0f);
        if (mc.level == null) return new float[]{1, 1, 1};
        // vanilla lightmap at sky light 15, block light 0 (LightTexture.updateLightTexture)
        float f = mc.level.getSkyDarken(1.0F);
        float f1 = mc.level.getSkyFlashTime() > 0 ? 1.0F : f * 0.95F + 0.05F;
        float[] tint = {f + (1 - f) * 0.35F, f + (1 - f) * 0.35F, 1.0F};
        float gamma = mc.options.gamma().get().floatValue();
        float[] v = new float[3];
        for (int c = 0; c < 3; c++) {
            float x = tint[c] * f1;
            x = x + (0.75F - x) * 0.04F;
            x = Math.max(0, Math.min(1, x));
            float ng = 1.0F - (float) Math.pow(1.0F - x, 4);
            x = x + (ng - x) * Math.max(0.0F, gamma);
            x = x + (0.75F - x) * 0.04F;
            v[c] = Math.max(0, Math.min(1, x));
        }
        // the globe's own shade under the camera (as baked into the mesh, see build)
        V3 u = axes.under().normalize();
        double night = GlobeConfig.NIGHT_LIGHT.get();
        double lit = selfLit ? 1.0 : Math.max(0.0, Math.min(1.0, u.dot(sun) * 1.15 + 0.08));
        double shade = night + (1.0 - night) * lit;
        float[] m = new float[3];
        for (int c = 0; c < 3; c++) {
            double target = shade + (v[c] - shade) * w;
            m[c] = (float) Math.max(0.25, Math.min(4.0, target / Math.max(1e-3, shade)));
            double terrain = Math.min(1.0, target / Math.max(1e-3, v[c])); // only ever darker
            TERRAIN_DARK[c] = (float) Math.max(0.0, Math.min(0.9, 1.0 - terrain));
        }
        return m;
    }

    // ------------------------------------------------------------------ globe under real terrain

    private static VertexBuffer underlay;

    /** Full under the land the client draws; gone once you are well above the build limit (none is drawn there). */
    private static float underlayFade(Minecraft mc, double cameraY) {
        double top = mc.level.getMaxBuildHeight();
        double t = (cameraY - (top - 40.0)) / 50.0;
        return (float) Math.max(0.0, Math.min(1.0, 1.0 - t));
    }

    /**
     * Where your client draws real terrain (your render distance around you), the globe is
     * covered by plain water of the local water colour, lit by the same sun, fading out over the
     * outer quarter of that radius. Real land and sea bed are drawn over it; where the sea bed is
     * too deep to be drawn, real water now lies over water rather than over the globe's map colours
     * (so no coastline, seam or night side shows through it). Nothing is cut out of the globe, so
     * there are no holes where terrain hasn't loaded: there it shows water-coloured globe.
     */
    private static void drawUnderlay(Minecraft mc, Matrix4f modelView, Matrix4f projection, GlobeFrame.Axes axes, V3 sun,
                                     double radius, Vec3 cam, float alpha) {
        double foot = Curvature.reach; // as far as real chunks really reach (fewer above spaceViewY)
        // ends before the terrain's edge fade (Curvature.fadeStart, 60% of render distance with the
        // globe fully in): where the terrain dissolves, the globe's own map shows through, not water
        double out = Math.min(0.6 * foot / radius, 1.2), in = out * 0.75;
        V3 u = axes.under().normalize();
        V3 ref = Math.abs(u.y()) < 0.9 ? new V3(0, 1, 0) : new V3(1, 0, 0);
        V3 e1 = ref.cross(u).normalize(), e2 = u.cross(e1);
        int rgb = mc.level.getBiome(net.minecraft.core.BlockPos.containing(cam.x, mc.level.getSeaLevel(), cam.z)).value().getWaterColor();
        float wr = ((rgb >> 16) & 0xFF) / 255.0F * 0.55F, wg = ((rgb >> 8) & 0xFF) / 255.0F * 0.55F, wb = (rgb & 0xFF) / 255.0F * 0.55F;
        double night = GlobeConfig.NIGHT_LIGHT.get();
        final int rings = 10, seg = 64;
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        for (int r = 0; r < rings; r++) {
            double t0 = out * r / rings, t1 = out * (r + 1) / rings;
            for (int k = 0; k < seg; k++) {
                double p0 = 2 * Math.PI * k / seg, p1 = 2 * Math.PI * (k + 1) / seg;
                underVertex(bb, u, e1, e2, t0, p0, sun, night, wr, wg, wb, alpha, in, out);
                underVertex(bb, u, e1, e2, t1, p0, sun, night, wr, wg, wb, alpha, in, out);
                underVertex(bb, u, e1, e2, t1, p1, sun, night, wr, wg, wb, alpha, in, out);
                underVertex(bb, u, e1, e2, t0, p0, sun, night, wr, wg, wb, alpha, in, out);
                underVertex(bb, u, e1, e2, t1, p1, sun, night, wr, wg, wb, alpha, in, out);
                underVertex(bb, u, e1, e2, t0, p1, sun, night, wr, wg, wb, alpha, in, out);
            }
        }
        com.mojang.blaze3d.vertex.MeshData mesh = bb.buildOrThrow();
        if (underlay == null) underlay = new VertexBuffer(VertexBuffer.Usage.DYNAMIC);
        RenderSystem.disableCull();
        RenderSystem.depthMask(false);
        // over the globe's land too (with relief it stands above the underlay's height); real
        // terrain is drawn over all of it afterwards
        RenderSystem.disableDepthTest();
        underlay.bind();
        underlay.upload(mesh);
        underlay.drawWithShader(modelView, projection, GameRenderer.getPositionColorShader());
        VertexBuffer.unbind();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
    }

    private static void underVertex(BufferBuilder bb, V3 u, V3 e1, V3 e2, double theta, double phi, V3 sun, double night,
                                    float r, float g, float b, float alpha, double in, double out) {
        double st = Math.sin(theta), ct = Math.cos(theta);
        V3 p = u.scale(ct).add(e1.scale(st * Math.cos(phi))).add(e2.scale(st * Math.sin(phi))).scale(1.002);
        double lit = Math.max(0.0, Math.min(1.0, p.dot(sun) * 1.15 + 0.08));
        float shade = (float) (night + (1.0 - night) * lit);
        double edge = theta <= in ? 1.0 : Math.max(0.0, 1.0 - (theta - in) / (out - in));
        edge = edge * edge * (3 - 2 * edge);
        bb.addVertex((float) p.x(), (float) p.y(), (float) p.z()).setColor(r * shade, g * shade, b * shade, (float) (alpha * edge));
    }

    /** The local axes under the camera, from the player's chart (the last good ones while it is missing). */
    private static GlobeFrame.Axes axes(Atlas atlas, double x, double z) {
        TruePosition t = TruePosition.fresh();
        Chart chart = t == null ? null : t.chart(atlas);
        if (chart != null) lastAxes = GlobeFrame.at(chart, atlas.sphere(), x, z);
        return lastAxes;
    }

    // ------------------------------------------------------------------ mesh

    private static void ensureMesh(Atlas atlas, V3 sun) {
        int detail = GlobeConfig.MESH_DETAIL.get();
        double night = GlobeConfig.NIGHT_LIGHT.get();
        boolean relief = GlobeConfig.RELIEF.get();
        // the heights come with the survey: rebuild when a finer level has arrived
        boolean geometry = detail != builtDetail || atlas.circumference() != builtCircumference
                || relief != builtRelief || relief && GlobeClient.received != builtReceived;
        boolean light = builtSun == null || sun.dot(builtSun) < Math.cos(Math.toRadians(1.0)) || night != builtNight || selfLit != builtSelfLit;
        builtSelfLit = selfLit;
        if (!geometry && !light) return;
        long t0 = System.nanoTime();
        if (geometry) {
            points = points(atlas, detail, relief);
            normals = normals(points, detail);
            builtReceived = GlobeClient.received;
            builtRelief = relief;
        }
        for (int f = 0; f < 6; f++) build(f, detail, sun, night);
        builtDetail = detail;
        builtCircumference = atlas.circumference();
        builtSun = sun;
        builtNight = night;
        rebuildMs += (System.nanoTime() - t0) / 1e6;
    }

    /**
     * The mesh's points: on the unit sphere (sea level, Y 63, is the radius), or with relief at the
     * terrain's height from the survey (water at the water's surface), blended between survey texels.
     */
    private static float[][] points(Atlas atlas, int n, boolean relief) {
        CubeSphere s = atlas.sphere();
        float[][] out = new float[6][(n + 1) * (n + 1) * 3];
        double size = atlas.size();
        Planet planet = GlobeClient.planet();
        double radius = planet == null ? size * 2 / Math.PI : planet.radius();
        boolean water = planet == null || !com.spacemod.planet.Planets.dry(planet.dimension());
        for (Face face : Face.values()) {
            float[] p = out[face.ordinal()];
            GlobeClient.FaceLevel fl = relief ? GlobeClient.DATA[face.ordinal()] : null;
            float[] smooth = fl == null ? null : smoothed(fl, n, water);
            double x0 = atlas.x0(face), z0 = atlas.z0(face);
            for (int j = 0; j <= n; j++) {
                for (int i = 0; i <= n; i++) {
                    V3 v = s.point(face, x0 + size * i / n, z0 + size * j / n).normalize();
                    double r = 1.0;
                    if (fl != null) r = 1.0 + (height(smooth, fl.res, (double) i / n, (double) j / n) - 63.0) / radius;
                    int k = (j * (n + 1) + i) * 3;
                    p[k] = (float) (v.x() * r);
                    p[k + 1] = (float) (v.y() * r);
                    p[k + 2] = (float) (v.z() * r);
                }
            }
        }
        return out;
    }

    /** Surface height (block Y) at face position (u, v) in 0..1 from a height grid, blended between texels. */
    private static double height(float[] g, int res, double u, double v) {
        double x = Math.max(0.0, Math.min(res - 1.0, u * res - 0.5)), y = Math.max(0.0, Math.min(res - 1.0, v * res - 0.5));
        int i0 = (int) Math.floor(x), j0 = (int) Math.floor(y), i1 = Math.min(res - 1, i0 + 1), j1 = Math.min(res - 1, j0 + 1);
        double fx = x - i0, fy = y - j0;
        double h00 = g[j0 * res + i0], h10 = g[j0 * res + i1], h01 = g[j1 * res + i0], h11 = g[j1 * res + i1];
        return (h00 * (1 - fx) + h10 * fx) * (1 - fy) + (h01 * (1 - fx) + h11 * fx) * fy;
    }

    /**
     * The survey's surface heights smoothed to the mesh's own spacing (a box blur as wide as one
     * quad, twice: close to a Gaussian), so the relief rises and falls between mesh points instead
     * of turning steep terrain into sharp triangles against the sky at the limb (Nov 29). The
     * colours (the textures) keep their full detail.
     */
    private static float[] smoothed(GlobeClient.FaceLevel fl, int n, boolean water) {
        int res = fl.res;
        float[] a = new float[res * res];
        for (int j = 0; j < res; j++) for (int i = 0; i < res; i++) a[j * res + i] = (float) surface(fl, i, j, water);
        int rad = Math.max(1, res / n / 2);
        float[] b = new float[res * res];
        for (int pass = 0; pass < 2; pass++) {
            for (int j = 0; j < res; j++) for (int i = 0; i < res; i++) { // along x
                double sum = 0; int cnt = 0;
                for (int k = Math.max(0, i - rad); k <= Math.min(res - 1, i + rad); k++) { sum += a[j * res + k]; cnt++; }
                b[j * res + i] = (float) (sum / cnt);
            }
            for (int j = 0; j < res; j++) for (int i = 0; i < res; i++) { // along z
                double sum = 0; int cnt = 0;
                for (int k = Math.max(0, j - rad); k <= Math.min(res - 1, j + rad); k++) { sum += b[k * res + i]; cnt++; }
                a[j * res + i] = (float) (sum / cnt);
            }
        }
        return a;
    }

    private static double surface(GlobeClient.FaceLevel fl, int i, int j, boolean water) {
        int h = fl.heights[j * fl.res + i];
        return water ? Math.max(h, fl.seaLevel) : h;
    }

    /** Terrain normals from the neighbouring points (one-sided at the face edges). */
    private static float[][] normals(float[][] pts, int n) {
        float[][] out = new float[6][(n + 1) * (n + 1) * 3];
        for (int f = 0; f < 6; f++) {
            float[] p = pts[f], o = out[f];
            int c = (n / 2) * (n + 1) + n / 2;
            V3 oc = vec(p, c);
            boolean flip = vec(p, c + 1).add(oc.scale(-1)).cross(vec(p, c + n + 1).add(oc.scale(-1))).dot(oc) < 0;
            for (int j = 0; j <= n; j++) {
                for (int i = 0; i <= n; i++) {
                    int a = j * (n + 1) + Math.max(0, i - 1), b = j * (n + 1) + Math.min(n, i + 1);
                    int d = Math.max(0, j - 1) * (n + 1) + i, e = Math.min(n, j + 1) * (n + 1) + i;
                    V3 nrm = vec(p, b).add(vec(p, a).scale(-1)).cross(vec(p, e).add(vec(p, d).scale(-1)));
                    if (flip) nrm = nrm.scale(-1);
                    V3 here = vec(p, j * (n + 1) + i);
                    nrm = nrm.dot(nrm) < 1e-20 ? here.normalize() : nrm.normalize();
                    int k = (j * (n + 1) + i) * 3;
                    o[k] = (float) nrm.x();
                    o[k + 1] = (float) nrm.y();
                    o[k + 2] = (float) nrm.z();
                }
            }
        }
        return out;
    }

    private static void build(int f, int n, V3 sun, double night) {
        float[] p = points[f], nm = normals[f];
        // winding: keep every quad counter-clockwise seen from outside (in the planet frame)
        int c = (n / 2) * (n + 1) + n / 2;
        V3 o = vec(p, c), du = vec(p, c + 1).add(o.scale(-1)), dv = vec(p, c + n + 1).add(o.scale(-1));
        boolean reverse = du.cross(dv).dot(o) < 0;
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        int[] order = reverse ? new int[]{0, 3, 2, 1} : new int[]{0, 1, 2, 3};
        int[] di = {0, 1, 1, 0}, dj = {0, 0, 1, 1};
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                for (int q : order) {
                    int ii = i + di[q], jj = j + dj[q];
                    int k = (jj * (n + 1) + ii) * 3;
                    float x = p[k], y = p[k + 1], z = p[k + 2];
                    float shade = shade(p, nm, k, sun, night);
                    bb.addVertex(x, y, z).setUv((float) ii / n, (float) jj / n).setColor(shade, shade, shade, 1.0F);
                }
            }
        }
        // skirts: a strip hanging down from each face edge, so the small height differences between
        // neighbouring faces' surveys never open a gap to the sky (drawn from both sides)
        if (builtRelief || GlobeConfig.RELIEF.get()) {
            for (int side = 0; side < 4; side++) {
                for (int t = 0; t < n; t++) {
                    int[] e0 = edge(side, t, n), e1 = edge(side, t + 1, n);
                    int k0 = (e0[1] * (n + 1) + e0[0]) * 3, k1 = (e1[1] * (n + 1) + e1[0]) * 3;
                    float s0 = shade(p, nm, k0, sun, night), s1 = shade(p, nm, k1, sun, night);
                    float u0 = (float) e0[0] / n, v0 = (float) e0[1] / n, u1 = (float) e1[0] / n, v1 = (float) e1[1] / n;
                    float d0 = SKIRT, d1 = SKIRT; // a few percent of the radius below the edge
                    float[][] q = {
                            {p[k0], p[k0 + 1], p[k0 + 2], u0, v0, s0},
                            {p[k1], p[k1 + 1], p[k1 + 2], u1, v1, s1},
                            {p[k1] * d1, p[k1 + 1] * d1, p[k1 + 2] * d1, u1, v1, s1},
                            {p[k0] * d0, p[k0 + 1] * d0, p[k0 + 2] * d0, u0, v0, s0}};
                    for (int[] ord : new int[][]{{0, 1, 2, 3}, {0, 3, 2, 1}}) {
                        for (int q2 : ord) bb.addVertex(q[q2][0], q[q2][1], q[q2][2]).setUv(q[q2][3], q[q2][4]).setColor(q[q2][5], q[q2][5], q[q2][5], 1.0F);
                    }
                }
            }
        }
        MeshData mesh = bb.buildOrThrow();
        if (VBOS[f] == null) VBOS[f] = new VertexBuffer(VertexBuffer.Usage.STATIC);
        VBOS[f].bind();
        VBOS[f].upload(mesh);
        VertexBuffer.unbind();
    }

    /**
     * Sunlight at a mesh point: day and night from the ball's own curve (soft terminator), and the
     * slope of the terrain on top (sunward slopes brighter, the far sides of hills darker).
     */
    /** The globe is the Sun's: lit all over, by itself. */
    private static boolean selfLit, builtSelfLit;

    private static float shade(float[] p, float[] nm, int k, V3 sun, double night) {
        if (selfLit) return 1f;
        float l = len(p, k);
        double up = (p[k] * sun.x() + p[k + 1] * sun.y() + p[k + 2] * sun.z()) / l;
        double lit = Math.max(0.0, Math.min(1.0, up * 1.15 + 0.08)); // soft terminator
        double slope = nm[k] * sun.x() + nm[k + 1] * sun.y() + nm[k + 2] * sun.z() - up;
        double relief = Math.max(0.45, Math.min(1.45, 1.0 + 1.6 * slope));
        return (float) Math.min(1.0, night + (1.0 - night) * lit * relief);
    }

    private static float len(float[] p, int k) {
        return (float) Math.sqrt(p[k] * p[k] + p[k + 1] * p[k + 1] + p[k + 2] * p[k + 2]);
    }

    /** Skirt bottom, as a share of the edge point's distance from the centre. */
    static final float SKIRT = 0.96F;

    /**
     * For /spacemod test globe: the mesh as last built. Heights range, and the largest height step
     * between neighbouring faces along their shared edges (the skirts must cover it).
     */
    static void test(java.util.List<String> lines, java.util.List<String> problems) {
        Planet planet = GlobeClient.planet();
        if (points == null || planet == null) {
            problems.add("the globe hasn't been drawn yet: fly above Y " + GlobeConfig.FADE_START_Y.get() + " (or go to space) first, then run this again");
            return;
        }
        int n = builtDetail;
        double radius = planet.radius();
        double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        java.util.Map<Long, double[]> shared = new java.util.HashMap<>();
        double worstGap = 0;
        for (int f = 0; f < 6; f++) {
            float[] p = points[f];
            for (int j = 0; j <= n; j++) {
                for (int i = 0; i <= n; i++) {
                    int k = (j * (n + 1) + i) * 3;
                    double r = len(p, k);
                    lo = Math.min(lo, r);
                    hi = Math.max(hi, r);
                    if (i != 0 && j != 0 && i != n && j != n) continue;
                    // edge points: neighbouring faces share the exact direction
                    long key = (Math.round(p[k] / r * 1e5) * 4_000_003L + Math.round(p[k + 1] / r * 1e5)) * 4_000_003L + Math.round(p[k + 2] / r * 1e5);
                    double[] mm = shared.computeIfAbsent(key, x -> new double[]{Double.MAX_VALUE, -Double.MAX_VALUE});
                    mm[0] = Math.min(mm[0], r);
                    mm[1] = Math.max(mm[1], r);
                }
            }
        }
        for (double[] mm : shared.values()) worstGap = Math.max(worstGap, (mm[1] - mm[0]) / mm[1]);
        lines.add(String.format("mesh: %d x %d quads per face, relief %s; surface from Y %.0f to Y %.0f; largest step between faces at an edge %.1f blocks (skirts reach %.0f blocks down)",
                n, n, builtRelief ? "on" : "off", 63 + (lo - 1) * radius, 63 + (hi - 1) * radius, worstGap * radius, (1 - SKIRT) * lo * radius));
        if (builtRelief && builtReceived != GlobeClient.received) problems.add("the relief was built from an older survey level (it rebuilds when the globe is next drawn)");
        if (builtRelief && worstGap > (1 - SKIRT) * 0.95) problems.add(String.format("a %.1f-block step between faces is deeper than the skirts", worstGap * radius));
        if (builtRelief && (hi - lo) * radius < 5) problems.add("the relief is flat: no heights from the survey");
    }

    /** Grid point (i, j) number t along one side of a face (0: j = 0, 1: i = n, 2: j = n, 3: i = 0). */
    private static int[] edge(int side, int t, int n) {
        return switch (side) {
            case 0 -> new int[]{t, 0};
            case 1 -> new int[]{n, t};
            case 2 -> new int[]{t, n};
            default -> new int[]{0, t};
        };
    }

    private static V3 vec(float[] p, int i) {
        return new V3(p[3 * i], p[3 * i + 1], p[3 * i + 2]);
    }

    // ------------------------------------------------------------------ fog

    /** While the globe shows, terrain fog moves out by the altitude, so the land below isn't covered by fog colour. */
    private static void onFog(ViewportEvent.RenderFog e) {
        // space: no air, so no fog (and the render distance there is capped for quick hand-offs,
        // OptionsSpaceMixin: fog following it would black out other ships beyond 64 blocks)
        var lvl = Minecraft.getInstance().level;
        if (lvl != null && lvl.dimension().location().equals(com.spacemod.SpaceMod.id("space"))) {
            e.setNearPlaneDistance(3000.0F);
            e.setFarPlaneDistance(4096.0F);
            e.setCanceled(true);
            return;
        }
        if (!GlobeConfig.PUSH_FOG.get() || lastAlpha <= 0 || e.getMode() != FogRenderer.FogMode.FOG_TERRAIN) return;
        if (e.getCamera().getFluidInCamera() != FogType.NONE) return;
        float far = e.getFarPlaneDistance(), near = e.getNearPlaneDistance();
        float target = far + (float) Math.max(0.0, lastAltitude);
        float newFar = far + (target - far) * lastAlpha;
        e.setFarPlaneDistance(newFar);
        e.setNearPlaneDistance(near * newFar / Math.max(1.0F, far));
        e.setCanceled(true);
    }

    static String stats() {
        int n = Math.max(builtDetail, 0);
        return String.format("mesh %d x %d quads per face (%d vertices) | last frame alpha %.2f | %s",
                n, n, 6 * n * n * 4, lastAlpha, frames > 0 ? String.format("%.3f ms per frame on average this window, %.2f ms worst", sumMs / frames, maxMs) : "not drawn this window");
    }
}
