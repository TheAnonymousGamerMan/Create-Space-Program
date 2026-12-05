package com.spacemod.mixin;

import com.spacemod.planet.Atlas;
import com.spacemod.seam.Alias;
import com.spacemod.seam.ChunkRotation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Game logic that reaches past a turned cube edge (water, redstone, pistons, block updates...)
 * reads and writes the real block on the other side, turned into its own frame.
 * The east-west band never needs this, so band positions return immediately.
 */
@Mixin(Level.class)
public abstract class LevelMixin {

    @Unique
    private Atlas spacemod$atlas;
    @Unique
    private boolean spacemod$checked;
    @Unique
    private int spacemod$bandHalf;

    @Unique
    private Alias.Hit spacemod$alias(BlockPos pos) {
        if (!spacemod$checked) {
            spacemod$checked = true;
            if ((Object) this instanceof ServerLevel) {
                spacemod$atlas = Alias.atlas((Level) (Object) this);
                if (spacemod$atlas != null) spacemod$bandHalf = spacemod$atlas.size() / 2;
            }
        }
        if (spacemod$atlas == null) return null;
        int z = pos.getZ();
        if (z >= -spacemod$bandHalf && z < spacemod$bandHalf) return null; // band: never unused
        return Alias.resolve(spacemod$atlas, pos.getX(), z);
    }

    @Inject(method = "getBlockState", at = @At("HEAD"), cancellable = true)
    private void spacemod$aliasGet(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
        Alias.Hit h = spacemod$alias(pos);
        if (h != null) {
            Level self = (Level) (Object) this;
            cir.setReturnValue(self.getBlockState(h.pos(pos.getY())).rotate(ChunkRotation.rotation(-h.turns())));
        }
    }

    @Inject(method = "getFluidState", at = @At("HEAD"), cancellable = true)
    private void spacemod$aliasFluid(BlockPos pos, CallbackInfoReturnable<FluidState> cir) {
        Alias.Hit h = spacemod$alias(pos);
        if (h != null) cir.setReturnValue(((Level) (Object) this).getFluidState(h.pos(pos.getY())));
    }

    @Inject(method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",
            at = @At("HEAD"), cancellable = true)
    private void spacemod$aliasSet(BlockPos pos, BlockState state, int flags, int recursionLeft, CallbackInfoReturnable<Boolean> cir) {
        Alias.Hit h = spacemod$alias(pos);
        if (h != null) {
            cir.setReturnValue(((Level) (Object) this).setBlock(h.pos(pos.getY()),
                    state.rotate(ChunkRotation.rotation(h.turns())), flags, recursionLeft));
        }
    }

    @Inject(method = "getBlockEntity", at = @At("HEAD"), cancellable = true)
    private void spacemod$aliasBlockEntity(BlockPos pos, CallbackInfoReturnable<BlockEntity> cir) {
        Alias.Hit h = spacemod$alias(pos);
        if (h != null) cir.setReturnValue(((Level) (Object) this).getBlockEntity(h.pos(pos.getY())));
    }
}
