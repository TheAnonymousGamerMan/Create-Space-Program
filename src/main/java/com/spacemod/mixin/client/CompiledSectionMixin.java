package com.spacemod.mixin.client;

import com.spacemod.client.corner.TerrainLayers;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.CompiledSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(CompiledSection.class)
public abstract class CompiledSectionMixin implements TerrainLayers.Mesh {
    @Shadow public abstract boolean isEmpty(RenderType layer);
    @Unique private int spacemod$mask = -1;

    // A rebuild publishes a new CompiledSection after its buffers are ready.
    @Override
    public int spacemod$layerMask() {
        if (spacemod$mask < 0) {
            spacemod$mask = (isEmpty(RenderType.solid()) ? 0 : 1)
                    | (isEmpty(RenderType.cutoutMipped()) ? 0 : 2)
                    | (isEmpty(RenderType.cutout()) ? 0 : 4)
                    | (isEmpty(RenderType.tripwire()) ? 0 : 8);
        }
        return spacemod$mask;
    }
}
