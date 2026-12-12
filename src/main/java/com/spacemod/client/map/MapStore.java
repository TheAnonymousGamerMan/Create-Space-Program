package com.spacemod.client.map;

import com.mojang.blaze3d.platform.NativeImage;
import com.spacemod.SpaceMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.Map;

/**
 * Everything the player has seen of one planet, in REAL (canonical) block coordinates, so it is
 * the same however their own view happens to be laid out. Saved as PNG tiles under
 * .minecraft/spacemod_maps/&lt;world&gt;/&lt;dimension&gt;/:
 *  - r.&lt;rx&gt;.&lt;rz&gt;.png: 512 x 512 blocks (32 x 32 chunks), one pixel per block;
 *  - m.&lt;rx&gt;.&lt;rz&gt;.png: the same tile at 4 blocks per pixel (128 x 128), each pixel the
 *    average of the explored blocks under it;
 *  - overview.png: the whole planet at one pixel per chunk (16 blocks), averaged the same way.
 * The world map draws whichever level matches its zoom, so it stays sharp at every scale.
 * Transparent pixels are unexplored. Client thread only.
 */
public final class MapStore {
    public static final int REGION = 512; // blocks per region side

    private final Path dir;
    /** Overview extent in chunks (canonical): x in [ox, ox + w), z in [oz, oz + h). */
    public final int ox, oz, w, h;

    private final Map<Long, Region> regions = new LinkedHashMap<>(16, 0.75F, true); // LRU order
    private static final int MAX_LOADED = 48;

    public static final int MIP = 4;                 // blocks per pixel of the middle level
    private static final int MIP_SIZE = REGION / MIP; // 128
    private final Map<Long, NativeImage> mips = new LinkedHashMap<>(16, 0.75F, true);
    private final java.util.Set<Long> dirtyMips = new java.util.HashSet<>();
    private static final int MAX_MIPS = 512;          // 64 KB each

    private final NativeImage overview;
    private DynamicTexture overviewTexture;
    private ResourceLocation overviewId;
    private boolean overviewDirty, overviewChanged;
    private long lastSave;
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "spacemod map tile writer");
        thread.setDaemon(true);
        return thread;
    });
    private final ArrayDeque<Region> saveRegions = new ArrayDeque<>();
    private final ArrayDeque<Long> saveMips = new ArrayDeque<>();
    private boolean saveOverview;
    private record Pending(NativeImage source, Path path, CompletableFuture<Void> job, Runnable retry) {}
    private Pending pending;
    /** Bumps whenever anything recorded changes (the world map redraws when it does). */
    public int changes;

    /** One loaded 512 x 512 tile. */
    public static final class Region {
        final int rx, rz;
        final NativeImage image;
        boolean dirty;
        DynamicTexture texture;
        ResourceLocation textureId;
        boolean textureStale = true;

        Region(int rx, int rz, NativeImage image) {
            this.rx = rx;
            this.rz = rz;
            this.image = image;
        }
    }

    /**
     * @param circumference planet circumference in blocks (the overview covers the cube net:
     *                      the full band width and both caps)
     */
    public Path dir() { return dir; }

    public MapStore(Path dir, int circumference) {
        this.dir = dir;
        int c = circumference / 16;          // chunks around the equator
        int s = c / 4;                       // chunks per face side
        this.ox = -c / 2;
        this.w = c;
        this.oz = -s * 3 / 2;
        this.h = s * 3;
        NativeImage ov = read(dir.resolve("overview.png"));
        if (ov != null && (ov.getWidth() != w || ov.getHeight() != h)) {
            ov.close();
            ov = null;
        }
        this.overview = ov != null ? ov : blank(w, h);
    }

    private static NativeImage blank(int w, int h) {
        NativeImage img = new NativeImage(w, h, true);
        img.fillRect(0, 0, w, h, 0);
        return img;
    }

    @Nullable
    private static NativeImage read(Path p) {
        if (!Files.isRegularFile(p)) return null;
        try (InputStream in = Files.newInputStream(p)) {
            return clearVoid(NativeImage.read(in));
        } catch (IOException e) {
            SpaceMod.LOGGER.warn("Couldn't read map tile {}: {}", p, e.toString());
            return null;
        }
    }

    /**
     * Older versions saved chunks that looked empty as opaque black; no real map colour is pure
     * black, so those pixels are turned back into "unexplored" (they get recorded properly the
     * next time the player passes).
     */
    private static NativeImage clearVoid(NativeImage img) {
        for (int z = 0; z < img.getHeight(); z++)
            for (int x = 0; x < img.getWidth(); x++)
                if (img.getPixelRGBA(x, z) == MapColours.VOID) img.setPixelRGBA(x, z, 0);
        return img;
    }

    private static long key(int rx, int rz) {
        return ((long) rx << 32) ^ (rz & 0xFFFFFFFFL);
    }

    // ------------------------------------------------------------------ regions

    /** The region holding canonical block (x, z), loading or creating it. */
    public synchronized Region region(int x, int z, boolean create) {
        int rx = Math.floorDiv(x, REGION), rz = Math.floorDiv(z, REGION);
        long k = key(rx, rz);
        Region r = regions.get(k);
        if (r != null) return r;
        if (!create && noRegionFile.contains(k)) return null; // known unexplored: no disk check
        NativeImage img = read(dir.resolve("r." + rx + "." + rz + ".png"));
        if (img == null) {
            if (!create) {
                noRegionFile.add(k);
                return null;
            }
            img = blank(REGION, REGION);
        }
        noRegionFile.remove(k);
        r = new Region(rx, rz, img);
        regions.put(k, r);
        evict();
        return r;
    }

    // ------------------------------------------------------------------ loading in the background

    /** Tiles with no file on disk (never explored), so they are not looked for again. */
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet noRegionFile = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet noMipFile = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
    private final java.util.Set<Long> loading = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.concurrent.ExecutorService LOADER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "spacemod map tile loader");
        t.setDaemon(true);
        return t;
    });

    /** The full-detail tile if it is in memory; otherwise starts loading it and returns null. */
    synchronized Region regionNow(int rx, int rz) {
        long k = key(rx, rz);
        Region r = regions.get(k);
        if (r != null || noRegionFile.contains(k)) return r;
        if (loading.add(k)) LOADER.execute(() -> loadRegion(rx, rz, k));
        return null;
    }

    /** True if the tile is known to have nothing explored (no file). */
    synchronized boolean unexplored(int rx, int rz) {
        return noRegionFile.contains(key(rx, rz));
    }

    private void loadRegion(int rx, int rz, long k) {
        NativeImage img = read(dir.resolve("r." + rx + "." + rz + ".png")); // outside the lock
        synchronized (this) {
            loading.remove(k);
            if (img == null) {
                noRegionFile.add(k);
                return;
            }
            if (closed || regions.containsKey(k)) {
                img.close();
                return;
            }
            regions.put(k, new Region(rx, rz, img));
            evict();
            changes++; // the world map redraws with the sharper tile
        }
    }

    /** The middle-level tile if it is in memory; otherwise starts loading it and returns null. */
    synchronized NativeImage mipNow(int rx, int rz) {
        long k = key(rx, rz);
        NativeImage m = mips.get(k);
        if (m != null || noMipFile.contains(k) && noRegionFile.contains(k)) return m;
        long lk = k ^ 0x5A5A5A5A5A5A5A5AL; // separate key space from regions
        if (loading.add(lk)) LOADER.execute(() -> {
            synchronized (this) {
                loading.remove(lk);
                if (closed) return;
                if (mip(rx, rz, false) != null) changes++;
            }
        });
        return null;
    }

    private boolean closed;

    /**
     * While pinned (the world map drawing on several threads), nothing is freed: a thread may
     * still be reading a tile another thread's lookup would evict.
     */
    private int pins;

    public synchronized void pin() {
        pins++;
    }

    public synchronized void unpin() {
        if (--pins == 0) {
            evict();
            evictMips();
        }
    }

    private void evict() {
        if (pins > 0 || regions.size() <= MAX_LOADED) return;
        Iterator<Region> it = regions.values().iterator();
        while (regions.size() > MAX_LOADED && it.hasNext()) {
            Region r = it.next();
            if (pending != null && pending.source == r.image) finishWrite();
            if (r.dirty) save(r);
            if (r.texture != null) {
                Minecraft.getInstance().getTextureManager().release(r.textureId);
            }
            r.image.close();
            it.remove();
        }
    }

    /** Colour (ABGR, 0 = unexplored) at canonical block (x, z), or 0 if that tile isn't on disk. */
    public int colour(int x, int z) {
        Region r = region(x, z, false);
        if (r == null) return 0;
        return r.image.getPixelRGBA(Math.floorMod(x, REGION), Math.floorMod(z, REGION));
    }

    // ------------------------------------------------------------------ coarser levels

    /** Colour at canonical block (x, z) at detail level 0 (1 block), 1 (4 blocks) or 2 (16 blocks). */
    public int colour(int level, int x, int z) {
        return level == 0 ? colour(x, z) : level == 1 ? mipColour(x, z) : overviewColour(x, z);
    }

    /** Middle level (4 blocks per pixel) at canonical block (x, z); 0 if unexplored. */
    public int mipColour(int x, int z) {
        NativeImage m = mip(Math.floorDiv(x, REGION), Math.floorDiv(z, REGION), false);
        if (m == null) return 0;
        return m.getPixelRGBA(Math.floorMod(x, REGION) / MIP, Math.floorMod(z, REGION) / MIP);
    }

    /** The middle-level image of a tile: from disk, else built from the full tile, else null/new. */
    private synchronized NativeImage mip(int rx, int rz, boolean create) {
        long k = key(rx, rz);
        NativeImage m = mips.get(k);
        if (m != null) return m;
        m = noMipFile.contains(k) ? null : read(dir.resolve("m." + rx + "." + rz + ".png"));
        if (m == null) {
            Region r = region(rx * REGION, rz * REGION, false);
            if (r == null && !create) {
                noMipFile.add(k);
                return null;
            }
            noMipFile.remove(k);
            m = blank(MIP_SIZE, MIP_SIZE);
            mips.put(k, m);
            if (r != null) { // a tile recorded before levels existed: build all its levels once
                for (int cz = 0; cz < REGION / 16; cz++)
                    for (int cx = 0; cx < REGION / 16; cx++) updateLevels(rx * (REGION / 16) + cx, rz * (REGION / 16) + cz);
            }
        } else {
            mips.put(k, m);
        }
        evictMips();
        return m;
    }

    private void evictMips() {
        if (pins > 0) return;
        while (mips.size() > MAX_MIPS) {
            Iterator<Map.Entry<Long, NativeImage>> it = mips.entrySet().iterator();
            Map.Entry<Long, NativeImage> e = it.next();
            if (pending != null && pending.source == e.getValue()) finishWrite();
            if (dirtyMips.remove(e.getKey())) saveMip(e.getKey(), e.getValue());
            e.getValue().close();
            it.remove();
        }
    }

    /**
     * Recomputes the coarser levels for one real chunk from its recorded blocks: the 4-block
     * pixels and the chunk's overview pixel are averages of the explored blocks under them.
     */
    public synchronized void updateLevels(int chunkX, int chunkZ) {
        int x0 = chunkX * 16, z0 = chunkZ * 16;
        Region r = region(x0, z0, false);
        if (r == null) return;
        int rx = Math.floorDiv(x0, REGION), rz = Math.floorDiv(z0, REGION);
        NativeImage m = mip(rx, rz, true);
        int lx0 = Math.floorMod(x0, REGION), lz0 = Math.floorMod(z0, REGION);
        long[] all = new long[4];
        boolean mipChanged = false;
        for (int bz = 0; bz < 16; bz += MIP) {
            for (int bx = 0; bx < 16; bx += MIP) {
                long[] sum = new long[4];
                for (int dz = 0; dz < MIP; dz++)
                    for (int dx = 0; dx < MIP; dx++) add(sum, r.image.getPixelRGBA(lx0 + bx + dx, lz0 + bz + dz));
                int c = average(sum);
                int mx = (lx0 + bx) / MIP, mz = (lz0 + bz) / MIP;
                if (m.getPixelRGBA(mx, mz) != c) {
                    m.setPixelRGBA(mx, mz, c);
                    mipChanged = true;
                }
                for (int i = 0; i < 4; i++) all[i] += sum[i];
            }
        }
        if (mipChanged) dirtyMips.add(key(rx, rz));
        int px = chunkX - ox, pz = chunkZ - oz;
        int c = average(all);
        if (px >= 0 && pz >= 0 && px < w && pz < h && overview.getPixelRGBA(px, pz) != c) {
            overview.setPixelRGBA(px, pz, c);
            overviewDirty = true;
            overviewChanged = true;
        }
    }

    /** Adds an ABGR pixel to a running sum {count, r, g, b}; unexplored pixels don't count. */
    private static void add(long[] sum, int abgr) {
        if ((abgr >>> 24) == 0 || abgr == MapColours.VOID) return;
        sum[0]++;
        sum[1] += abgr & 0xFF;
        sum[2] += (abgr >> 8) & 0xFF;
        sum[3] += (abgr >> 16) & 0xFF;
    }

    private static int average(long[] sum) {
        if (sum[0] == 0) return 0;
        int r = (int) (sum[1] / sum[0]), g = (int) (sum[2] / sum[0]), b = (int) (sum[3] / sum[0]);
        return 0xFF000000 | b << 16 | g << 8 | r;
    }

    private void saveMip(long k, NativeImage m) {
        int rx = (int) (k >> 32), rz = (int) k;
        try {
            Files.createDirectories(dir);
            m.writeToFile(dir.resolve("m." + rx + "." + rz + ".png"));
        } catch (IOException e) {
            SpaceMod.LOGGER.warn("Couldn't save map level tile {},{}: {}", rx, rz, e.toString());
        }
    }

    private java.util.ArrayDeque<long[]> upgrades;

    /**
     * Builds the averaged levels for one tile saved before they existed (call now and then);
     * returns false when there is nothing left to do.
     */
    public boolean upgradeOne() {
        if (upgrades == null) {
            upgrades = new java.util.ArrayDeque<>();
            try (var files = Files.list(dir)) {
                files.forEach(f -> {
                    String n = f.getFileName().toString();
                    if (!n.startsWith("r.") || !n.endsWith(".png")) return;
                    String[] parts = n.substring(2, n.length() - 4).split("\\.");
                    if (parts.length != 2) return;
                    try {
                        int rx = Integer.parseInt(parts[0]), rz = Integer.parseInt(parts[1]);
                        if (!Files.exists(dir.resolve("m." + rx + "." + rz + ".png"))) upgrades.add(new long[]{rx, rz});
                    } catch (NumberFormatException ignored) {
                    }
                });
            } catch (IOException ignored) {
                // no folder yet: nothing to upgrade
            }
        }
        long[] t = upgrades.poll();
        if (t == null) return false;
        mip((int) t[0], (int) t[1], false);
        dirtyMips.add(key((int) t[0], (int) t[1]));
        return true;
    }

    /**
     * Fast repeated reads at one detail level (for drawing a whole image): remembers the last
     * tile used, so neighbouring pixels skip the lookups.
     */
    public final class Sampler {
        private final int level;
        private final boolean wait;
        private int lastRx = Integer.MIN_VALUE, lastRz;
        private NativeImage last;
        private int lastLevel; // detail level of {@code last}; 2 = use the overview

        /** A sampler that loads tiles from disk when it needs them. */
        public Sampler(int level) {
            this(level, true);
        }

        /**
         * @param wait false: never wait for the disk. A tile not in memory yet is asked for in the
         *             background and the coarser level already in memory is used meanwhile.
         */
        public Sampler(int level, boolean wait) {
            this.level = level;
            this.wait = wait;
        }

        public int colour(int x, int z) {
            if (level == 2) return overviewColour(x, z);
            int rx = Math.floorDiv(x, REGION), rz = Math.floorDiv(z, REGION);
            if (rx != lastRx || rz != lastRz) {
                lastRx = rx;
                lastRz = rz;
                lastLevel = level;
                if (wait) {
                    if (level == 0) {
                        Region r = region(x, z, false);
                        last = r == null ? null : r.image;
                    } else {
                        last = mip(rx, rz, false);
                    }
                } else if (unexplored(rx, rz)) {
                    last = null;
                } else {
                    if (level == 0) {
                        Region r = regionNow(rx, rz);
                        last = r == null ? null : r.image;
                    } else {
                        last = null;
                    }
                    if (last == null) { // not in memory yet: the middle level, else the overview
                        last = mipNow(rx, rz);
                        lastLevel = last != null ? 1 : 2;
                    }
                }
            }
            if (lastLevel == 2) return overviewColour(x, z);
            if (last == null) return 0;
            int lx = Math.floorMod(x, REGION), lz = Math.floorMod(z, REGION);
            return lastLevel == 0 ? last.getPixelRGBA(lx, lz) : last.getPixelRGBA(lx / MIP, lz / MIP);
        }
    }

    /** Overview colour (one pixel per chunk) at canonical block (x, z); 0 if unexplored or outside. */
    public int overviewColour(int x, int z) {
        int px = (x >> 4) - ox, pz = (z >> 4) - oz;
        if (px < 0 || pz < 0 || px >= w || pz >= h) return 0;
        return overview.getPixelRGBA(px, pz);
    }

    /** Records one column. */
    public synchronized void put(int x, int z, int abgr) {
        if (abgr == MapColours.VOID || abgr == 0) return; // nothing real to record
        Region r = region(x, z, true);
        int lx = Math.floorMod(x, REGION), lz = Math.floorMod(z, REGION);
        if (r.image.getPixelRGBA(lx, lz) != abgr) {
            r.image.setPixelRGBA(lx, lz, abgr);
            r.dirty = true;
            changes++;
            r.textureStale = true;
        }
    }

    /** Texture of a region for drawing (null if never explored). */
    @Nullable
    public ResourceLocation regionTexture(int rx, int rz) {
        Region r = region(rx * REGION, rz * REGION, false);
        if (r == null) return null;
        if (r.texture == null) {
            r.texture = new DynamicTexture(REGION, REGION, false);
            r.textureId = Minecraft.getInstance().getTextureManager()
                    .register("spacemod_map_" + (rx & 0xFFFF) + "_" + (rz & 0xFFFF), r.texture);
        }
        if (r.textureStale) {
            r.texture.getPixels().copyFrom(r.image);
            r.texture.upload();
            r.textureStale = false;
        }
        return r.textureId;
    }

    /** Texture of the whole-planet overview (one pixel per chunk). */
    public ResourceLocation overviewTexture() {
        if (overviewTexture == null) {
            overviewTexture = new DynamicTexture(w, h, false);
            overviewId = Minecraft.getInstance().getTextureManager().register("spacemod_map_overview", overviewTexture);
            overviewChanged = true;
        }
        if (overviewChanged) {
            overviewTexture.getPixels().copyFrom(overview);
            overviewTexture.upload();
            overviewChanged = false;
        }
        return overviewId;
    }

    // ------------------------------------------------------------------ saving

    private static void writeSnapshot(NativeImage image, Path path) throws IOException {
        Files.createDirectories(path.getParent());
        Path temp = Files.createTempFile(path.getParent(), "map-", ".tmp");
        try {
            image.writeToFile(temp);
            try {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    // Only one detached snapshot per store. The worker never takes the store
    // lock or reads live pixels. Completion never clears edits made after copy.
    private void submit(NativeImage source, Path path, Runnable retry) {
        NativeImage copy = new NativeImage(source.format(), source.getWidth(), source.getHeight(), false);
        try {
            copy.copyFrom(source);
            CompletableFuture<Void> job = CompletableFuture.runAsync(() -> {
                try (copy) {
                    writeSnapshot(copy, path);
                } catch (IOException e) {
                    throw new CompletionException(e);
                }
            }, WRITER);
            pending = new Pending(source, path, job, retry);
        } catch (RuntimeException e) {
            copy.close();
            retry.run();
            SpaceMod.LOGGER.warn("Couldn't queue map image {}", path, e);
        }
    }

    private void finishWrite() {
        Pending write = pending;
        if (write == null) return;
        try {
            write.job.join();
        } catch (CompletionException e) {
            write.retry.run();
            SpaceMod.LOGGER.warn("Couldn't save map image {}: {}", write.path, e.getCause().toString());
        } finally {
            pending = null;
        }
    }

    /** Periodic saves copy at most one image per client tick. On close, drain
     * the writer before flushing the latest versions and freeing live images. */
    public synchronized void save(boolean all) {
        if (!all && (closed || (pending != null && !pending.job.isDone()))) return;
        finishWrite();
        long now = System.currentTimeMillis();
        if (!all) {
            if (saveRegions.isEmpty() && saveMips.isEmpty() && !saveOverview) {
                if (now - lastSave < 30_000) return;
                lastSave = now;
                for (Region r : regions.values()) if (r.dirty) saveRegions.add(r);
                saveMips.addAll(dirtyMips);
                saveOverview = overviewDirty;
            }
            while (!saveRegions.isEmpty()) {
                Region r = saveRegions.remove();
                if (!r.dirty || !regions.containsValue(r)) continue;
                r.dirty = false;
                submit(r.image, dir.resolve("r." + r.rx + "." + r.rz + ".png"), () -> r.dirty = true);
                return;
            }
            while (!saveMips.isEmpty()) {
                long k = saveMips.remove();
                if (!dirtyMips.remove(k)) continue;
                NativeImage image = mips.get(k);
                if (image == null) continue;
                submit(image, dir.resolve("m." + (int) (k >> 32) + "." + (int) k + ".png"), () -> dirtyMips.add(k));
                return;
            }
            if (saveOverview && overviewDirty) {
                overviewDirty = false;
                submit(overview, dir.resolve("overview.png"), () -> overviewDirty = true);
            }
            saveOverview = false;
            return;
        }
        saveRegions.clear();
        saveMips.clear();
        saveOverview = false;
        lastSave = now;
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            SpaceMod.LOGGER.warn("Couldn't create map folder {}: {}", dir, e.toString());
            return;
        }
        for (Region r : regions.values()) if (r.dirty) save(r);
        for (Long k : dirtyMips) {
            NativeImage m = mips.get(k);
            if (m != null) saveMip(k, m);
        }
        dirtyMips.clear();
        if (overviewDirty) {
            try {
                overview.writeToFile(dir.resolve("overview.png"));
                overviewDirty = false;
            } catch (IOException e) {
                SpaceMod.LOGGER.warn("Couldn't save map overview: {}", e.toString());
            }
        }
    }

    private void save(Region r) {
        try {
            Files.createDirectories(dir);
            r.image.writeToFile(dir.resolve("r." + r.rx + "." + r.rz + ".png"));
            r.dirty = false;
        } catch (IOException e) {
            SpaceMod.LOGGER.warn("Couldn't save map tile {},{}: {}", r.rx, r.rz, e.toString());
        }
    }

    /** Saves everything and frees memory and textures. */
    public void close() {
        synchronized (this) {
            closed = true;
        }
        save(true);
        synchronized (this) {
            closeAll();
        }
    }

    private void closeAll() {
        var textures = Minecraft.getInstance().getTextureManager();
        for (Region r : regions.values()) {
            if (r.texture != null) textures.release(r.textureId);
            r.image.close();
        }
        regions.clear();
        for (NativeImage m : mips.values()) m.close();
        mips.clear();
        if (overviewTexture != null) textures.release(overviewId);
        overview.close();
    }
}
