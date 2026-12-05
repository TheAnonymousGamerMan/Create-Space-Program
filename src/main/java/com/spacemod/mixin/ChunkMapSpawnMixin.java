package com.spacemod.mixin;

import com.spacemod.planet.Planets;
import com.spacemod.seam.CrossFrame;
import com.spacemod.seam.Seam;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;

/**
 * Natural spawning only happens in chunks within 128 blocks of a player. Vanilla measures (and
 * pre-filters with a flat-plane chunk counter) on the plane, so chunks just over a turned edge
 * or across the seam never counted as near. On round planets, measure along the planet instead.
 */
@Mixin(ChunkMap.class)
public abstract class ChunkMapSpawnMixin {
    @Shadow @Final ServerLevel level;

    private static final double SPAWN_RANGE_SQR = 16384.0;

    private boolean spacemod$round() {
        return Planets.round(level.dimension()) != null;
    }

    private static boolean spacemod$close(ServerLevel level, ServerPlayer p, ChunkPos c) {
        if (p.isSpectator()) return false;
        double x = c.getMiddleBlockX(), z = c.getMiddleBlockZ();
        if (!Seam.foldableZ(z) || !Seam.foldableZ(p.getZ())) {
            double dx = x - p.getX(), dz = z - p.getZ();
            return dx * dx + dz * dz < SPAWN_RANGE_SQR;
        }
        double dx = x - p.getX(), dz = z - p.getZ();
        if (dx * dx + dz * dz < SPAWN_RANGE_SQR) return true; // same face nearby: as vanilla
        return CrossFrame.distanceSqr(level, x, 0, z, p.getX(), 0, p.getZ()) < SPAWN_RANGE_SQR;
    }

    @Inject(method = "anyPlayerCloseEnoughForSpawning", at = @At("HEAD"), cancellable = true)
    private void spacemod$anyClose(ChunkPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (!spacemod$round()) return;
        for (ServerPlayer p : level.players()) {
            if (spacemod$close(level, p, pos)) {
                cir.setReturnValue(true);
                return;
            }
        }
        cir.setReturnValue(false);
    }

    @Inject(method = "getPlayersCloseForSpawning", at = @At("HEAD"), cancellable = true)
    private void spacemod$playersClose(ChunkPos pos, CallbackInfoReturnable<List<ServerPlayer>> cir) {
        if (!spacemod$round()) return;
        List<ServerPlayer> b = new ArrayList<>(1);
        for (ServerPlayer p : level.players()) {
            if (spacemod$close(level, p, pos)) b.add(p);
        }
        cir.setReturnValue(b.isEmpty() ? List.of() : List.copyOf(b));
    }
}
