package com.spacemod.mixin.client;

import java.util.List;
import java.util.Optional;
import net.minecraft.client.resources.model.WeightedBakedModel;
import net.minecraft.util.random.WeightedEntry;
import net.minecraft.util.random.WeightedRandom;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Avoid allocating an iterator for every side of every weighted terrain model. */
@Mixin(WeightedBakedModel.class)
public abstract class WeightedModelMixin {
    @Redirect(method = {"getQuads", "getRenderTypes"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/util/random/WeightedRandom;getWeightedItem(Ljava/util/List;I)Ljava/util/Optional;"),
            require = 0)
    private static <T extends WeightedEntry> Optional<T> spacemod$select(List<T> models, int ticket) {
        if (!(models instanceof java.util.RandomAccess)) return WeightedRandom.getWeightedItem(models, ticket);
        for (int i = 0; i < models.size(); i++) {
            T model = models.get(i);
            ticket -= model.getWeight().asInt();
            if (ticket < 0) return Optional.of(model);
        }
        return Optional.empty();
    }
}
