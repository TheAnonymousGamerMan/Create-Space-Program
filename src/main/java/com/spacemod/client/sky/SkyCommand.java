package com.spacemod.client.sky;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.spacemod.planet.CubeSphere.V3;
import com.spacemod.planet.SkyMath;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;

/**
 * /spacemod_sky                where the sun and moon are for you, and the clocks behind them
 * /spacemod_sky offset hours   debug: shift the sky and globe clock (not the physics, not the server)
 */
public final class SkyCommand {
    private SkyCommand() {}

    private static final String[] PHASES = {"full", "waning gibbous", "last quarter", "waning crescent", "new",
            "waxing crescent", "first quarter", "waxing gibbous"};

    public static void register(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod").then(Commands.literal("sky")
                .executes(c -> say(describe()))
                .then(Commands.literal("offset").then(Commands.argument("hours", DoubleArgumentType.doubleArg(-48, 48)).executes(c -> {
                    double h = DoubleArgumentType.getDouble(c, "hours");
                    LocalSky.offsetSeconds = h / 24.0 * com.spacemod.orbit.Celestial.SOLAR_DAY_SECONDS;
                    return say(String.format("Sky and globe clock shifted by %.2f local hours (visual only; physics and server unchanged). %s", h, describe()));
                })))));
    }

    static String describe() {
        LocalSky.State st = LocalSky.get(1.0F);
        if (st == null) return "Not on a round planet (or the local sky is off, or your position hasn't arrived yet): vanilla sky.";
        SkyMath.Local l = st.local();
        V3 up = st.axes().up();
        V3 east = new V3(-up.z(), 0, up.x()).normalize();
        V3 north = up.cross(east).scale(-1).normalize(); // east x up = north
        V3 s = new V3(st.sunBody().x(), st.sunBody().y(), st.sunBody().z());
        double az = Math.toDegrees(Math.atan2(s.dot(east), s.dot(north)));
        if (az < 0) az += 360;
        double moonEl = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, l.moon()[1]))));
        var level = Minecraft.getInstance().level;
        return String.format("%.2f%s %.2f%s, %.0f m up | local solar time %02d:%02d | sun %.1f deg above horizontal, azimuth %.0f deg "
                        + "(true horizon %.1f deg below horizontal here: %s) | sky uses celestial angle %.3f (vanilla world time would give %.3f, day time %d) "
                        + "| moon %s, %.1f deg | space %.0f%% | clock offset %.2f h | sky %s",
                Math.abs(l.latitude()), l.latitude() >= 0 ? "N" : "S", Math.abs(l.longitude()), l.longitude() >= 0 ? "E" : "W", st.height(),
                (int) l.solarHours(), (int) ((l.solarHours() % 1) * 60), Math.toDegrees(l.elevation()), az, Math.toDegrees(l.dip()),
                l.apparentElevation() > 0 ? "sun visible" : "sun behind the planet",
                l.timeOfDay(), level == null ? 0 : level.dimensionType().timeOfDay(level.getDayTime()), level == null ? 0 : level.getDayTime() % 24000,
                PHASES[st.moonPhase()], moonEl, st.space() * 100, LocalSky.offsetSeconds / com.spacemod.orbit.Celestial.SOLAR_DAY_SECONDS * 24,
                LocalSkyRenderer.lastNote);
    }

    private static int say(String s) {
        var p = Minecraft.getInstance().player;
        if (p != null) p.displayClientMessage(Component.literal(s), false);
        return 1;
    }
}
