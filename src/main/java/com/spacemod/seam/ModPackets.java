package com.spacemod.seam;

import com.spacemod.SpaceMod;
import com.spacemod.planet.Chart;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Positions in other mods' own packets (Create's wrench value panels, mechanical arm targets,
 * linked controllers, display links, Aeronautics/Simulated controls...): every block position,
 * point and facing a mod sends is converted between the real world and the player's view, like
 * vanilla packets are, so actions hit the right block after an edge or the seam.
 *
 * Packets are walked generically: fields (and lists, nested records and NBT) holding a
 * {@link BlockPos}, {@link Vec3}, JOML vector or {@link Direction}. Only values that are clearly
 * places near the player are converted:
 *  - to the client: a block or point the player's view currently shows (in a loaded view cell);
 *  - from the client: within 96 blocks of where the client says the player is.
 * Small vectors (|x| + |z| <= 32: offsets, directions) are left alone, and so are ship plot
 * coordinates (far out). Facings are turned with the first converted position of the packet.
 * Packets with their own adapter (Sable, the physics staff, punching) are skipped.
 */
public final class ModPackets {
    private ModPackets() {}

    private static final Set<String> SKIP_NAMESPACES = Set.of("minecraft", "neoforge", "c", "spacemod", "sable", "veil", "sablecompanion");
    private static final Set<String> SKIP_CLASSES = Set.of(
            "dev.simulated_team.simulated.network.packets.physics_staff.PhysicsStaffDragPacket",
            "dev.simulated_team.simulated.network.packets.physics_staff.PhysicsStaffActionPacket",
            "dev.simulated_team.simulated.network.packets.physics_staff.PhysicsStaffBeamPacket");
    private static final double NEAR = 96.0;
    private static final int MAX_DEPTH = 4;

    /** Types seen to carry positions (logged once each, to see what got converted). */
    private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();
    /** Classes known to hold nothing we convert (skipped quickly). */
    private static final Set<Class<?>> NOTHING = ConcurrentHashMap.newKeySet();

    // ------------------------------------------------------------------ the two directions

    private interface Way {
        /** Converted block, or null to leave it. */
        @Nullable BlockPos block(BlockPos p);

        /** Converted point, or null to leave it. */
        @Nullable double[] point(double x, double z);

        /** Quarter turns at the first converted position (facings follow it). */
        int turns();
    }

    /** Real -> this player's view. */
    private static final class ToClient implements Way {
        final PlayerView v;
        Integer turns;

        ToClient(PlayerView v) {
            this.v = v;
        }

        public BlockPos block(BlockPos p) {
            if (!Seam.foldableZ(p.getZ())) return null;
            Cell c = v.primaryCell(p.getX() + 0.5, p.getZ() + 0.5);
            if (c == null) return null;
            BlockPos out = PacketFolding.clientBlock(v, c, p);
            if (turns == null) turns = c.toClientTurns();
            return out.equals(p) ? null : out;
        }

        public double[] point(double x, double z) {
            if (!Seam.foldableZ(z) || Math.abs(x) + Math.abs(z) <= 32) return null;
            Cell c = v.primaryCell(x, z);
            if (c == null) return null;
            double cx = c.clientX(v.atlas, x, z), cz = c.clientZ(v.atlas, x, z);
            if (turns == null) turns = c.toClientTurns();
            return cx == x && cz == z ? null : new double[]{cx, cz};
        }

        public int turns() {
            return turns == null ? 0 : turns;
        }
    }

    /** This player's view -> real. */
    private static final class ToServer implements Way {
        final PlayerView v;
        Integer turns;

        ToServer(PlayerView v) {
            this.v = v;
        }

        private boolean near(double x, double z) {
            return Seam.foldableZ(z) && Math.abs(x - v.clientX) <= NEAR && Math.abs(z - v.clientZ) <= NEAR;
        }

        public BlockPos block(BlockPos p) {
            if (!near(p.getX() + 0.5, p.getZ() + 0.5)) return null;
            BlockPos out = PacketFolding.realBlock(v, p);
            if (turns == null) turns = v.chart.placePoint(p.getX() + 0.5, p.getZ() + 0.5).clientToHome().r;
            return out.equals(p) ? null : out;
        }

        public double[] point(double x, double z) {
            if (Math.abs(x) + Math.abs(z) <= 32 || !near(x, z)) return null;
            PacketFolding.Real r = PacketFolding.real(v, x, z);
            if (turns == null) turns = r.turns();
            return r.x() == x && r.z() == z ? null : new double[]{r.x(), r.z()};
        }

        public int turns() {
            return turns == null ? 0 : turns;
        }
    }

    // ------------------------------------------------------------------ entry points

    /** A mod payload going to this player, in their view (the same object if nothing changes). */
    public static CustomPacketPayload toClient(ServerPlayer player, PlayerView v, CustomPacketPayload p) {
        if (skip(p)) return p;
        return convert(p, new ToClient(v));
    }

    /** A mod payload from this player, in the real world (the same object if nothing changes). */
    public static CustomPacketPayload toServer(ServerPlayer player, CustomPacketPayload p) {
        if (p.getClass().getName().equals("dev.ryanhcode.sable.network.packets.tcp.ServerboundGizmoMoveSubLevelPacket")) {
            return gizmo(player, p);
        }
        if (skip(p)) return p;
        PlayerView v = Seam.existingView(player);
        if (v == null) return p;
        if (p.getClass().getName().equals("com.simibubi.create.content.kinetics.mechanicalArm.ArmPlacementPacket")) {
            return armTargets(v, p);
        }
        return convert(p, new ToServer(v));
    }

    /**
     * Sable's admin gizmo: ServerboundGizmoMoveSubLevelPacket(UUID subLevel, Vector3d position)
     * moves a ship to a world position given in the player's view: put it in the ship's frame.
     */
    private static CustomPacketPayload gizmo(ServerPlayer player, CustomPacketPayload p) {
        try {
            Class<?> c = p.getClass();
            java.util.UUID ship = (java.util.UUID) c.getMethod("subLevel").invoke(p);
            org.joml.Vector3dc pos = (org.joml.Vector3dc) c.getMethod("position").invoke(p);
            org.joml.Vector3d real = com.spacemod.compat.SableAdapter.staffPoint(player, ship, pos);
            if (real == null) return p;
            if (LOGGED.add(c.getName())) SpaceMod.LOGGER.info("[spacemod seam] converting Sable gizmo moves to the ship's frame");
            Constructor<?> ctor = c.getDeclaredConstructor(java.util.UUID.class, org.joml.Vector3d.class);
            ctor.setAccessible(true);
            return (CustomPacketPayload) ctor.newInstance(ship, real);
        } catch (ReflectiveOperationException | RuntimeException e) {
            PacketCopy.warnOnce("mod packet " + p.getClass().getName(), e);
            return p;
        }
    }

    /**
     * Create's mechanical arm: ArmPlacementPacket(ListTag tag, BlockPos pos) carries the targets
     * as offsets from the arm. The arm and every target go to their real places, and the offsets
     * are recomputed there (a target past a turned edge or the seam moves differently from the arm).
     */
    private static CustomPacketPayload armTargets(PlayerView v, CustomPacketPayload p) {
        try {
            Class<?> c = p.getClass();
            ListTag tag = (ListTag) c.getMethod("tag").invoke(p);
            BlockPos clientArm = (BlockPos) c.getMethod("pos").invoke(p);
            if (!Seam.foldableZ(clientArm.getZ())) return p;
            BlockPos realArm = PacketFolding.realBlock(v, clientArm);
            CompoundTag wrapper = new CompoundTag();
            wrapper.put("InteractionPoints", tag);
            CompoundTag converted = RelativeNbt.convert(wrapper, clientArm, realArm, RelativeNbt.toServer(v));
            ListTag newTag = converted == null ? tag : converted.getList("InteractionPoints", Tag.TAG_COMPOUND);
            if (newTag == tag && realArm.equals(clientArm)) return p;
            if (LOGGED.add(c.getName())) {
                SpaceMod.LOGGER.info("[spacemod seam] converting mechanical arm targets (arm {} -> {})", clientArm, realArm);
            }
            Constructor<?> ctor = c.getDeclaredConstructor(ListTag.class, BlockPos.class);
            ctor.setAccessible(true);
            return (CustomPacketPayload) ctor.newInstance(newTag, realArm);
        } catch (ReflectiveOperationException | RuntimeException e) {
            PacketCopy.warnOnce("mod packet " + p.getClass().getName(), e);
            return convert(p, new ToServer(v));
        }
    }

    private static boolean skip(CustomPacketPayload p) {
        if (SKIP_CLASSES.contains(p.getClass().getName()) || NOTHING.contains(p.getClass())) return true;
        try {
            return SKIP_NAMESPACES.contains(p.type().id().getNamespace());
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static CustomPacketPayload convert(CustomPacketPayload p, Way way) {
        try {
            // first the positions (so facings know the turn), then facings
            Object out = walk(p, way, 0, false);
            if (way.turns() != 0) out = walk(out, way, 0, true);
            if (out != p && LOGGED.add(p.getClass().getName())) {
                SpaceMod.LOGGER.info("[spacemod seam] converting positions in mod packet {} ({})", p.type().id(),
                        way instanceof ToClient ? "to the client's view" : "from the client's view");
            }
            return (CustomPacketPayload) out;
        } catch (RuntimeException | ReflectiveOperationException | LinkageError e) {
            PacketCopy.warnOnce("mod packet " + p.getClass().getName(), e);
            NOTHING.add(p.getClass()); // don't try again
            return p;
        }
    }

    // ------------------------------------------------------------------ walking values

    /** The value converted (a new object if anything inside changed), or the same object. */
    private static Object walk(Object value, Way way, int depth, boolean facings) throws ReflectiveOperationException {
        if (value == null) return null;
        if (value instanceof BlockPos p) {
            if (facings) return value;
            BlockPos b = way.block(p);
            return b == null ? value : b;
        }
        if (value instanceof Vec3 v) {
            if (facings) return value;
            double[] q = way.point(v.x, v.z);
            return q == null ? value : new Vec3(q[0], v.y, q[1]);
        }
        if (value instanceof org.joml.Vector3dc v) {
            if (facings) return value;
            double[] q = way.point(v.x(), v.z());
            return q == null ? value : new org.joml.Vector3d(q[0], v.y(), q[1]);
        }
        if (value instanceof Direction d) {
            if (!facings || d.getAxis().isVertical()) return value;
            return ChunkRotation.rotate(d, way.turns());
        }
        if (value instanceof Tag tag) {
            if (facings) return value;
            Tag t = walkTag(tag, way, depth);
            return t == null ? value : t;
        }
        if (depth >= MAX_DEPTH) return value;
        if (value instanceof List<?> list) return walkCollection(list, new ArrayList<>(list.size()), way, depth, facings);
        if (value instanceof Set<?> set) return walkCollection(set, new LinkedHashSet<>(), way, depth, facings);
        if (value instanceof Collection<?> || value instanceof Map<?, ?> || value.getClass().isArray()) return value;
        if (worthWalking(value.getClass(), depth)) return walkObject(value, way, depth, facings);
        return value;
    }

    private static <C extends Collection<Object>> Object walkCollection(Collection<?> in, C out, Way way, int depth, boolean facings)
            throws ReflectiveOperationException {
        boolean changed = false;
        for (Object o : in) {
            Object w = walk(o, way, depth + 1, facings);
            changed |= w != o;
            out.add(w);
        }
        return changed ? out : in;
    }

    /** The packet itself, records, and plain data classes from mods (not game, library or JDK objects). */
    private static boolean worthWalking(Class<?> c, int depth) {
        if (depth == 0) return true;
        if (NOTHING.contains(c) || c.isEnum() || c.isPrimitive()) return false;
        String n = c.getName();
        if (n.startsWith("java.") || n.startsWith("net.minecraft.") || n.startsWith("com.mojang.")
                || n.startsWith("it.unimi.") || n.startsWith("org.joml.") || n.startsWith("com.google.")
                || n.startsWith("io.netty.") || n.startsWith("net.neoforged.")) return false;
        return c.isRecord();
    }

    private static Object walkObject(Object obj, Way way, int depth, boolean facings) throws ReflectiveOperationException {
        Class<?> c = obj.getClass();
        if (c.isRecord()) {
            RecordComponent[] comps = c.getRecordComponents();
            Object[] vals = new Object[comps.length];
            boolean changed = false;
            for (int i = 0; i < comps.length; i++) {
                var acc = comps[i].getAccessor();
                acc.setAccessible(true);
                Object v = acc.invoke(obj);
                Object w = walk(v, way, depth + 1, facings);
                changed |= w != v;
                vals[i] = w;
            }
            if (!changed) return obj;
            Class<?>[] types = new Class<?>[comps.length];
            for (int i = 0; i < comps.length; i++) types[i] = comps[i].getType();
            Constructor<?> ctor = c.getDeclaredConstructor(types);
            ctor.setAccessible(true);
            return ctor.newInstance(vals);
        }
        if (c.isEnum() || c.getName().startsWith("java.")) return obj;
        Map<String, Object> changes = new LinkedHashMap<>();
        for (Class<?> k = c; k != null && k != Object.class && !k.getName().startsWith("java."); k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive() || changes.containsKey(f.getName())) continue;
                Object v = PacketCopy.get(obj, f.getName());
                Object w = walk(v, way, depth + 1, facings);
                if (w != v) changes.put(f.getName(), w);
            }
        }
        if (changes.isEmpty()) return obj;
        Object[] pairs = new Object[changes.size() * 2];
        int i = 0;
        for (Map.Entry<String, Object> e : changes.entrySet()) {
            pairs[i++] = e.getKey();
            pairs[i++] = e.getValue();
        }
        return PacketCopy.copyWith(obj, pairs);
    }

    /** NBT: block positions written by NbtUtils.writeBlockPos are int arrays of 3. Null = unchanged. */
    @Nullable
    private static Tag walkTag(Tag tag, Way way, int depth) {
        if (depth > 8) return null;
        if (tag instanceof IntArrayTag arr && arr.size() == 3) {
            int[] a = arr.getAsIntArray();
            BlockPos b = way.block(new BlockPos(a[0], a[1], a[2]));
            return b == null ? null : new IntArrayTag(new int[]{b.getX(), b.getY(), b.getZ()});
        }
        if (tag instanceof CompoundTag ct) {
            CompoundTag out = null;
            for (String key : ct.getAllKeys()) {
                Tag t = walkTag(ct.get(key), way, depth + 1);
                if (t != null) {
                    if (out == null) out = ct.copy();
                    out.put(key, t);
                }
            }
            return out;
        }
        if (tag instanceof ListTag lt) {
            ListTag out = null;
            for (int i = 0; i < lt.size(); i++) {
                Tag t = walkTag(lt.get(i), way, depth + 1);
                if (t != null) {
                    if (out == null) out = lt.copy();
                    out.set(i, t);
                }
            }
            return out;
        }
        return null;
    }
}
