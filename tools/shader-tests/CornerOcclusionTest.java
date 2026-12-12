package com.spacemod.client.corner;

import com.spacemod.planet.CornerFan;
import com.spacemod.planet.GasGiant;
import com.spacemod.client.sky.JupiterTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import com.spacemod.client.map.MapStore;
import com.spacemod.client.MousePacing;
import com.mojang.blaze3d.vertex.PoseStack;
import java.nio.file.Files;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.RenderType;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.CompiledSection;
import net.minecraft.core.Direction;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/** Loaded only into the disposable project created by Test-CornerOcclusion.ps1. */
public final class CornerOcclusionTest {
    private static boolean done;
    private static int checks;

    private static void check(boolean valid, String reason) {
        if (!valid) throw new AssertionError(reason);
        checks++;
    }

    public static void tick(ClientTickEvent.Post event) {
        if (done) return;
        done = true;
        try {
            testHandoffSnapshot();
            testCloudTextures();
            test();
            System.out.println("CORNER_TEST_OK " + checks);
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.out.println("CORNER_TEST_FAILED " + failure);
        } finally {
            Minecraft.getInstance().stop();
        }
    }

    private static void testHandoffSnapshot() {
        var old = new dev.ryanhcode.sable.companion.math.Pose3d();
        old.position().set(-1658, 665, 160);
        var moved = new dev.ryanhcode.sable.companion.math.Pose3d();
        moved.position().set(0, 0, 2048);
        var samples = new dev.ryanhcode.sable.network.client.SubLevelSnapshotInterpolator(old);
        samples.receiveSnapshot(10, old);
        samples.receiveSnapshot(11, moved);
        samples.receiveSnapshot(10, old);
        check(samples.buffer.size() == 1 && samples.buffer.getFirst().gameTick() == 11,
                "Old dimension snapshot replaced destination");
        samples.receiveStop();
        samples.tick(20);
        check(samples.getInterpolatedPose().position().distance(moved.position()) < 1e-6,
                "Stationary transfer lost destination after buffer expiry");
    }

    private static void testCloudTextures() throws Exception {
        var field = JupiterTexture.class.getDeclaredField("CLOUDS");
        field.setAccessible(true);
        var pending = (java.util.Map<?, ?>) field.get(null);
        for (String name : java.util.List.of(GasGiant.NAME, GasGiant.SATURN, GasGiant.URANUS, GasGiant.NEPTUNE)) {
            check(pending.containsKey(name), "Missing startup pixels for " + name);
            var id = JupiterTexture.get(name);
            check(!pending.containsKey(name) && JupiterTexture.get(name) == id, "Cloud cache failed for " + name);
            var texture = (DynamicTexture) Minecraft.getInstance().getTextureManager().getTexture(id);
            var image = texture.getPixels();
            check(image != null && image.getWidth() == 1024 && image.getHeight() == 512, "Cloud dimensions");
            for (int y : new int[]{0, 173, 256, 511}) {
                for (int x : new int[]{0, 423, 512, 1023}) {
                    int rgb = GasGiant.colour(name, Math.PI / 2 - (y + 0.5) * Math.PI / 512,
                            -Math.PI + (x + 0.5) * 2 * Math.PI / 1024);
                    int abgr = 0xff000000 | (rgb & 255) << 16 | (rgb & 0xff00) | (rgb >>> 16 & 255);
                    check(image.getPixelRGBA(x, y) == abgr, "Cloud pixel changed for " + name);
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void testLayers() throws Exception {
        var field = CompiledSection.class.getDeclaredField("hasBlocks");
        field.setAccessible(true);
        var types = java.util.List.of(RenderType.solid(), RenderType.cutoutMipped(), RenderType.cutout(),
                RenderType.tripwire(), RenderType.translucent());
        var sections = new ObjectArrayList<CompiledSection>();
        for (int mask = 0; mask < 32; mask++) {
            var mesh = new CompiledSection();
            var layers = (java.util.Set<RenderType>) field.get(mesh);
            for (int i = 0; i < types.size(); i++) if ((mask & (1 << i)) != 0) layers.add(types.get(i));
            check(((TerrainLayers.Mesh)mesh).spacemod$layerMask() == (mask & 15), "Wrong forward mask");
            check(EmptySection.canSkip(mesh) == (mask == 0), "Wrong empty section selection");
            sections.add(mesh);
        }
        var draw = new TerrainLayers<CompiledSection>();
        for (int pass = 0; pass < 2; pass++) {
            draw.collect(sections, mesh -> mesh);
            check(draw.matches(sections), "Layer list not reused");
            for (var type : types) {
                var expected = sections.stream().filter(m -> !m.isEmpty(type)).toList();
                var actual = draw.forLayer(type);
                if (type == RenderType.translucent()) {
                    check(actual.size() == draw.drawable(), "Lost transparency sort candidates");
                    var reverse = actual.listIterator(actual.size());
                    int index = expected.size();
                    while (reverse.hasPrevious()) {
                        var mesh = reverse.previous();
                        if (!mesh.isEmpty(type)) check(mesh == expected.get(--index), "Translucent order changed");
                    }
                    check(index == 0, "Missing translucent section");
                } else check(actual.equals(expected), "Wrong layer membership or order");
            }
            draw.clear();
            check(!draw.matches(sections), "Stale layer list across frames");
            sections.set(1, sections.get(16));
        }
    }

    private static void testMapSave() throws Exception {
        var dir = Files.createTempDirectory(Minecraft.getInstance().gameDirectory.toPath(), "map-test-");
        int old = 0xff123456, updated = 0xffabcdef;
        var store = new MapStore(dir, 4096);
        store.put(-1, 0, old);
        store.updateLevels(-1, 0);
        store.save(false);
        store.put(-1, 0, updated);
        store.updateLevels(-1, 0);
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!Files.isRegularFile(dir.resolve("overview.png")) && System.nanoTime() < deadline) {
            Thread.sleep(5);
            store.save(false);
        }
        check(Files.isRegularFile(dir.resolve("overview.png")), "Periodic map save did not complete");
        check(Files.isRegularFile(dir.resolve("m.-1.0.png")), "Missing periodic mip");
        try (var input = Files.newInputStream(dir.resolve("r.-1.0.png"));
             var tile = com.mojang.blaze3d.platform.NativeImage.read(input)) {
            check(tile.getPixelRGBA(511, 0) == old, "Live edits changed the detached map snapshot");
        }
        store.close();
        var reloaded = new MapStore(dir, 4096);
        check(reloaded.colour(-1, 0) == updated, "Map lost update on close");
        check(reloaded.mipColour(-1, 0) == updated, "Mip lost update on close");
        check(reloaded.overviewColour(-1, 0) == updated, "Overview lost update on close");
        reloaded.put(-1, 0, old);
        reloaded.updateLevels(-1, 0);
        reloaded.save(false);
        reloaded.close();
        var finalStore = new MapStore(dir, 4096);
        check(finalStore.colour(-1, 0) == old && finalStore.overviewColour(-1, 0) == old,
                "Closing during an active write lost map data");
        finalStore.close();
    }

    private static volatile byte[] allocation;

    private static void testPacing() throws Exception {
        var measure = MousePacing.class.getDeclaredMethod("measure");
        var started = MousePacing.class.getDeclaredField("started");
        var bytes = MousePacing.Phase.class.getDeclaredField("bytes");
        measure.setAccessible(true);
        started.setAccessible(true);
        bytes.setAccessible(true);
        for (int pass = 0; pass < 2; pass++) {
            measure.invoke(null);
            MousePacing.frame();
            var phase = MousePacing.Phase.TERRAIN;
            var worker = new Thread(() -> {
                var sample = MousePacing.workerSample();
                long start = sample.start();
                allocation = new byte[1024 * 1024];
                sample.finish(start);
            }, pass == 0 ? "Worker-Main-42" : "rend_chk_rebuild");
            worker.start();
            worker.join();
            var sampleField = MousePacing.class.getDeclaredField("meshSample");
            sampleField.setAccessible(true);
            var sample = sampleField.get(null);
            var meshBytes = sample.getClass().getDeclaredField("bytes");
            meshBytes.setAccessible(true);
            check(((Number) meshBytes.get(sample)).longValue() >= 1024 * 1024, "Worker mesh allocation missing");
            var renderSample = MousePacing.workerSample();
            long renderStart = renderSample.start();
            allocation = new byte[1024 * 1024];
            renderSample.finish(renderStart);
            var renderBytes = sample.getClass().getDeclaredField("renderBytes");
            renderBytes.setAccessible(true);
            check(renderBytes.getLong(sample) >= allocation.length && ((Number) meshBytes.get(sample)).longValue() < 2L * allocation.length,
                    "Mesh allocation attributed to wrong thread");
            check(bytes.getLong(phase) == 0, "Allocation counters did not reset");
            phase.begin();
            phase.begin();
            allocation = new byte[1024 * 1024];
            phase.end();
            phase.end();
            long count = bytes.getLong(phase);
            check(count >= allocation.length && count < 2L * allocation.length, "Nested terrain allocations counted incorrectly");
            started.setLong(null, System.nanoTime() - 16_000_000_000L);
            if (pass == 0) {
                MousePacing.Phase.CLIENT_TASKS.begin();
                MousePacing.Phase.SHIP_START.begin();
                MousePacing.Phase.SHIP_ALLOCATE.begin();
                allocation = new byte[1024 * 1024];
                MousePacing.Phase.SHIP_ALLOCATE.end();
                MousePacing.Phase.SHIP_START.end();
                MousePacing.Phase.CLIENT_TASKS.end();
            }
            MousePacing.frame();
            var shipFrame = MousePacing.class.getDeclaredField("shipFrame");
            shipFrame.setAccessible(true);
            check((shipFrame.getLong(null) > 0) == (pass == 0), "Ship arrival timing stale or missing");
        }
    }

    private static long poseBytes(boolean reuse) {
        var counters = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        var stack = new PoseStack();
        PoseStack.Pose scratch = null;
        long start = counters.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 4096; i++) {
            if (reuse) scratch = MeshPose.push(stack, scratch);
            else stack.pushPose();
            stack.translate(i & 15, (i >> 4) & 15, i >> 8);
            stack.popPose();
        }
        return counters.getCurrentThreadAllocatedBytes() - start;
    }

    private static void testMeshPose() {
        check(java.util.Arrays.stream(net.minecraft.client.renderer.chunk.SectionCompiler.class.getDeclaredMethods())
                .anyMatch(m -> m.getName().contains("spacemod$pushBlock")), "Missing terrain pose hook");
        var stack = new PoseStack();
        PoseStack.Pose scratch = null;
        for (int i = 0; i < 20; i++) {
            stack.setIdentity();
            stack.translate(i, -i, i * 2);
            if (i % 2 == 0) stack.scale(2, 3, 4);
            var reference = stack.last().copy();
            var next = MeshPose.push(stack, scratch);
            check(next == stack.last() && (scratch == null || scratch == next), "Pose not reused");
            scratch = next;
            check(reference.pose().equals(next.pose()) && reference.normal().equals(next.normal())
                    && reference.transformNormal(1, 2, 3, new org.joml.Vector3f()).equals(
                    next.transformNormal(1, 2, 3, new org.joml.Vector3f())), "Stale terrain transform or normals");
            stack.translate(2, 4, 8);
            stack.scale(1, 2, 3);
            stack.pushPose();
            stack.translate(8, 4, 2);
            stack.popPose();
            check(stack.last() == scratch, "Nested transform replaced outer pose");
            stack.popPose();
            check(stack.clear() && stack.last().pose().equals(reference.pose()), "Unbalanced terrain stack");
        }
        poseBytes(true);
        poseBytes(false);
        long vanilla = poseBytes(false), reused = poseBytes(true);
        System.out.println("MESH_POSE_BYTES vanilla=" + vanilla + " reused=" + reused);
        check(reused < vanilla, "No allocation reduction in terrain loop");
    }

    private static void testModelSelection() throws Exception {
        var select = java.util.Arrays.stream(net.minecraft.client.resources.model.WeightedBakedModel.class.getDeclaredMethods())
                .filter(m -> m.getName().contains("spacemod$select")).findFirst().orElseThrow();
        select.setAccessible(true);
        var models = java.util.List.of(net.minecraft.util.random.WeightedEntry.wrap("a", 2),
                net.minecraft.util.random.WeightedEntry.wrap("b", 1), net.minecraft.util.random.WeightedEntry.wrap("c", 4));
        for (var list : java.util.List.of(new java.util.ArrayList<>(models), new java.util.LinkedList<>(models))) {
            for (int ticket = -1; ticket <= 8; ticket++) {
                check(net.minecraft.util.random.WeightedRandom.getWeightedItem(list, ticket).equals(select.invoke(null, list, ticket)),
                        "Weighted model mismatch at " + ticket);
            }
        }
    }

    private static void test() throws Exception {
        check(EmptySection.canSkip(CompiledSection.EMPTY), "Empty section not recognized");
        check(!EmptySection.canSkip(CompiledSection.UNCOMPILED), "Skipped uncompiled section");
        var entitiesOnly = new CompiledSection();
        entitiesOnly.getRenderableBlockEntities().add(null);
        check(!EmptySection.canSkip(entitiesOnly), "Block entity section lost");
        var sectionClass = net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection.class;
        var section = sectionClass.getConstructor(net.minecraft.client.renderer.chunk.SectionRenderDispatcher.class,
                int.class, int.class, int.class, int.class).newInstance(null, 0, 0, 0, 0);
        try {
            var refresh = new java.util.concurrent.atomic.AtomicBoolean();
            section.setNotDirty();
            ((EmptySection) section).spacemod$watch(refresh);
            section.setDirty(false);
            check(refresh.getAndSet(false), "Stationary block edit failed to wake visibility");
            ((EmptySection) section).spacemod$watch(refresh);
            section.setOrigin(16, 0, 0);
            check(refresh.get(), "Repositioned section failed to wake visibility");
        } finally {
            section.releaseBuffers();
        }
        testModelSelection();
        check(java.util.Arrays.stream(dev.ryanhcode.sable.network.packets.tcp.ClientboundStartTrackingSubLevelPacket.class.getDeclaredMethods())
                .anyMatch(m -> m.getName().contains("spacemod$beginAllocate")), "Missing ship tracking timing");
        check(java.util.Arrays.stream(Minecraft.class.getDeclaredMethods())
                .anyMatch(m -> m.getName().contains("spacemod$beginTasks")), "Missing task timing");
        testMeshPose();
        check(java.util.Arrays.stream(dev.ryanhcode.sable.sublevel.render.dispatcher.VanillaSubLevelRenderDispatcher.class.getDeclaredMethods())
                .anyMatch(m -> m.getName().contains("spacemod$beginShipRender")), "Missing ship render timing");
        check(java.util.Arrays.stream(net.minecraft.client.renderer.chunk.SectionCompiler.class.getDeclaredMethods())
                .anyMatch(m -> m.getName().contains("spacemod$measureMesh")), "Missing mesh measurement hook");
        CornerRender.active = true;
        for (int gx : new int[]{-1,1}) for (int gz : new int[]{-1,1}) {
            CornerRender.view = new CornerFan.View(-512,512,gx,gz,0,0);
            for (int x = -33; x <= 32; x++) for (int z = -33; z <= 32; z++) {
                double dx = x + .5, dz = z + .5;
                var hit = GapMirror.map(new net.minecraft.core.BlockPos(-512+x, 72, 512+z));
                boolean gap = Math.signum(dx) == gx && Math.signum(dz) == gz;
                check((hit != null) == gap, "Gap boundary changed");
                if (!gap) continue;
                boolean ccw = (Math.abs(dz) < Math.abs(dx)) == (gx == gz);
                check(hit.source().equals(net.minecraft.core.BlockPos.containing(-512 + (ccw ? -dz : dz),
                        72, 512 + (ccw ? dx : -dx))) && hit.rotation() == (ccw
                        ? net.minecraft.world.level.block.Rotation.COUNTERCLOCKWISE_90
                        : net.minecraft.world.level.block.Rotation.CLOCKWISE_90), "Gap mapping changed");
            }
        }
        CornerRender.active = false;
        CornerRender.view = null;
        var frustum = new net.minecraft.client.renderer.culling.Frustum(new org.joml.Matrix4f(), new org.joml.Matrix4f());
        check(frustum.isVisible(new net.minecraft.world.phys.AABB(-.5, -.5, -.5, .5, .5, .5)), "Inside box hidden");
        check(!frustum.isVisible(new net.minecraft.world.phys.AABB(10, 10, 10, 26, 26, 26)), "Outside section visible");
        check(frustum.isVisible(net.minecraft.world.phys.AABB.INFINITE), "Infinite bounds hidden");
        testPacing();
        testMapSave();
        testLayers();
        check(java.util.Arrays.stream(com.mojang.blaze3d.systems.RenderSystem.class.getDeclaredMethods())
                .anyMatch(m -> m.getName().contains("spacemod$endPresent")), "Missing frame presentation timing");
        check(java.util.Arrays.stream(net.minecraft.client.renderer.LevelRenderer.class.getDeclaredMethods())
                .anyMatch(m -> m.getName().contains("spacemod$columnReady")), "Missing column lighting check");
        check(java.util.Arrays.stream(net.minecraft.client.renderer.LevelRenderer.class.getDeclaredMethods())
                .anyMatch(m -> m.getName().contains("spacemod$dirtySections")), "Missing compile filter");
        check(java.util.Arrays.stream(SectionOcclusionGraph.class.getDeclaredMethods())
                .anyMatch(m -> m.getName().contains("spacemod$beginScan")), "Missing section scan");
        for (int gx : new int[]{-1,1}) for (int gz : new int[]{-1,1}) {
            var view = new CornerFan.View(512, -512, gx, gz, 512 - gx * 24, -512 - gz * 24);
            for (int i = -32; i <= 32; i++) for (int j = -32; j <= 32; j++) {
                int x = 512 + 16 * i, z = -512 + 16 * j;
                boolean hidden = CornerOcclusion.hidden(view, x, z);
                boolean gap = CornerFan.inGap(view, x + 8, z + 8);
                check(!hidden || gap, "Visible land rejected");
                if (gap) check(hidden == (Math.abs(x + 8 - 512) > 16 && Math.abs(z + 8 + 512) > 16),
                        "Wrong seam margin");
                if (gap && !hidden) check(CornerOcclusion.protectedSection(view,x,0,z,0,0,0), "Seam blocked");
                check(CornerOcclusion.protectedSection(view,x,0,z,x+16,16,z-16), "Camera neighbor blocked");
            }
        }
        for (Direction exit : Direction.values()) {
            check(CornerOcclusion.canExit(CompiledSection.UNCOMPILED, exit), "Unbuilt section blocked");
            check(CornerOcclusion.canExit(CompiledSection.EMPTY, exit), "Air blocked");
            check(!CornerOcclusion.canExit(new CompiledSection(), exit), "Sealed section leaked");
            for (Direction entry : Direction.values()) {
                CompiledSection tunnel = new CompiledSection() {
                    @Override public boolean facesCanSeeEachother(Direction from, Direction to) {
                        return from == entry && to == exit;
                    }
                };
                check(CornerOcclusion.canExit(tunnel, exit) == (entry != exit), "Wrong exit connectivity");
            }
        }
        var graph = new SectionOcclusionGraph();
        var method = java.util.Arrays.stream(graph.getClass().getDeclaredMethods())
                .filter(m -> m.getName().contains("spacemod$selectOcclusion")).findFirst().orElseThrow();
        method.setAccessible(true);
        check((boolean)method.invoke(graph,true), "Normal culling outside fan");
        CornerRender.view = new CornerFan.View(0,0,1,1,-20,-20);
        CornerRender.active = true;
        check(!(boolean)method.invoke(graph,true), "Flat sight lines active in fan");
        var field = java.util.Arrays.stream(graph.getClass().getDeclaredFields())
                .filter(f -> f.getName().contains("spacemod$corner")).findFirst().orElseThrow();
        field.setAccessible(true);
        check(field.get(graph) == CornerRender.view, "Missing fan state");
        CornerRender.view = new CornerFan.View(16,0,-1,1,20,-20);
        method.invoke(graph,true);
        check(field.get(graph) == CornerRender.view, "Stale seam");
        method.invoke(graph,false);
        check(field.get(graph) == null, "Spectator bypass ignored");
        CornerOcclusion.setEnabled(false);
        check(!(boolean)method.invoke(graph,true) && field.get(graph) == null && CornerRender.active, "Toggle failed");
        CornerOcclusion.setEnabled(true);
        CornerRender.active = false;
        CornerRender.view = null;
        check((boolean)method.invoke(graph,true), "Vanilla culling not restored");
    }
}
