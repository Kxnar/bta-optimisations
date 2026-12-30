package dev.kxnar.bta.world;

import dev.kxnar.bta.lighting.LiveLightingEngine;
import dev.kxnar.bta.lighting.SharedLightPages;
import dev.kxnar.bta.mesh.MeshScheduler;
import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.startup.Audit;
import dev.kxnar.bta.startup.ClassPreloader;
import dev.kxnar.bta.startup.WarmUpWorld;
import dev.kxnar.bta.threads.WorkerLimit;
import dev.kxnar.bta.worldgen.ChunkPipeline;
import dev.kxnar.bta.worldgen.Column;
import dev.kxnar.bta.worldgen.LoadArea;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.world.chunk.provider.ChunkProviderThreadedClient;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.ProgressListener;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoader;
import net.minecraft.core.world.generate.chunk.ChunkGenerator;
import net.minecraft.core.world.pos.ChunkPos;
import net.minecraft.core.world.pos.ChunkPosc;

/**
 * Holds the columns of a singleplayer world. Replaces BTA's chunk provider.
 *
 * <p>BTA generates a column when something first asks for it, on the game thread. Here a {@link ChunkPipeline} does that on
 * other threads. This class tells the pipeline which columns are wanted, puts the finished ones into the world, and takes
 * out those that the player has left behind.
 *
 * <p>Everything here is only for the game thread, which includes the thread of a tick while the game thread waits for it
 * (see {@link TickSlicer}). Other threads may only call the methods inherited from BTA, and {@link #find} and
 * {@link #findIfLast}, which then return null.
 */
public final class ChunkStreamer extends ChunkProviderThreadedClient {
    private static final boolean TRACE = Boolean.getBoolean("btaopt.trace");
    private static final int MAX_SAVED_AT_ONCE = 6;
    private static final long WORK_PER_FRAME_NANOS = Long.getLong("btaopt.publishMicros", 2000) * 1000;

    /** While this is true, a column that is not there yet is empty, and nobody waits until it is made. */
    public static boolean neverWait;

    /** Runs something that only draws, and would rather have an empty column than a late frame. */
    public static void withoutWaiting(Runnable action) {
        boolean before = neverWait;
        neverWait = true;
        try {
            action.run();
        } finally {
            neverWait = before;
        }
    }

    private final Thread gameThread = Thread.currentThread();
    private final ChunkMemoryPool.Session poolSession;
    private final ChunkPipeline pipeline;
    private final UnloadedContents unloaded;
    private boolean worldEnded;
    private boolean leavingThroughPortal;

    /** Wider than any area that can be loaded, and a power of two for {@link #slot}. */
    private static final int NEARBY_WIDTH = 128;
    /**
     * The columns by {@link #slot}, which is faster than BTA's map. Shortly after a teleport, an old column and a new one
     * can have the same slot. Then the new one gets it, and the old one is only in the map.
     */
    private final Chunk[] nearby = new Chunk[NEARBY_WIDTH * NEARBY_WIDTH];
    /** Last corner of each 5 by 5 square known to be loaded for entity ticks. */
    private final Chunk[] tickAreas = new Chunk[32 * 32];
    /** While these are equal, every column is in {@link #nearby}, and nobody has to look into the map. */
    private int nearbyCount, loadedCount;

    private final ChunkPos scratchPos = new ChunkPos();
    /** See {@link #positionsIfFewerThan}. Null after a change. */
    private ChunkPos[] sortedPositions;

    private LoadArea area = LoadArea.NOTHING;
    private boolean scanForEviction;
    private final ArrayList<ChunkPos> evictQueue = new ArrayList<>();

    private long publishedCount, evictedCount;
    /** Starts so high that BTA's own numbers never get there. */
    private int nextEntityId = 1 << 30;

    /** Columns without decoration, which only exist while BTA looks for a spawn point. */
    private final Map<ChunkPos, Chunk> spawnSearchChunks = new HashMap<>();
    /** What {@link ChunkHooks#btaopt$edits} was for each of them when it was new. */
    private final Map<Chunk, Integer> spawnSearchEdits = new IdentityHashMap<>();

    public ChunkStreamer(World world, ChunkLoader storage, ChunkGenerator generator) {
        super(world, storage, generator);
        WarmUpWorld.end();
        ClassPreloader.end();
        poolSession = ChunkMemoryPool.worldOpening();
        pipeline = new ChunkPipeline(world, storage, SharedLightPages.sunlit());
        unloaded = new UnloadedContents(world);
        WorkerLimit.useAllWorkers();
    }

    public boolean onGameThread() {
        return gameThread == TickSlicer.logicalThread();
    }

    public ChunkPipeline pipeline() {
        return pipeline;
    }

    /** How many columns have ever been added to the world. */
    public long publishedCount() {
        return publishedCount;
    }

    // ---- Finding columns.

    /**
     * Where a column is in {@link #nearby}. {@code x & 127} is the remainder of a division by 128, but never negative:
     * 130 gives 2, and -1 gives 127. So as the player walks on, new columns take over the slots of those left behind.
     */
    private static int slot(int x, int z) {
        return x & NEARBY_WIDTH - 1 | (z & NEARBY_WIDTH - 1) * NEARBY_WIDTH;
    }

    /** The column or null. BTA then remembers it as the last one that somebody asked for, and so do we. */
    public Chunk findOnGameThread(int x, int z) {
        if (lastQueriedChunkPos.equals(x, z)) return lastQueriedChunk;
        Chunk chunk = nearby[slot(x, z)];
        if (chunk == null || chunk.pos.x != x || chunk.pos.z != z) {
            if (nearbyCount == loadedCount) {
                if (Audit.ON && loadedChunks.get(scratchPos.set(x, z)) != null)
                    throw new AssertionError("missing nearby chunk");
                return null;
            }
            synchronized (loadedChunks) {
                chunk = loadedChunks.get(scratchPos.set(x, z));
            }
            if (chunk == null) return null;
        } else if (Audit.ON && loadedChunks.get(chunk.pos) != chunk) throw new AssertionError("stale chunk slot");
        lastQueriedChunkPos = chunk.pos;
        lastQueriedChunk = chunk;
        return chunk;
    }

    /** The column, or null if it is not there or if this is not the game thread. */
    public Chunk find(int x, int z) {
        return onGameThread() ? findOnGameThread(x, z) : null;
    }

    private static int tickSlot(int x, int z) {
        return (x & 31) | (z & 31) << 5;
    }

    /** BTA checks the same 25 columns for every entity in a column. Preserve the last successful lookup too. */
    public boolean canTickAt(int lastX, int lastZ) {
        int slot = tickSlot(lastX, lastZ);
        Chunk last = tickAreas[slot];
        if (last != null && last.pos.x == lastX && last.pos.z == lastZ) {
            lastQueriedChunkPos = last.pos;
            lastQueriedChunk = last;
            return true;
        }
        for (int x = lastX - 4; x <= lastX; x++)
            for (int z = lastZ - 4; z <= lastZ; z++) if (findOnGameThread(x, z) == null) return false;
        tickAreas[slot] = lastQueriedChunk;
        return true;
    }

    /** The column if it is the last one that somebody asked for, or else null. */
    public Chunk findIfLast(int x, int z) {
        return onGameThread() && lastQueriedChunkPos.equals(x, z) ? lastQueriedChunk : null;
    }

    /**
     * The column, or null if it is not there. BTA does not notice that somebody asked. Shortly after a teleport this can
     * miss a column that is there.
     */
    public Chunk peek(int x, int z) {
        Chunk chunk = nearby[slot(x, z)];
        return chunk != null && chunk.pos.x == x && chunk.pos.z == z ? chunk : null;
    }

    private Chunk findOnOtherThread(ChunkPosc key) {
        synchronized (loadedChunks) {
            return loadedChunks.get(key);
        }
    }

    @Override
    public boolean isChunkLoaded(ChunkPosc key) {
        if (!onGameThread()) return findOnOtherThread(key) != null;
        return findOnGameThread(key.x(), key.z()) != null
                || world.findingSpawnPoint && spawnSearchChunks.containsKey(key);
    }

    @Override
    public Chunk provideChunk(ChunkPosc key, boolean priority) {
        if (!onGameThread()) {
            Chunk chunk = findOnOtherThread(key);
            return chunk != null ? chunk : empty;
        }
        int x = key.x(), z = key.z();
        Chunk chunk = findOnGameThread(x, z);
        if (chunk != null) return chunk;
        if (world.findingSpawnPoint) return chunkForSpawnSearch(key);
        // BTA still asks for columns after it has saved the world, to take the block entities out of them.
        boolean mayWait = priority && !worldEnded && !neverWait && isChunkValid(key);
        if (!mayWait) return empty;
        followPlayer();
        removeUnloadedContents();
        publish(pipeline.waitFor(x, z));
        chunk = findOnGameThread(x, z);
        return chunk == null ? empty : chunk;
    }

    @Override
    public boolean chunkExists(ChunkPosc key) {
        return isChunkLoaded(key) || chunkLoader.chunkExists(world, key.x(), key.z());
    }

    private Chunk chunkForSpawnSearch(ChunkPosc key) {
        Chunk chunk = spawnSearchChunks.get(key);
        if (chunk != null) return chunk;
        chunk = chunkGenerator.generate(key.x(), key.z());
        chunk.fixMissingBlocks();
        chunk.isModified = false;
        spawnSearchEdits.put(chunk, ChunkHooks.of(chunk).btaopt$edits());
        spawnSearchChunks.put(new ChunkPos(key), chunk);
        return chunk;
    }

    /** Whether this column is empty and stays empty if somebody asks for one of its blocks. */
    public boolean certainlyEmpty(int x, int z) {
        return onGameThread()
                && !world.findingSpawnPoint
                && findOnGameThread(x, z) == null
                && !isChunkValid(scratchPos.set(x, z));
    }

    /**
     * The positions of all columns, sorted by x and then z. For code that would otherwise look for this many columns one by
     * one. Returns null if that would be about as fast.
     */
    public ChunkPos[] positionsIfFewerThan(long columns) {
        if (!onGameThread() || columns <= 4L * loadedChunks.size()) return null;
        if (sortedPositions == null) {
            ChunkPos[] keys = loadedChunks.keySet().toArray(new ChunkPos[0]);
            Arrays.sort(keys, Comparator.comparingInt((ChunkPos pos) -> pos.x).thenComparingInt(pos -> pos.z));
            sortedPositions = keys;
        }
        return sortedPositions;
    }

    /**
     * Whether the column of the player and the eight around it are there, so that a tick does not have to wait for them. If
     * not, asks for the nearest missing one before all others. Only call this between two ticks.
     */
    public boolean surroundingsReady(double x, double z) {
        int playerChunkX = (int) Math.floor(x / 16), playerChunkZ = (int) Math.floor(z / 16);
        for (int radius = 0; radius <= 1; radius++)
            for (int chunkZ = playerChunkZ - radius; chunkZ <= playerChunkZ + radius; chunkZ++)
                for (int chunkX = playerChunkX - radius; chunkX <= playerChunkX + radius; chunkX++) {
                    if (peek(chunkX, chunkZ) != null || !isChunkValid(scratchPos.set(chunkX, chunkZ))) continue;
                    pipeline.hurry(chunkX, chunkZ);
                    return false;
                }
        pipeline.stopHurrying();
        return true;
    }

    // ---- Choosing which columns to load.

    /** BTA moves the player to the destination coordinates before saving the source world. */
    public void throughPortal(Runnable travel) {
        boolean before = leavingThroughPortal;
        leavingThroughPortal = true;
        try {
            travel.run();
        } finally {
            leavingThroughPortal = before;
        }
    }

    private void followPlayer() {
        if (worldEnded) return;
        if (!spawnSearchChunks.isEmpty()) {
            // Some world types build something at the spawn point, like the house in Indev worlds. That has to stay.
            for (Chunk chunk : spawnSearchChunks.values())
                if (ChunkHooks.of(chunk).btaopt$edits() != spawnSearchEdits.get(chunk)) pipeline.adopt(chunk);
            spawnSearchChunks.clear();
            spawnSearchEdits.clear();
        }
        // A block lookup can still request its column. Keep the old view instead of generating a
        // second view in this dimension around the coordinates of the other end of the portal.
        if (leavingThroughPortal) {
            pipeline.follow(area);
            return;
        }
        var player = Minecraft.getMinecraft().thePlayer;
        boolean hasPlayer = player != null;
        int x = hasPlayer ? (int) player.x >> 4 : 0, z = hasPlayer ? (int) player.z >> 4 : 0;
        // The area that is drawn does not always have the player in its centre, and all of it has to be loaded.
        var grid = MeshScheduler.centreOfGrid();
        boolean useGrid = grid != null && Math.abs(grid.x - x) <= 2 && Math.abs(grid.z - z) <= 2;
        int gridX = useGrid ? grid.x : x, gridZ = useGrid ? grid.z : z;
        int radius = world.renderDistance() + 1;
        boolean hasCentre = chunkOver != null;
        int centreX = hasCentre ? chunkOver.x : 0, centreZ = hasCentre ? chunkOver.z : 0;
        if (!area.matches(hasPlayer, x, z, gridX, gridZ, radius, hasCentre, centreX, centreZ)) {
            area = new LoadArea(hasPlayer, x, z, gridX, gridZ, radius, hasCentre, centreX, centreZ);
            scanForEviction = true;
        }
        pipeline.follow(area);
    }

    /** Whether a column may be loaded, because BTA wants it or because it is in the area that is drawn. */
    @Override
    public boolean isChunkValid(ChunkPosc key) {
        return super.isChunkValid(key) || area.coversWithGrid(key.x(), key.z());
    }

    @Override
    public void setCurrentChunkOver(ChunkPosc key) {
        if (chunkOver == null || chunkOver.x != key.x() || chunkOver.z != key.z()) scanForEviction = true;
        super.setCurrentChunkOver(key);
        if (onGameThread() && !world.findingSpawnPoint) followPlayer();
    }

    // ---- Adding columns to the world.

    /** Adds finished columns to the world. To be called once per frame. */
    public void frame() {
        if (!onGameThread() || world.findingSpawnPoint) return;
        ChunkMemoryPool.betweenFrames();
        long deadline = System.nanoTime() + WORK_PER_FRAME_NANOS;
        followPlayer();
        do {
            var column = pipeline.takeFinished();
            if (column == null) break;
            publish(column);
        } while (System.nanoTime() < deadline);
        pipeline.placeDistantWrites(deadline);
    }

    private void publish(Column column) {
        Chunk chunk = column.chunk();
        synchronized (loadedChunks) {
            if (loadedChunks.putIfAbsent(chunk.pos, chunk) != null) return;
        }
        loadedCount++;
        int slot = slot(chunk.pos.x, chunk.pos.z);
        if (nearby[slot] == null) nearbyCount++;
        nearby[slot] = chunk;
        sortedPositions = null;
        chunk.lastSaveTime = world.getWorldTime();
        for (int i = 0; i < 16; i++) {
            var entities = chunk.getSection(i).entities;
            // Two entities with the same number are equal to BTA, and those from saves and workers can have any number.
            if (!entities.isEmpty()) for (var entity : entities) entity.id = nextEntityId++;
        }
        chunk.onLoad();
        publishedCount++;
        MeshScheduler.columnArrived(world, chunk.pos.x, chunk.pos.z);
        int sides = pipeline.staleSides(column);
        if (sides != 0) relight(chunk, sides);
        int highestUnlitLava = column.unlitLavaHeight();
        if (highestUnlitLava >= 0 && world.getLightingEngine() instanceof LiveLightingEngine light) {
            int x = chunk.pos.x << 4, z = chunk.pos.z << 4;
            int highestLit = highestUnlitLava + 15; // light reaches 15 blocks
            light.joinColumns(x, z, -1, 0, highestLit);
            light.joinColumns(x, z, 1, 0, highestLit);
            light.joinColumns(x, z, 0, -1, highestLit);
            light.joinColumns(x, z, 0, 1, highestLit);
        }
        pipeline.scheduleTicks(column);
    }

    /** Which of the bits of {@link ChunkPipeline#staleSides} stands for which neighbour. */
    private static final int NORTH = 1 << 1, WEST = 1 << 3, EAST = 1 << 5, SOUTH = 1 << 7;

    /** Updates the light at the border to neighbours in which blocks have changed since a worker lit this column. */
    private void relight(Chunk chunk, int sides) {
        int x = chunk.pos.x << 4, z = chunk.pos.z << 4;
        for (LightLayer layer : LightLayer.values()) {
            if (layer == LightLayer.Block && world.getLightingEngine() instanceof LiveLightingEngine light) {
                if ((sides & WEST) != 0) light.updateStaleBlockLight(x - 1, z, x, z + 15);
                if ((sides & EAST) != 0) light.updateStaleBlockLight(x + 15, z, x + 16, z + 15);
                if ((sides & NORTH) != 0) light.updateStaleBlockLight(x, z - 1, x + 15, z);
                if ((sides & SOUTH) != 0) light.updateStaleBlockLight(x, z + 15, x + 15, z + 16);
                continue;
            }
            // BTA thinks that there is daylight below the world, and an update of the lowest layer would let it in.
            int y = layer == LightLayer.Sky ? 1 : 0;
            if ((sides & WEST) != 0) world.scheduleLightingUpdate(layer, x - 1, y, z, x, 255, z + 15);
            if ((sides & EAST) != 0) world.scheduleLightingUpdate(layer, x + 15, y, z, x + 16, 255, z + 15);
            if ((sides & NORTH) != 0) world.scheduleLightingUpdate(layer, x, y, z - 1, x + 15, 255, z);
            if ((sides & SOUTH) != 0) world.scheduleLightingUpdate(layer, x, y, z + 15, x + 15, 255, z + 16);
        }
    }

    // ---- Taking columns out of the world.

    @Override
    public boolean tick() {
        ++tickCount;
        if (world.findingSpawnPoint) return false;
        removeUnloadedContents();
        TickSlicer.yieldPoint();
        followPlayer();
        if (scanForEviction || !evictQueue.isEmpty()) evictSome();
        return false;
    }

    private void removeUnloadedContents() {
        if (unloaded.remove()) pipeline.releaseRetired();
    }

    /** Takes unwanted columns out of the world for about {@link #WORK_PER_FRAME_NANOS}. */
    private void evictSome() {
        if (evictQueue.isEmpty() && scanForEviction) {
            scanForEviction = false;
            synchronized (loadedChunks) {
                for (var key : loadedChunks.keySet()) if (!isChunkValid(key)) evictQueue.add(key);
            }
        }
        long nanosLeft = WORK_PER_FRAME_NANOS;
        while (!evictQueue.isEmpty()) {
            if (nanosLeft < 0) return;
            ChunkPos key = evictQueue.remove(evictQueue.size() - 1);
            TickSlicer.yieldPoint();
            long start = System.nanoTime();
            // Frames may have been drawn in yieldPoint, and the player may have come back.
            if (!isChunkValid(key)) evict(key);
            nanosLeft -= System.nanoTime() - start;
        }
    }

    private void evict(ChunkPos key) {
        Chunk chunk;
        synchronized (loadedChunks) {
            chunk = loadedChunks.get(key);
        }
        if (chunk == null) return;
        boolean needsSave = chunk.needsSaving(true);
        if (needsSave) chunk.lastSaveTime = world.getWorldTime();
        chunk.onUnload();
        synchronized (loadedChunks) {
            loadedChunks.remove(key);
        }
        // Any of these squares could have contained the departing column.
        for (int z = key.z; z <= key.z + 4; z++)
            for (int x = key.x; x <= key.x + 4; x++) tickAreas[tickSlot(x, z)] = null;
        loadedCount--;
        int slot = slot(key.x, key.z);
        if (nearby[slot] == chunk) {
            nearby[slot] = null;
            nearbyCount--;
        }
        sortedPositions = null;
        if (lastQueriedChunkPos.equals(key)) forgetLast();
        pipeline.retire(chunk, needsSave);
        unloaded.add(chunk);
        evictedCount++;
    }

    private void forgetLast() {
        lastQueriedChunkPos = MIN_POS;
        lastQueriedChunk = empty;
    }

    // ---- Saving and closing.

    @Override
    public boolean saveChunks(boolean immediately, ProgressListener progress) {
        if (immediately) {
            // The columns that BTA does not know about, because they are not finished.
            pipeline.flush(chunkGenerator);
            return super.saveChunks(true, progress);
        }
        int saved = 0;
        synchronized (loadedChunks) {
            for (Chunk chunk : loadedChunks.values()) {
                if (!chunk.needsSaving(false)) continue;
                chunk.lastSaveTime = world.getWorldTime();
                pipeline.saveLater(chunk);
                if (++saved > MAX_SAVED_AT_ONCE) return false;
            }
        }
        return true;
    }

    @Override
    public String getInfoString() {
        return "Loaded: " + loadedChunks.size() + ", " + pipeline.summary();
    }

    @Override
    public void unloadAllChunks() {
        // BTA updates the entities once more after this, and that must not load anything again.
        worldEnded = true;
        super.unloadAllChunks();
        Arrays.fill(nearby, null);
        Arrays.fill(tickAreas, null);
        nearbyCount = loadedCount = 0;
        sortedPositions = null;
        evictQueue.clear();
        scanForEviction = false;
        forgetLast();
        // In a portal the next world needs memory before the old frame ends and its chunks can be reused.
        pipeline.forget(ChunkMemoryPool.isCurrent(poolSession));
    }

    @Override
    public void close() {
        worldEnded = true;
        MeshScheduler.stopAll();
        super.close();
        pipeline.close();
        if (TRACE) printStats();
        if (ChunkMemoryPool.worldClosed(poolSession)) ChunkMemoryPool.startFilling();
    }

    private void printStats() {
        if (world.getLightingEngine() instanceof LiveLightingEngine light) System.out.println(light.stats());
        System.out.println(WorkerLimit.stats());
        System.out.println(TickSlicer.stats());
        System.out.println(ChunkMemoryPool.stats());
        System.out.println(ClassPreloader.stats());
        System.out.println("COLUMNS ticks=" + tickCount + " published=" + publishedCount + " evicted=" + evictedCount);
    }
}
