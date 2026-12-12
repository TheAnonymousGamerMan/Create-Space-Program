package com.spacemod.client.corner;

import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.CompiledSection;

/** A skipped section must rejoin the visible list even if the camera stays still. */
public interface EmptySection {
    void spacemod$watch(AtomicBoolean refresh);

    static boolean canSkip(CompiledSection mesh) {
        return mesh == CompiledSection.EMPTY || (mesh.getClass() == CompiledSection.class
                && mesh != CompiledSection.UNCOMPILED && mesh.hasNoRenderableLayers()
                && mesh.getRenderableBlockEntities().isEmpty());
    }
}
