package com.spacemod.client.sky;

import com.spacemod.orbit.D3;
import com.spacemod.planet.MapSurvey;
import com.spacemod.planet.SkyTexture;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.PacketDistributor;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;

/**
 * Client copies of whole-planet colour maps (SkyTexture), for drawing the other planet in the sky.
 * Asked for when first needed and again every few minutes (pregen keeps filling the survey).
 */
public final class SkyTextures {
    private SkyTextures() {}

    /** Packed 0xRRGGBB per pixel, 0 = no survey data there. */
    public record Tex(int w, int h, int[] rgb, int known) {}

    private static final Map<String, Tex> TEX = new HashMap<>();
    private static final Map<String, Long> ASKED = new HashMap<>();
    private static Object connection;
    private static final long REFRESH_MS = 2 * 60_000L, RETRY_MS = 30_000L;

    static {
        SkyTexture.clientReceiver = SkyTextures::accept;
    }

    @Nullable
    public static Tex get(ResourceKey<Level> dim) {
        Minecraft mc = Minecraft.getInstance();
        Object conn = mc.getConnection();
        if (conn != connection) {
            connection = conn;
            TEX.clear();
            ASKED.clear();
            PARTIAL.clear();
            PARTIAL_ROWS.clear();
            for (Gpu g : GPU.values()) mc.getTextureManager().release(g.id);
            GPU.clear();
        }
        if (conn == null) return null;
        String key = dim.location().toString();
        Tex t = TEX.get(key);
        long now = System.currentTimeMillis();
        Long asked = ASKED.get(key);
        long wait = t == null ? RETRY_MS : REFRESH_MS;
        if (asked == null || now - asked > wait) {
            ASKED.put(key, now);
            PacketDistributor.sendToServer(new SkyTexture.Request(dim.location()));
        }
        return t;
    }

    // ------------------------------------------------------------------ as a texture

    private record Gpu(Tex tex, ResourceLocation id) {}

    private static final Map<String, Gpu> GPU = new HashMap<>();
    private static int made;

    /**
     * The picture as a texture (longitude across, latitude down, wrapping round in longitude), with
     * smaller copies for when it is small on screen. Pixels without survey data get the fallback
     * colour. Made again when a newer picture has arrived.
     */
    @Nullable
    public static ResourceLocation texture(ResourceKey<Level> dim, @Nullable Tex t, int fallback) {
        if (t == null || t.known == 0) return null;
        String key = dim.location().toString();
        Gpu g = GPU.get(key);
        if (g != null && g.tex == t) return g.id;
        Minecraft mc = Minecraft.getInstance();
        if (g != null) mc.getTextureManager().release(g.id);
        NativeImage img = new NativeImage(t.w, t.h, false);
        for (int y = 0; y < t.h; y++) {
            for (int x = 0; x < t.w; x++) {
                int c = t.rgb[y * t.w + x];
                if (c == 0) c = fallback;
                img.setPixelRGBA(x, y, 0xFF000000 | (c & 0xFF) << 16 | (c & 0xFF00) | (c >> 16 & 0xFF));
            }
        }
        DynamicTexture dt = new DynamicTexture(img);
        ResourceLocation id = com.spacemod.SpaceMod.id("sky/" + dim.location().getPath() + "_" + (made++));
        mc.getTextureManager().register(id, dt);
        dt.bind(); // DynamicTexture(NativeImage) already uploaded the pixels.
        int levels = Integer.numberOfTrailingZeros(Integer.highestOneBit(Math.min(t.w, t.h)));
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, levels);
        org.lwjgl.opengl.GL30.glGenerateMipmap(GL11.GL_TEXTURE_2D);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GPU.put(key, new Gpu(t, id));
        return id;
    }

    /** For /spacemod test globe: the other planet's map and whether it is drawn as a texture. */
    public static String describe(ResourceKey<Level> dim) {
        Tex t = TEX.get(dim.location().toString());
        Gpu g = GPU.get(dim.location().toString());
        if (t == null) return "not received yet";
        return String.format("map %d x %d, %.0f%% surveyed, %s", t.w, t.h, 100.0 * t.known / (t.w * t.h),
                g != null && g.tex == t ? "drawn as a texture" : "not drawn as a texture yet (it is when it is in the sky)");
    }

    /** Texture coordinates (u across in longitude, v down in latitude) of body-fixed direction p, as in sample. */
    public static float[] uv(D3 p) {
        double lat = Math.asin(Math.max(-1, Math.min(1, p.y())));
        double lon = Math.atan2(p.z(), p.x());
        return new float[]{(float) ((lon + Math.PI) / (2 * Math.PI)), (float) ((Math.PI / 2 - lat) / Math.PI)};
    }

    /** Pictures being received band by band: shown once every band is in. */
    private static final Map<String, int[]> PARTIAL = new HashMap<>();
    private static final Map<String, Integer> PARTIAL_ROWS = new HashMap<>();

    private static void accept(SkyTexture.Data d) {
        String key = d.dimension().toString();
        int w = d.width(), h = d.height();
        if (d.y0() < 0 || d.rows() <= 0 || d.y0() + d.rows() > h) return;
        byte[] raw = new byte[w * d.rows() * 3];
        try {
            MapSurvey.inflate(d.deflated(), raw);
        } catch (Exception e) {
            return;
        }
        int[] rgb = PARTIAL.get(key);
        if (rgb == null || rgb.length != w * h || d.y0() == 0) {
            rgb = new int[w * h];
            PARTIAL.put(key, rgb);
            PARTIAL_ROWS.put(key, 0);
        }
        int base = d.y0() * w;
        for (int i = 0; i < w * d.rows(); i++) {
            rgb[base + i] = (raw[i * 3] & 0xFF) << 16 | (raw[i * 3 + 1] & 0xFF) << 8 | (raw[i * 3 + 2] & 0xFF);
        }
        int rows = PARTIAL_ROWS.merge(key, d.rows(), Integer::sum);
        if (rows < h) return;
        PARTIAL.remove(key);
        PARTIAL_ROWS.remove(key);
        ASKED.put(key, System.currentTimeMillis());
        // GPU entries use Tex identity. Preserve the existing texture and mipmaps
        // when a periodic survey refresh contains exactly the same pixels.
        Tex old = TEX.get(key);
        if (old != null && old.w == w && old.h == h && java.util.Arrays.equals(old.rgb, rgb)) return;
        int known = 0;
        for (int c : rgb) if (c != 0) known++;
        TEX.put(key, new Tex(w, h, rgb, known));
    }

    /**
     * Colour (0xRRGGBB) of the surface in body-fixed direction p (unit), bilinear over the pixels
     * that have data; the fallback where none do.
     */
    public static int sample(@Nullable Tex t, D3 p, int fallback) {
        if (t == null || t.known == 0) return fallback;
        double lat = Math.asin(Math.max(-1, Math.min(1, p.y())));
        double lon = Math.atan2(p.z(), p.x());
        double fx = (lon + Math.PI) / (2 * Math.PI) * t.w - 0.5;
        double fy = (Math.PI / 2 - lat) / Math.PI * t.h - 0.5;
        int x0 = (int) Math.floor(fx), y0 = (int) Math.floor(fy);
        double ax = fx - x0, ay = fy - y0;
        double r = 0, g = 0, b = 0, wsum = 0;
        for (int k = 0; k < 4; k++) {
            int x = x0 + (k & 1), y = y0 + (k >> 1);
            double w = ((k & 1) == 0 ? 1 - ax : ax) * ((k >> 1) == 0 ? 1 - ay : ay);
            x = Math.floorMod(x, t.w);
            y = Math.max(0, Math.min(t.h - 1, y));
            int c = t.rgb[y * t.w + x];
            if (c == 0 || w <= 0) continue;
            r += w * (c >> 16 & 0xFF);
            g += w * (c >> 8 & 0xFF);
            b += w * (c & 0xFF);
            wsum += w;
        }
        if (wsum <= 1e-6) return fallback;
        return (int) (r / wsum) << 16 | (int) (g / wsum) << 8 | (int) (b / wsum);
    }
}
