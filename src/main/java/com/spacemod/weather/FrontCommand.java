package com.spacemod.weather;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.spacemod.planet.CubeSphere.V3;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * Debug controls for fronts and pressure systems (W2):
 * <pre>
 * /spacemod weather front cold|warm|stationary [contrast] [hours]   a front through you
 * /spacemod weather front occluded [contrast]                        a mature occluded low beside you
 * /spacemod weather low|high [hPa]                                   a low or high centred on you
 * /spacemod weather squall                                           a squall line through you
 * /spacemod weather fronts                                           what's on the planet, nearest first
 * /spacemod weather fronts clear                                     removes every front and squall line
 * </pre>
 * Cold fronts get their cold air to the west (they move east), warm fronts to the east,
 * stationary fronts poleward. Hours are weather hours (50 real seconds each).
 */
public final class FrontCommand {
    private FrontCommand() {}

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        var contrast = DoubleArgumentType.doubleArg(1, 20);
        event.getDispatcher().register(Commands.literal("spacemod")
                .then(Commands.literal("weather")
                        .then(Commands.literal("front").requires(s -> s.hasPermission(2))
                                .then(kind("cold", Fronts.COLD, contrast))
                                .then(kind("warm", Fronts.WARM, contrast))
                                .then(kind("stationary", Fronts.STATIONARY, contrast))
                                .then(Commands.literal("occluded").executes(c -> occluded(c, 10))
                                        .then(Commands.argument("contrast", contrast).executes(c -> occluded(c, DoubleArgumentType.getDouble(c, "contrast"))))))
                        .then(Commands.literal("low").requires(s -> s.hasPermission(2)).executes(c -> system(c, -16))
                                .then(Commands.argument("hPa", DoubleArgumentType.doubleArg(2, 40)).executes(c -> system(c, -DoubleArgumentType.getDouble(c, "hPa")))))
                        .then(Commands.literal("high").requires(s -> s.hasPermission(2)).executes(c -> system(c, 10))
                                .then(Commands.argument("hPa", DoubleArgumentType.doubleArg(2, 40)).executes(c -> system(c, DoubleArgumentType.getDouble(c, "hPa")))))
                        .then(Commands.literal("squall").requires(s -> s.hasPermission(2)).executes(FrontCommand::squall))
                        .then(Commands.literal("fronts").executes(FrontCommand::list)
                                .then(Commands.literal("clear").requires(s -> s.hasPermission(2)).executes(FrontCommand::clear)))));
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> kind(String name, int kind, DoubleArgumentType contrast) {
        return Commands.literal(name).executes(c -> front(c, kind, 10, 12))
                .then(Commands.argument("contrast", contrast).executes(c -> front(c, kind, DoubleArgumentType.getDouble(c, "contrast"), 12))
                        .then(Commands.argument("hours", DoubleArgumentType.doubleArg(1, 240)).executes(c -> front(c, kind, DoubleArgumentType.getDouble(c, "contrast"), DoubleArgumentType.getDouble(c, "hours")))));
    }

    private static Weather here(CommandSourceStack src) {
        Weather w = Weather.of(src.getLevel());
        if (w == null) src.sendFailure(Component.literal("No running weather here (not a planet with air, or still starting)."));
        return w;
    }

    private static V3 at(Weather w, CommandSourceStack src) {
        Vec3 p = src.getPosition();
        return WeatherLocal.direction(w.planet, p.x, p.z);
    }

    static double lat(V3 d) {
        return Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, d.y()))));
    }

    private static String belt(V3 d) {
        double l = Math.abs(lat(d));
        return l < 20 || l > 65 ? String.format(" Note: you are at latitude %.0f, outside the belt fronts belong to (about 25-60); the winds here may carry it oddly.", lat(d)) : "";
    }

    private static int front(CommandContext<CommandSourceStack> c, int kind, double contrast, double hours) {
        CommandSourceStack src = c.getSource();
        Weather w = here(src);
        if (w == null) return 0;
        V3 d = at(w, src);
        double u = WeatherSim.steering(Weather.params(true));
        int[] id = new int[1];
        w.edit(s -> {
            if (id[0] == 0) id[0] = s.nextId;
            s.nextId = Math.max(s.nextId, id[0] + 1);
            s.freeFronts.add(Fronts.free(kind, d, FrontChecks.coldSides(lat(d))[kind], 0.5, contrast, hours + 1, id[0], u));
        });
        String side = kind == Fronts.COLD ? "cold air to the west, moving east" : kind == Fronts.WARM ? "cold air to the east, warm air pushing east into it" : "cold air on the polar side, barely moving";
        say(src, String.format("A %s front through you (#%d): %.0f C contrast, %s, for %.0f weather hours (%.0f real minutes). /spacemod weather fronts lists it; /spacemod weather fronts clear removes it.%s",
                Fronts.NAMES[kind], id[0], contrast, side, hours, hours * 50 / 60, belt(d)));
        return 1;
    }

    private static int occluded(CommandContext<CommandSourceStack> c, double contrast) {
        CommandSourceStack src = c.getSource();
        Weather w = here(src);
        if (w == null) return 0;
        V3 d = at(w, src);
        double h = d.y() >= 0 ? 1 : -1;
        WeatherSim.System3 x = new WeatherSim.System3();
        x.amp = -18; x.radius = 0.3; x.life = 48; x.age = 0.5 * x.life;
        x.fronts = 3; x.frontsDone = true; x.frontContrast = contrast;
        x.warmBearing = Fronts.equatorward(h) - h * 120;
        x.coldBearing = x.warmBearing + h * 20; // the warm sector closed: occluding
        x.frontLength = 1.6 * x.radius;
        x.occlusion = 0.4 * x.frontLength;
        // the low set back so the occluded front runs past you
        double occB = (x.coldBearing + x.warmBearing) / 2;
        V3 centre = Fronts.move(d, occB + 180, x.occlusion / 2);
        x.x = centre.x(); x.y = centre.y(); x.z = centre.z();
        int[] id = new int[1];
        w.edit(s -> {
            if (id[0] == 0) id[0] = s.nextId;
            s.nextId = Math.max(s.nextId, id[0] + 1);
            WeatherSim.System3 copy = x.copy();
            copy.id = id[0];
            s.systems.add(copy);
        });
        say(src, String.format("A mature occluded low (#%d, -18 hPa) set %.0f blocks off so its occluded front runs past you, with its cold and warm fronts beyond; it fills over the next %.0f weather hours.%s",
                id[0], x.occlusion / 2 * w.planet.radius(), x.life - x.age, belt(d)));
        return 1;
    }

    private static int system(CommandContext<CommandSourceStack> c, double amp) {
        CommandSourceStack src = c.getSource();
        Weather w = here(src);
        if (w == null) return 0;
        V3 d = at(w, src);
        WeatherSim.System3 x = new WeatherSim.System3();
        x.x = d.x(); x.y = d.y(); x.z = d.z();
        x.amp = amp; x.radius = 0.3; x.life = 48; x.age = 0.1 * x.life;
        int[] id = new int[1];
        w.edit(s -> {
            if (id[0] == 0) id[0] = s.nextId;
            s.nextId = Math.max(s.nextId, id[0] + 1);
            WeatherSim.System3 copy = x.copy();
            copy.id = id[0];
            s.systems.add(copy);
        });
        say(src, String.format("A %s (#%d, %+.0f hPa) centred on you, %.0f blocks across, living %.0f weather hours (%.0f real minutes)%s.",
                amp < 0 ? "low" : "high", id[0], amp, 2 * x.radius * w.planet.radius(), x.life, x.life * 50 / 60,
                amp < 0 ? "; it may grow fronts if it sits in enough temperature contrast" : ""));
        return 1;
    }

    private static int squall(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        Weather w = here(src);
        if (w == null) return 0;
        V3 d = at(w, src);
        double u = WeatherSim.steering(Weather.params(true));
        // a cold front set back to the west; the squall line goes ahead of it, through you
        Fronts.Front behind = Fronts.free(Fronts.COLD, Fronts.move(d, 270, 2 * Fronts.WIDTH), 270, 0.5, 10, 10, 0, u);
        int[] id = new int[1];
        w.edit(s -> {
            if (id[0] == 0) id[0] = s.nextId;
            s.nextId = Math.max(s.nextId, id[0] + 1);
            Fronts.Squall q = Fronts.aheadOf(behind, 2 * Fronts.WIDTH, 1.6 * u, 4, id[0]);
            q.intensity = 0.6;
            s.squalls.add(q);
        });
        say(src, String.format("A squall line (#%d) through you, running east at about %.0f blocks per weather hour; it weakens over stable air and lasts at most 4 weather hours.",
                id[0], 1.6 * u * w.planet.radius()));
        return 1;
    }

    private static int clear(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        Weather w = here(src);
        if (w == null) return 0;
        w.edit(s -> {
            s.freeFronts.clear();
            s.squalls.clear();
            for (WeatherSim.System3 x : s.systems) { x.fronts = 0; x.frontsDone = true; x.occlusion = 0; }
        });
        say(src, "Every front and squall line removed (lows keep their pressure but won't grow new fronts).");
        return 1;
    }

    private static int list(CommandContext<CommandSourceStack> c) {
        CommandSourceStack src = c.getSource();
        Weather w = here(src);
        if (w == null) return 0;
        V3 d = at(w, src);
        WeatherSim.State s = w.state;
        double R = w.planet.radius();
        record Item(double dist, String text) {}
        List<Item> items = new ArrayList<>();
        for (WeatherSim.System3 x : s.systems) {
            V3 c0 = new V3(x.x, x.y, x.z).normalize();
            double a = Math.acos(Math.max(-1, Math.min(1, c0.dot(d))));
            String fr = x.amp >= 0 ? "" : x.fronts == 0 ? (x.frontsDone ? ", fronts gone" : ", no fronts yet")
                    : ", fronts: " + (((x.fronts & 1) != 0 ? "cold " : "") + ((x.fronts & 2) != 0 ? "warm " : "") + (x.occlusion > 1e-4 ? "occluded" : "")).trim();
            if (x.anchor != 0) {
                items.add(new Item(a, String.format("pressurizer %s #%d now %+.1f hPa, aiming for %+.1f, %.0f blocks %s, lat %.0f%s",
                        x.amp < 0 || x.target < 0 ? "low" : "high", x.id, x.amp, x.target, a * R, compass(d, c0), lat(c0), fr)));
                continue;
            }
            items.add(new Item(a, String.format("%s #%d %+.0f hPa (now %+.0f), %.0f blocks %s, lat %.0f, age %.0f of %.0f h%s",
                    x.amp < 0 ? "low" : "high", x.id, x.amp, x.amp * x.strength(), a * R, compass(d, c0), lat(c0), x.age, x.life, fr)));
        }
        for (Fronts.Front f : s.allFronts()) {
            double[] dd = Fronts.distance(f, d);
            double a = Math.abs(dd[0]);
            V3 near = nearest(f, d);
            items.add(new Item(a, String.format("  %s front #%d%s, %.1f C, %.0f blocks %s, you are on its %s side%s",
                    Fronts.NAMES[f.kind], f.id, f.system >= 0 ? " (of low #" + f.system + ")" : "", f.strength(), a * R, compass(d, near),
                    f.kind == Fronts.OCCLUDED ? "near" : dd[0] > 0 ? "cold" : "warm",
                    f.system >= 0 ? "" : String.format(", age %.0f of %.0f h", f.age, f.life))));
        }
        for (Fronts.Squall q : s.squalls) {
            Fronts.Front line = new Fronts.Front();
            line.pts = q.pts;
            double a = Math.abs(Fronts.distance(line, d)[0]);
            items.add(new Item(a, String.format("  squall line #%d, intensity %.0f%%, %.0f blocks %s, age %.1f of %.0f h", q.id, q.intensity * 100, a * R, compass(d, nearest(line, d)), q.age, q.life)));
        }
        items.sort((p, q) -> Double.compare(p.dist, q.dist));
        say(src, String.format("Weather systems and fronts on the planet (%d systems, %d fronts, %d squall lines), nearest first:",
                s.systems.size(), s.allFronts().size(), s.squalls.size()));
        for (int i = 0; i < Math.min(14, items.size()); i++) say(src, "  " + items.get(i).text);
        if (items.size() > 14) say(src, "  ... and " + (items.size() - 14) + " more");
        return 1;
    }

    private static V3 nearest(Fronts.Front f, V3 d) {
        V3 best = f.point(0);
        for (int i = 1; i < f.count(); i++) if (f.point(i).dot(d) > best.dot(d)) best = f.point(i);
        return best;
    }

    /** Compass direction from a to b. */
    static String compass(V3 a, V3 b) {
        V3 e = Fronts.east(a), n = Fronts.north(a);
        V3 t = b.add(a.scale(-b.dot(a)));
        if (t.length() < 1e-9) return "here";
        double brg = Math.toDegrees(Math.atan2(t.dot(e), t.dot(n)));
        if (brg < 0) brg += 360;
        String[] names = {"north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west"};
        return "to the " + names[(int) Math.round(brg / 45) % 8];
    }

    private static void say(CommandSourceStack src, String s) {
        src.sendSystemMessage(Component.literal(s));
    }
}
