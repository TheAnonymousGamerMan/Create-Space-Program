package com.spacemod.mixin.sable;

import com.spacemod.flight.Flight;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.storage.holding.SubLevelHoldingChunkMap;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A spacecraft that Sable puts away (it reached an unloaded chunk) goes into the spacecraft registry. */
@Mixin(value = SubLevelHoldingChunkMap.class, remap = false)
public abstract class HoldingChunkMapMixin {
    @Inject(method = "moveToUnloaded", at = @At("HEAD"))
    private void spacemod$recordUnload(ServerSubLevel subLevel, ChunkPos pos, CallbackInfo ci) {
        Flight.onUnload(subLevel, pos);
    }
}
