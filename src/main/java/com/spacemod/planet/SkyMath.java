package com.spacemod.planet;

import com.spacemod.orbit.D3;
import com.spacemod.planet.CubeSphere.V3;

/**
 * The sun and moon as seen from one place on the planet (pure math). Inputs: the local axes under
 * the observer (GlobeFrame), their height above sea level, and the sun/moon directions in the
 * body-fixed frame (Celestial). The same sun direction lights the distant globe, so the sky and
 * the globe's day/night boundary always agree.
 */
public final class SkyMath {
    private SkyMath() {}

    /**
     * @param sun               unit direction to the sun in client space (x, y = up, z)
     * @param moon              unit direction to the moon in client space
     * @param elevation         sun's elevation above the local horizontal plane (radians)
     * @param dip               how far the true horizon lies below horizontal at this height (radians)
     * @param apparentElevation elevation + dip: above 0 the sun is above the horizon the observer sees
     * @param timeOfDay         vanilla-style celestial angle (0 noon, 0.25 sunset, 0.5 midnight, 0.75
     *                          sunrise) whose brightness curve matches the sun's elevation over the ground
     *                          below the observer (the point the globe lights the same way): vanilla's sky,
     *                          fog, star and light-level code run on it unchanged. High up the sun can
     *                          still be seen after the ground below has passed sunset (apparentElevation),
     *                          but the land and sky are lit as that ground is.
     * @param morning           the sun is on the eastern side of the local meridian
     * @param solarHours        local solar time, 0..24 (12 = sun on the meridian)
     */
    public record Local(double[] sun, double[] moon, double elevation, double dip, double apparentElevation,
                        double timeOfDay, boolean morning, double solarHours, double latitude, double longitude) {}

    public static Local local(GlobeFrame.Axes axes, double heightAboveSea, double radius, D3 sunBody, D3 moonBody) {
        V3 s = new V3(sunBody.x(), sunBody.y(), sunBody.z());
        V3 m = new V3(moonBody.x(), moonBody.y(), moonBody.z());
        double[] sun = axes.toClient(s), moon = axes.toClient(m);
        // the local vertical is the direction from the planet's centre (axes.under): on the planet
        // it is client +Y; in space (OrbitView) client axes are fixed and it can be anywhere
        V3 up = axes.under() != null ? axes.under().normalize() : axes.up();
        double elevation = Math.asin(clamp(s.dot(up)));
        double dip = Math.acos(radius / (radius + Math.max(0.0, heightAboveSea)));
        double apparent = elevation + dip;
        V3 east = new V3(-up.z(), 0, up.x());
        boolean morning = east.length() > 1e-9 ? east.dot(s) > 0 : sun[0] > 0;
        double a = Math.acos(clamp(Math.sin(elevation)));
        double tod = morning ? 1.0 - a / (2 * Math.PI) : a / (2 * Math.PI);
        double lat = CubeSphere.latitude(up), lon = CubeSphere.longitude(up);
        double subLon = CubeSphere.longitude(s);
        double hours = 12.0 + (lon - subLon) / 15.0;
        hours -= 24.0 * Math.floor(hours / 24.0);
        return new Local(sun, moon, elevation, dip, apparent, tod, morning, hours, lat, lon);
    }

    private static double clamp(double v) {
        return Math.max(-1.0, Math.min(1.0, v));
    }
}
