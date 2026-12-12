package com.spacemod.seam;

import com.spacemod.planet.Chart;
import com.spacemod.planet.RigidMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.RelativeMovement;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Rewrites positions between the real world and one player's flat view of it (their chart).
 *
 * Outbound: every real position is drawn where the player's chart shows it: shifted and, across
 * a turned cube edge, turned (positions, block states, directions, yaw, velocities, chunk
 * contents, light). A real block shown twice near a cube corner gets every update in both
 * places. Entities are drawn once, in the copy reached through the fewest edges.
 *
 * Inbound: positions the client sends are mapped back to the one real place they show.
 *
 * Mod packets: Sable ships have their own adapter ({@link com.spacemod.compat.SableAdapter});
 * positions in other mods' packets are converted generically ({@link ModPackets}).
 */
public final class PacketFolding {

    private PacketFolding() {}

    private static final ThreadLocal<Boolean> BYPASS = ThreadLocal.withInitial(() -> false);

    public static boolean bypassing() {
        return BYPASS.get();
    }

    /** Sends a packet already in client coordinates (not rewritten again). */
    public static void sendRaw(ServerPlayer player, Packet<?> packet) {
        sendBypass(player.connection, packet, null);
    }

    public static void sendBypass(ServerCommonPacketListenerImpl listener, Packet<?> packet, @Nullable PacketSendListener l) {
        boolean was = BYPASS.get();
        BYPASS.set(true);
        try {
            listener.send(packet, l);
        } finally {
            BYPASS.set(was);
        }
    }

    // ================================================================== outbound

    /** The packet as this player should see it; null = don't send. */
    @Nullable
    public static Packet<?> toClient(ServerPlayer player, Packet<?> packet) {
        PlayerView v = Seam.view(player);
        if (v == null) return packet;
        try {
            return rewrite(player, v, packet);
        } catch (RuntimeException e) {
            PacketCopy.warnOnce(packet.getClass().getSimpleName(), e);
            return packet;
        }
    }

    private static int turns(Cell c) {
        return c.toClientTurns();
    }

    /** The player's own frame: used for things outside their view (far teleports, knockback). */
    private static Cell ownCell(PlayerView v) {
        if (v.current != null) {
            Cell c = v.current.cells().get(v.clientChunk());
            if (c != null) return c;
        }
        Chart.Placement p = v.chart.placePoint(v.clientX, v.clientZ);
        RigidMap m = p.clientToHome();
        int ccx = Math.floorDiv((int) Math.floor(v.clientX), 16), ccz = Math.floorDiv((int) Math.floor(v.clientZ), 16);
        return new Cell(ChunkPos.asLong(ccx, ccz), v.atlas.toCanonicalChunkX(m.chunkX(ccx, ccz)), m.chunkZ(ccx, ccz),
                p.face(), m, m.inverse(), p.crossings());
    }

    static Cell cellOrOwn(PlayerView v, double x, double z) {
        Cell c = v.primaryCell(x, z);
        if (c != null) return c;
        // Not in the current layout (e.g. sent while the layout is being rebuilt): work out where
        // the view draws this real point (nearest copy) instead of using the player's own frame,
        // which put such entities far off, often in the face-less quadrant behind a corner.
        Cell drawn = drawnCell(v, x, z);
        return drawn != null ? drawn : ownCell(v);
    }

    @javax.annotation.Nullable
    private static Cell drawnCell(PlayerView v, double x, double z) {
        com.spacemod.planet.CubeSphere.Face f = v.atlas.sphere().faceAt(x, z);
        if (f == null) return null;
        RigidMap m = com.spacemod.planet.Frames.realToClient(v.chart, x, z, v.clientX, v.clientZ);
        if (m == null) return null;
        double hx = v.atlas.toHomeX(f, x);
        RigidMap homeToClient = m.after(RigidMap.translation(Math.round(x - hx), 0));
        double cx = homeToClient.x(hx, z), cz = homeToClient.z(hx, z);
        long clientChunk = ChunkPos.asLong(Math.floorDiv((int) Math.floor(cx), 16), Math.floorDiv((int) Math.floor(cz), 16));
        return new Cell(clientChunk, Math.floorDiv((int) Math.floor(x), 16), Math.floorDiv((int) Math.floor(z), 16),
                f, homeToClient.inverse(), homeToClient, 1);
    }

    static BlockPos clientBlock(PlayerView v, Cell c, BlockPos pos) {
        return new BlockPos(c.clientBlockX(v.atlas, pos.getX(), pos.getZ()), pos.getY(), c.clientBlockZ(v.atlas, pos.getX(), pos.getZ()));
    }

    private static byte turnByte(byte b, int q) {
        return (byte) (b + 64 * q);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Nullable
    private static Packet<?> many(List<Packet<?>> out) {
        if (out.isEmpty()) return null;
        if (out.size() == 1) return out.get(0);
        return new ClientboundBundlePacket((List) out);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Nullable
    private static Packet<?> rewrite(ServerPlayer player, PlayerView v, Packet<?> p) {
        if (p instanceof ClientboundBundlePacket bundle) {
            List<Packet<?>> out = new ArrayList<>();
            boolean changed = false;
            for (Packet<?> sub : bundle.subPackets()) {
                Packet<?> r = rewrite(player, v, sub);
                changed |= r != sub;
                if (r instanceof ClientboundBundlePacket inner) {
                    for (Packet<?> q : inner.subPackets()) out.add(q);
                } else if (r != null) {
                    out.add(r);
                }
            }
            if (!changed) return p;
            return out.isEmpty() ? null : new ClientboundBundlePacket((List) out);
        }

        // ---------------------------------------------------------- mod adapters
        if (p instanceof net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket cp) {
            if (cp.payload() instanceof net.neoforged.neoforge.network.payload.AdvancedOpenScreenPayload open) {
                var turned = openScreen(player, v, open);
                return turned == open ? p : new net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket(turned);
            }
            var payload = com.spacemod.compat.SableAdapter.rewrite(player, v, cp.payload());
            if (payload == cp.payload()) payload = ModPackets.toClient(player, v, payload); // other mods' positions
            return payload == cp.payload() ? p : new net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket(payload);
        }

        // ---------------------------------------------------------- chunks & light
        if (p instanceof ClientboundLevelChunkWithLightPacket chunk) {
            if (!Seam.foldableZ(chunk.getZ() * 16.0)) return p;
            if (v.current == null) return p;
            List<Packet<?>> out = new ArrayList<>();
            LevelChunk src = null;
            boolean extraOnly = v.sendingCopies.remove(ChunkPos.asLong(chunk.getX(), chunk.getZ()));
            for (Cell c : v.current.cellsFor(chunk.getX(), chunk.getZ())) {
                if (extraOnly && !v.extraCopies.contains(c.clientChunk())) {
                    v.copiesSkipped++;
                    continue;
                }
                if (turns(c) != 0 && src == null) {
                    src = v.level.getChunkSource().getChunkNow(chunk.getX(), chunk.getZ());
                    if (src == null) continue;
                }
                var replacement = relativeBlockData(v, c, chunk, ChunkRotation.chunk(chunk, src, turns(c), c.clientChunkX(), c.clientChunkZ()));
                // The bundle is handled as one client task, including the light reset.
                if (v.swaps.replace(c.clientChunk()))
                    out.add(new ClientboundForgetLevelChunkPacket(new ChunkPos(c.clientChunk())));
                out.add(replacement);
                v.extraCopies.remove(c.clientChunk());
            }
            return many(out);
        }
        if (p instanceof ClientboundForgetLevelChunkPacket forget) {
            // Forgets are sent by ChunkMapMixin in client coordinates; vanilla's are redundant.
            return Seam.foldableZ(forget.pos().z * 16.0) ? null : p;
        }
        if (p instanceof ClientboundSetChunkCacheCenterPacket) {
            return null; // sent by ChunkMapMixin in client coordinates
        }
        if (p instanceof ClientboundLightUpdatePacket light) {
            if (!Seam.foldableZ(light.getZ() * 16.0) || v.current == null) return p;
            List<Packet<?>> out = new ArrayList<>();
            for (Cell c : v.current.cellsFor(light.getX(), light.getZ())) {
                if (v.swaps.waiting(c.clientChunk())) continue;
                out.add(PacketCopy.copyWith(light, "x", c.clientChunkX(), "z", c.clientChunkZ(),
                        "lightData", ChunkRotation.light(light.getLightData(), turns(c))));
            }
            return many(out);
        }

        // ---------------------------------------------------------- blocks (sent to every copy)
        if (p instanceof ClientboundBlockUpdatePacket u) {
            if (!Seam.foldableZ(u.getPos().getZ())) return p;
            List<Packet<?>> out = new ArrayList<>();
            for (Cell c : v.cellsForBlock(u.getPos().getX(), u.getPos().getZ())) {
                if (v.swaps.waiting(c.clientChunk())) continue;
                out.add(new ClientboundBlockUpdatePacket(clientBlock(v, c, u.getPos()),
                        u.getBlockState().rotate(ChunkRotation.rotation(turns(c)))));
            }
            return many(out);
        }
        if (p instanceof ClientboundSectionBlocksUpdatePacket s) {
            SectionPos sp = (SectionPos) PacketCopy.get(p, "sectionPos");
            if (!Seam.foldableZ(sp.minBlockZ()) || v.current == null) return p;
            short[] pos = (short[]) PacketCopy.get(p, "positions");
            BlockState[] states = (BlockState[]) PacketCopy.get(p, "states");
            List<Packet<?>> out = new ArrayList<>();
            for (Cell c : v.current.cellsFor(sp.x(), sp.z())) {
                if (v.swaps.waiting(c.clientChunk())) continue;
                int q = turns(c);
                out.add(PacketCopy.copyWith(p,
                        "sectionPos", SectionPos.of(c.clientChunkX(), sp.y(), c.clientChunkZ()),
                        "positions", ChunkRotation.sectionPositions(pos, q),
                        "states", ChunkRotation.states(states, q)));
            }
            return many(out);
        }
        if (p instanceof ClientboundBlockEntityDataPacket be) {
            if (!Seam.foldableZ(be.getPos().getZ())) return p;
            List<Packet<?>> out = new ArrayList<>();
            for (Cell c : v.cellsForBlock(be.getPos().getX(), be.getPos().getZ())) {
                if (v.swaps.waiting(c.clientChunk())) continue;
                BlockPos cpos = clientBlock(v, c, be.getPos());
                net.minecraft.nbt.CompoundTag tag = be.getTag();
                net.minecraft.nbt.CompoundTag rel = RelativeNbt.has(tag)
                        ? RelativeNbt.convert(tag, be.getPos(), cpos, RelativeNbt.toClient(v, c, cpos)) : null;
                out.add(rel == null ? PacketCopy.copyWith(p, "pos", cpos) : PacketCopy.copyWith(p, "pos", cpos, "tag", rel));
            }
            return many(out);
        }
        if (p instanceof ClientboundBlockDestructionPacket d) {
            if (!Seam.foldableZ(d.getPos().getZ())) return p;
            List<Packet<?>> out = new ArrayList<>();
            for (Cell c : v.cellsForBlock(d.getPos().getX(), d.getPos().getZ())) {
                if (v.swaps.waiting(c.clientChunk())) continue;
                out.add(new ClientboundBlockDestructionPacket(d.getId(), clientBlock(v, c, d.getPos()), d.getProgress()));
            }
            return many(out);
        }
        if (p instanceof ClientboundBlockEventPacket ev) {
            if (!Seam.foldableZ(ev.getPos().getZ())) return p;
            List<Packet<?>> out = new ArrayList<>();
            for (Cell c : v.cellsForBlock(ev.getPos().getX(), ev.getPos().getZ())) {
                if (v.swaps.waiting(c.clientChunk())) continue;
                int b1 = ev.getB1();
                if (ev.getBlock() instanceof PistonBaseBlock) {
                    b1 = ChunkRotation.rotate(Direction.from3DDataValue(b1), turns(c)).get3DDataValue();
                }
                out.add(new ClientboundBlockEventPacket(clientBlock(v, c, ev.getPos()), ev.getBlock(), ev.getB0(), b1));
            }
            return many(out);
        }

        // ---------------------------------------------------------- effects (drawn once)
        if (p instanceof ClientboundLevelEventPacket ev) {
            if (!Seam.foldableZ(ev.getPos().getZ())) return p;
            Cell c = v.primaryCell(ev.getPos().getX() + 0.5, ev.getPos().getZ() + 0.5);
            if (c == null) return ev.isGlobalEvent() ? p : null;
            int data = ev.getData();
            if (ev.getType() == 2000) { // dispenser smoke: data is a direction
                data = ChunkRotation.rotate(Direction.from3DDataValue(data), turns(c)).get3DDataValue();
            }
            return new ClientboundLevelEventPacket(ev.getType(), clientBlock(v, c, ev.getPos()), data, ev.isGlobalEvent());
        }
        if (p instanceof ClientboundSoundPacket sound) {
            if (!Seam.foldableZ(sound.getZ())) return p;
            Cell c = v.primaryCell(sound.getX(), sound.getZ());
            if (c == null) return null;
            double x = c.clientX(v.atlas, sound.getX(), sound.getZ()), z = c.clientZ(v.atlas, sound.getX(), sound.getZ());
            return PacketCopy.copyWith(p, "x", (int) Math.round(x * 8.0), "z", (int) Math.round(z * 8.0));
        }
        if (p instanceof ClientboundLevelParticlesPacket pa) {
            if (!Seam.foldableZ(pa.getZ())) return p;
            Cell c = v.primaryCell(pa.getX(), pa.getZ());
            if (c == null) return null;
            boolean swap = (turns(c) & 1) == 1;
            return PacketCopy.copyWith(p, "x", c.clientX(v.atlas, pa.getX(), pa.getZ()), "z", c.clientZ(v.atlas, pa.getX(), pa.getZ()),
                    "xDist", swap ? pa.getZDist() : pa.getXDist(), "zDist", swap ? pa.getXDist() : pa.getZDist());
        }
        if (p instanceof ClientboundExplodePacket boom) {
            if (!Seam.foldableZ(boom.getZ())) return p;
            Cell c = cellOrOwn(v, boom.getX(), boom.getZ());
            List<BlockPos> blown = new ArrayList<>(boom.getToBlow().size());
            for (BlockPos b : boom.getToBlow()) {
                Cell bc = v.primaryCell(b.getX() + 0.5, b.getZ() + 0.5);
                if (bc != null) blown.add(clientBlock(v, bc, b));
            }
            RigidMap m = c.homeToClient();
            return PacketCopy.copyWith(p, "x", c.clientX(v.atlas, boom.getX(), boom.getZ()), "z", c.clientZ(v.atlas, boom.getX(), boom.getZ()),
                    "toBlow", blown,
                    "knockbackX", (float) m.dx(boom.getKnockbackX(), boom.getKnockbackZ()),
                    "knockbackZ", (float) m.dz(boom.getKnockbackX(), boom.getKnockbackZ()));
        }
        if (p instanceof ClientboundOpenSignEditorPacket sign) {
            if (!Seam.foldableZ(sign.getPos().getZ())) return p;
            Cell c = cellOrOwn(v, sign.getPos().getX() + 0.5, sign.getPos().getZ() + 0.5);
            return PacketCopy.copyWith(p, "pos", clientBlock(v, c, sign.getPos()));
        }
        if (p instanceof ClientboundSetDefaultSpawnPositionPacket spawn) {
            if (!Seam.foldableZ(spawn.getPos().getZ())) return p;
            Cell c = cellOrOwn(v, spawn.getPos().getX() + 0.5, spawn.getPos().getZ() + 0.5);
            return new ClientboundSetDefaultSpawnPositionPacket(clientBlock(v, c, spawn.getPos()), spawn.getAngle() + 90.0F * turns(c));
        }
        if (p instanceof ClientboundPlayerLookAtPacket look) {
            double x = (Double) PacketCopy.get(p, "x"), z = (Double) PacketCopy.get(p, "z");
            if (!Seam.foldableZ(z)) return p;
            Cell c = cellOrOwn(v, x, z);
            return PacketCopy.copyWith(p, "x", c.clientX(v.atlas, x, z), "z", c.clientZ(v.atlas, x, z));
        }

        // ---------------------------------------------------------- entities (drawn once)
        if (p instanceof ClientboundAddEntityPacket add) {
            if (!Seam.foldableZ(add.getZ())) return p;
            // Vanilla's add packet carries the position last sent to anyone, not where the entity
            // is: right after an edge crossing that is its old spot in the unused area, which the
            // view can't place. Use where it is now (the next update then teleports, the old base
            // being far away).
            double ax = add.getX(), az = add.getZ();
            Entity ae = v.level.getEntity(add.getId());
            if (ae != null && v.primaryCell(ax, az) == null && Seam.foldableZ(ae.getZ())) {
                ax = ae.getX();
                az = ae.getZ();
            }
            Cell c = cellOrOwn(v, ax, az);
            int q = turns(c);
            if (ae != null) checkGap(v, ae, c, "add");
            v.entityMaps.put(add.getId(), frameKey(c));
            RigidMap m = c.homeToClient();
            int xa = (Integer) PacketCopy.get(p, "xa"), za = (Integer) PacketCopy.get(p, "za");
            int data = add.getData();
            EntityType<?> type = add.getType();
            if (q != 0 && (type == EntityType.ITEM_FRAME || type == EntityType.GLOW_ITEM_FRAME || type == EntityType.PAINTING)) {
                data = ChunkRotation.rotate(Direction.from3DDataValue(data), q).get3DDataValue();
            }
            return PacketCopy.copyWith(p, "x", c.clientX(v.atlas, ax, az), "z", c.clientZ(v.atlas, ax, az),
                    "xa", (int) Math.round(m.dx(xa, za)), "za", (int) Math.round(m.dz(xa, za)),
                    "yRot", turnByte((Byte) PacketCopy.get(p, "yRot"), q), "yHeadRot", turnByte((Byte) PacketCopy.get(p, "yHeadRot"), q),
                    "data", data);
        }
        if (p instanceof ClientboundTeleportEntityPacket tp) {
            if (!Seam.foldableZ(tp.getZ())) return p;
            return teleport(v, tp);
        }
        if (p instanceof ClientboundMoveEntityPacket move) {
            int id = (Integer) PacketCopy.get(p, "entityId");
            Entity e = v.level.getEntity(id);
            if (e == null || !Seam.foldableZ(e.getZ())) return p;
            Cell c = cellOrOwn(v, e.getX(), e.getZ());
            Object key = frameKey(c);
            boolean hasPos = (Boolean) PacketCopy.get(p, "hasPos");
            if (v.primaryCell(e.getX(), e.getZ()) == null) traceEntity(e, "move: not in the player's view, drawn in their own frame");
            checkGap(v, e, c, "move");
            if (hasPos && !key.equals(v.entityMaps.get(id))) {
                // The entity moved into a differently placed copy (seam, edge, corner): a relative
                // move would be wrong, send where it is now.
                traceEntity(e, "move: changed copy (" + v.entityMaps.get(id) + " -> " + key + "), sent as a teleport");
                return teleport(v, new ClientboundTeleportEntityPacket(e));
            }
            int q = turns(c);
            if (q == 0) return p;
            RigidMap m = c.homeToClient();
            short xa = (Short) PacketCopy.get(p, "xa"), za = (Short) PacketCopy.get(p, "za");
            return PacketCopy.copyWith(p, "xa", (short) Math.round(m.dx(xa, za)), "za", (short) Math.round(m.dz(xa, za)),
                    "yRot", turnByte((Byte) PacketCopy.get(p, "yRot"), q));
        }
        if (p instanceof ClientboundRotateHeadPacket head) {
            Entity e = v.level.getEntity((Integer) PacketCopy.get(p, "entityId"));
            if (e == null || !Seam.foldableZ(e.getZ())) return p;
            int q = turns(cellOrOwn(v, e.getX(), e.getZ()));
            return q == 0 ? p : PacketCopy.copyWith(p, "yHeadRot", turnByte(head.getYHeadRot(), q));
        }
        if (p instanceof ClientboundSetEntityMotionPacket motion) {
            Entity e = v.level.getEntity(motion.getId());
            if (e == null || !Seam.foldableZ(e.getZ())) return p;
            Cell c = e == player ? ownCell(v) : cellOrOwn(v, e.getX(), e.getZ());
            if (turns(c) == 0) return p;
            RigidMap m = c.homeToClient();
            int xa = (Integer) PacketCopy.get(p, "xa"), za = (Integer) PacketCopy.get(p, "za");
            return PacketCopy.copyWith(p, "xa", (int) Math.round(m.dx(xa, za)), "za", (int) Math.round(m.dz(xa, za)));
        }
        if (p instanceof ClientboundRemoveEntitiesPacket rm) {
            for (int id : rm.getEntityIds()) v.entityMaps.remove(id);
            return p;
        }
        if (p instanceof ClientboundAddExperienceOrbPacket orb) {
            if (!Seam.foldableZ(orb.getZ())) return p;
            Cell c = cellOrOwn(v, orb.getX(), orb.getZ());
            v.entityMaps.put(orb.getId(), frameKey(c));
            return PacketCopy.copyWith(p, "x", c.clientX(v.atlas, orb.getX(), orb.getZ()), "z", c.clientZ(v.atlas, orb.getX(), orb.getZ()));
        }

        // ---------------------------------------------------------- the player themselves
        if (p instanceof ClientboundMoveVehiclePacket veh) {
            if (!Seam.foldableZ(veh.getZ())) return p;
            Cell c = cellOrOwn(v, veh.getX(), veh.getZ());
            double x = c.clientX(v.atlas, veh.getX(), veh.getZ()), z = c.clientZ(v.atlas, veh.getX(), veh.getZ());
            v.vehicleClientX = x;
            v.vehicleClientZ = z;
            return PacketCopy.copyWith(p, "x", x, "z", z, "yRot", veh.getYRot() + 90.0F * turns(c));
        }
        if (p instanceof ClientboundPlayerPositionPacket pos) {
            return playerPosition(player, v, pos);
        }
        return p;
    }

    private static Object frameKey(Cell c) {
        return List.of(c.face(), c.homeToClient());
    }

    /**
     * After the player's view changed: every entity they know whose copy (frame) is now different
     * gets its position re-sent in the new layout. Without this an entity that doesn't move keeps
     * its place in the old layout, which can now be the face-less quadrant or a re-sent chunk.
     */
    public static void refreshEntities(ServerPlayer player, PlayerView v) {
        if (v.current == null || v.entityMaps.isEmpty()) return;
        int sent = 0;
        for (var it = v.entityMaps.int2ObjectEntrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            Entity ent = v.level.getEntity(e.getIntKey());
            if (ent == null || ent == player || !Seam.foldableZ(ent.getZ())) continue;
            Cell c = v.primaryCell(ent.getX(), ent.getZ());
            if (c == null || frameKey(c).equals(e.getValue())) continue;
            player.connection.send(new ClientboundTeleportEntityPacket(ent)); // folded into the new layout
            sent++;
        }
        if (sent > 0) com.spacemod.SpaceMod.LOGGER.debug("[spacemod entities] view changed: re-sent {} entities", sent);
    }

    private static long lastTrace;

    /** Debugging mobs near edges: at most a few lines a second. */
    static void traceEntity(Entity e, String what) {
        if (!(e instanceof net.minecraft.world.entity.Mob)) return;
        long now = System.currentTimeMillis();
        if (now - lastTrace < 100) return;
        lastTrace = now;
        com.spacemod.SpaceMod.LOGGER.debug("[spacemod entities] {} #{} at {} {}: {}", e.getType().toShortString(), e.getId(),
                String.format("%.2f", e.getX()), String.format("%.2f", e.getZ()), what);
    }

    /** Debugging: an entity placed in the face-less quadrant of the player's own (server) view. */
    static void checkGap(PlayerView v, Entity e, Cell c, String how) {
        if (!(e instanceof net.minecraft.world.entity.Mob)) return;
        double[] apex = v.chart.cornerClient();
        int[] gap = v.chart.gapClient();
        if (apex == null || gap == null) return;
        double cx = c.clientX(v.atlas, e.getX(), e.getZ()), cz = c.clientZ(v.atlas, e.getX(), e.getZ());
        if (Math.signum(cx - apex[0]) == gap[0] && Math.signum(cz - apex[1]) == gap[1]) {
            Cell primary = v.primaryCell(e.getX(), e.getZ());
            traceEntity(e, how + ": placed in the face-less quadrant at client " + String.format("%.1f %.1f", cx, cz)
                    + " (copy " + c.face() + " crossings " + c.crossings() + " client chunk " + new ChunkPos(c.clientChunk())
                    + "; primary lookup " + (primary == null ? "FAILED" : primary.face() + " at " + new ChunkPos(primary.clientChunk()))
                    + "; layout " + (v.current == null ? "none" : v.current.cells().size() + " cells")
                    + "; real chunk " + new ChunkPos(Math.floorDiv((int) Math.floor(e.getX()), 16), Math.floorDiv((int) Math.floor(e.getZ()), 16))
                    + "; player client " + String.format("%.1f %.1f", v.clientX, v.clientZ)
                    + "; view " + v.chart.key() + ", layout built for " + v.builtKeyString() + ")");
        }
    }

    private static Packet<?> teleport(PlayerView v, ClientboundTeleportEntityPacket tp) {
        Cell c = cellOrOwn(v, tp.getX(), tp.getZ());
        Entity te = v.level.getEntity(tp.getId());
        if (te != null) checkGap(v, te, c, "teleport");
        if (v.primaryCell(tp.getX(), tp.getZ()) == null) {
            Entity e = v.level.getEntity(tp.getId());
            if (e != null) traceEntity(e, "teleport: not in the player's view, drawn in their own frame");
        }
        v.entityMaps.put(tp.getId(), frameKey(c));
        int q = turns(c);
        return PacketCopy.copyWith(tp, "x", c.clientX(v.atlas, tp.getX(), tp.getZ()), "z", c.clientZ(v.atlas, tp.getX(), tp.getZ()),
                "yRot", turnByte((Byte) PacketCopy.get(tp, "yRot"), q));
    }

    private static Packet<?> playerPosition(ServerPlayer player, PlayerView v, ClientboundPlayerPositionPacket pos) {
        Set<RelativeMovement> rel = pos.getRelativeArguments();
        boolean relX = rel.contains(RelativeMovement.X), relZ = rel.contains(RelativeMovement.Z);
        if (relX || relZ) {
            // Deltas in the player's own frame.
            Cell c = ownCell(v);
            RigidMap m = c.homeToClient();
            double dx = relX ? pos.getX() : 0, dz = relZ ? pos.getZ() : 0;
            double cdx = m.dx(dx, dz), cdz = m.dz(dx, dz);
            if (relX && relZ) {
                if (Math.hypot(cdx, cdz) > 16) v.resetMotion();
                v.clientX += cdx;
                v.clientZ += cdz;
                float yaw = rel.contains(RelativeMovement.Y_ROT) ? pos.getYRot() : pos.getYRot() + 90.0F * turns(c);
                return PacketCopy.copyWith(pos, "x", cdx, "z", cdz, "yRot", yaw);
            }
            return pos; // mixed relative/absolute horizontal teleports: leave alone
        }
        if (!Seam.foldableZ(pos.getZ())) return pos;
        // On dimension entry the new view may already be at the destination
        // before vanilla has installed its first tracking view. Nothing was lost.
        if (v.current == null && v.lastTurns == 0 && v.clientX == pos.getX() && v.clientZ == pos.getZ()) {
            v.resetMotion();
            player.server.execute(() -> Seam.refreshChunks(player));
            return pos;
        }
        Cell c = v.primaryCell(pos.getX(), pos.getZ());
        if (c == null && v.current != null) {
            var target = com.spacemod.planet.ChartMotion.overlap(v.chart, v.clientX, v.clientZ,
                    pos.getX(), pos.getZ(), v.current.viewDistance());
            if (target != null) {
                v.clientX = v.vehicleClientX = target.x();
                v.clientZ = v.vehicleClientZ = target.z();
                v.resetMotion();
                v.chart.update(target.x(), target.z());
                v.lastTurns = v.chart.toClient().inverse().r;
                float yaw = rel.contains(RelativeMovement.Y_ROT) ? pos.getYRot()
                        : pos.getYRot() + 90.0F * v.chart.toClient().r;
                player.server.execute(() -> Seam.refreshChunks(player));
                return PacketCopy.copyWith(pos, "x", target.x(), "z", target.z(), "yRot", yaw);
            }
        }
        if (c == null) {
            // A long teleport (command, respawn point...): start a fresh layout around the destination.
            // Separate destinations cannot share a chart. Keep unexpected local
            // misses visible, but a command to another corner is normal travel.
            if (v.current != null && player.tickCount > 20) {
                double[] from = v.chart.toCanonical(v.clientX, v.clientZ);
                double distance = Math.hypot(pos.getX() - from[0], pos.getZ() - from[1]);
                if (distance <= 16 * v.current.viewDistance()) {
                    com.spacemod.SpaceMod.LOGGER.warn("[spacemod seam] local position {} {} outside view {} for {}",
                            pos.getX(), pos.getZ(), v.chart.key(), player.getGameProfile().getName());
                } else {
                    com.spacemod.SpaceMod.LOGGER.debug("[spacemod seam] rebuilding distant view for {} at {} {}",
                            player.getGameProfile().getName(), pos.getX(), pos.getZ());
                }
            }
            v.reset(pos.getX(), pos.getZ());
            player.server.execute(() -> Seam.refreshChunks(player));
            return pos;
        }
        double x = c.clientX(v.atlas, pos.getX(), pos.getZ()), z = c.clientZ(v.atlas, pos.getX(), pos.getZ());
        if (Math.hypot(x - v.clientX, z - v.clientZ) > 16) v.resetMotion();
        v.clientX = x;
        v.clientZ = z;
        v.lastTurns = c.clientToHome().r;
        float yaw = rel.contains(RelativeMovement.Y_ROT) ? pos.getYRot() : pos.getYRot() + 90.0F * turns(c);
        return PacketCopy.copyWith(pos, "x", x, "z", z, "yRot", yaw);
    }

    /**
     * A block's screen (Create's schematic table, most modded machines): mods put the block's
     * position first in the screen's extra data and the client looks the block up there. If the
     * data starts with a position next to the player, it is redrawn in their view. (Anything
     * else is left alone: data that isn't a nearby position is not touched.)
     */
    private static net.neoforged.neoforge.network.payload.AdvancedOpenScreenPayload openScreen(
            ServerPlayer player, PlayerView v, net.neoforged.neoforge.network.payload.AdvancedOpenScreenPayload open) {
        byte[] data = open.additionalData();
        if (data == null || data.length < 8) return open;
        long packed = java.nio.ByteBuffer.wrap(data, 0, 8).getLong(); // FriendlyByteBuf.writeBlockPos: big-endian long
        BlockPos pos = BlockPos.of(packed);
        if (!Seam.foldableZ(pos.getZ()) || pos.distToCenterSqr(player.position()) > 32 * 32) return open;
        Cell c = cellOrOwn(v, pos.getX() + 0.5, pos.getZ() + 0.5);
        BlockPos client = clientBlock(v, c, pos);
        if (client.equals(pos)) return open;
        byte[] copy = data.clone();
        java.nio.ByteBuffer.wrap(copy, 0, 8).putLong(client.asLong());
        return new net.neoforged.neoforge.network.payload.AdvancedOpenScreenPayload(open.windowId(), open.menuType(), open.name(), copy);
    }

    /**
     * Block entities in a chunk packet whose data stores other blocks as offsets (Create's arm,
     * display link): re-expressed for this copy of the chunk. Turned copies keep the block entity
     * list in the same order, so entries are matched by index.
     */
    @SuppressWarnings("unchecked")
    private static ClientboundLevelChunkWithLightPacket relativeBlockData(PlayerView v, Cell c,
            ClientboundLevelChunkWithLightPacket orig, ClientboundLevelChunkWithLightPacket turned) {
        List<Object> realInfos = (List<Object>) PacketCopy.get(orig.getChunkData(), "blockEntitiesData");
        List<Object> infos = null;
        for (int i = 0; i < realInfos.size(); i++) {
            net.minecraft.nbt.CompoundTag tag = (net.minecraft.nbt.CompoundTag) PacketCopy.get(realInfos.get(i), "tag");
            if (!RelativeNbt.has(tag)) continue;
            int packed = (Integer) PacketCopy.get(realInfos.get(i), "packedXZ");
            int y = (Integer) PacketCopy.get(realInfos.get(i), "y");
            BlockPos real = new BlockPos(orig.getX() * 16 + ((packed >> 4) & 15), y, orig.getZ() * 16 + (packed & 15));
            BlockPos client = clientBlock(v, c, real);
            net.minecraft.nbt.CompoundTag rel = RelativeNbt.convert(tag, real, client, RelativeNbt.toClient(v, c, client));
            if (rel == null) continue;
            if (infos == null) infos = new ArrayList<>((List<Object>) PacketCopy.get(turned.getChunkData(), "blockEntitiesData"));
            infos.set(i, PacketCopy.copyWith(infos.get(i), "tag", rel));
        }
        if (infos == null) return turned;
        return PacketCopy.copyWith(turned, "chunkData", PacketCopy.copyWith(turned.getChunkData(), "blockEntitiesData", infos));
    }

    // ================================================================== inbound
    // Inbound packets belong to one connection, so they are changed in place.

    /** Client point -> real point and the turns (client -> real) at that point. */
    record Real(double x, double z, int turns, RigidMap map) {}

    static Real real(PlayerView v, double cx, double cz) {
        Chart.Placement pl = v.chart.placePoint(cx, cz);
        double[] h = v.chart.toHome(pl, cx, cz);
        return new Real(v.atlas.toCanonicalX(h[0]), h[1], pl.clientToHome().r, pl.clientToHome());
    }

    static BlockPos realBlock(PlayerView v, BlockPos clientPos) {
        Chart.Placement pl = v.chart.placePoint(clientPos.getX() + 0.5, clientPos.getZ() + 0.5);
        RigidMap m = pl.clientToHome();
        int hx = m.blockX(clientPos.getX(), clientPos.getZ()), hz = m.blockZ(clientPos.getX(), clientPos.getZ());
        return new BlockPos(v.atlas.toCanonicalBlockX(hx), clientPos.getY(), hz);
    }

    /**
     * Player movement. The chart follows the player; if their real position has to jump (seam,
     * cube edge, corner) the server moves it silently first, then the packet is a small step.
     */
    public static void foldMovePlayer(ServerPlayer player, ServerboundMovePlayerPacket packet) {
        PlayerView v = Seam.view(player);
        if (v == null) return;
        boolean hasRot = (Boolean) PacketCopy.get(packet, "hasRot");
        if (!packet.hasPosition()) {
            if (hasRot) PacketCopy.set(packet, "yRot", packet.getYRot(0) + 90.0F * v.lastTurns);
            return;
        }
        double cx = packet.getX(0), cz = packet.getZ(0);
        if (!Seam.foldableZ(cz)) return;
        v.chart.update(cx, cz);
        Real r = real(v, cx, cz);
        if (!player.isPassenger()) {
            // Where the player was a moment ago, in the frame of where they are now.
            double ex = r.x() - r.map().dx(cx - v.clientX, cz - v.clientZ);
            double ez = r.z() - r.map().dz(cx - v.clientX, cz - v.clientZ);
            if (Math.abs(ex - player.getX()) > 1e-3 || Math.abs(ez - player.getZ()) > 1e-3) {
                Seam.transfer(player, player.getX(), player.getZ(), ex, ez, r.turns() - v.lastTurns);
            }
        }
        PacketCopy.set(packet, "x", r.x());
        PacketCopy.set(packet, "z", r.z());
        if (hasRot) PacketCopy.set(packet, "yRot", packet.getYRot(0) + 90.0F * r.turns());
        v.clientX = cx;
        v.clientZ = cz;
        v.lastTurns = r.turns();
    }

    public static void foldMoveVehicle(ServerPlayer player, ServerboundMoveVehiclePacket packet) {
        PlayerView v = Seam.view(player);
        if (v == null || !Seam.foldableZ(packet.getZ())) return;
        Entity vehicle = player.getRootVehicle();
        double cx = packet.getX(), cz = packet.getZ();
        v.chart.update(cx, cz);
        Real r = real(v, cx, cz);
        double ex = r.x() - r.map().dx(cx - v.vehicleClientX, cz - v.vehicleClientZ);
        double ez = r.z() - r.map().dz(cx - v.vehicleClientX, cz - v.vehicleClientZ);
        int prevTurns = real(v, v.vehicleClientX, v.vehicleClientZ).turns();
        if (Math.abs(ex - vehicle.getX()) > 1e-3 || Math.abs(ez - vehicle.getZ()) > 1e-3) {
            Seam.transfer(vehicle, vehicle.getX(), vehicle.getZ(), ex, ez, r.turns() - prevTurns);
        }
        PacketCopy.set(packet, "x", r.x());
        PacketCopy.set(packet, "z", r.z());
        PacketCopy.set(packet, "yRot", packet.getYRot() + 90.0F * r.turns());
        v.vehicleClientX = cx;
        v.vehicleClientZ = cz;
        v.clientX = cx;
        v.clientZ = cz;
        v.lastTurns = r.turns();
    }

    public static void foldUseItemOn(ServerPlayer player, ServerboundUseItemOnPacket packet) {
        PlayerView v = Seam.view(player);
        BlockHitResult hit = packet.getHitResult();
        if (v == null || !Seam.foldableZ(hit.getBlockPos().getZ())) return;
        BlockPos cpos = hit.getBlockPos();
        Chart.Placement pl = v.chart.placePoint(cpos.getX() + 0.5, cpos.getZ() + 0.5);
        RigidMap m = pl.clientToHome();
        BlockPos rpos = realBlock(v, cpos);
        Vec3 loc = hit.getLocation();
        // keep the hit point at the same spot relative to its block
        double lx = loc.x - (cpos.getX() + 0.5), lz = loc.z - (cpos.getZ() + 0.5);
        Vec3 rloc = new Vec3(rpos.getX() + 0.5 + m.dx(lx, lz), loc.y, rpos.getZ() + 0.5 + m.dz(lx, lz));
        Direction dir = ChunkRotation.rotate(hit.getDirection(), m.r);
        PacketCopy.set(packet, "blockHit", new BlockHitResult(rloc, dir, rpos, hit.isInside()));
    }

    public static void foldPlayerAction(ServerPlayer player, ServerboundPlayerActionPacket packet) {
        PlayerView v = Seam.view(player);
        if (v == null || !Seam.foldableZ(packet.getPos().getZ())) return;
        BlockPos cpos = packet.getPos();
        int turns = v.chart.placePoint(cpos.getX() + 0.5, cpos.getZ() + 0.5).clientToHome().r;
        PacketCopy.set(packet, "pos", realBlock(v, cpos));
        PacketCopy.set(packet, "direction", ChunkRotation.rotate(packet.getDirection(), turns));
    }

    public static void foldSignUpdate(ServerPlayer player, ServerboundSignUpdatePacket packet) {
        PlayerView v = Seam.view(player);
        if (v == null || !Seam.foldableZ(packet.getPos().getZ())) return;
        PacketCopy.set(packet, "pos", realBlock(v, packet.getPos()));
    }

    public static void foldUseItem(ServerPlayer player, ServerboundUseItemPacket packet) {
        PlayerView v = Seam.view(player);
        if (v == null) return;
        PacketCopy.set(packet, "yRot", packet.getYRot() + 90.0F * v.lastTurns);
    }

    public static void foldInteract(ServerPlayer player, ServerboundInteractPacket packet) {
        PlayerView v = Seam.view(player);
        if (v == null || v.lastTurns == 0) return;
        Object action = PacketCopy.get(packet, "action");
        if (action.getClass().getSimpleName().contains("AtLocation")) {
            Vec3 loc = (Vec3) PacketCopy.get(action, "location");
            RigidMap m = new RigidMap(v.lastTurns, 0, 0);
            PacketCopy.set(action, "location", new Vec3(m.dx(loc.x, loc.z), loc.y, m.dz(loc.x, loc.z)));
        }
    }
}
