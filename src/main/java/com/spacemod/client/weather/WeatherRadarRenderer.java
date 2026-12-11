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

    /**
     * The dish's angle in degrees (same for the block and the scope's sweep). Timed by Create's
     * animation clock (Dec 11): the level's game time stands still in Ponder, so the dish didn't turn there.
     */
    public static float angle(Level level, float speed, float partialTick) {
        double t = net.createmod.catnip.animation.AnimationTickHolder.getRenderTime(level) % 1_200_000.0;
        return (float) ((t * speed * 0.3) % 360.0);
    }

    /**
     * The dish as a Flywheel partial model, drawn through Create's cached buffers like its own turning
     * parts (Dec 11): drawn face by face with the vanilla model renderer, parts of the dish went missing
     * in game (half faces, thin slivers) though the model itself is whole; Create's buffers also shade
     * faces by side. Made when this class loads (client start, before models are baked).
     */
    public static final dev.engine_room.flywheel.lib.model.baked.PartialModel DISH_PARTIAL =
            dev.engine_room.flywheel.lib.model.baked.PartialModel.of(SpaceMod.id("block/weather_radar_dish"));

    @Override
    public void render(WeatherRadarBlockEntity be, float partialTick, PoseStack pose, MultiBufferSource buffers, int light, int overlay) {
        Level level = be.getLevel();
        if (level == null) return;
        float radians = (float) Math.toRadians(-angle(level, be.getSpeed(), partialTick));
        net.createmod.catnip.render.CachedBuffers.partial(DISH_PARTIAL, be.getBlockState())
                .light(light)
                .rotateCentered(radians, net.minecraft.core.Direction.UP)
                .renderInto(pose, buffers.getBuffer(RenderType.cutoutMipped()));
    }
}
