package com.spacemod.client.corner;

import com.spacemod.planet.CornerFan;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.List;

/**
 * The block or entity under the crosshair, when the crosshair ray passes over land drawn turned
 * around a corner (see CornerFan). The ray is straight on screen; each point along it is mapped
 * back to the client point drawn there, and the first block shape or entity box containing it is
 * the hit. Off the turned land the vanilla result is kept unchanged.
 */
public final class CornerPick {
    private CornerPick() {}

    private static final double STEP = 0.02;
    private static long lastLog;

    public static HitResult pick(Entity viewer, double blockRange, double entityRange, float partialTick, HitResult vanilla) {
        Vec3 eye = viewer.getEyePosition(partialTick);
        CornerFan.View v = CornerRender.currentView(eye.x, eye.z);
        if (v == null) return vanilla;
        CornerFan fan = CornerRender.fan;
        Vec3 dir = viewer.getViewVector(partialTick);
        double range = Math.max(blockRange, entityRange);
        // Unchanged unless some of the ray is drawn turned
        boolean turned = false;
        for (int i = 0; i <= 32 && !turned; i++) {
            double t = range * i / 32.0;
            double[] c = fan.unwarp(v, eye.x + dir.x * t, eye.z + dir.z * t);
            turned = Math.abs(c[0] - (eye.x + dir.x * t)) > 1e-6 || Math.abs(c[1] - (eye.z + dir.z * t)) > 1e-6;
        }
        if (!turned) return vanilla;

        Level level = viewer.level();
        CollisionContext ctx = CollisionContext.of(viewer);
        List<Entity> entities = level.getEntities(viewer, viewer.getBoundingBox().inflate(range + 2.0),
                e -> !e.isSpectator() && e.isPickable());
        Vec3 prev = null;
        for (double t = 0; t <= range; t += STEP) {
            double sx = eye.x + dir.x * t, sy = eye.y + dir.y * t, sz = eye.z + dir.z * t;
            double[] c = fan.unwarp(v, sx, sz);
            Vec3 here = new Vec3(c[0], sy, c[1]);
            if (t <= entityRange) {
                for (Entity e : entities) {
                    AABB box = e.getBoundingBox().inflate(e.getPickRadius());
                    if (box.contains(here)) return new EntityHitResult(e, here);
                }
            }
            if (t <= blockRange) {
                BlockPos pos = BlockPos.containing(here);
                BlockState state = level.getBlockState(pos);
                if (!state.isAir()) {
                    VoxelShape shape = state.getShape(level, pos, ctx);
                    Vec3 local = here.subtract(pos.getX(), pos.getY(), pos.getZ());
                    for (AABB box : shape.toAabbs()) {
                        if (box.contains(local)) {
                            Direction face = entryFace(box, prev == null ? local.subtract(dir) : prev.subtract(pos.getX(), pos.getY(), pos.getZ()), local);
                            return new BlockHitResult(here, face, pos, false);
                        }
                    }
                }
            }
            prev = here;
        }
        if (System.currentTimeMillis() - lastLog > 2000 && !entities.isEmpty()) {
            lastLog = System.currentTimeMillis();
            com.spacemod.SpaceMod.LOGGER.debug("[spacemod corners] bent pick found nothing; {} entities nearby", entities.size());
        }
        Vec3 end = eye.add(dir.scale(range));
        double[] c = fan.unwarp(v, end.x, end.z);
        Vec3 endClient = new Vec3(c[0], end.y, c[1]);
        return BlockHitResult.miss(endClient, Direction.getNearest(dir.x, dir.y, dir.z), BlockPos.containing(endClient));
    }

    /** The face of {@code box} the step from {@code before} (outside) to {@code after} (inside) went through. */
    private static Direction entryFace(AABB box, Vec3 before, Vec3 after) {
        double best = -1;
        Direction face = Direction.UP;
        double[] out = {box.minX - before.x, before.x - box.maxX, box.minY - before.y, before.y - box.maxY, box.minZ - before.z, before.z - box.maxZ};
        Direction[] dirs = {Direction.WEST, Direction.EAST, Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH};
        for (int i = 0; i < 6; i++) {
            if (out[i] > best) {
                best = out[i];
                face = dirs[i];
            }
        }
        return face;
    }
}
