package com.spacemod.client.flight;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacemod.content.ThrusterBaseBlockEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.resources.model.BakedModel;
import org.joml.Quaternionf;

/**
 * The Thruster Base's bell (Dec 10), swung about the top of its block (where it meets the Thruster
 * Top) by the gimbal's tilt: the block model turned so its up points along the push's lean, so its
 * mouth points the other way. Eases towards each tilt received (sent a few times a second).
 */
public final class ThrusterBaseRenderer implements BlockEntityRenderer<ThrusterBaseBlockEntity> {
    private static long logMs;

    @Override
    public void render(ThrusterBaseBlockEntity be, float partialTick, PoseStack pose, MultiBufferSource buffers, int light, int overlay) {
        // diagnostics (Dec 10: in game the bell didn't swing): once a second, that this draws and what it has
        long ms = System.currentTimeMillis();
        if (ms - logMs > 1000) {
            logMs = ms;
            com.spacemod.SpaceMod.LOGGER.debug("[gimbal] client: drawing base at {}, received tilt {} deg, drawn {} deg",
                    be.getBlockPos().toShortString(), String.format("%.2f", Math.toDegrees(Math.sqrt(be.tx * be.tx + be.ty * be.ty + be.tz * be.tz))),
                    String.format("%.2f", Math.toDegrees(Math.sqrt(be.sx * be.sx + be.sy * be.sy + be.sz * be.sz))));
        }
        float k = 0.25f; // a frame's share of the way to the received tilt
        be.sx += (be.tx - be.sx) * k;
        be.sy += (be.ty - be.sy) * k;
        be.sz += (be.tz - be.sz) * k;
        float ang = (float) Math.sqrt(be.sx * be.sx + be.sy * be.sy + be.sz * be.sz);
        BakedModel model = Minecraft.getInstance().getBlockRenderer().getBlockModel(be.getBlockState());
        pose.pushPose();
        if (ang > 1e-4f) {
            // about up x tilt = (tz, 0, -tx): turns the model's up towards the lean
            float axX = be.sz, axZ = -be.sx, axL = (float) Math.sqrt(axX * axX + axZ * axZ);
            if (axL > 1e-6f) {
                pose.translate(0.5, 1.0, 0.5);
                pose.mulPose(new Quaternionf().rotationAxis(ang, axX / axL, 0f, axZ / axL));
                pose.translate(-0.5, -1.0, -0.5);
            }
        }
        Minecraft.getInstance().getBlockRenderer().getModelRenderer().renderModel(pose.last(), buffers.getBuffer(RenderType.cutout()),
                be.getBlockState(), model, 1f, 1f, 1f, light, overlay);
        pose.popPose();
    }
}
