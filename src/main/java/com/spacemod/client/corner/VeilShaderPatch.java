package com.spacemod.client.corner;

import com.spacemod.SpaceMod;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * Adds the corner fan to mods' own Veil world shaders (Create Aeronautics' burner flame,
 * levitite, hot air and soft light). Their vertex stages are not vanilla's, so instead of
 * rewriting how they build the position, the finished clip-space position is taken back to
 * camera-relative world space with this frame's projection and view (SmProjInv, SmViewInv),
 * bent, and projected again. Only vertex shaders that use a projection are patched (full-screen
 * passes don't), and only from the mods listed.
 */
public final class VeilShaderPatch {
    private VeilShaderPatch() {}

    static final Set<String> NAMESPACES = Set.of("aeronautics", "simulated", "offroad", "create");
    private static final Pattern PROJECTION = Pattern.compile("ProjMat|ProjectionMatrix|VeilCamera|Projection");
    private static int patched;

    static final String EXTRA = """
            uniform mat4 SmProj;
            uniform mat4 SmProjInv;
            uniform mat4 SmView;
            uniform mat4 SmViewInv;
            """;

    static final String TAIL = """

                // spacemod: bend the finished position around the cube corner
                if (SmOn != 0 || SmCurve.x > 0.0) {
                    vec4 sm_v = SmProjInv * gl_Position;
                    if (abs(sm_v.w) > 1e-12) {
                        vec3 sm_w = (SmViewInv * vec4(sm_v.xyz / sm_v.w, 1.0)).xyz;
                        sm_w = spacemod_warp(sm_w, vec3(0.0));
                        gl_Position = SmProj * (SmView * vec4(sm_w, 1.0));
                    }
                }
            """;

    public static String patch(String id, String src) {
        if (id == null || src == null || src.contains("spacemod_warp")) return src;
        int colon = id.indexOf(':');
        if (colon < 0 || !NAMESPACES.contains(id.substring(0, colon))) return src;
        return patchSource(id, src);
    }

    /** Whether the current compile comes from Veil's own shader compiler (not vanilla's Program). */
    public static boolean fromVeil() {
        for (StackTraceElement e : Thread.currentThread().getStackTrace()) {
            if (e.getClassName().startsWith("foundry.veil.impl.client.render.shader.compiler.")) return true;
        }
        return false;
    }

    /** A Veil vertex shader whose source id isn't known here: patched if it places things with a projection. */
    public static String patchAny(String src) {
        return patchSource("(veil program)", src);
    }

    private static String patchSource(String id, String src) {
        if (!src.contains("gl_Position") || !PROJECTION.matcher(src).find()) return src;
        int main = src.indexOf("void main()");
        if (main < 0) return src;
        int open = src.indexOf('{', main);
        int close = matching(src, open);
        if (open < 0 || close < 0) return src;
        String out = src.substring(0, main) + ShaderPatch.HEADER + EXTRA + "\n" + src.substring(main, close) + TAIL + src.substring(close);
        if (patched++ < 40) SpaceMod.LOGGER.info("[spacemod corners] patched Veil vertex shader {} ({} chars)", id, src.length());
        return out;
    }

    private static int matching(String s, int open) {
        if (open < 0) return -1;
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return i;
        }
        return -1;
    }
}
