package com.spacemod.client.ponder;

import com.spacemod.SpaceMod;
import net.createmod.ponder.api.registration.PonderPlugin;
import net.createmod.ponder.api.registration.PonderSceneRegistrationHelper;
import net.minecraft.resources.ResourceLocation;

/**
 * Ponder scenes (hold W over the item, Dec 11) for the rocket parts. Each scene's structure is
 * assets/spacemod/ponder/&lt;name&gt;.nbt; its text is in the lang file as spacemod.ponder.&lt;scene&gt;.header
 * and .text_1, .text_2... in the order the scene shows them (Ponder reads the lang file, not the code).
 */
public class SpacePonderPlugin implements PonderPlugin {
    @Override
    public String getModId() {
        return SpaceMod.MODID;
    }

    @Override
    public void registerScenes(PonderSceneRegistrationHelper<ResourceLocation> helper) {
        helper.forComponents(SpaceMod.id("thruster_top"), SpaceMod.id("thruster_base"), SpaceMod.id("thruster_base_diamond"),
                        SpaceMod.id("thruster_base_brass"), SpaceMod.id("thruster_base_netherite"))
                .addStoryBoard("thruster", SpacePonderScenes::thruster);
        helper.forComponents(SpaceMod.id("flight_computer"))
                .addStoryBoard("flight_computer", SpacePonderScenes::flightComputer)
                .addStoryBoard("rocket_fuel", SpacePonderScenes::rocketFuel)
                .addStoryBoard("reaction_wheel", SpacePonderScenes::reactionWheel);
        helper.forComponents(SpaceMod.id("reaction_wheel"))
                .addStoryBoard("reaction_wheel", SpacePonderScenes::reactionWheel);
        // Dec 11: fuel, the weather blocks and the boots
        helper.forComponents(SpaceMod.id("rocket_fuel_bucket"), ResourceLocation.fromNamespaceAndPath("create", "fluid_tank"))
                .addStoryBoard("rocket_fuel", SpacePonderScenes::rocketFuel);
        helper.forComponents(SpaceMod.id("weather_radar"))
                .addStoryBoard("weather_radar", SpacePonderScenes::weatherRadar);
        helper.forComponents(SpaceMod.id("low_pressurizer"), SpaceMod.id("high_pressurizer"))
                .addStoryBoard("pressurizer", SpacePonderScenes::pressurizer);
        helper.forComponents(SpaceMod.id("gravity_boots"))
                .addStoryBoard("gravity_boots", SpacePonderScenes::gravityBoots);
    }
}
