package com.spacemod.client.corner;

import com.spacemod.SpaceMod;

/**
 * Adds the corner fan to Flywheel's instanced rendering (Create's shafts, cogs, belts, and parts
 * on contraptions and ships). Every Flywheel vertex program includes
 * {@code flywheel:internal/common.vert}, whose main step ends with
 * {@code gl_Position = flw_viewProjection * flw_vertexPos}; flw_vertexPos is a world position
 * relative to Flywheel's render origin, and flw_cameraPos the camera relative to the same origin.
 * The fan is applied to the camera-relative position just before that line.
 */
public final class FlywheelShaderPatch {
    private FlywheelShaderPatch() {}

    static final String MARKER = "gl_Position = flw_viewProjection * flw_vertexPos;";

    public static String patch(String name, String src) {
        if (!name.equals("flywheel:internal/common.vert") || src.contains("spacemod_warp")) return src;
        int at = src.indexOf(MARKER);
        if (at < 0) {
            SpaceMod.LOGGER.warn("[spacemod corners] Flywheel's {} has changed; its parts will not be bent at corners", name);
            return src;
        }
        int lineStart = src.lastIndexOf('\n', at) + 1;
        String indent = src.substring(lineStart, at);
        String warp = indent + "flw_vertexPos.xyz = spacemod_warp(flw_vertexPos.xyz - flw_cameraPos, vec3(0.0)) + flw_cameraPos;\n";
        String out = ShaderPatch.HEADER + "\n" + src.substring(0, lineStart) + warp + src.substring(lineStart);
        SpaceMod.LOGGER.info("[spacemod corners] patched Flywheel's {}", name);
        return out;
    }
}
