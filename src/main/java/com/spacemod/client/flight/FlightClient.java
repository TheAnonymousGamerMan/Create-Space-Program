package com.spacemod.client.flight;

import com.mojang.blaze3d.platform.InputConstants;
import com.spacemod.SpaceMod;
import com.spacemod.flight.FlightNet;
import com.spacemod.orbit.D3;
import com.spacemod.orbit.Kepler;
import com.spacemod.orbit.Orbit;
import com.spacemod.orbit.PlanetFrame;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Client side of orbital flight: piloting keys, the flight readout, and the orbit map.
 * Everything shown is computed from the server's telemetry (the server owns the orbit).
 */
public final class FlightClient {
    private FlightClient() {}

    static final String CATEGORY = "key.categories.spacemod";
    public static final KeyMapping THROTTLE_UP = new KeyMapping("key.spacemod.throttle_up", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_R, CATEGORY);
    public static final KeyMapping THROTTLE_DOWN = new KeyMapping("key.spacemod.throttle_down", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F, CATEGORY);
    public static final KeyMapping THROTTLE_CUT = new KeyMapping("key.spacemod.throttle_cut", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_X, CATEGORY);
    public static final KeyMapping THROTTLE_FULL = new KeyMapping("key.spacemod.throttle_full", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_Z, CATEGORY);
    /** World map in flight: switch between the space-fixed and planet-fixed view (G; unbound elsewhere). */
    public static final KeyMapping MAP_FRAME = new KeyMapping("key.spacemod.map_frame", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, CATEGORY);
    public static final KeyMapping HOLD = new KeyMapping("key.spacemod.hold", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_H, CATEGORY);
    /** Time warp (in space): faster, slower, off. */
    public static final KeyMapping WARP_UP = new KeyMapping("key.spacemod.warp_up", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_RIGHT_BRACKET, CATEGORY);
    public static final KeyMapping WARP_DOWN = new KeyMapping("key.spacemod.warp_down", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_LEFT_BRACKET, CATEGORY);
    public static final KeyMapping WARP_OFF = new KeyMapping("key.spacemod.warp_off", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_BACKSLASH, CATEGORY);
    /** Auto burn on/off: fly the maneuver node by itself (Dec 5). */
    public static final KeyMapping AUTO_BURN = new KeyMapping("key.spacemod.auto_burn", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_B, CATEGORY);

    static volatile FlightNet.Telemetry latest;
    /** Every spacecraft's orbit around the planet the player is on (sent once a second). */
    static volatile com.spacemod.flight.OrbitList orbits;
    static volatile long orbitsAt;
    /** Orbit lists of every round planet (for the map's other focus bodies), with arrival times. */
    static final Map<String, com.spacemod.flight.OrbitList> ORBITS_BY_DIM = new ConcurrentHashMap<>();
    static final Map<String, Long> ORBITS_AT = new ConcurrentHashMap<>();

    /** The orbit list around the planet in a dimension if it is fresh (under 5 s old), else null. */
    public static com.spacemod.flight.OrbitList orbits(net.minecraft.resources.ResourceLocation dim) {
        com.spacemod.flight.OrbitList o = ORBITS_BY_DIM.get(dim.toString());
        Long at = ORBITS_AT.get(dim.toString());
        return o == null || at == null || System.currentTimeMillis() - at > 5000 ? null : o;
    }

    /** The orbit list for the player's dimension if it is fresh (under 5 s old), else null. */
    public static com.spacemod.flight.OrbitList orbits() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level == null ? null : orbits(mc.level.dimension().location());
    }
    static volatile long receivedAt; // client game time (ticks)
    private static final Map<String, PlanetFrame> FRAMES = new ConcurrentHashMap<>();

    public static void init(IEventBus modBus) {
        modBus.addListener(FlightClient::registerKeys);
        modBus.addListener(FlightClient::registerLayer);
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Pre.class, e -> onTick());
        GuidanceMarkers.init();
        NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.client.event.RenderGuiLayerEvent.Pre.class, FlightClient::hideVanillaBars);
        // forget the last world's flight data when leaving it
        NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut.class, e -> { latest = null; receivedAt = 0; });
        com.spacemod.flight.OrbitList.clientReceiver = o -> {
            orbits = o;
            orbitsAt = System.currentTimeMillis();
            ORBITS_BY_DIM.put(o.dimension().toString(), o);
            ORBITS_AT.put(o.dimension().toString(), orbitsAt);
        };
        NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut.class, e -> {
            orbits = null;
            ORBITS_BY_DIM.clear();
            ORBITS_AT.clear();
        });
        FlightNet.clientReceiver = t -> {
            latest = t;
            Minecraft mc = Minecraft.getInstance();
            receivedAt = mc.level == null ? 0 : mc.level.getGameTime();
        };
    }

    private static void registerKeys(RegisterKeyMappingsEvent event) {
        event.register(THROTTLE_UP);
        event.register(THROTTLE_DOWN);
        event.register(THROTTLE_CUT);
        event.register(THROTTLE_FULL);
        event.register(HOLD);
        event.register(MAP_FRAME);
        event.register(WARP_UP);
        event.register(WARP_DOWN);
        event.register(WARP_OFF);
        event.register(AUTO_BURN);
    }

    /** One step of time warp up (+1), down (-1) or off (0), from the rate your bubble runs at now. */
    static void warpStep(int dir) {
        double now = com.spacemod.client.space.OrbitView.warp();
        double[] rates = com.spacemod.space.TimeWarp.RATES;
        int i = 0;
        for (int k = 0; k < rates.length; k++) if (Math.abs(rates[k] - now) < Math.abs(rates[i] - now)) i = k;
        int next = dir == 0 ? 0 : Math.max(0, Math.min(rates.length - 1, i + dir));
        PacketDistributor.sendToServer(new com.spacemod.space.TimeWarp.Request(rates[next], ""));
    }

    private static void registerLayer(RegisterGuiLayersEvent event) {
        event.registerBelow(VanillaGuiLayers.DEBUG_OVERLAY, SpaceMod.id("flight"), FlightClient::renderHud);
    }

    /** The latest fresh telemetry (for the map's buttons), or null. */
    public static FlightNet.Telemetry latestTelemetry() {
        return fresh();
    }

    /** Telemetry from the last 2 seconds, or null. */
    static FlightNet.Telemetry fresh() {
        Minecraft mc = Minecraft.getInstance();
        FlightNet.Telemetry t = latest;
        // age < 0: telemetry from another world (its game time was later; Nov 27: the navball
        // showed on joining a new world, and on loading the 16384 world with no ship)
        long age = mc.level == null ? Long.MAX_VALUE : mc.level.getGameTime() - receivedAt;
        if (t == null || age < 0 || age > 40) return null;
        return t;
    }

    static PlanetFrame frame(FlightNet.Telemetry t) {
        double g = t.mu() / (t.radius() * t.radius());
        return FRAMES.computeIfAbsent(t.circumference() + "/" + g + "/" + t.datumY() + "/" + t.omega(),
                k -> new PlanetFrame(t.circumference(), g, t.datumY(), t.omega()));
    }

    /** Seconds since the telemetry was taken (including the partial tick). */
    static double age(float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return 0;
        // time warp: the ship's clock runs warp times as fast as the game's ticks
        return Math.max(0, (mc.level.getGameTime() - receivedAt + partialTick) / 20.0) * com.spacemod.client.space.OrbitView.warp();
    }

    /** The telemetry state carried forward to now along its orbit (smooth readouts between packets). */
    static Kepler.State now(FlightNet.Telemetry t, float partialTick) {
        double dt = age(partialTick);
        if (resting(t)) {
            // standing still on the ground (Dec 5): carried round with the planet, not falling. A free
            // coast between telemetry packets let a landed ship fall for up to a tick (up to 0.5 m/s
            // on the Moon, more on the Overworld), then snap back: a speed that flickered and
            // twitching markers
            PlanetFrame pf = frame(t);
            double t1 = t.t() + dt;
            D3 r = t.r().turnY(pf.angle(t1) - pf.angle(t.t()));
            D3 v = t.v().turnY(pf.angle(t1) - pf.angle(t.t()));
            v = v.sub(pf.surfaceVelocity(r, v, t1).turnY(pf.angle(t1))); // exactly with the ground
            return new Kepler.State(r, v);
        }
        return Kepler.propagate(t.mu(), t.r(), t.v(), dt);
    }

    /** Resting: under 0.3 m/s over the ground as the server measured it, throttle off, low (inside the air's height). */
    static boolean resting(FlightNet.Telemetry t) {
        return t.surfaceSpeed() < 0.3 && t.throttle() <= 0
                && t.r().length() - t.radius() < t.atmosphereTop() - t.datumY();
    }

    // ------------------------------------------------------------------ piloting

    private static void onTick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        FlightNet.Telemetry t = fresh();
        boolean inMap = mc.screen instanceof com.spacemod.client.map.WorldMapScreen;
        if (t == null || !t.pilot() || (mc.screen != null && !inMap) || !mc.player.isPassenger()) {
            rawPrev.clear();
            return;
        }
        if (inMap) {
            mapInput(mc, t);
            return;
        }
        // H: cycle the attitude hold (prograde, retrograde, normal, antinormal, radial out, radial in,
        // maneuver if there is a node, off); shift+H: off
        while (HOLD.consumeClick()) cycleHold(t, net.minecraft.client.gui.screens.Screen.hasShiftDown());
        while (WARP_UP.consumeClick()) warpStep(1);
        while (WARP_DOWN.consumeClick()) warpStep(-1);
        while (WARP_OFF.consumeClick()) warpStep(0);
        while (AUTO_BURN.consumeClick()) toggleAutoBurn(t);
        var o = mc.options;
        // while piloting, Q / E / F steer and throttle instead of dropping, opening the inventory and swapping hands
        while (o.keyDrop.consumeClick()) {}
        while (o.keyInventory.consumeClick()) {}
        while (o.keySwapOffhand.consumeClick()) {}
        float pitch = (o.keyDown.isDown() ? 1f : 0f) - (o.keyUp.isDown() ? 1f : 0f);
        float yaw = (o.keyRight.isDown() ? 1f : 0f) - (o.keyLeft.isDown() ? 1f : 0f);
        float roll = (o.keyInventory.isDown() ? 1f : 0f) - (o.keyDrop.isDown() ? 1f : 0f);
        byte throttle = FlightNet.HOLD;
        boolean cut = false, full = false;
        while (THROTTLE_CUT.consumeClick()) cut = true;
        while (THROTTLE_FULL.consumeClick()) full = true;
        if (cut) throttle = FlightNet.CUT;
        else if (full) throttle = FlightNet.FULL;
        else if (THROTTLE_UP.isDown()) throttle = FlightNet.UP;
        else if (THROTTLE_DOWN.isDown()) throttle = FlightNet.DOWN;
        PacketDistributor.sendToServer(new FlightNet.Input(pitch, yaw, roll, throttle));
    }

    /** Auto burn on (with a node) or off. */
    public static void toggleAutoBurn(FlightNet.Telemetry t) {
        PacketDistributor.sendToServer(new FlightNet.AutoBurn(t.auto() == 0));
    }

    private static void cycleHold(FlightNet.Telemetry t, boolean off) {
        int next;
        if (off) next = 0;
        else {
            next = (t.hold() + 1) % HOLD_NAMES.length;
            if (next == HOLD_NAMES.length - 1 && !t.nodeActive()) next = 0; // MANEUVER needs a node
        }
        PacketDistributor.sendToServer(new FlightNet.HoldSet((byte) next));
    }

    // ---- piloting from the world map: with a screen open Minecraft doesn't update key bindings,
    // so the keys are read straight from the keyboard (edges for Z, X and H)
    private static final java.util.Set<Integer> rawPrev = new java.util.HashSet<>();

    private static boolean raw(KeyMapping k) {
        InputConstants.Key key = k.getKey();
        if (key.getType() != InputConstants.Type.KEYSYM || key.getValue() < 0) return false;
        return InputConstants.isKeyDown(Minecraft.getInstance().getWindow().getWindow(), key.getValue());
    }

    private static boolean pressed(KeyMapping k) {
        boolean down = raw(k);
        int code = k.getKey().getValue();
        boolean edge = down && !rawPrev.contains(code);
        if (down) rawPrev.add(code); else rawPrev.remove(code);
        return edge;
    }

    private static void mapInput(Minecraft mc, FlightNet.Telemetry t) {
        var o = mc.options;
        boolean ctrl = net.minecraft.client.gui.screens.Screen.hasControlDown();
        float pitch = (raw(o.keyDown) ? 1f : 0f) - (raw(o.keyUp) ? 1f : 0f);
        float yaw = (raw(o.keyRight) ? 1f : 0f) - (raw(o.keyLeft) ? 1f : 0f);
        float roll = (raw(o.keyInventory) ? 1f : 0f) - (raw(o.keyDrop) ? 1f : 0f);
        if (ctrl) pitch = yaw = roll = 0; // ctrl+key shortcuts in the map (Ctrl+Z) don't steer
        boolean cut = pressed(THROTTLE_CUT) && !ctrl, full = pressed(THROTTLE_FULL) && !ctrl;
        if (pressed(HOLD)) cycleHold(t, net.minecraft.client.gui.screens.Screen.hasShiftDown());
        if (pressed(WARP_UP)) warpStep(1);
        if (pressed(WARP_DOWN)) warpStep(-1);
        if (pressed(WARP_OFF)) warpStep(0);
        if (pressed(AUTO_BURN) && !ctrl) toggleAutoBurn(t);
        byte throttle = cut ? FlightNet.CUT : full ? FlightNet.FULL
                : raw(THROTTLE_UP) ? FlightNet.UP : raw(THROTTLE_DOWN) ? FlightNet.DOWN : FlightNet.HOLD;
        PacketDistributor.sendToServer(new FlightNet.Input(pitch, yaw, roll, throttle));
    }

    /** True while there is fresh flight data (riding a spacecraft). */
    public static boolean flying() {
        return fresh() != null;
    }

    /** A click in the map on the navball cluster (hold buttons); true if it was on the cluster. */
    public static boolean mapClick(double mx, double my) {
        return FlightHud.click(mx, my, fresh());
    }

    /** The navball cluster in the world map (bottom right). */
    public static void drawMapHud(GuiGraphics g, float pt, int width, int height) {
        FlightNet.Telemetry t = fresh();
        if (t == null) return;
        FlightHud.drawCluster(g, t, pt, width - FlightHud.RADIUS - 108, height - FlightHud.RADIUS - 10);
        drawAutoBurn(g, Minecraft.getInstance(), t, pt);
    }

    // ------------------------------------------------------------------ readout

    /** Craft.Hold names, by ordinal. */
    static final String[] HOLD_NAMES = {"OFF", "PROGRADE", "RETROGRADE", "NORMAL", "ANTINORMAL", "RADIAL OUT", "RADIAL IN", "MANEUVER"};

    static String time(double s) {
        if (!Double.isFinite(s)) return "-";
        long total = Math.round(s);
        if (total >= 3600) return String.format("%d:%02d:%02d", total / 3600, (total / 60) % 60, total % 60);
        return String.format("%d:%02d", total / 60, total % 60);
    }

    private static void renderHud(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.options.hideGui || mc.getDebugOverlay().showDebugScreen() || mc.screen instanceof com.spacemod.client.map.WorldMapScreen) return;
        FlightNet.Telemetry t = fresh();
        if (t == null) return;
        float pt = delta.getGameTimeDeltaPartialTick(false);
        GuidanceMarkers.draw(g);
        FlightHud.drawTop(g, t, pt, g.guiWidth());
        FlightHud.drawCluster(g, t, pt, g.guiWidth() / 2, g.guiHeight() - FlightHud.RADIUS - 8);
        String hint = com.spacemod.client.Minimap.OPEN_MAP.getTranslatedKeyMessage().getString() + ": map";
        if (com.spacemod.client.space.OrbitView.ready()) hint += "   " + WARP_DOWN.getTranslatedKeyMessage().getString() + " " + WARP_UP.getTranslatedKeyMessage().getString()
                + " " + WARP_OFF.getTranslatedKeyMessage().getString() + ": time warp";
        FlightHud.small(g, mc.font, hint, 4, g.guiHeight() - 8, 0xFF808080, 0.65F);
        drawWarp(g, mc);
        drawAutoBurn(g, mc, t, pt);
    }

    /** The auto burn's state under the altitude box (and the warp line). */
    static void drawAutoBurn(GuiGraphics g, Minecraft mc, FlightNet.Telemetry t, float pt) {
        if (t.auto() == 0) return;
        double left = t.remaining().length(), toNode = t.nodeTime() - (t.t() + age(pt));
        double burn = t.maxAccel() > 0 ? left / t.maxAccel() : Double.NaN;
        String s = switch (t.auto()) {
            case 1 -> String.format("AUTO BURN in %s  (%.1f m/s, %.0f s)", time(Math.max(0, toNode - 0.5 * burn)), left, burn);
            case 2 -> String.format("AUTO BURN  turning to the node (%.0f° off)", t.holdError());
            default -> String.format("AUTO BURN  %.2f m/s left", left);
        } + "   " + AUTO_BURN.getTranslatedKeyMessage().getString() + ": off";
        int x = g.guiWidth() / 2 - mc.font.width(s) / 2, y = 58;
        g.fill(x - 3, y - 2, x + mc.font.width(s) + 3, y + 10, 0xA0000000);
        g.drawString(mc.font, s, x, y, t.auto() == 3 ? 0xFFFF9030 : 0xFF66CCFF, true);
    }

    /** Time warp and your ship's clock, under the altitude box (in space, when either is on). */
    static void drawWarp(GuiGraphics g, Minecraft mc) {
        double w = com.spacemod.client.space.OrbitView.warp(), c = com.spacemod.client.space.OrbitView.clock();
        if (w <= 1.0001 && c < 0.5) return;
        String s = (w > 1.0001 ? "TIME WARP " + com.spacemod.space.TimeWarp.rateName(w) + "   " : "")
                + "clock " + com.spacemod.space.TimeWarp.clockText(c);
        int x = g.guiWidth() / 2 - mc.font.width(s) / 2, y = 44;
        g.fill(x - 3, y - 2, x + mc.font.width(s) + 3, y + 10, 0xA0000000);
        g.drawString(mc.font, s, x, y, w > 1.0001 ? 0xFFFFC040 : 0xFF9AC8FF, true);
    }

    /** While piloting, the hotbar, hearts and XP bar make way for the navball (KSP has none either). */
    private static void hideVanillaBars(net.neoforged.neoforge.client.event.RenderGuiLayerEvent.Pre e) {
        FlightNet.Telemetry t = fresh();
        if (t == null || !t.pilot()) return;
        var n = e.getName();
        if (n.equals(VanillaGuiLayers.HOTBAR) || n.equals(VanillaGuiLayers.PLAYER_HEALTH) || n.equals(VanillaGuiLayers.ARMOR_LEVEL)
                || n.equals(VanillaGuiLayers.FOOD_LEVEL) || n.equals(VanillaGuiLayers.VEHICLE_HEALTH) || n.equals(VanillaGuiLayers.AIR_LEVEL)
                || n.equals(VanillaGuiLayers.JUMP_METER) || n.equals(VanillaGuiLayers.EXPERIENCE_BAR) || n.equals(VanillaGuiLayers.EXPERIENCE_LEVEL)
                || n.equals(VanillaGuiLayers.SELECTED_ITEM_NAME)) {
            e.setCanceled(true);
        }
    }

    static D3 currentPosition(FlightNet.Telemetry t, float pt) {
        return now(t, pt).r();
    }
}
