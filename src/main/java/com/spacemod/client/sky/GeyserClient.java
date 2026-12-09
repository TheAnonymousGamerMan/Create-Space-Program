package com.spacemod.client.sky;

import com.spacemod.planet.CubeSphere;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.worldgen.SaturnTerrain;
import net.minecraft.client.Minecraft;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;

import java.util.ArrayList;
import java.util.List;

/**
 * Enceladus's geysers (Dec 6), and Triton's dark plumes (TritonTerrain.vents): plumes of ice spray rising from the vents along its tiger stripes
 * (SaturnTerrain.vents), drawn as particles round you when you are on Enceladus within a few
 * hundred blocks of one. Look only.
 */
public final class GeyserClient {
    private GeyserClient() {}

    private static final double RANGE = 192;
    private static int ventsFor;
    private static net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> ventsDim;
    private static List<int[]> vents = List.of();

    public static void init() {
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, e -> tick());
    }

    /** The vents' block columns {x, z} on a moon of this circumference (on each one's own cube face). */
    static List<int[]> columns(int circumference, boolean triton) {
        CubeSphere s = CubeSphere.of(circumference);
        List<int[]> out = new ArrayList<>();
        for (double[] v : triton ? com.spacemod.worldgen.TritonTerrain.vents() : SaturnTerrain.vents()) {
            CubeSphere.V3 p = new CubeSphere.V3(v[0], v[1], v[2]);
            CubeSphere.Face f = s.faceOf(p);
            out.add(new int[]{(int) Math.floor(s.x(f, p)), (int) Math.floor(s.z(f, p))});
        }
        return out;
    }

    private static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || mc.isPaused()) return;
        boolean triton = Planets.isTriton(mc.level.dimension()); // Triton's dark plumes too (Dec 6)
        if (!triton && !mc.level.dimension().equals(Planets.ENCELADUS.dimension())) return;
        Planet planet = Planets.round(mc.level.dimension());
        if (planet == null) return;
        if (ventsFor != planet.circumference() || !mc.level.dimension().equals(ventsDim)) {
            vents = columns(planet.circumference(), triton);
            ventsFor = planet.circumference();
            ventsDim = mc.level.dimension();
        }
        RandomSource r = mc.level.random;
        double px = mc.player.getX(), pz = mc.player.getZ();
        for (int[] v : vents) {
            double dx = v[0] + 0.5 - px, dz = v[1] + 0.5 - pz;
            if (dx * dx + dz * dz > RANGE * RANGE) continue;
            if (!mc.level.hasChunk(v[0] >> 4, v[1] >> 4)) continue;
            int y = mc.level.getHeight(Heightmap.Types.MOTION_BLOCKING, v[0], v[1]);
            // each vent puffs on and off on its own slow rhythm
            long phase = mc.level.getGameTime() + (v[0] * 31L + v[1] * 17L);
            if (Math.floorMod(phase / 40, 5) == 0) continue;
            if (triton) { // a tall narrow dark column, its top blown off sideways
                for (int k = 0; k < 3; k++) {
                    double ox = (r.nextDouble() - 0.5) * 0.8, oz = (r.nextDouble() - 0.5) * 0.8;
                    mc.level.addAlwaysVisibleParticle(k == 0 ? ParticleTypes.LARGE_SMOKE : ParticleTypes.SMOKE, true,
                            v[0] + 0.5 + ox, y + 0.2, v[1] + 0.5 + oz, 0.02 + ox * 0.02, 0.9 + r.nextDouble() * 0.5, 0.02 + oz * 0.02);
                }
                continue;
            }
            for (int k = 0; k < 4; k++) {
                double ox = (r.nextDouble() - 0.5) * 1.5, oz = (r.nextDouble() - 0.5) * 1.5;
                mc.level.addAlwaysVisibleParticle(k == 0 ? ParticleTypes.SNOWFLAKE : ParticleTypes.CLOUD, true,
                        v[0] + 0.5 + ox, y + 0.2, v[1] + 0.5 + oz,
                        ox * 0.04, 0.55 + r.nextDouble() * 0.45, oz * 0.04);
            }
        }
    }
}
