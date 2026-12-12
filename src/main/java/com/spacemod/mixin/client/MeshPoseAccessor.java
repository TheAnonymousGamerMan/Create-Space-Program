package com.spacemod.mixin.client;

import com.mojang.blaze3d.vertex.PoseStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(PoseStack.Pose.class)
public interface MeshPoseAccessor {
    @Accessor("trustedNormals")
    boolean spacemod$trusted();

    @Accessor("trustedNormals")
    void spacemod$trusted(boolean value);
}
