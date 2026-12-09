package com.spacemod.client.globe;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.spacemod.SpaceMod;
import com.spacemod.client.map.MapRecorder;
import com.spacemod.client.map.MapStore;
import com.spacemod.planet.Atlas;
import com.spacemod.planet.CubeSphere.Face;
import com.spacemod.planet.Planet;
import com.spacemod.planet.Planets;
import com.spacemod.planet.globe.GlobeNet;
import com.spacemod.planet.globe.GlobeSurvey;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.Tags;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import javax.annotation.Nullable;
import java.util.ArrayDeque;

/**
 * The planet's six face textures for the distant view (client thread only).
 *
 * Asks the server for its survey of this planet (see GlobeSurvey), keeps the finest level
 * received per face, and paints each face texture from:
 *  - the player's own explored map (MapStore, real map colours) where it has the texel: "seen";
 *  - otherwise the survey: biome colour by land height, water by depth: "approximate" (drawn a
 *    little desaturated, or tinted with /spacemod_globe mark).
 * Painting runs a few rows per tick within a small time budget; a face texture is uploaded when
 * finished. Faces are repainted when the explored map has changed (checked every 20 s).
 */
public final class GlobeClient {
    private GlobeClient() {}

    static final class FaceLevel {
        final int res, seaLevel;
        final short[] heights, biomes;
        final Holder<Biome>[] palette;

        FaceLevel(int res, int seaLevel, short[] heights, short[] biomes, Holder<Biome>[] palette) {
            this.res = res;
            this.seaLevel = seaLevel;
            this.heights = heights;
            this.biomes = biomes;
            this.palette = palette;
        }
    }

    static final class FaceTexture {
        final int res;
        final DynamicTexture texture;
        final ResourceLocation id;

        FaceTexture(int res, DynamicTexture texture, ResourceLocation id) {
            this.res = res;
            this.texture = texture;
            this.id = id;
        }
    }

    private static ClientLevel level;
    private static Object connection;
    private static Planet planet;
    private static boolean requested;
    static final FaceLevel[] DATA = new FaceLevel[6];
    static final FaceTexture[] TEXTURES = new FaceTexture[6];
    /** Texels per face painted from the explored map / from the survey, at the last paint. */
    static final int[] SEEN = new int[6], APPROX = new int[6];
    static boolean mark;
    static int received;

    private static final ArrayDeque<Integer> QUEUE = new ArrayDeque<>();
    private static int paintFace = -1, paintRow, paintTarget;
    /** Survey colours of the face being painted, one row of survey texels at a time (computed as needed). */
    private static int[][] approxRows;
    private static NativeImage painting;
    private static int paintSeen, paintApprox;
    private static int lastMapChanges = -1;
    private static long lastMapCheck;
    private static final long BUDGET_NS = 2_000_000L;

    public static void init() {
        GlobeNet.clientReceiver = GlobeClient::accept;
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, e -> tick());
    }

    @Nullable
    static Planet planet() {
        return planet;
    }

    static boolean anyTexture() {
        for (FaceTexture t : TEXTURES) if (t != null) return true;
        return false;
    }

    private static void tick() {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel l = mc.level;
        // the planet to draw: the one this dimension is, or in space the one the bubble orbits
        Planet p = l == null ? null : Planets.round(l.dimension());
        if (p == null && l != null) p = com.spacemod.client.space.OrbitView.planet();
        boolean samePlanet = p == null ? planet == null
                : planet != null && p.dimension().equals(planet.dimension()) && p.circumference() == planet.circumference();
        // a new level object alone (a hand-off between this planet and space) keeps the globe: it is
        // the same planet, and rebuilding it would leave the view without it for seconds
        Object conn = mc.getConnection();
        if (conn != connection || !samePlanet) {
            connection = conn;
            reset(l, p);
        }
        level = l;
        if (level == null || planet == null || !GlobeConfig.ENABLED.get()) return;
        if (!requested && mc.getConnection() != null) {
            requested = true;
            int max = GlobeConfig.MAX_RESOLUTION.get();
            PacketDistributor.sendToServer(new GlobeNet.Request(planet.dimension().location().toString(), max));
            SpaceMod.LOGGER.info("[globe] asked the server for the planet survey up to {} x {} per face", max, max);
        }
        long now = System.currentTimeMillis();
        if (now - lastMapCheck > 20_000) {
            lastMapCheck = now;
            MapStore store = MapRecorder.store();
            int changes = store == null ? 0 : store.changes;
            if (store != null && changes != lastMapChanges) { // in space there is no map of the planet: keep what was painted
                lastMapChanges = changes;
                for (int f = 0; f < 6; f++) if (DATA[f] != null) enqueue(f);
            }
        }
        paint();
    }

    /** Leaving a world or planet: drop everything. */
    private static void reset(@Nullable ClientLevel l, @Nullable Planet p) {
        level = l;
        planet = p;
        requested = false;
        received = 0;
        QUEUE.clear();
        paintFace = -1;
        if (painting != null) {
            painting.close();
            painting = null;
        }
        for (int f = 0; f < 6; f++) {
            DATA[f] = null;
            if (TEXTURES[f] != null) {
                Minecraft.getInstance().getTextureManager().release(TEXTURES[f].id);
                TEXTURES[f] = null;
            }
            SEEN[f] = APPROX[f] = 0;
        }
        lastMapChanges = -1;
        GlobeRenderer.forget();
    }

    /** Re-asks the server and repaints (the reload command). */
    static void reload() {
        Minecraft mc = Minecraft.getInstance();
        reset(mc.level, mc.level == null ? null : Planets.round(mc.level.dimension()));
    }

    @SuppressWarnings("unchecked")
    private static void accept(GlobeNet.FaceData d) {
        com.spacemod.client.map.Relief.accept(d); // heights for the maps' relief, any planet (Dec 6)
        if (level == null || planet == null || !planet.dimension().location().toString().equals(d.dimension())
                || d.circumference() != planet.circumference() || d.face() < 0 || d.face() >= 6) return;
        FaceLevel old = DATA[d.face()];
        if (old != null && old.res > d.res()) return;
        var registry = level.registryAccess().registryOrThrow(Registries.BIOME);
        Holder<Biome>[] pal = new Holder[d.palette().size()];
        for (int i = 0; i < pal.length; i++) {
            ResourceLocation id = ResourceLocation.tryParse(d.palette().get(i));
            var h = id == null ? java.util.Optional.<Holder.Reference<Biome>>empty() : registry.getHolder(ResourceKey.create(Registries.BIOME, id));
            pal[i] = h.isPresent() ? h.get() : registry.getHolderOrThrow(Biomes.PLAINS);
        }
        DATA[d.face()] = new FaceLevel(d.res(), d.seaLevel(), d.heights(), d.biomes(), pal);
        received++;
        if (d.face() == 5) {
            SpaceMod.LOGGER.info("[globe] survey level {} x {} per face received ({} KB)", d.res(), d.res(), 6L * d.res() * d.res() * 4 / 1024);
        }
        enqueue(d.face());
    }

    static void enqueue(int f) {
        if (f != paintFace && !QUEUE.contains(f)) QUEUE.add(f);
    }

    static void repaintAll() {
        for (int f = 0; f < 6; f++) if (DATA[f] != null) enqueue(f);
    }

    // ------------------------------------------------------------------ painting

    /** Size of a quick first texture for a face that has none yet (a full-size one takes much longer to paint). */
    private static final int FIRST_PASS = 256;

    /**
     * Texture size for a face: the configured texture resolution (a power of two), at least the
     * survey's. 0 = automatic: one texel per block, up to 2048. Never more than the graphics card takes.
     */
    private static int texRes(FaceLevel fl) {
        int cfg = GlobeConfig.TEXTURE_RESOLUTION.get();
        int want = cfg <= 0 ? Math.min(2048, Integer.highestOneBit(Math.max(16, Atlas.of(planet.circumference()).size() * 2 - 1)))
                : Integer.highestOneBit(Math.max(16, cfg));
        int max = Integer.highestOneBit(Math.max(256, com.mojang.blaze3d.systems.RenderSystem.maxSupportedTextureSize()));
        return Math.min(max, Math.max(fl.res, want));
    }

    private static void paint() {
        long start = System.nanoTime();
        while (System.nanoTime() - start < BUDGET_NS) {
            if (paintFace < 0) {
                Integer next = QUEUE.poll();
                if (next == null) return;
                FaceLevel fl = DATA[next];
                if (fl == null) continue;
                paintFace = next;
                paintRow = 0;
                paintSeen = paintApprox = 0;
                if (painting != null) painting.close();
                paintTarget = texRes(fl);
                // no texture yet: a quick small one first, then the full one
                int n = TEXTURES[next] == null && paintTarget > FIRST_PASS ? Math.max(fl.res, FIRST_PASS) : paintTarget;
                painting = new NativeImage(n, n, false);
                approxRows = new int[fl.res][];
            }
            FaceLevel fl = DATA[paintFace];
            if (fl == null || texRes(fl) != paintTarget || approxRows.length != fl.res) { // newer data or settings arrived meanwhile: start again
                int f = paintFace;
                paintFace = -1;
                enqueue(f);
                continue;
            }
            paintRow(fl, paintFace, paintRow, painting.getWidth());
            if (++paintRow >= painting.getWidth()) {
                int f = paintFace, n = painting.getWidth();
                finishFace(fl);
                if (n < paintTarget) enqueue(f); // the quick pass is up: now the full one
            }
        }
    }

    private static void paintRow(FaceLevel fl, int f, int j, int res) {
        Atlas atlas = Atlas.of(planet.circumference());
        Face face = Face.values()[f];
        MapStore store = MapRecorder.store();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        // the explored map's level matching the texel size: 1 block where texels are a block or
        // smaller, 4 blocks where they are finer than a chunk, else the 1-pixel-per-chunk overview.
        // Never waits for the disk: a tile not in memory yet is asked for, a coarser level is used
        // meanwhile, and the face is repainted once the map has changed (the tile arrived).
        double texelBlocks = (double) atlas.size() / res;
        MapStore.Sampler fine = store == null || texelBlocks >= 16 ? null : store.new Sampler(texelBlocks <= 1.0 ? 0 : 1, false);
        // the survey is coarser than the texture: its colours are blended between the four nearest
        // survey texels (bilinear), not stretched into blocks
        double sv = Math.max(0.0, Math.min(fl.res - 1.0, (j + 0.5) * fl.res / res - 0.5));
        int sj0 = (int) Math.floor(sv), sj1 = Math.min(fl.res - 1, sj0 + 1);
        double fv = sv - sj0;
        for (int i = 0; i < res; i++) {
            int[] b = GlobeSurvey.texelBlock(atlas, face, res, i, j);
            int seen = store == null ? 0 : fine != null ? fine.colour(b[0], b[1]) : store.overviewColour(b[0], b[1]);
            int abgr;
            if (seen != 0) {
                abgr = seen | 0xFF000000;
                paintSeen++;
            } else {
                double su = Math.max(0.0, Math.min(fl.res - 1.0, (i + 0.5) * fl.res / res - 0.5));
                int si0 = (int) Math.floor(su), si1 = Math.min(fl.res - 1, si0 + 1);
                double fu = su - si0;
                int[] r0 = approxRow(fl, atlas, face, sj0, pos), r1 = approxRow(fl, atlas, face, sj1, pos);
                abgr = lerp(lerp(r0[si0], r0[si1], fu), lerp(r1[si0], r1[si1], fu), fv);
                paintApprox++;
            }
            painting.setPixelRGBA(i, j, abgr);
        }
    }

    /** One row of survey colours for the face being painted. */
    private static int[] approxRow(FaceLevel fl, Atlas atlas, Face face, int sj, BlockPos.MutableBlockPos pos) {
        int[] row = approxRows[sj];
        if (row == null) {
            row = new int[fl.res];
            for (int si = 0; si < fl.res; si++) {
                int[] b = GlobeSurvey.texelBlock(atlas, face, fl.res, si, sj);
                row[si] = approximate(fl, si, sj, b[0], b[1], pos);
            }
            approxRows[sj] = row;
        }
        return row;
    }

    /** Blend of two ABGR colours (opaque). */
    private static int lerp(int a, int b, double t) {
        if (a == b || t <= 0) return a;
        if (t >= 1) return b;
        int r = (int) Math.round((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
        int g = (int) Math.round(((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
        int bl = (int) Math.round(((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
        return 0xFF000000 | (bl << 16) | (g << 8) | r;
    }

    private static void finishFace(FaceLevel fl) {
        int f = paintFace;
        paintFace = -1;
        SEEN[f] = paintSeen;
        APPROX[f] = paintApprox;
        FaceTexture t = TEXTURES[f];
        int n = painting.getWidth();
        if (t == null || t.res != n) {
            if (t != null) Minecraft.getInstance().getTextureManager().release(t.id);
            DynamicTexture tex = new DynamicTexture(painting);
            painting = null; // owned by the texture now
            ResourceLocation id = SpaceMod.id("globe/face_" + f + "_" + n);
            Minecraft.getInstance().getTextureManager().register(id, tex);
            t = new FaceTexture(n, tex, id);
            TEXTURES[f] = t;
        } else {
            NativeImage px = t.texture.getPixels();
            if (px != null) px.copyFrom(painting);
        }
        t.texture.upload();
        // smooth, and no wrap-around at the face edges (each face meets its neighbour there); with
        // smaller copies (mipmaps) for far away, so a block-sharp texture doesn't shimmer from orbit
        t.texture.bind();
        int levels = Integer.numberOfTrailingZeros(Integer.highestOneBit(n));
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, levels);
        org.lwjgl.opengl.GL30.glGenerateMipmap(GL11.GL_TEXTURE_2D);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR);
        if (org.lwjgl.opengl.GL.getCapabilities().GL_EXT_texture_filter_anisotropic) {
            float most = GL11.glGetFloat(org.lwjgl.opengl.EXTTextureFilterAnisotropic.GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT);
            GL11.glTexParameterf(GL11.GL_TEXTURE_2D, org.lwjgl.opengl.EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT, Math.min(8.0F, most));
        }
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        if (painting != null) {
            painting.close();
            painting = null;
        }
    }

    // ------------------------------------------------------------------ colours from the survey

    private static final int SAND = 0xD8CB98, RED_SAND = 0xB4673A, SNOW = 0xEEF2F6, ICE = 0xA9C6F2, STONE = 0x8A8A86;

    /** ABGR colour of a texel taken from the world generator survey. */
    private static int approximate(FaceLevel fl, int i, int j, int bx, int bz, BlockPos.MutableBlockPos pos) {
        int res = fl.res;
        int h = fl.heights[j * res + i];
        Holder<Biome> holder = fl.palette[fl.biomes[j * res + i] & 0xFFFF];
        Biome biome = holder.value();
        int sea = fl.seaLevel;
        int rgb;
        String moonBiome = holder.unwrapKey().filter(k -> k.location().getNamespace().equals(com.spacemod.SpaceMod.MODID)
                // every one of the mod's own biomes (Dec 6: Jupiter's moons' were left out, so their
                // globes took plain biome colours)
                ).map(k -> k.location().getPath()).orElse(null);
        // the Nether (Dec 5): its vanilla biomes, under lava seas
        if (moonBiome == null && com.spacemod.planet.Planets.isNether(planet.dimension()))
            moonBiome = holder.unwrapKey().map(k -> "nether:" + k.location().getPath()).orElse("nether:");
        if (moonBiome != null && moonBiome.startsWith("titan") && h < sea) {
            rgb = scale(0x3A2C1C, 1.0 - 0.45 * Math.min(1.0, (sea - h) / 12.0)); // Titan's dark lakes (Dec 6)
        } else if (moonBiome != null && (moonBiome.startsWith("sun") || moonBiome.startsWith("nether:")) && h < sea) {
            rgb = moonBiome.startsWith("sun") ? 0xFF7A18 : 0xD8601C; // the lava between the plates (Nov 30); the Nether's lava seas
        } else if (moonBiome != null) {
            // no water: dark maria, bright highlands (the two Moon biomes, as the surface rule paints
            // them); Mars: rust highlands, darker lowlands, white polar caps
            rgb = switch (moonBiome) {
                case "moon_mare" -> 0x5C5D60;
                case "mars_highlands" -> 0xB8643A;
                case "mars_lowlands" -> 0x8A4A2E;
                case "mars_polar" -> 0xE8E4DE;
                case "sun_photosphere" -> 0xD8501A;
                case "sun_spot" -> 0x3C2A22;
                case "sun_faculae" -> 0xFFD27A;
                case "io_plains" -> 0xD8BE45;
                case "io_frost" -> 0xEEEDE0;
                case "io_patera" -> 0x3A2E26;
                case "europa_ice" -> 0xE6EAEC;
                case "europa_lineae" -> 0x8A5A3A;
                case "europa_chaos" -> 0x9AB8D8;
                case "ganymede_grooved" -> 0xB4B0AA;
                case "ganymede_dark" -> 0x6A6460;
                case "ganymede_polar" -> 0xEEF0F2;
                case "callisto_dark" -> 0x5A5048;
                case "callisto_bright" -> 0xD8D8D0;
                case "titan_dunes" -> 0x6A4A2C;
                case "titan_highlands" -> 0xC8B48C;
                case "titan_lakes" -> 0x4A3A28;
                case "enceladus_plains" -> 0xF2F5F8;
                case "enceladus_cratered" -> 0xE2E6EA;
                case "enceladus_stripes" -> 0x7AB0E0;
                // Uranus's moons (Dec 6): grey ices, Umbriel the darkest
                case "miranda_plains" -> 0xA8A8A4;
                case "miranda_coronae" -> 0x8C8C88;
                case "miranda_cliffs" -> 0xD0D0CC;
                case "ariel_plains" -> 0xBEBEBA;
                case "ariel_ridged" -> 0xD4D4D0;
                case "ariel_chasmata" -> 0x9C9C98;
                case "umbriel_plains" -> 0x585856;
                case "umbriel_highlands" -> 0x4A4A48;
                case "umbriel_wunda" -> 0xD8D8D2;
                case "titania_plains" -> 0xAAA29A;
                case "titania_frost" -> 0xE0E2E4;
                case "titania_canyons" -> 0x7E7872;
                case "oberon_plains" -> 0x8C847C;
                case "oberon_mountain" -> 0xA8A098;
                case "oberon_craters" -> 0x403A36;
                // Triton (Dec 6): the pink polar cap, grey-green cantaloupe, pale plains
                case "triton_cap" -> 0xE6C8C0;
                case "triton_cantaloupe" -> 0x9C9A88;
                case "triton_plains" -> 0xC8C2B6;
                // Pluto and Charon (Dec 6)
                case "pluto_sputnik" -> 0xF2EAE2;
                case "pluto_uplands" -> 0xC8A68C;
                case "pluto_cthulhu" -> 0x5E2A1C;
                case "charon_plains" -> 0xA8A8A4;
                case "charon_canyons" -> 0x86868A;
                case "charon_mordor" -> 0x7A3A2A;
                case "nether:crimson_forest" -> 0x8E2222;
                case "nether:warped_forest" -> 0x1F6F6A;
                case "nether:soul_sand_valley" -> 0x5C4838;
                case "nether:basalt_deltas" -> 0x4A494F;
                case "nether:nether_wastes" -> 0x6F302C;
                default -> 0xAAA9A5;
            };
            int hw = fl.heights[j * res + Math.max(0, i - 1)], he = fl.heights[j * res + Math.min(res - 1, i + 1)];
            int hn = fl.heights[Math.max(0, j - 1) * res + i], hs = fl.heights[Math.min(res - 1, j + 1) * res + i];
            double texelBlocks = (double) Atlas.of(planet.circumference()).size() / res;
            double slope = ((hw - he) + (hn - hs)) / (2.0 * texelBlocks);
            rgb = scale(rgb, Math.max(0.6, Math.min(1.35, 1.0 + slope * 1.2)));
        } else if (h < sea) {
            boolean frozen = biome.coldEnoughToSnow(pos.set(bx, sea, bz));
            if (frozen) {
                rgb = ICE;
            } else {
                int depth = sea - h;
                rgb = scale(biome.getWaterColor(), 1.0 - 0.55 * Math.min(1.0, depth / 40.0));
            }
        } else {
            if (biome.coldEnoughToSnow(pos.set(bx, h, bz)) || holder.is(Tags.Biomes.IS_SNOWY)) rgb = SNOW;
            else if (holder.is(BiomeTags.IS_BADLANDS)) rgb = RED_SAND;
            else if (holder.is(Tags.Biomes.IS_DESERT) || holder.is(BiomeTags.IS_BEACH)) rgb = SAND;
            else {
                rgb = biome.getGrassColor(bx, bz);
                if (holder.is(BiomeTags.IS_FOREST) || holder.is(BiomeTags.IS_JUNGLE) || holder.is(BiomeTags.IS_TAIGA)) rgb = scale(rgb, 0.78);
                double rock = Math.max(0.0, Math.min(1.0, (h - (sea + 55)) / 50.0));
                rgb = mix(rgb, STONE, rock * 0.8);
            }
            // hill shading from the neighbouring texels (same face)
            int hw = fl.heights[j * res + Math.max(0, i - 1)], he = fl.heights[j * res + Math.min(res - 1, i + 1)];
            int hn = fl.heights[Math.max(0, j - 1) * res + i], hs = fl.heights[Math.min(res - 1, j + 1) * res + i];
            double texelBlocks = (double) Atlas.of(planet.circumference()).size() / res;
            double slope = ((hw - he) + (hn - hs)) / (2.0 * texelBlocks);
            rgb = scale(rgb, Math.max(0.7, Math.min(1.25, 1.0 + slope * 0.9)));
        }
        if (mark) rgb = mix(rgb, 0xFF30FF, 0.45);
        else rgb = desaturate(rgb, GlobeConfig.APPROXIMATE_DESATURATION.get());
        return 0xFF000000 | toAbgr(rgb);
    }

    private static int toAbgr(int rgb) {
        return ((rgb & 0xFF) << 16) | (rgb & 0xFF00) | ((rgb >> 16) & 0xFF);
    }

    private static int scale(int rgb, double k) {
        int r = (int) Math.min(255, ((rgb >> 16) & 0xFF) * k), g = (int) Math.min(255, ((rgb >> 8) & 0xFF) * k), b = (int) Math.min(255, (rgb & 0xFF) * k);
        return (r << 16) | (g << 8) | b;
    }

    private static int mix(int a, int b, double t) {
        int r = (int) Math.round(((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
        int g = (int) Math.round(((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
        int bl = (int) Math.round((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
        return (r << 16) | (g << 8) | bl;
    }

    private static int desaturate(int rgb, double t) {
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        int l = (int) Math.round(0.3 * r + 0.59 * g + 0.11 * b);
        return mix(rgb, (l << 16) | (l << 8) | l, t);
    }

    // ------------------------------------------------------------------ test

    /** For /spacemod test globe: survey levels, texture sizes, mipmaps and painting. */
    static void test(java.util.List<String> lines, java.util.List<String> problems) {
        if (planet == null) { problems.add("not on (or orbiting) a round planet"); return; }
        int want = Math.min(GlobeSurvey.MAX_RES, Integer.highestOneBit(Math.max(16, GlobeConfig.MAX_RESOLUTION.get())));
        int size = Atlas.of(planet.circumference()).size();
        StringBuilder sb = new StringBuilder();
        boolean surveyDone = true, texturesDone = true;
        for (int f = 0; f < 6; f++) {
            FaceLevel fl = DATA[f];
            FaceTexture t = TEXTURES[f];
            int target = fl == null ? 0 : texRes(fl);
            int mips = 0;
            if (t != null) {
                t.texture.bind();
                mips = GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL);
            }
            sb.append(String.format("%s: survey %s, texture %s (%.2f blocks per texel, %d smaller copies)%s", Face.values()[f],
                    fl == null ? "-" : fl.res, t == null ? "-" : t.res + "px", t == null ? 0.0 : (double) size / t.res, mips, f < 5 ? "; " : ""));
            if (fl == null || fl.res < want) surveyDone = false;
            if (t == null || t.res != target) texturesDone = false;
            if (t != null && mips <= 0) problems.add(Face.values()[f] + "'s texture has no smaller copies (mipmaps)");
        }
        lines.add(sb.toString());
        int seen = 0, approx = 0;
        for (int f = 0; f < 6; f++) { seen += SEEN[f]; approx += APPROX[f]; }
        lines.add(String.format("painting: %s; %.1f%% from your explored map, the rest from the survey (blended)",
                paintFace >= 0 || !QUEUE.isEmpty() ? "still going (" + (QUEUE.size() + (paintFace >= 0 ? 1 : 0)) + " face(s) left)" : "done",
                100.0 * seen / Math.max(1, seen + approx)));
        if (!surveyDone) problems.add("the survey hasn't reached " + want + " x " + want + " on every face yet (the first time it takes the server a few minutes; it is kept afterwards): run this again later");
        if (!texturesDone) problems.add("not every face has its full-size texture yet: run this again in a minute");
    }

    // ------------------------------------------------------------------ stats

    static String stats() {
        StringBuilder sb = new StringBuilder();
        long bytes = 0;
        int seen = 0, approx = 0;
        for (int f = 0; f < 6; f++) {
            FaceTexture t = TEXTURES[f];
            sb.append(Face.values()[f]).append(' ').append(t == null ? "-" : t.res + "px").append(f < 5 ? ", " : "");
            if (t != null) bytes += 4L * t.res * t.res;
            seen += SEEN[f];
            approx += APPROX[f];
        }
        int total = Math.max(1, seen + approx);
        return String.format("faces: %s | texture memory %d KB | from your explored map %.1f%%, from the world generator (approximate) %.1f%% | %d face levels received",
                sb, bytes / 1024, 100.0 * seen / total, 100.0 * approx / total, received);
    }
}
