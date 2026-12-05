package com.spacemod.mixin.client;

import com.spacemod.client.PlanetSizeButton;
import net.minecraft.client.gui.components.tabs.GridLayoutTab;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Adds the "Planet size" button as a last full-width row of the Create World screen's World tab. */
@Mixin(targets = "net.minecraft.client.gui.screens.worldselection.CreateWorldScreen$WorldTab")
public abstract class CreateWorldTabMixin extends GridLayoutTab {
    private CreateWorldTabMixin(Component title) {
        super(title);
    }

    @Inject(method = "<init>", at = @At("RETURN"))
    private void spacemod$planetSize(CreateWorldScreen screen, CallbackInfo ci) {
        PlanetSizeButton.addTo(this.layout, screen.getUiState());
    }
}
