package com.spacemod.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.spacemod.planet.Planets;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.dedicated.DedicatedServerProperties;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(DedicatedServerProperties.class)
public abstract class DedicatedServerPropertiesMixin {
    // Change only the fallback argument for a missing level-type property.
    @ModifyExpressionValue(method = "<init>", at = @At(value = "FIELD",
            target = "Lnet/minecraft/world/level/levelgen/presets/WorldPresets;NORMAL:Lnet/minecraft/resources/ResourceKey;"))
    private ResourceKey<WorldPreset> spacemod$defaultPreset(ResourceKey<WorldPreset> original) {
        return Planets.NEW_WORLD_PRESET;
    }
}
