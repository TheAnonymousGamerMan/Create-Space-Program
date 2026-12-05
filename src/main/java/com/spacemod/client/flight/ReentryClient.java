package com.spacemod.client.flight;

import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Off by default (globe client config "reentryEffects"; confirmed working Nov 29, then deferred).
 *
 * Re-entry heating, client-side only (looks, no damage): coming down fast through the Overworld's
 * air, flames stream back from the front of your ship (or of you, on EVA), smoke trails behind, the
 * edges of the screen glow orange and fire roars.
 *
 * Heat = (how fast through the air) x (how thick the air is):
 *  - speed: your speed in Minecraft terms on the planet (Minecraft coordinates turn with the planet,
 *    so that is your speed relative to the air); nothing below 35 m/s, full at 70 m/s (an orbit
 *    here is about 55-65 m/s);
 *  - air: none above 400 m (sea level = Y 63), full from 150 m down.
 * Worlds without air (the Moon) and the space dimension have none.
 */
public final class ReentryClient {
    private ReentryClient() {}

    private static final double V_START = 35.0, V_FULL = 70.0, AIR_TOP = 400.0, AIR_FULL = 150.0;

    /** 0..1, smoothed so it doesn't flicker. */
    private static double heat;
    private static Vec3 lastPos;
    private static long soundAt;

    public static void init() {
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, e -> tick());
        NeoForge.EVENT_BUS.addListener(RenderGuiEvent.Post.class, ReentryClient::overlay);
    }

    public static double heat() { return heat; }

    private static void tick() {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null || mc.isPaused() || !com.spacemod.client.globe.GlobeConfig.REENTRY.get()) { heat = 0; lastPos = null; return; }
        Planet planet = Planets.round(mc.level.dimension());
        boolean air = planet != null && Planets.hasAir(mc.level.dimension());
        // where you are and how fast: your ship's centre if you sit in one, else you
        Vec3 pos = p.position();
        dev.ryanhcode.sable.sublevel.SubLevel ship = p.getVehicle() == null ? null : dev.ryanhcode.sable.Sable.HELPER.getContaining(p.getVehicle());
        if (ship != null) {
            var c = ship.logicalPose().position();
            pos = new Vec3(c.x(), c.y(), c.z());
        }
        Vec3 v = lastPos == null ? Vec3.ZERO : pos.subtract(lastPos).scale(20); // m/s
        lastPos = pos;
        if (v.length() > 2000) v = Vec3.ZERO; // a teleport or edge crossing, not motion
        double target = 0;
        if (air) {
            double h = pos.y - mc.level.getSeaLevel();
            double thick = clamp((AIR_TOP - h) / (AIR_TOP - AIR_FULL));
            double fast = clamp((v.length() - V_START) / (V_FULL - V_START));
            target = thick * fast * fast;
        }
        heat += (target - heat) * (target > heat ? 0.25 : 0.08);
        if (heat < 0.01) { heat = target < 0.01 ? 0 : heat; return; }

        // particles at the front (the side facing the motion), carried back along the path
        RandomSource r = mc.level.random;
        Vec3 dir = v.length() > 1e-6 ? v.normalize() : new Vec3(0, -1, 0);
        double size = ship != null ? 2.5 : 0.8;
        int flames = (int) Math.round(heat * (ship != null ? 10 : 4));
        for (int i = 0; i < flames; i++) {
            Vec3 at = pos.add(dir.scale(size)).add(jitter(r, size));
            Vec3 back = dir.scale(-0.4 - r.nextDouble() * 0.4).add(jitter(r, 0.08));
            mc.level.addParticle(heat > 0.5 && r.nextFloat() < 0.4 ? ParticleTypes.SOUL_FIRE_FLAME : ParticleTypes.FLAME,
                    at.x, at.y, at.z, back.x, back.y, back.z);
        }
        int smoke = (int) Math.round(heat * (ship != null ? 4 : 2));
        for (int i = 0; i < smoke; i++) {
            Vec3 at = pos.add(jitter(r, size));
            Vec3 back = dir.scale(-0.1).add(jitter(r, 0.03));
            mc.level.addParticle(ParticleTypes.LARGE_SMOKE, at.x, at.y, at.z, back.x, back.y, back.z);
        }
        long now = mc.level.getGameTime();
        if (now - soundAt > 30 && heat > 0.15) {
            soundAt = now;
            mc.level.playLocalSound(pos.x, pos.y, pos.z, SoundEvents.FIRE_AMBIENT, SoundSource.AMBIENT,
                    (float) (0.4 + heat * 1.2), 0.6F + r.nextFloat() * 0.3F, false);
        }
    }

    /** An orange glow creeping in from the screen's edges. */
    private static void overlay(RenderGuiEvent.Post e) {
        if (heat < 0.02 || Minecraft.getInstance().options.hideGui) return;
        GuiGraphics g = e.getGuiGraphics();
        int w = g.guiWidth(), h = g.guiHeight();
        int a = (int) Math.min(170, heat * 170);
        int band = (int) (Math.min(w, h) * (0.12 + 0.18 * heat));
        int hot = a << 24 | 0xFF6A1A, none = 0x00FF6A1A;
        g.fillGradient(0, 0, w, band, hot, none);              // top
        g.fillGradient(0, h - band, w, h, none, hot);          // bottom
        // sides: fillGradient is vertical only, so in thin columns
        int steps = 12;
        for (int i = 0; i < steps; i++) {
            int x0 = band * i / steps, x1 = band * (i + 1) / steps;
            int ai = (int) (a * (1.0 - (i + 0.5) / steps));
            int c = ai << 24 | 0xFF6A1A;
            g.fill(x0, 0, x1, h, c);
            g.fill(w - x1, 0, w - x0, h, c);
        }
    }

    private static Vec3 jitter(RandomSource r, double s) {
        return new Vec3((r.nextDouble() - 0.5) * 2 * s, (r.nextDouble() - 0.5) * 2 * s, (r.nextDouble() - 0.5) * 2 * s);
    }

    private static double clamp(double x) {
        return Math.max(0.0, Math.min(1.0, x));
    }
}
