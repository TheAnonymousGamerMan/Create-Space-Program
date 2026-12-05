package com.spacemod.mixin.client;

import com.spacemod.client.space.HandOffClient;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Only during a managed ship hand-off (HandOffClient.active: transfer id, handshake, a kept
 * frame): the last frame of the old view is drawn instead of "Loading terrain", and the screen
 * closes when the new view is ready, not when vanilla thinks the chunk is. Any other dimension
 * change (portals, respawn, a hand-off whose handshake didn't complete, one taking over 3 s)
 * keeps vanilla's screen and timing.
 */
@Mixin(ReceivingLevelScreen.class)
public abstract class ReceivingLevelScreenMixin extends net.minecraft.client.gui.screens.Screen {
    protected ReceivingLevelScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void spacemod$managedHandOff(CallbackInfo ci) {
        HandOffClient.checkTimeout();
        if (!HandOffClient.active()) return;
        ci.cancel(); // don't let vanilla close it before the ship and the view are back
        if (HandOffClient.ready()) {
            HandOffClient.reveal();
            this.onClose();
        }
    }

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void spacemod$heldFrame(GuiGraphics g, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
        if (!HandOffClient.active()) return;
        HandOffClient.drawHeld();
        ci.cancel();
    }
}
