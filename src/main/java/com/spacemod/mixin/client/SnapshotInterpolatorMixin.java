package com.spacemod.mixin.client;

import com.spacemod.client.space.FrameShiftClient;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.network.client.SubLevelSnapshotInterpolator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Ship snapshots that arrive after a bubble moved them but were taken before: shift them too. */
@Mixin(value = SubLevelSnapshotInterpolator.class, remap = false)
public abstract class SnapshotInterpolatorMixin {
    @Shadow
    public abstract void receiveSnapshot(int gameTick, Pose3dc data);

    @Unique
    private boolean spacemod$inner;

    @Inject(method = "receiveSnapshot", at = @At("HEAD"), cancellable = true)
    private void spacemod$shiftLate(int gameTick, Pose3dc data, CallbackInfo ci) {
        if (spacemod$inner) return;
        Pose3dc moved = FrameShiftClient.lateSnapshot((SubLevelSnapshotInterpolator) (Object) this, data);
        if (moved == null) return;
        ci.cancel();
        spacemod$inner = true;
        try {
            this.receiveSnapshot(gameTick, moved);
        } finally {
            spacemod$inner = false;
        }
    }
}
