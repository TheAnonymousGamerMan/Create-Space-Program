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

/**
 * Ship snapshots that arrive after a bubble moved them but were taken before: shift them too.
 * <p>Dec 11, the hand-off freeze: a snapshot (or the first pair of poses) more than JUMP from the
 * ship's last one is a teleport (a hand-off between dimensions, a warp), so the older snapshots are
 * dropped. Before, after a hand-off into space the buffer held one pose from before the move (the
 * other dimension's coordinates) and one after; the ship then came to rest in its bubble, Sable put it
 * to sleep and sent a stop, and the client extrapolated from those two: it drew the ship at
 * new + (new - old), kilometres off (4,607 m on Dec 11), and never moved it again.
 */
@Mixin(value = SubLevelSnapshotInterpolator.class, remap = false)
public abstract class SnapshotInterpolatorMixin {
    @Shadow
    public abstract void receiveSnapshot(int gameTick, Pose3dc data);

    @Shadow
    public abstract void setFirstPoses(Pose3dc last, Pose3dc now);

    @Unique
    private boolean spacemod$inner;

    @Unique
    private static final double SPACEMOD_JUMP = 200.0;

    @Unique
    private static long spacemod$lastLog;

    /** After the frame-shift correction: a snapshot far from the last one is a teleport (drop the older ones). */
    @Unique
    private void spacemod$dropAcrossJump(int gameTick, Pose3dc data, CallbackInfo ci) {
        SubLevelSnapshotInterpolator in = (SubLevelSnapshotInterpolator) (Object) this;
        if (data == null) return;
        synchronized (in.buffer) {
            var last = in.buffer.isEmpty() ? null : in.buffer.getLast();
            Pose3dc previous = last == null ? in.getInterpolatedPose() : last.pose();
            double d = previous.position().distance(data.position());
            if (d <= SPACEMOD_JUMP) return;
            if (last != null && gameTick < last.gameTick()) {
                ci.cancel();
                return;
            }
            // Sable can discard a single sample older than six ticks before it
            // ever displays it. A sleeping ship may never send a second one.
            in.buffer.clear();
            if (in.getInterpolatedPose() instanceof dev.ryanhcode.sable.companion.math.Pose3d running)
                running.set(data);
            spacemod$log("snapshot", d);
        }
    }

    @Inject(method = "setFirstPoses", at = @At("HEAD"), cancellable = true)
    private void spacemod$firstPosesAcrossJump(Pose3dc last, Pose3dc now, CallbackInfo ci) {
        if (spacemod$inner || last == null || now == null || last.position().distance(now.position()) <= SPACEMOD_JUMP) return;
        double d = last.position().distance(now.position());
        ci.cancel();
        spacemod$inner = true;
        try {
            this.setFirstPoses(now, now); // start at rest where it is, not moving from where it was
        } finally {
            spacemod$inner = false;
        }
        spacemod$log("first poses", d);
    }

    @Unique
    private static void spacemod$log(String what, double d) {
        long t = System.currentTimeMillis();
        if (t - spacemod$lastLog < 1000) return;
        spacemod$lastLog = t;
        com.spacemod.SpaceMod.LOGGER.info("[hand-off] ship {} jumped {} m on this game (a teleport): older snapshots dropped so it isn't drawn extrapolated", what, Math.round(d));
    }

    @Inject(method = "receiveSnapshot", at = @At("HEAD"), cancellable = true)
    private void spacemod$shiftLate(int gameTick, Pose3dc data, CallbackInfo ci) {
        if (spacemod$inner) { spacemod$dropAcrossJump(gameTick, data, ci); return; } // the shifted re-call
        Pose3dc moved = FrameShiftClient.lateSnapshot((SubLevelSnapshotInterpolator) (Object) this, data);
        if (moved == null) { spacemod$dropAcrossJump(gameTick, data, ci); return; }
        ci.cancel();
        spacemod$inner = true;
        try {
            this.receiveSnapshot(gameTick, moved);
        } finally {
            spacemod$inner = false;
        }
    }
}
