package com.spacemod.planet;

import com.mojang.brigadier.context.CommandContext;
import com.spacemod.orbit.Celestial;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.SolarSystem;
import com.spacemod.orbit.SunLook;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * /spacemod test sunview (Dec 5): the Sun as an object seen from space, and the map in space
 * following your sphere of influence. Checks the Sun's size in the sky from each planet (its true
 * angular size, never vanishing, never the whole sky) and that it grows as you come closer; the
 * glowing colour of its globe on the map (bright middle, orange darker edge, glowing even over a
 * surveyed lava sea); that the map centres on your SOI body (the Sun between planets) and on a trip
 * from the Overworld to Mars changes body only at the SOI edges, each body once (Overworld, Sun,
 * Mars) instead of jumping to whichever body is nearest; and that the zoom glide after a change is smooth (no overshoot)
 * and settles within about a second. PASSED or the problems.
 */
public final class SunViewTest {
    private SunViewTest() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("test").requires(s -> s.hasPermission(2))
                        .then(Commands.literal("sunview").executes(SunViewTest::run))));
    }

    private static int run(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        List<String> lines = new ArrayList<>(), problems = new ArrayList<>();
        try {
            check(lines, problems);
        } catch (Exception e) {
            problems.add("the test crashed: " + e);
            com.spacemod.SpaceMod.LOGGER.error("[sunview] test crashed", e);
        }
        for (String l : lines) {
            src.sendSuccess(() -> Component.literal(l), false);
            com.spacemod.SpaceMod.LOGGER.info("[sunview] {}", l);
        }
        String end = problems.isEmpty() ? "Sun view test PASSED" : "Sun view test found problems: " + String.join("; ", problems);
        src.sendSuccess(() -> Component.literal(end), false);
        com.spacemod.SpaceMod.LOGGER.info("[sunview] {}", end);
        return problems.isEmpty() ? 1 : 0;
    }

    static void check(List<String> lines, List<String> problems) {
        SolarSystem sys = Celestial.system();
        double t = 0, R = sys.sun.radius;

        // 1. the Sun's size in the sky from each planet
        StringBuilder sizes = new StringBuilder("Sun across, from:");
        double prev = Double.NaN;
        for (SolarSystem.Body b : new SolarSystem.Body[]{sys.overworld, sys.moon, sys.mars}) {
            double d = b.position(t).sub(sys.sun.position(t)).length();
            double a = SunLook.angularRadius(R, d), trueA = Math.asin(R / d);
            sizes.append(String.format(" %s %.2f°", b.name, Math.toDegrees(2 * a)));
            if (!(a >= Math.toRadians(SunLook.MIN_RADIUS_DEG) - 1e-12) || a > Math.toRadians(80))
                problems.add(b.name + ": Sun radius " + Math.toDegrees(a) + "° out of range");
            if (trueA > Math.toRadians(SunLook.MIN_RADIUS_DEG) && Math.abs(a - trueA) > 1e-9)
                problems.add(b.name + ": Sun not at its true size");
            if (b == sys.mars && !(a < prev)) problems.add("the Sun is not smaller from Mars than from the Overworld");
            if (b == sys.overworld) prev = a;
        }
        lines.add(sizes.toString());
        // 2. closer is bigger, all the way down to the surface, with the glow never the whole sky
        double last = 0;
        boolean mono = true;
        for (double d = 1e12; d > R + 100; d /= 1.5) {
            double a = SunLook.angularRadius(R, d);
            if (a + 1e-15 < last) mono = false;
            last = a;
            if (SunLook.glowRadius(a) > Math.toRadians(80) + 1e-12) problems.add("glow wider than 80°");
        }
        if (!mono) problems.add("the Sun shrinks as you come closer");
        double near = Math.toDegrees(2 * SunLook.angularRadius(R, R + 200));
        lines.add(String.format("200 m above the Sun it is %.0f° across", near));
        if (near < 120) problems.add("close to the Sun it should fill much of the sky (" + near + "°)");

        // 3. the globe's colour on the map
        int mid = SunLook.globeColour(0, 0, 0, 1.0), edge = SunLook.globeColour(0, 0, 0, 0.05);
        int lava = SunLook.globeColour(0xFF3A0E02, 5, 9, 0.8); // a dark surveyed pixel
        if (lum(mid) <= lum(edge)) problems.add("the Sun's globe is not brighter in the middle than at the edge");
        for (int col : new int[]{mid, edge, lava}) {
            int r = col >> 16 & 0xFF, g = col >> 8 & 0xFF, b = col & 0xFF;
            if (!(r >= g && g >= b)) problems.add(String.format("globe colour %06X is not warm (red ≥ green ≥ blue)", col & 0xFFFFFF));
        }
        if ((edge & 0xFF) > 0.5 * (edge >> 16 & 0xFF)) problems.add("the limb is not orange");
        if ((lava >> 16 & 0xFF) < 150) problems.add("a surveyed dark pixel does not glow");
        lines.add(String.format("globe: middle %06X, edge %06X, surveyed lava %06X", mid & 0xFFFFFF, edge & 0xFFFFFF, lava & 0xFFFFFF));

        // 4. the body the map centres on
        if (!SunLook.mapDimension(null).equals(Planets.SUN.dimension())) problems.add("between planets the map is not round the Sun");
        if (!SunLook.mapDimension(Planets.MOON.dimension()).equals(Planets.MOON.dimension())) problems.add("in the Moon's SOI the map is not round the Moon");
        if (Planets.round(Planets.SUN.dimension()) == null) problems.add("the Sun has no map planet");

        // 5. a trip Overworld -> Mars: the SOI body changes only at the edges, each body once
        D3 from = sys.overworld.position(t), to = sys.mars.position(t);
        int n = 20000, soiChanges = 0, nearChanges = 0;
        List<String> seen = new ArrayList<>();
        SolarSystem.Body soiPrev = null, nearPrev = null;
        for (int k = 0; k <= n; k++) {
            D3 p = from.add(to.sub(from).scale(k / (double) n));
            SolarSystem.Body soi = sys.soiAt(p, t);
            SolarSystem.Body nearest = null;
            double best = Double.POSITIVE_INFINITY;
            for (SolarSystem.Body b : sys.bodies()) {
                double h = p.sub(b.position(t)).length() - b.radius;
                if (h < best) { best = h; nearest = b; }
            }
            if (soiPrev != null && soi != soiPrev) soiChanges++;
            if (nearPrev != null && nearest != nearPrev) nearChanges++;
            if (soi != soiPrev) {
                if (seen.contains(soi.name)) problems.add("the map would come back to " + soi.name + " on the way");
                seen.add(soi.name);
            }
            soiPrev = soi;
            nearPrev = nearest;
        }
        lines.add("Overworld to Mars, map round: " + String.join(" → ", seen) + " (" + soiChanges + " changes; nearest-body view would switch " + nearChanges + "x mid-cruise)");
        if (seen.isEmpty() || !seen.get(0).equals(sys.overworld.name) || !seen.get(seen.size() - 1).equals(sys.mars.name))
            problems.add("the trip does not start round the Overworld and end round Mars");
        if (!seen.contains(sys.sun.name)) problems.add("between planets the map is not round the Sun");

        // 6. the zoom glide: monotone, no overshoot, settles in about a second (60 fps)
        for (double[] st : new double[][]{{1000, 1}, {0.01, 5}, {3, 2}}) {
            double s = st[0], target = st[1], dt = 1 / 60.0, secs = 0;
            boolean over = false, back = false;
            double gap = Math.abs(Math.log(s / target));
            while (s != target && secs < 5) {
                double next = SunLook.glideStep(s, target, dt);
                double g2 = Math.abs(Math.log(next / target));
                if (g2 > gap + 1e-12) back = true;
                if ((s - target) * (next - target) < 0) over = true;
                gap = g2;
                s = next;
                secs += dt;
            }
            lines.add(String.format("glide %s → %s: %.2f s", fmt(st[0]), fmt(target), secs));
            if (s != target) problems.add("the glide " + fmt(st[0]) + " → " + fmt(target) + " never settles");
            else if (secs > 1.5) problems.add("the glide takes " + secs + " s");
            if (over) problems.add("the glide overshoots");
            if (back) problems.add("the glide goes backwards");
        }
        if (SunLook.glideStep(1000, 1, 10) != 1) problems.add("a long frame does not finish the glide");
    }

    private static String fmt(double v) {
        return v >= 1 ? String.valueOf((long) v) : String.valueOf(v);
    }

    private static double lum(int c) {
        return 0.3 * (c >> 16 & 0xFF) + 0.59 * (c >> 8 & 0xFF) + 0.11 * (c & 0xFF);
    }
}
