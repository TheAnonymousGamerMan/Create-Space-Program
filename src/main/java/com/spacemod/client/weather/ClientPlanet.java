package com.spacemod.client.weather;

import com.spacemod.planet.Atlas;
import com.spacemod.planet.Chart;
import com.spacemod.planet.CubeSphere.V3;
import com.spacemod.planet.Planet;
import com.spacemod.planet.TruePosition;
import com.spacemod.weather.WeatherLocal;

import javax.annotation.Nullable;

/**
 * Client coordinates -> the real place on the planet. On a round planet the client's x/z are the
 * player's own flat layout (they keep counting past seams and are turned after crossing cube
 * edges), so they go through the player's chart (from the server's TruePosition) to the planet's
 * canonical coordinates first. Without a chart (none received yet) the coordinates are taken as
 * canonical, which is right everywhere on the player's home face.
 */
public final class ClientPlanet {
    private ClientPlanet() {}

    private static TruePosition chartFor;
    private static int chartCircumference;
    private static Chart chart;

    /** The player's current chart, or null; new instance per view change, so it may be handed to another thread. */
    @Nullable
    public static synchronized Chart chart(Planet planet) {
        TruePosition t = TruePosition.fresh();
        if (t == null) return null;
        if (t != chartFor || chartCircumference != planet.circumference()) {
            chartFor = t;
            chartCircumference = planet.circumference();
            chart = t.chart(Atlas.of(planet.circumference()));
        }
        return chart;
    }

    /** Body-fixed unit direction of a client position, through a chart (null = take x/z as canonical). */
    public static V3 direction(Planet planet, @Nullable Chart chart, double clientX, double clientZ) {
        if (chart != null) {
            double[] c = chart.toCanonical(clientX, clientZ);
            return WeatherLocal.direction(planet, c[0], c[1]);
        }
        return WeatherLocal.direction(planet, clientX, clientZ);
    }

    /** Body-fixed unit direction of a client position now. */
    public static V3 direction(Planet planet, double clientX, double clientZ) {
        return direction(planet, chart(planet), clientX, clientZ);
    }
}
