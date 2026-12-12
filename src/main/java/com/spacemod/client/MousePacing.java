package com.spacemod.client;

import com.spacemod.SpaceMod;
import com.spacemod.client.globe.Curvature;
import com.spacemod.client.corner.CornerConfig;
import com.spacemod.client.corner.CornerOcclusion;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.system.Platform;

public final class MousePacing {
    private MousePacing() {}

    private static final boolean WINDOWS = Platform.get() == Platform.WINDOWS
            && "amd64".equals(System.getProperty("os.arch"));
    private static boolean failed, active, measuring;
    private static long started, lastFrame, pollStart, slowestFrame, slowestPoll;
    private static int frames, stalls, over50, reports, batches, activeFrames;
    private static Curvature.CacheStats before;
    private static java.lang.management.GarbageCollectorMXBean[] collectors;
    private static long previousGcMs, totalGcMs;
    private static long worstGcMs, worstEndNs, framePollNs, worstPollNs;
    private static int gcFrames, slowGcFrames;
    private static long visibleSections, drawableSections, forwardEntries;
    private static int terrainPasses;
    private static long compileScanned, compileDirty;
    private static long lightChecks, lightHits;
    private static com.sun.management.ThreadMXBean allocations;
    private static long initialRenderBytes, initialJvmBytes, allocationStart;
    private static long[] threadIds, initialThreadBytes;
    private static volatile MeshSample meshSample;

    public static final class MeshSample {
        private final com.sun.management.ThreadMXBean bean;
        private final Thread renderThread = Thread.currentThread();
        private long renderBuilds, renderBytes;
        private final java.util.concurrent.atomic.LongAdder builds = new java.util.concurrent.atomic.LongAdder();
        private final java.util.concurrent.atomic.LongAdder bytes = new java.util.concurrent.atomic.LongAdder();

        private MeshSample(com.sun.management.ThreadMXBean bean) { this.bean = bean; }

        public long start() { return bean.getCurrentThreadAllocatedBytes(); }

        public void finish(long start) {
            long end = bean.getCurrentThreadAllocatedBytes();
            if (start < 0 || end < start || meshSample != this) return;
            if (Thread.currentThread() == renderThread) {
                renderBytes += end - start;
                renderBuilds++;
                return;
            }
            bytes.add(end - start);
            builds.increment();
        }
    }

    public static MeshSample workerSample() {
        // Minecraft can temporarily rename pool threads to the current task.
        return meshSample;
    }

    private static void reportWorkers(com.sun.management.ThreadMXBean bean, double scale) {
        if (threadIds == null) return;
        try {
            long[] end = bean.getThreadAllocatedBytes(threadIds);
            var info = bean.getThreadInfo(threadIds, 0);
            var groups = new java.util.HashMap<String, Long>();
            for (int i = 0; i < threadIds.length; i++) {
                if (info[i] == null || threadIds[i] == Thread.currentThread().threadId()
                        || initialThreadBytes[i] < 0 || end[i] <= initialThreadBytes[i]) continue;
                String name = info[i].getThreadName().replaceFirst("[- #]?[0-9]+$", "");
                groups.merge(name, end[i] - initialThreadBytes[i], Long::sum);
            }
            String top = groups.entrySet().stream()
                    .sorted(java.util.Map.Entry.<String, Long>comparingByValue().reversed()).limit(6)
                    .map(e -> String.format(java.util.Locale.ROOT, "%s %.1f", e.getKey(), e.getValue() * scale))
                    .collect(java.util.stream.Collectors.joining(", "));
            SpaceMod.LOGGER.info("[mouse] Top non-render allocations MiB/s (threads present throughout): {}", top);
        } catch (UnsupportedOperationException | SecurityException ignored) {
            // Per-thread access can be restricted separately from JVM counters.
        } finally {
            threadIds = initialThreadBytes = null;
        }
    }

    private static void beginAllocations() {
        meshSample = null;
        allocations = null;
        threadIds = initialThreadBytes = null;
        try {
            if (java.lang.management.ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean
                    && bean.isThreadAllocatedMemorySupported() && bean.isThreadAllocatedMemoryEnabled()) {
                initialJvmBytes = bean.getTotalThreadAllocatedBytes();
                initialRenderBytes = bean.getCurrentThreadAllocatedBytes();
                allocationStart = System.nanoTime();
                if (initialRenderBytes >= 0 && initialJvmBytes >= 0) allocations = bean;
                if (allocations != null) meshSample = new MeshSample(bean);
                long[] ids = bean.getAllThreadIds();
                initialThreadBytes = bean.getThreadAllocatedBytes(ids);
                threadIds = ids;
            }
        } catch (UnsupportedOperationException | SecurityException | LinkageError ignored) {
            // Keep the timing test usable on runtimes without allocation counters.
        }
    }

    private static void reportAllocations(long duration) {
        MeshSample meshes = meshSample;
        meshSample = null;
        if (allocations == null) return;
        long render = allocations.getCurrentThreadAllocatedBytes() - initialRenderBytes;
        long jvm = allocations.getTotalThreadAllocatedBytes() - initialJvmBytes;
        var bean = allocations;
        allocations = null;
        if (duration <= 0 || render < 0 || jvm < 0) return;
        double scale = 1e9 / duration / (1024 * 1024);
        SpaceMod.LOGGER.info(String.format(java.util.Locale.ROOT,
                "[mouse] Heap allocations MiB/s: JVM %.1f, render thread %.1f (visibility %.1f, compile %.1f, terrain %.1f, ticks %.1f, present %.1f)",
                jvm * scale, render * scale, Phase.VISIBILITY.bytes * scale, Phase.COMPILE.bytes * scale,
                Phase.TERRAIN.bytes * scale, Phase.CLIENT_TICK.bytes * scale, Phase.PRESENT.bytes * scale));
        reportWorkers(bean, scale);
        if (meshes != null) {
            long count = meshes.builds.sum(), bytes = meshes.bytes.sum();
            SpaceMod.LOGGER.info(String.format(java.util.Locale.ROOT,
                    "[mouse] Terrain mesh builds: background %d completed, %.1f MiB/s, %.1f KiB/build, render thread %d completed, %.1f MiB/s",
                    count, bytes * scale, count == 0 ? 0 : bytes / 1024.0 / count, meshes.renderBuilds, meshes.renderBytes * scale));
        }
    }

    public static void lightChecks(int checks, int hits) {
        if (!measuring) return;
        lightChecks += checks;
        lightHits += hits;
    }

    public static void compileCandidates(int scanned, int dirty) {
        if (!measuring) return;
        compileScanned += scanned;
        compileDirty += dirty;
    }

    // Elapsed render-thread time, including any driver waits. Several terrain
    // layers may run in a frame. Count nested passes of the same phase once.
    public enum Phase {
        VISIBILITY, COMPILE, TERRAIN, CLIENT_TICK, PRESENT, SHIP_RENDER,
        CLIENT_TASKS, GAME_RENDER, SHIP_START, SHIP_ALLOCATE, SHIP_RENDER_DATA;

        private long start, current, total, slowTotal, peak, onWorst;
        private long startBytes, bytes;
        private int depth;

        public void begin() {
            if (measuring && depth++ == 0) {
                if (allocations != null) startBytes = allocations.getCurrentThreadAllocatedBytes();
                start = System.nanoTime();
            }
        }

        public void end() {
            if (measuring && depth > 0 && --depth == 0) {
                current += System.nanoTime() - start;
                if (allocations != null) bytes += Math.max(0, allocations.getCurrentThreadAllocatedBytes() - startBytes);
            }
        }

        private void finishFrame(boolean complete, boolean slow) {
            if (complete) {
                total += current;
                if (slow) slowTotal += current;
                peak = Math.max(peak, current);
            }
            current = 0;
            depth = 0;
        }

        private void report() {
            String slow = over50 == 0 ? "n/a" : String.format(java.util.Locale.ROOT, "%.2f", slowTotal / 1e6 / over50);
            SpaceMod.LOGGER.info(String.format(java.util.Locale.ROOT,
                    "[mouse] %s render thread ms per frame: mean %.2f, mean on frames >=50 ms %s, peak %.2f",
                    name(), total / 1e6 / frames, slow, peak / 1e6));
        }
    }
    private static final Phase[] PHASES = Phase.values();
    private static long shipFrame, shipAt;
    private static final long[] shipTimes = new long[PHASES.length];

    private static void reportBreakdown(String label, long duration, long at, long[] times) {
        SpaceMod.LOGGER.info(String.format(java.util.Locale.ROOT,
                "[mouse] %s %.1f ms at %.2f s: queued tasks %.1f ms, game render %.1f ms, ship tracking %.1f ms (allocation %.1f, render data %.1f), ship drawing %.1f ms",
                label, duration / 1e6, at / 1e9, times[Phase.CLIENT_TASKS.ordinal()] / 1e6,
                times[Phase.GAME_RENDER.ordinal()] / 1e6, times[Phase.SHIP_START.ordinal()] / 1e6,
                times[Phase.SHIP_ALLOCATE.ordinal()] / 1e6, times[Phase.SHIP_RENDER_DATA.ordinal()] / 1e6,
                times[Phase.SHIP_RENDER.ordinal()] / 1e6));
    }

    public static void terrainSections(int visible, int drawable, int forward) {
        if (!measuring) return;
        visibleSections += visible;
        drawableSections += drawable;
        forwardEntries += forward;
        terrainPasses++;
    }

    private static long collectionTime() {
        long ms = 0;
        for (var collector : collectors) ms += Math.max(0L, collector.getCollectionTime());
        return ms;
    }
    private static long[] frameTimes = new long[1024];

    public static void register(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("csp").then(Commands.literal("test")
                .then(Commands.literal("mouse").executes(c -> MouseTour.running() ? 0 : measure())
                        .then(Commands.literal("auto").executes(c -> MouseTour.start()))
                        .then(Commands.literal("stop").executes(c -> MouseTour.stop()))
                        .then(Commands.literal("on").executes(c -> toggle(true)))
                        .then(Commands.literal("off").executes(c -> toggle(false))))));
    }

    private static int toggle(boolean value) {
        if (MouseTour.running()) return 0;
        CornerConfig.BATCH_MOUSE.set(value);
        CornerConfig.BATCH_MOUSE.save();
        failed = false;
        return measure();
    }

    static boolean measuring() { return measuring; }

    static void cancelMeasurement() {
        measuring = false;
        meshSample = null;
        allocations = null;
        threadIds = initialThreadBytes = null;
        pollStart = 0;
    }

    static int measure() {
        meshSample = null;
        // ZGC reports concurrent cycles and pauses separately. Counting both
        // would attribute background work to a single frame when a cycle ends.
        collectors = java.lang.management.ManagementFactory.getGarbageCollectorMXBeans().stream()
                .filter(c -> !(c.getName().startsWith("ZGC ") && c.getName().endsWith("Cycles")))
                .toArray(java.lang.management.GarbageCollectorMXBean[]::new);
        gcFrames = slowGcFrames = 0;
        visibleSections = drawableSections = forwardEntries = terrainPasses = 0;
        compileScanned = compileDirty = 0;
        lightChecks = lightHits = 0;
        totalGcMs = 0;
        for (Phase phase : PHASES) {
            phase.finishFrame(false, false);
            phase.total = phase.slowTotal = phase.peak = phase.onWorst = 0;
        }
        before = Curvature.cacheStats();
        measuring = true;
        started = System.nanoTime();
        lastFrame = slowestFrame = slowestPoll = 0;
        shipFrame = shipAt = 0;
        worstGcMs = worstEndNs = framePollNs = worstPollNs = pollStart = 0;
        frames = stalls = over50 = reports = batches = activeFrames = 0;
        if (!MouseTour.running()) Minecraft.getInstance().gui.getChat().addMessage(Component.literal(
                "Turn continuously for 15 seconds. Mouse batching requested: " + CornerConfig.BATCH_MOUSE.get()));
        return 1;
    }

    public static void frame() {
        if (MouseTour.running() && !MouseTour.checkClient()) return;
        if (!measuring) return;
        long gcMs = collectionTime();
        long now = System.nanoTime();
        if (lastFrame != 0) {
            long elapsed = now - lastFrame;
            if (Phase.SHIP_START.current > 0 && elapsed > shipFrame) {
                shipFrame = elapsed;
                shipAt = now - started;
                for (Phase phase : PHASES) shipTimes[phase.ordinal()] = phase.current;
            }
            if (gcMs > previousGcMs) {
                gcFrames++;
                totalGcMs += gcMs - previousGcMs;
                if (elapsed >= 50_000_000L) slowGcFrames++;
            }
            if (frames == frameTimes.length) frameTimes = java.util.Arrays.copyOf(frameTimes, frames * 2);
            frameTimes[frames++] = elapsed;
            if (active) activeFrames++;
            if (elapsed > slowestFrame) {
                slowestFrame = elapsed;
                worstEndNs = now - started;
                worstGcMs = Math.max(0, gcMs - previousGcMs);
                worstPollNs = framePollNs;
                for (Phase phase : PHASES) phase.onWorst = phase.current;
            }
            if (elapsed >= 50_000_000L) over50++;
            if (elapsed >= 100_000_000L) stalls++;
        }
        if (lastFrame == 0) {
            beginAllocations();
            for (Phase phase : PHASES) phase.bytes = 0;
        }
        for (Phase phase : PHASES) phase.finishFrame(lastFrame != 0, now - lastFrame >= 50_000_000L);
        framePollNs = 0;
        previousGcMs = gcMs;
        lastFrame = now;
        if (frames == 0 || now - started < 15_000_000_000L) return;
        measuring = false;
        reportAllocations(now - allocationStart);
        SpaceMod.LOGGER.info(String.format(java.util.Locale.ROOT,
                "[mouse] Worst frame %.1f ms at %.2f s: visibility %.1f, compile %.1f, terrain %.1f, "
                + "client ticks %.1f, presentation %.1f ms. Overlapping counters: ship render %.1f ms, polls %.1f ms, GC %d ms",
                slowestFrame / 1e6, worstEndNs / 1e9, Phase.VISIBILITY.onWorst / 1e6,
                Phase.COMPILE.onWorst / 1e6, Phase.TERRAIN.onWorst / 1e6, Phase.CLIENT_TICK.onWorst / 1e6,
                Phase.PRESENT.onWorst / 1e6, Phase.SHIP_RENDER.onWorst / 1e6, worstPollNs / 1e6, worstGcMs));
        long[] worst = new long[PHASES.length];
        for (Phase phase : PHASES) worst[phase.ordinal()] = phase.onWorst;
        reportBreakdown("Worst frame breakdown", slowestFrame, worstEndNs, worst);
        if (shipFrame != 0) reportBreakdown("Slowest ship arrival frame", shipFrame, shipAt, shipTimes);
        else SpaceMod.LOGGER.info("[mouse] No ship tracking start recorded during this test");
        for (Phase phase : PHASES) phase.report();
        if (terrainPasses > 0) SpaceMod.LOGGER.info(
                "[mouse] Forward terrain lists averaged {} entries across four layers, previously {} candidates",
                forwardEntries / terrainPasses, 4 * drawableSections / terrainPasses);
        if (compileScanned > 0) SpaceMod.LOGGER.info(
                "[mouse] Corner compilation: {} dirty candidates in {} section checks, {} of {} lighting checks reused",
                compileDirty, compileScanned, lightHits, lightChecks);
        if (terrainPasses > 0) SpaceMod.LOGGER.info(
                "[mouse] Corner terrain averaged {} visible sections, {} with terrain layers over {} passes, occlusion requested {}",
                visibleSections / terrainPasses, drawableSections / terrainPasses, terrainPasses, CornerOcclusion.enabled());
        SpaceMod.LOGGER.info("[mouse] GC time increased on {} frames, including {} of {} frames >=50 ms, {} ms total",
                gcFrames, slowGcFrames, over50, totalGcMs);
        var after = Curvature.cacheStats();
        SpaceMod.LOGGER.info("[mouse] Render section cache: {} hits, {} misses, {} slot conflicts, {} camera position changes, {} projection changes, {} ordered hits",
                after.hits() - before.hits(), after.misses() - before.misses(), after.conflicts() - before.conflicts(),
                after.cameraChanges() - before.cameraChanges(), after.projectionChanges() - before.projectionChanges(),
                after.orderedHits() - before.orderedHits());
        var options = Minecraft.getInstance().options;
        StringBuilder spikes = new StringBuilder();
        long elapsedNs = 0;
        int shown = 0;
        for (int i = 0; i < frames; i++) {
            elapsedNs += frameTimes[i];
            if (shown < 20 && frameTimes[i] >= 50_000_000L) {
                if (shown++ > 0) spikes.append(", ");
                spikes.append(elapsedNs / 1_000_000L).append('/').append(frameTimes[i] / 1_000_000L);
            }
        }
        java.util.Arrays.sort(frameTimes, 0, frames);
        double p95 = frameTimes[(int) Math.ceil(frames * 0.95) - 1] / 1e6;
        double p99 = frameTimes[(int) Math.ceil(frames * 0.99) - 1] / 1e6;
        String result = String.format(java.util.Locale.ROOT,
                "Mouse test: %d frames, %d at least 100 ms, worst %.1f ms, longest event poll %.1f ms, "
                + "batching active %d frames, %d reports in %d batches, %d at least 50 ms, p95 %.1f ms, p99 %.1f ms, "
                + "render %d, simulation %d",
                frames, stalls, slowestFrame / 1e6, slowestPoll / 1e6, activeFrames, reports, batches, over50, p95, p99,
                options.getEffectiveRenderDistance(), options.simulationDistance().get());
        if (shown > 0) SpaceMod.LOGGER.info("[mouse] First {} slow frames (end/duration in ms): {}", shown, spikes);
        SpaceMod.LOGGER.info("[mouse] {}", result);
        if (MouseTour.running()) {
            MouseTour.completeSample(frames * 1e9 / elapsedNs, slowestFrame / 1e6, stalls, shipFrame / 1e6);
        } else Minecraft.getInstance().gui.getChat().addMessage(Component.literal(result));
    }

    public static void beforePoll() {
        if (measuring) pollStart = System.nanoTime();
        active = false;
        if (!WINDOWS || failed) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null || mc.player == null || mc.screen != null || mc.getOverlay() != null
                || !mc.isWindowActive() || !mc.mouseHandler.isMouseGrabbed()
                || !CornerConfig.SPEC.isLoaded() || !CornerConfig.BATCH_MOUSE.get()) return;
        long window = mc.getWindow().getWindow();
        if (GLFW.glfwGetInputMode(window, GLFW.GLFW_CURSOR) != GLFW.GLFW_CURSOR_DISABLED
                || !GLFW.glfwRawMouseMotionSupported()
                || GLFW.glfwGetInputMode(window, GLFW.GLFW_RAW_MOUSE_MOTION) != GLFW.GLFW_TRUE) return;
        try {
            int count = WindowsMouse.drain(window, mc.mouseHandler);
            active = count >= 0;
            if (measuring && count > 0) {
                reports += count;
                batches++;
            }
        } catch (RuntimeException | LinkageError error) {
            failed = true;
            SpaceMod.LOGGER.warn("[mouse] Falling back to GLFW input", error);
        }
    }

    public static void afterPoll() {
        if (measuring && pollStart != 0) {
            long elapsed = System.nanoTime() - pollStart;
            slowestPoll = Math.max(slowestPoll, elapsed);
            framePollNs += elapsed;
        }
        pollStart = 0;
    }

    public static boolean active() {
        return active;
    }
}
