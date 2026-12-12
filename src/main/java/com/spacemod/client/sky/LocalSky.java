package com.spacemod.client.sky;

import com.spacemod.client.globe.GlobeConfig;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.planet.Atlas;
import com.spacemod.planet.Chart;
import com.spacemod.planet.CubeSphere.V3;
import com.spacemod.planet.GlobeFrame;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.planet.SkyMath;
import com.spacemod.planet.TruePosition;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;

/**
 * The sky as seen from where the camera is on a round planet (client side), from the shared
 * celestial model: simulation time and rotation (Celestial), the sun/moon directions, and the
 * local axes under the camera (GlobeFrame). Everything that draws the sky, lights the client's
 * terrain or the distant globe reads this one state, so they always agree.
 *
 * Vanilla's own sky code runs on a single number, the celestial angle (ClientLevel.getTimeOfDay).
 * On a round planet that number is replaced by one equivalent to the local sun elevation (see
 * SkyMath.Local#timeOfDay), so vanilla's sky colour, fog colour, star brightness, cloud colour,
 * sunrise glow strength and the client's light-level darkening follow the local sun. The sun,
 * moon and stars themselves are drawn by LocalSkyRenderer at their true directions.
 */
public final class LocalSky {
    private LocalSky() {}

    /** Debug only (/spacemod sky offset): shifts the sky and globe clock, not the physics. */
    public static double offsetSeconds;

    /** moonBody / local.moon: the other big body in the sky (the Moon, or the Overworld from the Moon). */
    public record State(double t, D3 sunBody, D3 moonBody, SkyMath.Local local, int moonPhase, double space,
                        GlobeFrame.Axes axes, double height, Planet planet,
                        boolean inSpace, double virtualY, double[] radialClient, double otherRadius) {}

    private static State cache;
    /** How much of space shows through Titan's haze from the ground (0 a bright sky, 1 black space). */
    public static final double TITAN_SPACE = 0.55;
    private static long cacheGameTime = Long.MIN_VALUE;
    private static float cachePt = Float.NaN;
    private static double cacheX = Double.NaN, cacheY, cacheZ;
    private static GlobeFrame.Axes lastAxes;
    private static TruePosition cachePosition;
    private static double axesX, axesZ;
    private static ClientLevel axesLevel;

    @Nullable
    public static State get(float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || !GlobeConfig.LOCAL_SKY.get()) return null;
        Planet planet = Planets.round(level.dimension());
        Vec3 cam = cameraPosition(mc, partialTick);
        if (cam == null) return null;
        if (planet == null) return space(level, cam, partialTick);
        long gt = level.getGameTime();
        TruePosition tp = TruePosition.fresh();
        if (axesLevel == level && cachePosition == tp && cache != null && gt == cacheGameTime && partialTick == cachePt
                && cam.x == cacheX && cam.y == cacheY && cam.z == cacheZ && cache.planet == planet) return cache;
        if (axesLevel != level) {
            lastAxes = null;
            axesLevel = level;
        }
        Atlas atlas = Atlas.of(planet.circumference());
        Chart chart = tp == null ? null : tp.chart(atlas);
        if (chart != null) {
            lastAxes = GlobeFrame.follow(lastAxes, GlobeFrame.at(chart, atlas.sphere(), cam.x, cam.z),
                    Math.hypot(cam.x - axesX, cam.z - axesZ));
            axesX = cam.x;
            axesZ = cam.z;
        }
        if (lastAxes == null) return null;
        double t = Celestial.time(gt, partialTick) + offsetSeconds;
        // per planet: from the Moon, the Sun as the Moon sees it and the Overworld hanging still
        double height = cam.y - level.getSeaLevel();
        // the other body from where you are (parallax: up to 4 degrees from the Overworld's surface)
        V3 up = lastAxes.under().normalize();
        double[] seen = Celestial.otherFrom(level.dimension(), t, new D3(up.x(), up.y(), up.z()).scale(planet.radius() + height));
        D3 sun = Celestial.sunBody(level.dimension(), t), moon = new D3(seen[0], seen[1], seen[2]);
        // on the Sun (Nov 30) it is noon everywhere: the light comes from straight above (no disc is drawn)
        boolean onSun = Planets.isSun(level.dimension());
        if (onSun) sun = new D3(up.x(), up.y(), up.z());
        SkyMath.Local local = SkyMath.local(lastAxes, height, planet.radius(), sun, moon);
        double top = level.getMaxBuildHeight();
        // Mars's thin air ends low (110 m above its datum, FlightConfig marsCeiling; Nov 30)
        if (level.dimension().equals(com.spacemod.planet.Planets.MARS.dimension())) top = level.getSeaLevel() + 110;
        // the air thins as you climb: the sky darkens from 170 blocks below the atmosphere's top
        // (the build limit, as Flight.atmosphereTop), slowly at first, mostly dark at the top and
        // black with stars 30 blocks above it
        double start = top - 170.0, end = top + 30.0;
        double thin = Math.max(0.0, Math.min(1.0, (cam.y - start) / (end - start)));
        double space = Math.pow(thin, 1.6);
        // airless worlds (the Moon): a black sky with stars, at noon too
        if (!com.spacemod.planet.Planets.hasAir(level.dimension())) space = 1.0;
        // Titan (Dec 6, "no space on Titan when looking at the sky"): its haze is a dim amber veil, not
        // a bright daytime sky, so space shows through from the ground: the stars faintly by day,
        // Saturn and the Sun solid over it
        if (com.spacemod.planet.Planets.isTitan(level.dimension())) space = Math.max(space, TITAN_SPACE);
        // the Sun: no air to speak of, but its glow fills the sky (orange, from its biomes)
        if (onSun) space = Math.max(0.0, Math.min(1.0, (cam.y - (level.getSeaLevel() + 200.0)) / 400.0));
        cache = new State(t, sun, moon, local, Celestial.moonPhase(t), space, lastAxes, height, planet,
                false, cam.y, new double[]{0, 1, 0}, seen[3]);
        cachePosition = tp;
        cacheGameTime = gt;
        cachePt = partialTick;
        cacheX = cam.x;
        cacheY = cam.y;
        cacheZ = cam.z;
        return cache;
    }

    /**
     * In the space dimension: the same sky as over the planet the bubble orbits, from where the
     * camera really is (OrbitView). Airless (space = 1), so black with stars; the Sun is hidden
     * only below the true horizon, as from orbit over the planet itself.
     */
    @Nullable
    private static State space(ClientLevel level, Vec3 cam, float partialTick) {
        double tClient = Celestial.time(level.getGameTime(), partialTick) + offsetSeconds;
        com.spacemod.client.space.OrbitView.Camera c = com.spacemod.client.space.OrbitView.camera(cam, tClient);
        double t = com.spacemod.client.space.OrbitView.time() + offsetSeconds; // the bubble's clock (see OrbitView.time)
        if (c == null) return null;
        V3 bx = new V3(c.bx().x(), c.bx().y(), c.bx().z()), by = new V3(c.by().x(), c.by().y(), c.by().z()),
                bz = new V3(c.bz().x(), c.bz().y(), c.bz().z()), under = new V3(c.u().x(), c.u().y(), c.u().z());
        GlobeFrame.Axes axes = new GlobeFrame.Axes(bx, by, bz, under);
        var dim = c.planet().dimension();
        // the other body from where the camera really is (in orbit that can be close to it)
        double[] seen = Celestial.otherFrom(dim, t, c.u().normalize().scale(c.planet().radius() + c.height()));
        D3 sun = Celestial.sunBody(dim, t), other = new D3(seen[0], seen[1], seen[2]);
        if (Planets.isSun(dim)) sun = c.u().normalize(); // over the Sun: it lights itself
        SkyMath.Local local = SkyMath.local(axes, c.height(), c.planet().radius(), sun, other);
        double[] radial = axes.toClient(under);
        return new State(t, sun, other, local, Celestial.moonPhase(t), 1.0, axes, c.height(), c.planet(),
                true, 63 + c.height(), radial, seen[3]); // both planets' datum is Y 63
    }

    @Nullable
    private static Vec3 cameraPosition(Minecraft mc, float partialTick) {
        Camera c = mc.gameRenderer == null ? null : mc.gameRenderer.getMainCamera();
        if (c != null && c.isInitialized()) return c.getPosition();
        return mc.player == null ? null : mc.player.getEyePosition(partialTick);
    }

    /** Unit horizontal direction to the sun in client space {x, z}, or null (vanilla's east/west, or sun overhead). */
    @Nullable
    public static double[] sunHorizontal() {
        State s = get(Float.isNaN(cachePt) ? 0.0F : cachePt);
        if (s == null) return null;
        double[] d = s.local().sun();
        double l = Math.hypot(d[0], d[2]);
        return l < 1e-4 ? null : new double[]{d[0] / l, d[2] / l};
    }

    /** ClientLevel.getTimeOfDay on a round planet, or null to use vanilla's. */
    @Nullable
    public static Float timeOfDay(float partialTick) {
        State s = get(partialTick);
        return s == null ? null : (float) s.local().timeOfDay();
    }

    /** ClientLevel.getMoonPhase on a round planet, or null to use vanilla's. */
    @Nullable
    public static Integer moonPhase() {
        State s = get(Float.isNaN(cachePt) ? 0.0F : cachePt);
        return s == null ? null : s.moonPhase();
    }
}
