package com.spacemod.client.corner;

import com.spacemod.SpaceMod;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Adds the corner fan to vanilla's world vertex shaders (terrain, entities, block entities,
 * outlines, particles): every vertex position goes through {@code spacemod_warp} before it is
 * projected and before fog distance is measured, and terrain sections in the gap quadrant are
 * dropped. Draws with their own transform in the model-view matrix (ships, translucent batches)
 * are bent too, through {@code SmModel}. With {@code SmOn = 0} (outside the level render) the
 * shader behaves exactly as before.
 */
public final class ShaderPatch {
    private ShaderPatch() {}

    private static final Pattern POSITION = Pattern.compile("\\bPosition\\b");
    private static int patched;

    /** Whether this vanilla vertex program draws things placed in the world. */
    public static boolean wanted(String name) {
        String n = name;
        int colon = n.indexOf(':');
        if (colon >= 0) {
            if (!n.substring(0, colon).equals("minecraft")) return false;
            n = n.substring(colon + 1);
        }
        int slash = n.lastIndexOf('/');
        if (slash >= 0) n = n.substring(slash + 1);
        if (n.endsWith(".vsh")) n = n.substring(0, n.length() - 4);
        if (n.equals("particle")) return true;
        if (!n.startsWith("rendertype_")) return false;
        return !n.contains("gui") && !n.equals("rendertype_end_portal");
    }

    public static final String HEADER = """

            // ---- spacemod: seamless cube corners (see CornerFan) ----
            uniform int SmOn;
            uniform vec2 SmApex;
            uniform vec3 SmAngles; // gap end, real eye angle, client eye angle
            uniform vec2 SmGap;
            uniform float SmA0;
            uniform float SmK;
            uniform int SmPlain;
            uniform mat4 SmModel;
            uniform mat4 SmModelInv;
            uniform vec4 SmCurve; // planet curve: blend, radius, camera height above sea level (Curvature)
            const float SM_BACK = 2.35619449;
            const float SM_CONE = 4.71238898;
            const float SM_PI = 3.14159265;
            const float SM_TAU = 6.28318531;
            float sm_mod(float a, float m) { return a - m * floor(a / m); }
            float sm_g(float a) {
                float m = abs(a);
                if (m <= SmA0) return a;
                float t = min(1.0, (m - SmA0) / (SM_BACK - SmA0));
                return sign(a) * (m + SmK * (SM_BACK - SmA0) * (t * t * t - 0.5 * t * t * t * t));
            }
            float sm_real(float angle) {
                float t = sm_mod(angle - SmAngles.x, SM_TAU);
                // on the gap's edge lines rounding can land inside the gap's range: snap to its edges
                if (t > SM_CONE) t = t > SM_CONE + 0.78539816 ? 0.0 : SM_CONE;
                return t;
            }
            // a camera-relative point drawn where it would be on the sphere (Curvature.bend)
            vec3 spacemod_curve(vec3 w) {
                float s = length(w.xz);
                if (s < 1e-4) return w;
                float h = w.y + SmCurve.z; // height above sea level
                // arc angle: measured at sea level far away (so the ground lands on the globe), and at
                // the point's own height near the camera (so nothing around you is stretched)
                float q = s * s / 9216.0; // (s / 96)^2
                float th = min(s / (SmCurve.y + h / (1.0 + q * q)), 3.0);
                float rr = SmCurve.y + h;
                float k = rr * sin(th) / s;
                float h2 = sin(0.5 * th);
                // the drop as y cos(th) - (R + camera height)(1 - cos th), without cancelling large numbers
                vec3 c = vec3(w.x * k, w.y * cos(th) - (SmCurve.y + SmCurve.z) * 2.0 * h2 * h2, w.z * k);
                return mix(w, c, SmCurve.x);
            }
            vec3 spacemod_warp(vec3 p, vec3 off) {
                if (SmOn == 0 && SmCurve.x <= 0.0) return p;
                // SmModel takes the draw's own space (a ship's pose, an extra transform) to
                // camera-relative world space; identity for plain world draws.
                vec3 w = (SmModel * vec4(p + off, 1.0)).xyz;
                bool moved = false;
                if (SmOn != 0) {
                    vec2 d = w.xz - SmApex;
                    if (dot(d, d) >= 1e-8) {
                        float angle = atan(d.y, d.x);
                        float a = sm_real(angle) - SmAngles.y;
                        if (a > SM_BACK) a -= SM_CONE; else if (a <= -SM_BACK) a += SM_CONE;
                        float t = sm_mod(SmAngles.z + sm_g(a) - angle + SM_PI, SM_TAU) - SM_PI;
                        if (abs(t) >= 2e-5) {
                            float c = cos(t), s = sin(t);
                            w.xz = SmApex + vec2(c * d.x - s * d.y, s * d.x + c * d.y);
                            moved = true;
                        }
                    }
                }
                if (SmCurve.x > 0.0) {
                    w = spacemod_curve(w);
                    moved = true;
                }
                if (!moved) return p;
                return (SmModelInv * vec4(w, 1.0)).xyz - off;
            }
            bool spacemod_hidden(vec3 off) {
                if (SmOn == 0 || SmPlain == 0) return false;
                vec2 c = off.xz + vec2(8.0) - SmApex;
                return sign(c.x) == SmGap.x && sign(c.y) == SmGap.y;
            }
            // ---- end spacemod ----
            """;

    /** The patched source, or the original if it doesn't look like a vanilla world vertex shader. */
    public static String patch(String name, String src) {
        int version = src.indexOf("#version");
        int main = src.indexOf("void main()");
        if (version < 0 || main < 0 || !POSITION.matcher(src).find() || src.contains("spacemod_warp")) return src;
        int open = src.indexOf('{', main);
        int close = matching(src, open);
        if (open < 0 || close < 0) return src;
        boolean terrain = src.matches("(?s).*uniform\\s+vec3\\s+ChunkOffset\\s*;.*");
        String off = terrain ? "ChunkOffset" : "vec3(0.0)";
        String body = src.substring(open + 1, close);
        body = POSITION.matcher(body).replaceAll(Matcher.quoteReplacement("sm_Pos"));
        body = "\n    vec3 sm_Pos = spacemod_warp(Position, " + off + ");" + body;
        // terrain: the flat horizontal distance from the camera, for the edge fade (patchFragment)
        if (terrain) body = "\n    sm_HDist = length((Position + ChunkOffset).xz);" + body;
        if (terrain) body = body + "    if (spacemod_hidden(ChunkOffset)) gl_Position = vec4(2.0, 2.0, 2.0, 1.0);\n";
        int eol = src.indexOf('\n', version);
        String out = src.substring(0, eol + 1) + HEADER + (terrain ? "out float sm_HDist;\n" : "") + src.substring(eol + 1, open + 1) + body + src.substring(close);
        if (patched++ < 80) SpaceMod.LOGGER.info("[spacemod corners] patched vertex shader {}", name);
        return out;
    }

    private static final java.util.Set<String> FADED = java.util.Set.of(
            "rendertype_solid", "rendertype_cutout", "rendertype_cutout_mipped", "rendertype_translucent", "rendertype_tripwire");

    /** Whether this vanilla fragment program draws terrain (gets the edge fade). */
    public static boolean wantedFragment(String name) {
        String n = name;
        int colon = n.indexOf(':');
        if (colon >= 0) {
            if (!n.substring(0, colon).equals("minecraft")) return false;
            n = n.substring(colon + 1);
        }
        int slash = n.lastIndexOf('/');
        if (slash >= 0) n = n.substring(slash + 1);
        if (n.endsWith(".fsh")) n = n.substring(0, n.length() - 4);
        return FADED.contains(n) || n.equals("rendertype_clouds");
    }

    private static boolean isClouds(String name) {
        return name.endsWith("rendertype_clouds") || name.endsWith("rendertype_clouds.fsh");
    }

    public static final String CLOUD_TAIL = """

            // ---- spacemod: clouds give way to blocks they run into (CloudRenderer.SoftDepth) ----
            uniform sampler2D SmSceneDepth;
            uniform vec4 SmSoft; // x: on, y: blocks over which the cloud fades in in front of a block, z: near, w: far
            uniform vec4 SmNear; // x, y: blocks from the camera over which cloud and fog fade in (y > x: on); z: 1 in the depth-only pass
            float spacemod_lin(float d) {
                float z = d * 2.0 - 1.0;
                return 2.0 * SmSoft.z * SmSoft.w / (SmSoft.w + SmSoft.z - z * (SmSoft.w - SmSoft.z));
            }
            void main() {
                sm_cloud_main();
                float sm_scene = texelFetch(SmSceneDepth, ivec2(gl_FragCoord.xy), 0).r;
                // only where a block was drawn behind: open sky behind a cloud near the far plane gave
                // a gap of a few blocks lost in rounding, so far clouds sparkled (Nov 30)
                float sm_sceneLin = spacemod_lin(sm_scene);
                if (SmSoft.x > 0.5 && sm_scene < 1.0 && sm_sceneLin < 0.97 * SmSoft.w) {
                    float sm_gap = sm_sceneLin - spacemod_lin(gl_FragCoord.z);
                    float sm_k = clamp(sm_gap / SmSoft.y, 0.0, 1.0);
                    if (sm_k <= 0.02) discard;
                    fragColor.a *= sm_k;
                }
                if (SmNear.y > SmNear.x) {
                    // a steady ramp: half see-through halfway in, clear at the end
                    float sm_n = clamp((spacemod_lin(gl_FragCoord.z) - SmNear.x) / (SmNear.y - SmNear.x), 0.0, 1.0);
                    // faded parts still write depth (Nov 30): only the nearest cloud surface draws, and
                    // through it you see the world, not the bank's farther faces (which showed through
                    // as dark squares and triangles); only where it is fully clear does the next show
                    if (sm_n <= 0.004) discard;
                    fragColor.a *= sm_n;
                }
            #ifdef SM_FOG_ALPHA
                // fogged out is faded out (Nov 30): a cloud block deep in the fog showed as a solid
                // block in the fog's colour, seen through the faded block in front of it
                if (FogEnd > FogStart) {
                    float sm_f = clamp((FogEnd - vertexDistance) / (FogEnd - FogStart), 0.0, 1.0);
                    fragColor.a *= sm_f * sm_f * (3.0 - 2.0 * sm_f);
                    if (fragColor.a <= 0.004) discard;
                }
            #endif
            }
            // ---- end spacemod ----
            """;

    /** The clouds' fragment shader: its main renamed, and a new main that fades the cloud out just in front of blocks behind it. */
    public static String patchCloudFragment(String name, String src) {
        int main = src.indexOf("void main()");
        if (main < 0 || src.contains("sm_cloud_main") || !src.contains("fragColor")) return src;
        // with vanilla's fog inputs at hand, a cloud fogged out fades out too (SM_FOG_ALPHA)
        boolean fog = src.contains("vertexDistance") && src.contains("FogStart") && src.contains("FogEnd");
        String tail = fog ? "\n#define SM_FOG_ALPHA\n" + CLOUD_TAIL : CLOUD_TAIL;
        String out = src.substring(0, main) + "void sm_cloud_main()" + src.substring(main + "void main()".length()) + tail;
        if (patched++ < 80) SpaceMod.LOGGER.info("[spacemod clouds] patched fragment shader {} (blocks show where clouds meet them{})", name, fog ? "; fogged clouds fade out" : "");
        return out;
    }

    public static final String FRAGMENT_HEADER = """

            // ---- spacemod: terrain fades into the globe at the edge of render distance (Curvature) ----
            uniform float SmSwapCutout;
            uniform vec2 SmFade;
            uniform vec3 SmDark; // darkening of real terrain high up at night (GlobeRenderer.TERRAIN_DARK); 0 = none
            in float sm_HDist;
            float spacemod_bayer(vec2 p) {
                ivec2 q = ivec2(mod(p, 4.0));
                const float m[16] = float[16](0.0, 8.0, 2.0, 10.0, 12.0, 4.0, 14.0, 6.0, 3.0, 11.0, 1.0, 9.0, 15.0, 7.0, 13.0, 5.0);
                return (m[q.x + q.y * 4] + 0.5) / 16.0;
            }
            // ---- end spacemod ----
            """;

    static final String FRAGMENT_BODY = """

                if (SmFade.y > SmFade.x) {
                    float sm_a = clamp((sm_HDist - SmFade.x) / (SmFade.y - SmFade.x), 0.0, 1.0);
                    if (sm_a > 0.0 && sm_a >= spacemod_bayer(gl_FragCoord.xy)) discard;
                }
            """;

    /**
     * Terrain fragment shaders: beyond SmFade.x (flat horizontal distance) an ordered dither drops
     * a growing share of pixels until none are left at SmFade.y, so the globe drawn behind the
     * world shows through and the square edge of render distance becomes a soft circular blend.
     * Uses sm_HDist, written by the terrain vertex patch above (both are patched by name, in the
     * same places, so the pair always links).
     */
    public static String patchFragment(String name, String src) {
        if (isClouds(name)) return patchCloudFragment(name, src);
        int version = src.indexOf("#version");
        int main = src.indexOf("void main()");
        if (version < 0 || main < 0 || src.contains("spacemod_bayer")) return src;
        int open = src.indexOf('{', main);
        if (open < 0) return src;
        int eol = src.indexOf('\n', version);
        // at the end of main, the colour darkened (only plain world draws, see FanUniforms)
        int close = matching(src, open);
        String tail = src.substring(open + 1);
        if (close > open && src.contains("fragColor")) {
            tail = src.substring(open + 1, close) + "    fragColor.rgb *= (vec3(1.0) - SmDark);\n" + src.substring(close);
        }
        // Keep the vanilla alpha test unless the other cutout program is
        // standing in for this one. Leave resource-pack custom tests untouched.
        if (name.contains("rendertype_cutout")) {
            // Veil's GLSL writer loses the grouping of a ternary inside a comparison.
            tail = tail.replace("color.a < 0.1)", "color.a < mix(0.1, 0.5, SmSwapCutout))")
                       .replace("color.a < 0.5)", "color.a < mix(0.5, 0.1, SmSwapCutout))");
        }
        String out = src.substring(0, eol + 1) + FRAGMENT_HEADER + src.substring(eol + 1, open + 1) + FRAGMENT_BODY + tail;
        if (patched++ < 80) SpaceMod.LOGGER.info("[spacemod globe] patched fragment shader {} (edge fade)", name);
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

    public static int count() {
        return patched;
    }
}
