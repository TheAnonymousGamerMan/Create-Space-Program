import com.spacemod.client.corner.ShaderPatch;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.lwjgl.opengl.GL;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL20.*;

/** Link the actual Minecraft terrain programs on the local GPU, outside a world. */
public class TerrainShaders {
    static String source(String file) throws Exception {
        try (var in = TerrainShaders.class.getResourceAsStream("/assets/minecraft/shaders/" + file)) {
            if (in == null) throw new AssertionError("Missing shader " + file);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static int compile(String name, int type, boolean veil) throws Exception {
        boolean vertex = type == GL_VERTEX_SHADER;
        String src = source("core/" + name + (vertex ? ".vsh" : ".fsh"));
        var imports = Pattern.compile("#moj_import <([^>]+)>").matcher(src);
        while (imports.find()) src = src.replace(imports.group(), source("include/" + imports.group(1)).replaceAll("(?m)^#version.*", ""));
        String patched = vertex ? ShaderPatch.patch(name, src) : ShaderPatch.patchFragment(name, src);
        if (!vertex && name.contains("cutout")) {
            String thresholds = name.endsWith("mipped") ? "0.5, 0.1" : "0.1, 0.5";
            if (!patched.contains("mix(" + thresholds + ", SmSwapCutout)")) throw new AssertionError(name + " alpha test");
        }
        if (veil) {
            patched = io.github.ocelot.glslprocessor.api.GlslParser
                    .preprocessParse(patched, new java.util.HashMap<>()).toSourceString();
        }
        int shader = glCreateShader(type);
        glShaderSource(shader, patched);
        glCompileShader(shader);
        if (glGetShaderi(shader, GL_COMPILE_STATUS) == 0) throw new AssertionError(name + glGetShaderInfoLog(shader));
        return shader;
    }

    public static void main(String[] args) throws Exception {
        if (!glfwInit()) throw new AssertionError("GLFW unavailable");
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        long window = glfwCreateWindow(32, 32, "Terrain shader check", 0, 0);
        try {
            if (window == 0) throw new AssertionError("OpenGL unavailable");
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            for (boolean veil : new boolean[]{false, true}) for (String layer : new String[]{"solid", "cutout", "cutout_mipped", "translucent"}) {
                String name = "rendertype_" + layer;
                int program = glCreateProgram();
                for (int type : new int[]{GL_VERTEX_SHADER, GL_FRAGMENT_SHADER}) {
                    int shader = compile(name, type, veil);
                    glAttachShader(program, shader);
                    glDeleteShader(shader);
                }
                glLinkProgram(program);
                if (glGetProgrami(program, GL_LINK_STATUS) == 0) throw new AssertionError(glGetProgramInfoLog(program));
                for (String uniform : new String[]{"SmOn", "SmCurve", "SmModel", "SmGap", "SmAngles", "ChunkOffset", "SmSwapCutout"}) {
                    if (uniform.equals("SmSwapCutout") && !layer.contains("cutout")) continue;
                    if (glGetUniformLocation(program, uniform) < 0) throw new AssertionError(name + " missing " + uniform);
                }
                System.out.println((veil ? "Veil GLSL " : "vanilla ") + name + " linked, uniforms active");
                glDeleteProgram(program);
            }
        } finally {
            if (window != 0) glfwDestroyWindow(window);
            glfwTerminate();
        }
    }
}
