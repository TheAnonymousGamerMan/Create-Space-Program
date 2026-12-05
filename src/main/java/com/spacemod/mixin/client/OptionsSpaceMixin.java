package com.spacemod.mixin.client;

import com.spacemod.SpaceMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * In the space dimension the world renderer works with at most 4 chunks of render distance.
 * There is no terrain there (ships are drawn by Sable, entities by their own distance), and a
 * level change rebuilds vanilla's grid of render sections, (2 rd + 1)^2 x the level's height in
 * sections: at render distance 12 and space's 64 sections that was 40,000 sections, about 0.65 s
 * of buffer deleting and creating on the main thread at every hand-off into or out of space (Nov 28
 * sampler). The camera's far plane and the fog are kept large in space separately
 * (GameRendererMixin, SpaceFog), so nothing far away disappears because of this.
 */
@Mixin(Options.class)
public abstract class OptionsSpaceMixin {
    private static final int SPACE_RENDER_DISTANCE = 4;

    @Inject(method = "getEffectiveRenderDistance", at = @At("RETURN"), cancellable = true)
    private void spacemod$smallGridInSpace(CallbackInfoReturnable<Integer> cir) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) return;
        if (mc.level.dimension().location().equals(SpaceMod.id("space")) && cir.getReturnValue() > SPACE_RENDER_DISTANCE) {
            cir.setReturnValue(SPACE_RENDER_DISTANCE);
        }
    }
}
