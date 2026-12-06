package com.spacemod.client.map;

import com.spacemod.SpaceMod;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.planet.ReliefGrid;
import com.spacemod.planet.globe.GlobeNet;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.PacketDistributor;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;

/**
 * Land heights of any planet for the maps' relief shading (Dec 6: ridges on the planets in the
 * orbit map, as seen from a real orbit). Asks the server once per planet for its globe survey
 * (GlobeSurvey, cached in the world), at RES x RES per face, and keeps it for the session. The
 * same packets also feed the 3D globe (GlobeClient passes each face on here).
 */
public final class Relief {
    private Relief() {}

    /** Survey resolution asked for: 16 blocks a texel on a 16384 world. */
    public static final int RES = 256;
    /** How much slopes are steepened in the shading: real ridges are gentle next to a planet. */
    public static final double EXAGGERATION = 3.0; // Dec 6: 6 was too much

    private static final Map<String, ReliefGrid> GRIDS = new HashMap<>();
    private static final Map<String, Long> ASKED = new HashMap<>();
    private static Object connection;

    /** The planet's heights so far (faces may still be missing), asking for them the first time. */
    @Nullable
    public static ReliefGrid of(ResourceKey<Level> dim) {
        Minecraft mc = Minecraft.getInstance();
        Object conn = mc.getConnection();
        if (conn != connection) { // a new world: forget the old one's
            connection = conn;
            GRIDS.clear();
            ASKED.clear();
        }
        if (conn == null) return null;
        Planet p = Planets.round(dim);
        if (p == null) return null;
        String key = key(dim.location().toString(), p.circumference());
        ReliefGrid g = GRIDS.get(key);
        long now = System.currentTimeMillis();
        Long asked = ASKED.get(key);
        if ((g == null || !g.complete()) && (asked == null || now - asked > 60_000)) { // again after a minute if it didn't come
            ASKED.put(key, now);
            PacketDistributor.sendToServer(new GlobeNet.Request(dim.location().toString(), RES));
            SpaceMod.LOGGER.info("[relief] asked the server for {}'s heights ({} x {} per face)", p.name(), RES, RES);
        }
        return g;
    }

    /** A face of a globe survey arrived (any planet): keep the finest one per planet. */
    public static void accept(GlobeNet.FaceData d) {
        String key = key(d.dimension(), d.circumference());
        ReliefGrid g = GRIDS.get(key);
        if (g == null || d.res() > g.res) {
            if (g != null && !g.complete() && d.res() > g.res && d.face() != 0) return; // wait for a whole new level from face 0
            if (g == null || d.face() == 0) {
                g = new ReliefGrid(d.res(), d.seaLevel());
                GRIDS.put(key, g);
            } else return;
        }
        if (d.res() == g.res) g.put(d.face(), d.heights());
    }

    private static String key(String dim, int circumference) {
        return dim + "@" + circumference;
    }
}
