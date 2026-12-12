package com.spacemod.mixin.client;

import com.spacemod.client.corner.CornerPick;
import com.spacemod.client.MousePacing;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Crosshair picking follows the corner fan (land drawn turned around a corner). */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void spacemod$beginGameRender(CallbackInfo ci) {
        MousePacing.Phase.GAME_RENDER.begin();
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void spacemod$endGameRender(CallbackInfo ci) {
        MousePacing.Phase.GAME_RENDER.end();
    }

    /**
     * In space the render distance is capped at 4 chunks (OptionsSpaceMixin) to keep hand-offs
     * quick; the far plane would follow it (64 x 4 = 256 blocks) and cut off other ships in the
     * bubble. Keep it far there.
     */
    @Inject(method = "getDepthFar", at = @At("RETURN"), cancellable = true)
    private void spacemod$farInSpace(CallbackInfoReturnable<Float> cir) {
        var mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.level != null && mc.level.dimension().location().equals(com.spacemod.SpaceMod.id("space"))) {
            cir.setReturnValue(Math.max(cir.getReturnValue(), 4096.0F));
        }
    }

    @Inject(method = "pick(Lnet/minecraft/world/entity/Entity;DDF)Lnet/minecraft/world/phys/HitResult;", at = @At("RETURN"), cancellable = true)
    private void spacemod$cornerPick(Entity entity, double blockRange, double entityRange, float partialTick, CallbackInfoReturnable<HitResult> cir) {
        cir.setReturnValue(CornerPick.pick(entity, blockRange, entityRange, partialTick, cir.getReturnValue()));
    }
}
