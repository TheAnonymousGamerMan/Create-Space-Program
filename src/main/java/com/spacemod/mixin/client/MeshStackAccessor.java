package com.spacemod.mixin.client;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.Deque;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(PoseStack.class)
public interface MeshStackAccessor {
    @Accessor("poseStack")
    Deque<PoseStack.Pose> spacemod$poses();
}
