package com.spacemod.client.weather;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.spacemod.SpaceMod;
import com.spacemod.content.WeatherRadarBlockEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.client.event.ModelEvent;

/** Draws the radar's dish, turning about the block's vertical axis with the shaft (Create's angle: 0.3 x RPM degrees a tick). */
public final class WeatherRadarRenderer implements BlockEntityRenderer<WeatherRadarBlockEntity> {
    public static final ModelResourceLocation DISH = ModelResourceLocation.standalone(SpaceMod.id("block/weather_radar_dish"));

    public static void registerModels(ModelEvent.RegisterAdditional event) {
        event.register(DISH);
    }

    /** The dish's angle in degrees (same for the block and the scope's sweep). */
    public static float angle(Level level, float speed, float partialTick) {
        double t = (level.getGameTime() % 1_200_000L) + partialTick;
        return (float) ((t * speed * 0.3) % 360.0);
    }

    @Override
    public void render(WeatherRadarBlockEntity be, float partialTick, PoseStack pose, MultiBufferSource buffers, int light, int overlay) {
        Level level = be.getLevel();
        if (level == null) return;
        BakedModel model = Minecraft.getInstance().getModelManager().getModel(DISH);
        pose.pushPose();
        pose.translate(0.5, 0, 0.5);
        pose.mulPose(Axis.YP.rotationDegrees(-angle(level, be.getSpeed(), partialTick)));
        pose.translate(-0.5, 0, -0.5);
        Minecraft.getInstance().getBlockRenderer().getModelRenderer().renderModel(pose.last(), buffers.getBuffer(RenderType.cutout()),
                be.getBlockState(), model, 1f, 1f, 1f, light, overlay);
        pose.popPose();
    }
}
