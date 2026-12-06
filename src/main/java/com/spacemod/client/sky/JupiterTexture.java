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

    public static ResourceLocation get() {
        return get(GasGiant.NAME);
    }

    /** A gas giant's clouds by body name (Jupiter's or Saturn's, Dec 6). */
    public static ResourceLocation get(String name) {
        ResourceLocation have = IDS.get(name);
        if (have != null) return have;
        int w = 1024, h = 512;
        NativeImage img = new NativeImage(w, h, false);
        for (int y = 0; y < h; y++) {
            double lat = Math.PI / 2 - (y + 0.5) * Math.PI / h;
            for (int x = 0; x < w; x++) {
                double lon = -Math.PI + (x + 0.5) * 2 * Math.PI / w;
                int c = GasGiant.colour(name, lat, lon);
                img.setPixelRGBA(x, y, 0xFF000000 | (c & 0xFF) << 16 | (c & 0xFF00) | (c >> 16 & 0xFF));
            }
        }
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
