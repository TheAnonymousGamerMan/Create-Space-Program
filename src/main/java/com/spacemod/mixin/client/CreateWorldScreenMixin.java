package com.spacemod.mixin.client;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.spacemod.planet.Planets;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(CreateWorldScreen.class)
public abstract class CreateWorldScreenMixin {
    // Only select once, before the tabs are built. Recreate and tab changes
    // must keep the player's choice. Fall back to vanilla if a pack omits it.
    @ModifyExpressionValue(method = "openFresh", at = @At(value = "NEW",
            target = "net/minecraft/client/gui/screens/worldselection/CreateWorldScreen"))
    private static CreateWorldScreen spacemod$selectPlanet(CreateWorldScreen screen) {
        var state = screen.getUiState();
        state.getNormalPresetList().stream()
                .filter(entry -> entry.preset() != null && entry.preset().is(Planets.NEW_WORLD_PRESET))
                .findFirst().ifPresent(state::setWorldType);
        return screen;
    }
}
