package com.spacemod.client.sky;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.spacemod.planet.GasGiant;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

/**
 * Jupiter's (and Saturn's) cloud bands as a texture (Dec 6), made once from GasGiant.colour: 1024 x 512,
 * equirectangular in its body-fixed latitude and longitude, the same layout as the planets' sky
 * textures (SkyTextures.uv), mipmapped and repeating round the date line.
 */
public final class JupiterTexture {
    private JupiterTexture() {}

    private static final java.util.Map<String, ResourceLocation> IDS = new java.util.HashMap<>();
    private static final java.util.Map<String, int[]> CLOUDS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final int WIDTH = 1024, HEIGHT = 512;

    // Parallel mod loading can generate the pixels without a graphics context.
    // Only create and upload native textures on the render thread, as needed.
    public static void prepare(net.neoforged.fml.event.lifecycle.FMLClientSetupEvent event) {
        long start = System.nanoTime();
        for (String name : java.util.List.of(GasGiant.NAME, GasGiant.SATURN, GasGiant.URANUS, GasGiant.NEPTUNE))
            CLOUDS.put(name, generate(name));
        com.spacemod.SpaceMod.LOGGER.info("[sky texture] Prepared gas giant clouds in {} ms",
                (System.nanoTime() - start) / 1_000_000);
    }

    public static ResourceLocation get() {
        return get(GasGiant.NAME);
    }

    /** A gas giant's clouds by body name (Jupiter's or Saturn's, Dec 6). */
    public static ResourceLocation get(String name) {
        ResourceLocation have = IDS.get(name);
        if (have != null) return have;
        int[] pixels = CLOUDS.remove(name);
        return upload(name, pixels != null ? pixels : generate(name));
    }

    private static int[] generate(String name) {
        int w = WIDTH, h = HEIGHT;
        int[] pixels = new int[w * h];
        for (int y = 0; y < h; y++) {
            double lat = Math.PI / 2 - (y + 0.5) * Math.PI / h;
            for (int x = 0; x < w; x++) {
                double lon = -Math.PI + (x + 0.5) * 2 * Math.PI / w;
                int c = GasGiant.colour(name, lat, lon);
                pixels[y * w + x] = 0xFF000000 | (c & 0xFF) << 16 | (c & 0xFF00) | (c >> 16 & 0xFF);
            }
        }
        return pixels;
    }

    private static ResourceLocation upload(String name, int[] pixels) {
        NativeImage img = new NativeImage(WIDTH, HEIGHT, false);
        for (int y = 0; y < HEIGHT; y++)
            for (int x = 0; x < WIDTH; x++)
                img.setPixelRGBA(x, y, pixels[y * WIDTH + x]);
        DynamicTexture dt = new DynamicTexture(img);
        ResourceLocation r = com.spacemod.SpaceMod.id("sky/" + name.toLowerCase(java.util.Locale.ROOT));
        Minecraft.getInstance().getTextureManager().register(r, dt);
        dt.upload();
        dt.bind();
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 9);
        org.lwjgl.opengl.GL30.glGenerateMipmap(GL11.GL_TEXTURE_2D);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
        IDS.put(name, r);
        return r;
    }
}
