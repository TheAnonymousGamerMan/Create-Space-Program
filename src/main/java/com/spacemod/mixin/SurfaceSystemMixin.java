package com.spacemod.mixin;

import com.spacemod.worldgen.PlanetSurface;
import com.spacemod.worldgen.SphereSurface;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.BlockColumn;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Surface patch noises sampled on the sphere (see SphereSurface). */
@Mixin(SurfaceSystem.class)
public abstract class SurfaceSystemMixin implements PlanetSurface {
    @Unique
    private int spacemod$circumference;

    @Override
    public int spacemod$circumference() {
        return spacemod$circumference;
    }

    @Override
    public void spacemod$setCircumference(int circumference) {
        spacemod$circumference = circumference;
    }

    // surface rule noise conditions read this while the surface is being built
    @Inject(method = "buildSurface", at = @At("HEAD"))
    private void spacemod$enterBuild(CallbackInfo ci) {
        SphereSurface.enter(spacemod$circumference);
    }

    @Inject(method = "buildSurface", at = @At("RETURN"))
    private void spacemod$exitBuild(CallbackInfo ci) {
        SphereSurface.enter(0);
    }

    @Inject(method = "topMaterial", at = @At("HEAD"))
    private void spacemod$enterTop(CallbackInfoReturnable<?> cir) {
        SphereSurface.enter(spacemod$circumference);
    }

    @Inject(method = "topMaterial", at = @At("RETURN"))
    private void spacemod$exitTop(CallbackInfoReturnable<?> cir) {
        SphereSurface.enter(0);
    }

    @Redirect(method = "getSurfaceDepth", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/synth/NormalNoise;getValue(DDD)D"))
    private double spacemod$depth(NormalNoise n, double x, double y, double z, int bx, int bz) {
        return SphereSurface.normal(n, spacemod$circumference, bx, bz, 1.0);
    }

    @Redirect(method = "getSurfaceSecondary", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/synth/NormalNoise;getValue(DDD)D"))
    private double spacemod$secondary(NormalNoise n, double x, double y, double z, int bx, int bz) {
        return SphereSurface.normal(n, spacemod$circumference, bx, bz, 1.0);
    }

    @Redirect(method = "getBand", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/synth/NormalNoise;getValue(DDD)D"))
    private double spacemod$band(NormalNoise n, double x, double y, double z, int bx, int by, int bz) {
        return SphereSurface.normal(n, spacemod$circumference, bx, bz, 1.0);
    }

    // eroded badlands pillars: surface (x1), pillar (x0.2), pillar roof (x0.75), in that order
    @Redirect(method = "erodedBadlandsExtension", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/synth/NormalNoise;getValue(DDD)D", ordinal = 0))
    private double spacemod$badlands0(NormalNoise n, double x, double y, double z, BlockColumn c, int bx, int bz, int h, LevelHeightAccessor l) {
        return SphereSurface.normal(n, spacemod$circumference, bx, bz, 1.0);
    }

    @Redirect(method = "erodedBadlandsExtension", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/synth/NormalNoise;getValue(DDD)D", ordinal = 1))
    private double spacemod$badlands1(NormalNoise n, double x, double y, double z, BlockColumn c, int bx, int bz, int h, LevelHeightAccessor l) {
        return SphereSurface.normal(n, spacemod$circumference, bx, bz, 0.2);
    }

    @Redirect(method = "erodedBadlandsExtension", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/synth/NormalNoise;getValue(DDD)D", ordinal = 2))
    private double spacemod$badlands2(NormalNoise n, double x, double y, double z, BlockColumn c, int bx, int bz, int h, LevelHeightAccessor l) {
        return SphereSurface.normal(n, spacemod$circumference, bx, bz, 0.75);
    }

    // frozen ocean icebergs: surface (x1), pillar (x1.28), pillar roof (x1.17), in that order
    @Redirect(method = "frozenOceanExtension", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/synth/NormalNoise;getValue(DDD)D", ordinal = 0))
    private double spacemod$iceberg0(NormalNoise n, double x, double y, double z, int min, Biome biome, BlockColumn c,
                                     BlockPos.MutableBlockPos top, int bx, int bz, int h) {
        return SphereSurface.normal(n, spacemod$circumference, bx, bz, 1.0);
    }

    @Redirect(method = "frozenOceanExtension", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/synth/NormalNoise;getValue(DDD)D", ordinal = 1))
    private double spacemod$iceberg1(NormalNoise n, double x, double y, double z, int min, Biome biome, BlockColumn c,
                                     BlockPos.MutableBlockPos top, int bx, int bz, int h) {
        return SphereSurface.normal(n, spacemod$circumference, bx, bz, 1.28);
    }

    @Redirect(method = "frozenOceanExtension", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/synth/NormalNoise;getValue(DDD)D", ordinal = 2))
    private double spacemod$iceberg2(NormalNoise n, double x, double y, double z, int min, Biome biome, BlockColumn c,
                                     BlockPos.MutableBlockPos top, int bx, int bz, int h) {
        return SphereSurface.normal(n, spacemod$circumference, bx, bz, 1.17);
    }
}
