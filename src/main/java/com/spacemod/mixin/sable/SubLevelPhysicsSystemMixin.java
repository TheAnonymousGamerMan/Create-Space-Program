package com.spacemod.mixin.sable;

import com.spacemod.compat.SableAdapter;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** After each physics tick, ships whose centre went past a cube edge or the seam move across. */
@Mixin(value = SubLevelPhysicsSystem.class, remap = false)
public abstract class SubLevelPhysicsSystemMixin {
    /** A real block near a turned edge changed: update its physics copies past the edge too. */
    @Inject(method = "handleBlockChange", at = @At("TAIL"))
    private void spacemod$aliasChange(net.minecraft.core.SectionPos section, net.minecraft.world.level.chunk.LevelChunkSection chunk,
                                      int x, int y, int z, net.minecraft.world.level.block.state.BlockState oldState,
                                      net.minecraft.world.level.block.state.BlockState newState, CallbackInfo ci) {
        SableAdapter.aliasBlockChange((SubLevelPhysicsSystem) (Object) this, section, x, y, z, oldState, newState);
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void spacemod$crossEdges(SubLevelContainer container, CallbackInfo ci) {
        SableAdapter.crossEdges((SubLevelPhysicsSystem) (Object) this, container);
        com.spacemod.flight.Flight.afterTick((SubLevelPhysicsSystem) (Object) this, container);
    }
}
