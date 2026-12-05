package com.spacemod.seam;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

import javax.annotation.Nullable;
import java.util.List;

/**
 * Block data that stores other blocks as offsets from itself: Create's mechanical arm targets
 * ("InteractionPoints"[i]."Pos") and display link target ("TargetOffset"). An offset is only
 * the same in both worlds when nothing turns or jumps in between; past a turned edge (or with
 * the target across the seam or an edge) it has to be recomputed: anchor + offset -> the other
 * world's place -> new offset from the anchor there.
 */
final class RelativeNbt {
    private RelativeNbt() {}

    static boolean has(@Nullable CompoundTag tag) {
        return tag != null && (tag.contains("InteractionPoints", Tag.TAG_LIST) || tag.contains("TargetOffset"));
    }

    /** Real block -> where this player's view draws it, as close to {@code near} as possible. */
    interface Place {
        @Nullable BlockPos map(BlockPos p);
    }

    /** A copy of {@code tag} with every relative position re-expressed from {@code from} to {@code to}; null = unchanged. */
    @Nullable
    static CompoundTag convert(CompoundTag tag, BlockPos fromAnchor, BlockPos toAnchor, Place place) {
        CompoundTag out = null;
        if (tag.contains("InteractionPoints", Tag.TAG_LIST)) {
            ListTag list = tag.getList("InteractionPoints", Tag.TAG_COMPOUND);
            ListTag newList = null;
            for (int i = 0; i < list.size(); i++) {
                CompoundTag point = list.getCompound(i);
                int[] d = offset(point.get("Pos"));
                if (d == null) continue;
                int[] nd = reanchor(d, fromAnchor, toAnchor, place);
                if (nd == null) continue;
                if (newList == null) newList = list.copy();
                CompoundTag np = point.copy();
                np.put("Pos", new IntArrayTag(nd));
                newList.set(i, np);
            }
            if (newList != null) {
                out = tag.copy();
                out.put("InteractionPoints", newList);
            }
        }
        if (tag.contains("TargetOffset")) {
            int[] d = offset(tag.get("TargetOffset"));
            int[] nd = d == null ? null : reanchor(d, fromAnchor, toAnchor, place);
            if (nd != null) {
                if (out == null) out = tag.copy();
                out.put("TargetOffset", new IntArrayTag(nd));
            }
        }
        return out;
    }

    /** NbtUtils.writeBlockPos writes an int array; older data used a compound with X/Y/Z. */
    @Nullable
    private static int[] offset(@Nullable Tag t) {
        if (t instanceof IntArrayTag a && a.size() == 3) return a.getAsIntArray();
        if (t instanceof CompoundTag c && c.contains("X") && c.contains("Y") && c.contains("Z")) {
            return new int[]{c.getInt("X"), c.getInt("Y"), c.getInt("Z")};
        }
        return null;
    }

    @Nullable
    private static int[] reanchor(int[] d, BlockPos from, BlockPos to, Place place) {
        BlockPos target = from.offset(d[0], d[1], d[2]);
        BlockPos mapped = place.map(target);
        if (mapped == null) return null;
        int[] nd = {mapped.getX() - to.getX(), mapped.getY() - to.getY(), mapped.getZ() - to.getZ()};
        return nd[0] == d[0] && nd[1] == d[1] && nd[2] == d[2] ? null : nd;
    }

    // ------------------------------------------------------------------ to the client

    /** Real block -> this player's view: the copy nearest the anchor's drawing (cells), else the anchor's own frame. */
    static Place toClient(PlayerView v, Cell anchorCell, BlockPos clientAnchor) {
        return p -> {
            if (!Seam.foldableZ(p.getZ())) return null;
            List<Cell> cells = v.cellsForBlock(p.getX(), p.getZ());
            BlockPos best = null;
            double bestD = Double.MAX_VALUE;
            for (Cell c : cells) {
                BlockPos q = PacketFolding.clientBlock(v, c, p);
                double dd = q.distSqr(clientAnchor);
                if (dd < bestD) {
                    bestD = dd;
                    best = q;
                }
            }
            return best != null ? best : PacketFolding.clientBlock(v, anchorCell, p);
        };
    }

    /** This player's view -> real. */
    static Place toServer(PlayerView v) {
        return p -> Seam.foldableZ(p.getZ()) ? PacketFolding.realBlock(v, p) : null;
    }
}
