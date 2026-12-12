package com.spacemod.seam;

import com.spacemod.planet.Atlas;
import com.spacemod.planet.Chart;
import com.spacemod.planet.Planet;
import com.spacemod.planet.RigidMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

import java.util.ArrayList;
import java.util.List;

/** Everything the server knows about how one player sees one round planet. */
public final class PlayerView {
    public final ServerLevel level;
    public final Planet planet;
    public final Atlas atlas;
    public Chart chart;

    /** Last known client position of the player (and of their vehicle). */
    public double clientX, clientZ;
    public double vehicleClientX, vehicleClientZ;
    /** Quarter turns client -> real at the player's last position. */
    public int lastTurns;

    /** Current chunk view (null until vanilla first tracks chunks for the player). */
    public ChartTrackingView current;
    Chart.Key builtKey;
    long builtCenter = Long.MIN_VALUE;
    int builtViewDistance = -1;

    /** Frame (face + map) each entity was last drawn in, per entity id: a change means "teleport, not move". */
    public final Int2ObjectMap<Object> entityMaps = new Int2ObjectOpenHashMap<>();
    double sampleX = Double.NaN, sampleZ;
    private double lastX = Double.NaN, lastY, lastZ;

    // Called once per second. Real X/Z can jump across the atlas even during
    // a one-block step. The player's client chart stays continuous across faces.
    public double sampleTravel(double y) {
        double distance = Math.hypot(Math.hypot(clientX - lastX, clientZ - lastZ), y - lastY);
        lastX = clientX;
        lastY = y;
        lastZ = clientZ;
        return distance <= 2000 ? distance : 0;
    }

    void resetMotion() {
        lastX = sampleX = Double.NaN;
        predictedChunks = 0;
        lastAhead.clear();
    }

    public int predictedChunks;
    final it.unimi.dsi.fastutil.longs.LongOpenHashSet lastAhead = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();

    // Extra client copies of already watched real chunks. Keep them out of vanilla's
    // pending set so the original copy still receives block and light changes.
    public final LongSet extraCopies = new LongOpenHashSet();
    public final LongSet sendingCopies = new LongOpenHashSet();
    public int copiesSkipped;
    public final ChunkSwaps swaps = new ChunkSwaps();

    public long sendStart;
    public int batchSize;
    public double microsPerChunk;
    public int lastBatchTick;

    public int priority(long real, boolean extraOnly, int tick) {
        int best = Integer.MAX_VALUE;
        long center = current.centerClient();
        for (Cell c : current.cellsFor(real)) {
            if (extraOnly && !extraCopies.contains(c.clientChunk())) continue;
            int dx = c.clientChunkX() - ChunkPos.getX(center);
            int dz = c.clientChunkZ() - ChunkPos.getZ(center);
            int rank = ChunkBudget.deliveryOrder(dx, dz, current.viewDistance(), swaps.deadline(c.clientChunk(), tick));
            best = Math.min(best, rank);
        }
        return best;
    }

    /** Ticket distances: 0 = loaded, 1 = block ticking, 2 = entity ticking. */
    public final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap tickets = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
    /** Whether the tickets were built for a player without vanilla player tickets (in space): then they cover every chunk in view. */
    public boolean ticketsCoverAll;

    PlayerView(ServerLevel level, Planet planet, double x, double z) {
        this.level = level;
        this.planet = planet;
        this.atlas = Atlas.of(planet.circumference());
        reset(x, z);
    }

    /** Start over at a real position, client coordinates = real ones (used on join and long teleports). */
    public void reset(double x, double z) {
        this.chart = Chart.at(atlas, x, z);
        resetMotion();
        this.clientX = this.vehicleClientX = x;
        this.clientZ = this.vehicleClientZ = z;
        this.lastTurns = chart.placePoint(x, z).clientToHome().r;
        this.entityMaps.clear();
        this.builtKey = null;
    }

    public long clientChunk() {
        return ChunkPos.asLong(Math.floorDiv((int) Math.floor(clientX), 16), Math.floorDiv((int) Math.floor(clientZ), 16));
    }

    /** Why the view is stale (diagnostics). */
    public String staleReason(int viewDistance) {
        if (current == null) return "no view yet";
        if (builtViewDistance != viewDistance) return "view distance " + builtViewDistance + " -> " + viewDistance;
        if (!chart.key().equals(builtKey)) return "chart " + builtKey + " -> " + chart.key();
        if (builtCenter != clientChunk()) return "moved a chunk";
        return "fresh";
    }

    /** True if the chunk view should be rebuilt. */
    public String builtKeyString() {
        return String.valueOf(builtKey);
    }

    public boolean stale(int viewDistance) {
        return current == null || builtViewDistance != viewDistance || builtCenter != clientChunk()
                || !chart.key().equals(builtKey);
    }

    /** Builds the chunk view around the player's client position. */
    public ChartTrackingView build(int viewDistance) {
        long center = clientChunk();
        int cx = ChunkPos.getX(center), cz = ChunkPos.getZ(center);
        List<Cell> list = new ArrayList<>();
        int r = viewDistance + 1;
        for (int i = -r; i <= r; i++) {
            for (int j = -r; j <= r; j++) {
                int x = cx + i, z = cz + j;
                if (!ChunkTrackingView.isWithinDistance(cx, cz, viewDistance, x, z, true)) continue;
                Chart.Placement p = chart.placeChunk(x, z);
                if (!p.resolved()) continue;
                RigidMap m = p.clientToHome();
                int hx = m.chunkX(x, z), hz = m.chunkZ(x, z);
                if (!Seam.foldableZ(hz * 16.0)) continue;
                list.add(new Cell(ChunkPos.asLong(x, z), atlas.toCanonicalChunkX(hx), hz, p.face(), m, m.inverse(), p.crossings()));
            }
        }
        builtKey = chart.key();
        builtCenter = center;
        builtViewDistance = viewDistance;
        return ChartTrackingView.of(center, viewDistance, list);
    }

    // ------------------------------------------------------------------ lookups for packets

    /**
     * The cell to draw a real point in: the copy with the fewest crossings (the "primary" one),
     * then the one nearest the player. Null if the point is not in view.
     */
    public Cell primaryCell(double x, double z) {
        if (current == null) return null;
        Cell best = null;
        double bestD = Double.MAX_VALUE;
        // Near a corner the face-less gap quadrant holds duplicates of land that is also drawn in
        // its own quadrant. The seamless corner view hides the gap's sections, so a copy there is
        // never the one to use (a ship or mob placed there was drawn out of place, and a moving
        // ship jumped between copies as its "fewest crossings" copy changed).
        double[] apex = chart.cornerClient();
        int[] gap = chart.gapClient();
        for (Cell c : current.cellsFor(Math.floorDiv((int) Math.floor(x), 16), Math.floorDiv((int) Math.floor(z), 16))) {
            double d = c.crossings() * 1.0e9 + Math.hypot(c.clientX(atlas, x, z) - clientX, c.clientZ(atlas, x, z) - clientZ);
            if (apex != null && gap != null) {
                double gx = c.clientChunkX() * 16 + 8 - apex[0], gz = c.clientChunkZ() * 16 + 8 - apex[1];
                if (Math.signum(gx) == gap[0] && Math.signum(gz) == gap[1]) d += 1.0e12;
            }
            if (d < bestD) {
                bestD = d;
                best = c;
            }
        }
        return best;
    }

    /** All cells showing the real block (bx, bz). */
    public List<Cell> cellsForBlock(int bx, int bz) {
        if (current == null) return List.of();
        return current.cellsFor(Math.floorDiv(bx, 16), Math.floorDiv(bz, 16));
    }
}
