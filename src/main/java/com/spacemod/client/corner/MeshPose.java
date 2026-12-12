package com.spacemod.client.corner;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacemod.mixin.client.MeshPoseAccessor;
import com.spacemod.mixin.client.MeshStackAccessor;

/** One scratch pose for the outer block loop of one section build. */
public final class MeshPose {
    private MeshPose() {}

    public static PoseStack.Pose push(PoseStack stack, PoseStack.Pose scratch) {
        // Leave nested transforms and custom stacks to their own push/pop logic.
        if (stack.getClass() != PoseStack.class || !stack.clear()) {
            stack.pushPose();
            return null;
        }
        if (scratch == null) {
            stack.pushPose();
            return stack.last();
        }
        PoseStack.Pose parent = stack.last();
        scratch.pose().set(parent.pose());
        scratch.normal().set(parent.normal());
        ((MeshPoseAccessor) (Object) scratch).spacemod$trusted(((MeshPoseAccessor) (Object) parent).spacemod$trusted());
        ((MeshStackAccessor) stack).spacemod$poses().addLast(scratch);
        return scratch;
    }
}
