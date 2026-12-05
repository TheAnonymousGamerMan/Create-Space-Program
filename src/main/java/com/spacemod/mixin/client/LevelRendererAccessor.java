package com.spacemod.mixin.client;

import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LevelRenderer.class)
public interface LevelRendererAccessor {
    /** Setting this to NaN makes the next frame re-check which sections are on screen. */
    @Accessor("prevCamRotX")
    void spacemod$setPrevCamRotX(double value);

    @Accessor("skyBuffer")
    com.mojang.blaze3d.vertex.VertexBuffer spacemod$skyBuffer();

    @Accessor("starBuffer")
    com.mojang.blaze3d.vertex.VertexBuffer spacemod$starBuffer();

    @Accessor("darkBuffer")
    com.mojang.blaze3d.vertex.VertexBuffer spacemod$darkBuffer();
}
