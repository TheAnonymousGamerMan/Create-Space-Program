package com.spacemod.mixin;

import com.spacemod.SpaceMod;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import javax.annotation.Nullable;

/**
 * Nov 28 16:30: joining a world that had been half saved (an exception aborted "Saving worlds"
 * twice), a light task crashed on a section with no light data ("datalayer is null" in
 * getStoredLevel). The crashed task never finished, so the chunks waiting on that light step
 * never finished generating, and on quitting 1,403 Moon chunks could never unload: the save
 * waited forever. A missing section now reads as dark (0) instead of crashing the light engine.
 */
@Mixin(LayerLightSectionStorage.class)
public abstract class LightSectionNullMixin {
    @Shadow
    @Nullable
    protected abstract DataLayer getDataLayer(long sectionPos, boolean cached);

    @Unique
    private static volatile boolean spacemod$warned;

    @Inject(method = "getStoredLevel", at = @At("HEAD"), cancellable = true)
    private void spacemod$missingSection(long levelPos, CallbackInfoReturnable<Integer> cir) {
        if (this.getDataLayer(SectionPos.blockToSection(levelPos), true) != null) return;
        if (!spacemod$warned) {
            spacemod$warned = true;
            SpaceMod.LOGGER.warn("[light] a light update read a section with no light data (section {}); treated as dark instead of crashing (logged once)",
                    SectionPos.of(SectionPos.blockToSection(levelPos)));
        }
        cir.setReturnValue(0);
    }
}
