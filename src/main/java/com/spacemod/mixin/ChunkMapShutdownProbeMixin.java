package com.spacemod.mixin;

import com.spacemod.SpaceMod;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;

/**
 * Bound unload retries and diagnose shutdown. While stopping, vanilla ticks every level's chunk map
 * until none "has work" (MinecraftServer.stopServer). Nov 27 20:00 the save never finished: the
 * server thread spun in ChunkMap.processUnloads for minutes. Every 2 s while stopping, log for each
 * level what is still pending and which ticket types are still held, so the next hang says why.
 * Fields are read by reflection so a renamed one only loses that number.
 */
@Mixin(ChunkMap.class)
public abstract class ChunkMapShutdownProbeMixin {
    @Shadow
    @Final
    ServerLevel level;

    @Unique
    private long spacemod$probeAt;

    @Unique
    private int spacemod$unloadSteps;

    @Unique
    private int spacemod$remainingUnloads;

    // A callback whose holder isn't ready for saving can enqueue itself again
    // immediately. Retrying it in the same pass starves the main-thread tasks
    // needed to complete pending loads. Use vanilla's existing queue size read
    // after scheduling drops. Leave newly queued callbacks for the next pass.
    @com.llamalad7.mixinextras.injector.ModifyExpressionValue(method = "processUnloads",
            at = @At(value = "INVOKE", target = "Ljava/util/Queue;size()I"))
    private int spacemod$beginUnloadPass(int size) {
        spacemod$remainingUnloads = size;
        return size;
    }

    @com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation(method = "processUnloads",
            at = @At(value = "INVOKE", target = "Ljava/util/Queue;poll()Ljava/lang/Object;"))
    private Object spacemod$pollOnce(java.util.Queue<?> queue,
            com.llamalad7.mixinextras.injector.wrapoperation.Operation<Object> original) {
        if (spacemod$remainingUnloads <= 0) return null;
        spacemod$remainingUnloads--;
        return original.call(queue);
    }

    /**
     * While stopping, vanilla calls processUnloads with "always more time", and scheduleUnload puts a
     * chunk that isn't ready to save (a generation task still holds it) straight back on the unload
     * queue. The loop then never ends and the main thread never gets back to the tasks that would
     * finish that generation: the save hangs forever (Nov 27 20:00, Nov 28 10:13: one space chunk,
     * pendingUnloads 1, the server thread spinning in processUnloads). Give the loop at most 5,000
     * steps per call while stopping, so stopServer's own loop waits a tick and runs those tasks.
     */
    @Inject(method = "processUnloads", at = @At("HEAD"))
    private void spacemod$resetUnloadSteps(BooleanSupplier hasMoreTime, CallbackInfo ci) {
        this.spacemod$unloadSteps = 0;
    }

    @org.spongepowered.asm.mixin.injection.Redirect(method = "processUnloads",
            at = @At(value = "INVOKE", target = "Ljava/util/function/BooleanSupplier;getAsBoolean()Z"))
    private boolean spacemod$capWhileStopping(BooleanSupplier hasMoreTime) {
        boolean more = hasMoreTime.getAsBoolean();
        if (!more || this.level.getServer().isRunning()) return more;
        return ++this.spacemod$unloadSteps <= 5000;
    }

    /**
     * Made on first use: Nov 28 16:25 this field was null when the stop loop ran (the mixin's
     * field initialiser hadn't been applied), the NullPointerException aborted "Saving worlds"
     * and the world was left half saved (a ship lost its flight state).
     */
    @Unique
    private Map<Object, Long> spacemod$stuckSince;

    @Inject(method = "tick(Ljava/util/function/BooleanSupplier;)V", at = @At("HEAD"))
    private void spacemod$shutdownProbe(BooleanSupplier hasMoreTime, CallbackInfo ci) {
        if (this.level.getServer().isRunning()) return;
        long now = System.currentTimeMillis();
        try {
            spacemod$releaseStuck(now);
        } catch (Throwable e) { // diagnostics and rescue must never stop the save itself
            SpaceMod.LOGGER.warn("[shutdown] stuck-chunk check failed: {}", e.toString());
        }
        if (now - this.spacemod$probeAt < 2000) return;
        this.spacemod$probeAt = now;
        try {
            StringBuilder b = new StringBuilder();
            for (String f : new String[]{"updatingChunkMap", "pendingUnloads", "toDrop", "unloadQueue", "entitiesInLevel"}) {
                b.append(f).append(' ').append(spacemod$size(spacemod$field(this, f))).append(", ");
            }
            Object dm = spacemod$field(this, "distanceManager");
            Object tickets = dm == null ? null : spacemod$field(dm, "tickets");
            Map<String, Integer> byType = new TreeMap<>();
            int chunks = 0;
            if (tickets instanceof Map<?, ?> m) {
                chunks = m.size();
                for (Object set : m.values()) {
                    if (!(set instanceof Iterable<?> it)) continue;
                    for (Object t : it) {
                        Object ty = spacemod$field(t, "type");
                        String type = ty != null ? ty.toString() : String.valueOf(t);
                        byType.merge(type, 1, Integer::sum);
                    }
                }
            }
            SpaceMod.LOGGER.info("[shutdown probe] {}: {}tickets on {} chunks {}", this.level.dimension().location(), b, chunks, byType);
            if (spacemod$field(this, "pendingUnloads") instanceof Map<?, ?> pu && !pu.isEmpty() && pu.size() <= 5) {
                for (Object h : pu.values()) {
                    Object pos = h instanceof net.minecraft.server.level.ChunkHolder ch ? ch.getPos() : h;
                    Object ref = spacemod$field(h, "generationRefCount");
                    SpaceMod.LOGGER.info("[shutdown probe]   waiting to unload: chunk {} (generation references {})", pos, ref);
                }
            }
        } catch (Throwable e) {
            SpaceMod.LOGGER.info("[shutdown probe] {}: could not read ({})", this.level.dimension().location(), e.toString());
        }
    }

    /**
     * Nov 28 10:18: even with the loop capped, one chunk inside Sable's ship storage (a plot chunk,
     * [1280064, 1285056]) never became ready to save: no generation reference, but its "save sync"
     * waited on a load-to-ticking future that a plot chunk never reaches (its neighbours are never
     * loaded the vanilla way). The stop loop then waits forever. Sable saves ship storage itself
     * ("Saving sub-levels"), so after 5 s of shutdown such a chunk's wait is released and vanilla
     * finishes unloading it.
     */
    @Unique
    private void spacemod$releaseStuck(long now) {
        if (this.spacemod$stuckSince == null) this.spacemod$stuckSince = new java.util.IdentityHashMap<>();
        if (this.spacemod$dropped == null) this.spacemod$dropped = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        spacemod$releaseStalledGeneration(now);
        if (!(spacemod$field(this, "pendingUnloads") instanceof Map<?, ?> pu) || pu.isEmpty()) {
            this.spacemod$stuckSince.clear();
            return;
        }
        java.util.Set<Object> live = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        live.addAll(pu.values());
        this.spacemod$stuckSince.keySet().retainAll(live);
        java.util.List<net.minecraft.server.level.ChunkHolder> drop = new java.util.ArrayList<>();
        for (Object h : pu.values()) {
            if (!(h instanceof net.minecraft.server.level.ChunkHolder ch) || ch.isReadyForSaving()) continue;
            long since = this.spacemod$stuckSince.computeIfAbsent(h, k -> now);
            if (now - since < 5000) continue;
            Object ref = spacemod$field(h, "generationRefCount");
            if (ref instanceof java.util.concurrent.atomic.AtomicInteger ai && ai.get() != 0) continue; // really generating: leave it
            drop.add(ch);
            this.spacemod$stuckSince.remove(h);
        }
        // Nov 28 16:23: releasing its save wait wasn't enough (the chunk went straight back on the
        // unload queue every time). Now: save it directly, take it off the pending list, and let
        // scheduleUnload ignore it from then on (spacemod$skipDropped), so the loop ends.
        for (net.minecraft.server.level.ChunkHolder ch : drop) {
            String saved = "nothing to save";
            try {
                net.minecraft.world.level.chunk.ChunkAccess c = ch.getLatestChunk();
                if (c != null) {
                    java.lang.reflect.Method m = ChunkMap.class.getDeclaredMethod("save", net.minecraft.world.level.chunk.ChunkAccess.class);
                    m.setAccessible(true);
                    saved = "saved " + m.invoke(this, c);
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                saved = "save failed: " + e;
            }
            ((Map<?, ?>) pu).remove(ch.getPos().toLong());
            this.spacemod$dropped.add(ch);
            SpaceMod.LOGGER.warn("[shutdown] chunk {} in {} was never ready to unload (waiting on a load that can't finish): {}, dropped so the save can end",
                    ch.getPos(), this.level.dimension().location(), saved);
        }
    }

    @Unique
    private java.util.Set<Object> spacemod$dropped;

    @Unique
    private int spacemod$toDropLast = -1;
    @Unique
    private long spacemod$toDropSince;

    /**
     * Nov 28 16:32: 1,403 Moon chunks sat in toDrop for minutes: vanilla won't unload a chunk while
     * its generation reference count isn't 0, and their generation had stalled for good (a light
     * task had crashed on joining). If toDrop hasn't shrunk for 10 s while stopping, their
     * generation references are cleared so they move on to unloading (and, if their save can't
     * finish either, are saved and dropped by releaseStuck).
     */
    @Unique
    private void spacemod$releaseStalledGeneration(long now) {
        Object td = spacemod$field(this, "toDrop");
        Object ucm = spacemod$field(this, "updatingChunkMap");
        if (!(td instanceof it.unimi.dsi.fastutil.longs.LongSet toDrop) || !(ucm instanceof it.unimi.dsi.fastutil.longs.Long2ObjectMap<?> updating)) return;
        int size = toDrop.size();
        if (size == 0 || size != this.spacemod$toDropLast) {
            this.spacemod$toDropLast = size;
            this.spacemod$toDropSince = now;
            return;
        }
        if (now - this.spacemod$toDropSince < 10_000) return;
        int cleared = 0;
        for (long k : toDrop.toLongArray()) {
            Object h = updating.get(k);
            if (h == null) continue;
            Object ref = spacemod$field(h, "generationRefCount");
            if (ref instanceof java.util.concurrent.atomic.AtomicInteger ai && ai.get() != 0) {
                ai.set(0);
                cleared++;
            }
        }
        this.spacemod$toDropSince = now;
        SpaceMod.LOGGER.warn("[shutdown] {} chunks in {} were stuck generating (no progress for 10 s): cleared {} generation references so they can unload",
                size, this.level.dimension().location(), cleared);
    }

    /** A chunk dropped above is never put back on the unload queue (it is no longer pending). */
    @Inject(method = "scheduleUnload", at = @At("HEAD"), cancellable = true)
    private void spacemod$skipDropped(long pos, net.minecraft.server.level.ChunkHolder holder, CallbackInfo ci) {
        if (this.spacemod$dropped != null && !this.spacemod$dropped.isEmpty() && this.spacemod$dropped.contains(holder)) ci.cancel();
    }

    @Unique
    private static Object spacemod$field(Object o, String name) {
        for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(o);
            } catch (NoSuchFieldException ignored) {
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }
        return null;
    }

    @Unique
    private static String spacemod$size(Object o) {
        if (o == null) return "?";
        if (o instanceof java.util.Collection<?> c) return String.valueOf(c.size());
        if (o instanceof Map<?, ?> m) return String.valueOf(m.size());
        if (o instanceof it.unimi.dsi.fastutil.longs.LongCollection l) return String.valueOf(l.size());
        return o.getClass().getSimpleName();
    }
}
