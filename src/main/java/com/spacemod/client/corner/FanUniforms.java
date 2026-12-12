package com.spacemod.client.corner;

import com.mojang.blaze3d.shaders.Uniform;
import com.spacemod.planet.CornerFan;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import org.lwjgl.opengl.GL20;

import java.nio.FloatBuffer;

/** Uploads the fan to patched shaders, for draws inside the level render (see {@link #model}). */
public final class FanUniforms {
    private FanUniforms() {}

    private static final Int2ObjectOpenHashMap<int[]> LOCATIONS = new Int2ObjectOpenHashMap<>();
    private static final String[] NAMES = {"SmOn", "SmApex", "SmGap", "SmA0", "SmK", "SmAngles", "SmPlain", "SmModel", "SmModelInv", "SmProj", "SmProjInv", "SmView", "SmViewInv", "SmCurve", "SmFade", "SmDark", "SmSwapCutout"};
    private static final org.joml.Matrix4f PROJ_INV = new org.joml.Matrix4f(), VIEW_INV = new org.joml.Matrix4f();
    private static final org.joml.Matrix4f MV = new org.joml.Matrix4f(), MODEL = new org.joml.Matrix4f(), MODEL_INV = new org.joml.Matrix4f();
    private static CornerFan.View angleView;
    private static float gapEnd, realEye, clientEye;
    private static final float[] TMP = new float[16];
    private static final java.util.Set<String> LOGGED = new java.util.HashSet<>();

    public static void relinked(int program) {
        LOCATIONS.remove(program);
    }

    // Vanilla cutout and cutout_mipped share a vertex format, vertex source,
    // samplers and uniforms. Only their alpha thresholds differ. Keep the layer's
    // textures and mipmapping, even if one program lost the planet transform.
    public static ShaderInstance terrainShader(ShaderInstance shader) {
        if (shader == null || !CornerRender.inLevel
                || !(CornerRender.active || com.spacemod.client.globe.Curvature.on())) return shader;
        boolean mipped = shader == GameRenderer.getRendertypeCutoutMippedShader();
        if (!mipped && shader != GameRenderer.getRendertypeCutoutShader()) return shader;
        if (hasTransform(shader)) return shader;
        ShaderInstance other = mipped ? GameRenderer.getRendertypeCutoutShader()
                : GameRenderer.getRendertypeCutoutMippedShader();
        if (other == null || !hasTransform(other) || locations(other.getId())[16] < 0) return shader;
        if (LOGGED.add("fallback/" + shader.getName()))
            com.spacemod.SpaceMod.LOGGER.warn("[spacemod corners] {} lost its terrain transform, using {} for this layer",
                    shader.getName(), other.getName());
        return other;
    }

    private static boolean hasTransform(ShaderInstance shader) {
        int[] loc = locations(shader.getId());
        return loc[0] >= 0 && loc[13] >= 0;
    }

    /** Called right after a shader is applied (its program is bound). */
    public static void afterApply(ShaderInstance shader) {
        com.spacemod.client.weather.CloudRenderer.SoftDepth.afterApply(shader);
        int[] loc = locations(shader.getId());
        if (loc[0] < 0) { // not a patched shader
            notBent(shader.getName());
            return;
        }
        CornerFan.View v = CornerRender.view;
        boolean corners = CornerRender.active && CornerRender.inLevel && v != null;
        boolean curve = CornerRender.inLevel && com.spacemod.client.globe.Curvature.on();
        if (loc[16] >= 0) {
            // The section renderer uses the substitute locally. RenderSystem
            // still identifies the requested layer, including its alpha cutoff.
            ShaderInstance requested = com.mojang.blaze3d.systems.RenderSystem.getShader();
            boolean swap = CornerRender.inLevel && requested != null && requested != shader
                    && (requested == GameRenderer.getRendertypeCutoutMippedShader()
                    || requested == GameRenderer.getRendertypeCutoutShader());
            GL20.glUniform1f(loc[16], swap ? 1f : 0f);
        }
        int kind = corners || curve ? model(shader.MODEL_VIEW_MATRIX) : 0;
        upload(loc, kind, corners);
        if (kind == 2 && LOGGED.size() < 40 && LOGGED.add(shader.getName())) {
            com.spacemod.SpaceMod.LOGGER.info("[spacemod corners] {} drawn with its own transform (translation {} {} {}): bent through SmModel",
                    shader.getName(), String.format("%.1f", MODEL.m30()), String.format("%.1f", MODEL.m31()), String.format("%.1f", MODEL.m32()));
        }
    }

    /**
     * Called after Flywheel binds one of its programs. Flywheel's patched vertex stage (see
     * FlywheelShaderPatch) passes camera-relative world positions, so the model map is identity.
     */
    public static boolean afterFlywheelBind() {
        int program = GL20.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        if (program == 0) return false;
        int[] loc = locations(program);
        if (loc[0] < 0) return false;
        boolean corners = CornerRender.active && CornerRender.inLevel && CornerRender.view != null;
        boolean on = corners || (CornerRender.inLevel && com.spacemod.client.globe.Curvature.on());
        if (on) {
            MODEL.identity();
            MODEL_INV.identity();
        }
        upload(loc, on ? 2 : 0, corners); // never hide sections here (SmPlain 0)
        return true;
    }

    private static int[] locations(int program) {
        return LOCATIONS.computeIfAbsent(program, p -> {
            int[] l = new int[NAMES.length];
            for (int i = 0; i < NAMES.length; i++) l[i] = GL20.glGetUniformLocation(p, NAMES[i]);
            return l;
        });
    }

    /**
     * kind: 0 leave the draw alone, 1 a plain world draw, 2 a draw with its own transform.
     * corners: the corner fan is on (else only the planet's curve, if any, is applied).
     */
    private static void upload(int[] loc, int kind, boolean corners) {
        boolean fan0 = corners && kind != 0;
        GL20.glUniform1i(loc[0], fan0 ? 1 : 0);
        if (loc[13] >= 0) {
            float amount = kind != 0 ? com.spacemod.client.globe.Curvature.amount : 0f;
            GL20.glUniform4f(loc[13], amount, com.spacemod.client.globe.Curvature.radius, com.spacemod.client.globe.Curvature.height, 0f);
        }
        if (loc[14] >= 0) { // terrain edge fade (ShaderPatch.patchFragment), only inside the level render
            boolean fade = CornerRender.inLevel && com.spacemod.client.globe.Curvature.fadeEnd > com.spacemod.client.globe.Curvature.fadeStart;
            GL20.glUniform2f(loc[14], fade ? com.spacemod.client.globe.Curvature.fadeStart : 0f, fade ? com.spacemod.client.globe.Curvature.fadeEnd : 0f);
        }
        if (loc[15] >= 0) { // darkening of real terrain (plain world draws only: not ships, which have their own transform)
            float[] d = com.spacemod.client.globe.GlobeRenderer.TERRAIN_DARK;
            boolean plain = CornerRender.inLevel && kind == 1;
            GL20.glUniform3f(loc[15], plain ? d[0] : 0f, plain ? d[1] : 0f, plain ? d[2] : 0f);
        }
        if (kind == 0) return;
        if (fan0) {
            CornerFan.View v = CornerRender.view;
            CornerFan fan = CornerRender.fan;
            GL20.glUniform2f(loc[1], (float) (v.apexX() - CornerRender.camX), (float) (v.apexZ() - CornerRender.camZ));
            GL20.glUniform2f(loc[2], v.gapX(), v.gapZ());
            GL20.glUniform1f(loc[3], (float) fan.a0);
            GL20.glUniform1f(loc[4], (float) ((Math.PI / 2) / (CornerFan.BACK - fan.a0)));
            if (angleView != v) {
                gapEnd = (float) v.gapEnd();
                realEye = (float) CornerFan.realAngle(v, v.eyeX(), v.eyeZ());
                clientEye = (float) Math.atan2(v.eyeZ() - v.apexZ(), v.eyeX() - v.apexX());
                angleView = v;
            }
            GL20.glUniform3f(loc[5], gapEnd, realEye, clientEye);
        }
        GL20.glUniform1i(loc[6], fan0 && kind == 1 ? 1 : 0);
        GL20.glUniformMatrix4fv(loc[7], false, MODEL.get(TMP));
        GL20.glUniformMatrix4fv(loc[8], false, MODEL_INV.get(TMP));
        if (loc[9] >= 0) { // Veil shaders bent after projection (VeilShaderPatch)
            GL20.glUniformMatrix4fv(loc[9], false, CornerRender.projMatrix.get(TMP));
            GL20.glUniformMatrix4fv(loc[10], false, CornerRender.projMatrix.invert(PROJ_INV).get(TMP));
            GL20.glUniformMatrix4fv(loc[11], false, CornerRender.viewMatrix.get(TMP));
            GL20.glUniformMatrix4fv(loc[12], false, CornerRender.viewMatrix.invert(VIEW_INV).get(TMP));
        }
    }

    /**
     * Works out SmModel = view^-1 * modelView: the map from the draw's own space to camera-relative
     * world space. 1: a plain world draw (identity). 2: a draw with its own transform, such as a
     * ship drawn through its pose or a batch drawn in view space. 0: not something placed in the
     * world (not an affine, size-preserving map), left alone.
     */
    private static int model(Uniform mv) {
        if (mv == null) return 0;
        FloatBuffer b = mv.getFloatBuffer();
        if (b == null || b.capacity() < 16) return 0;
        MV.set(b.duplicate().position(0));
        CornerRender.viewMatrix.invert(MODEL).mul(MV);
        if (Math.abs(MODEL.m03()) > 1e-4f || Math.abs(MODEL.m13()) > 1e-4f || Math.abs(MODEL.m23()) > 1e-4f
                || Math.abs(MODEL.m33() - 1f) > 1e-4f) return 0;
        float det = MODEL.determinant3x3();
        if (!(det > 0.01f && det < 10000f)) return 0; // clouds are drawn scaled 12 x 1 x 12
        boolean identity = true;
        for (int c = 0; c < 4 && identity; c++) {
            for (int r = 0; r < 4; r++) {
                float want = c == r ? 1f : 0f;
                if (Math.abs(MODEL.get(c, r) - want) > 1e-4f) { identity = false; break; }
            }
        }
        if (identity) {
            MODEL.identity();
            MODEL_INV.identity();
            return 1;
        }
        MODEL.invertAffine(MODEL_INV);
        return 2;
    }

    private static final java.util.Set<String> UNBENT = new java.util.HashSet<>();

    /** Diagnostics: name each shader used inside the level render near a corner that the fan doesn't reach. */
    public static void notBent(String name) {
        if (CornerRender.active && CornerRender.inLevel && UNBENT.size() < 60 && UNBENT.add(name)) {
            com.spacemod.SpaceMod.LOGGER.info("[spacemod corners] not bent: shader {} used in the level render", name);
        }
    }

    /** Programs are recreated on resource reload. */
    public static void clear() {
        LOCATIONS.clear();
        LOGGED.clear();
        UNBENT.clear();
    }
}
