package dev.kxnar.bta.world;

import dev.kxnar.bta.lighting.LiveLightingEngine;
import dev.kxnar.bta.lighting.SharedLightPages;
import dev.kxnar.bta.mesh.MeshScheduler;
import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.startup.ClassPreloader;
import dev.kxnar.bta.startup.WarmUpWorld;
import dev.kxnar.bta.threads.WorkerLimit;
import dev.kxnar.bta.worldgen.ChunkPipeline;
import dev.kxnar.bta.worldgen.Column;
import dev.kxnar.bta.worldgen.LoadArea;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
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
 * The columns of a singleplayer world, in place of BTA's chunk provider.
 *
 * <p>BTA generates a column when something first asks for it, and decorates it once its neighbours are there.
 * Here all of that happens in a {@link ChunkPipeline} on other threads. This class tells the pipeline which
 * columns are wanted, puts the finished ones into the world, and takes out those that the player has left.
 *
 * <p>"The game thread" also means the thread of a tick while the game thread waits for it, see
 * {@link TickSlicer}. Other threads can only look for columns, through the methods that BTA has for that.
 */
public final class ChunkStreamer extends ChunkProviderThreadedClient {
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit"), TRACE = Boolean.getBoolean("btaopt.trace");
    private static final long WORK_PER_FRAME_NANOS = Long.getLong("btaopt.publishMicros", 2000) * 1000;

    /**
     * Whoever asks for a column that is not there gets an empty one instead of waiting until it is made. For
     * code that only draws. Only on the game thread.
     */
    public static boolean neverWait;

    /** Runs something with {@link #neverWait}. */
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
    private final ChunkPipeline pipeline;
    private final UnloadedContents unloaded;
    private boolean worldEnded;

    // Finding columns.

    private static final int NEARBY_WIDTH = 128;
    /**
     * The columns by the lowest bits of their position, which is faster than BTA's map. This is wider than
     * any area that can be loaded. After a teleport an old column can still share its place with a new one,
     * which then has it.
     */
    private final Chunk[] nearby = new Chunk[NEARBY_WIDTH * NEARBY_WIDTH];
    /** While these are equal, a column that is not in {@link #nearby} is not in the map either. */
    private int nearbyCount, loadedCount;

    private final ChunkPos scratchPos = new ChunkPos();
    /** The positions of all columns by x, then z. Null after a change. */
    private ChunkPos[] sortedPositions;
    /** The lowest corners of squares of 2 and of 5 columns that are all there. */
    private final LongOpenHashSet loaded2x2 = new LongOpenHashSet(), loaded5x5 = new LongOpenHashSet();

    // Choosing and publishing columns.

    /** What the pipeline has been asked for. */
    private LoadArea area = LoadArea.NOTHING;
    /** There may be columns that are not wanted any more. */
    private boolean needsEviction;

    private long publishedCount, evictedCount;
    private int nextEntityId = 1 << 30;

    /** Terrain without decoration, which BTA looks at to find a spawn point. */
    private final Map<ChunkPos, Chunk> spawnSearchChunks = new HashMap<>();
    /** How many blocks had been changed in each when it was new. */
    private final Map<Chunk, Integer> spawnSearchEdits = new IdentityHashMap<>();

    public ChunkStreamer(World world, ChunkLoader storage, ChunkGenerator generator) {
        super(world, storage, generator);
        WarmUpWorld.end();
        ClassPreloader.end();
        ChunkMemoryPool.worldOpening();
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

    /** Grows with every column that is added to the world. */
    public long publishedCount() {
        return publishedCount;
    }

    // ---- Finding columns.

    private static int slot(int x, int z) {
        return x & NEARBY_WIDTH - 1 | (z & NEARBY_WIDTH - 1) * NEARBY_WIDTH;
    }

    /** The column or null. Only on the game thread. As in BTA, it is remembered as the last one asked for. */
    public Chunk findOnGameThread(int x, int z) {
        if (lastQueriedChunkPos.equals(x, z)) return lastQueriedChunk;
        Chunk chunk = nearby[slot(x, z)];
        if (chunk == null || chunk.pos.x != x || chunk.pos.z != z) {
            if (nearbyCount == loadedCount) {
                if (AUDIT && loadedChunks.get(scratchPos.set(x, z)) != null)
                    throw new AssertionError("missing nearby chunk");
                return null;
            }
            synchronized (loadedChunks) {
                chunk = loadedChunks.get(scratchPos.set(x, z));
            }
            if (chunk == null) return null;
        } else if (AUDIT && loadedChunks.get(chunk.pos) != chunk) throw new AssertionError("stale chunk slot");
        lastQueriedChunkPos = chunk.pos;
        lastQueriedChunk = chunk;
        return chunk;
    }

    /** The column, or null if it is not there or this is not the game thread. */
    public Chunk find(int x, int z) {
        return onGameThread() ? findOnGameThread(x, z) : null;
    }

    /** The column if it is the last one that was asked for on the game thread, else null. */
    public Chunk findIfLast(int x, int z) {
        return onGameThread() && lastQueriedChunkPos.equals(x, z) ? lastQueriedChunk : null;
    }

    /**
     * The column, or null if it is not there. Does not count as asking for it. Shortly after a teleport this
     * can miss a column.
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
        // After it has saved the world, BTA still takes the block entities out of their columns.
        if (!priority || worldEnded || neverWait || !isChunkValid(key)) return empty;
        // Something needs this column now. BTA would generate it right here.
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
        spawnSearchEdits.put(chunk, ((ChunkHooks) (Object) chunk).btaopt$edits());
        spawnSearchChunks.put(new ChunkPos(key), chunk);
        return chunk;
    }

    /** Whether asking for a block of this column can only return air, and does not generate it. */
    public boolean certainlyEmpty(int x, int z) {
        return onGameThread()
                && !world.findingSpawnPoint
                && findOnGameThread(x, z) == null
                && !isChunkValid(scratchPos.set(x, z));
    }

    /**
     * The positions of all columns by x, then z. Null if it would be about as fast to look for each of the
     * given number of columns.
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

    /** Whether all columns of a square are there. Remembers the squares that BTA asks about most. */
    public boolean areColumnsLoaded(int x, int z, int maxX, int maxZ) {
        int width = maxX - x == maxZ - z ? maxX - x + 1 : 0;
        LongOpenHashSet complete = !onGameThread() ? null : width == 5 ? loaded5x5 : width == 2 ? loaded2x2 : null;
        if (complete == null) return world.areBlocksLoaded(x << 4, 0, z << 4, maxX << 4, 255, maxZ << 4);
        long key = (long) x << 32 | z & 0xffffffffL;
        if (complete.contains(key)) return true;
        for (int cx = x; cx <= maxX; cx++)
            for (int cz = z; cz <= maxZ; cz++) if (findOnGameThread(cx, cz) == null) return false;
        complete.add(key);
        return true;
    }

    /**
     * Whether a tick can go on without waiting for a column around the player. If not, the
     * nearest one that is missing comes before all others. Between two ticks only.
     */
    public boolean surroundingsReady(double x, double z) {
        int px = (int) Math.floor(x / 16), pz = (int) Math.floor(z / 16);
        for (int r = 0; r <= 1; r++)
            for (int dz = -r; dz <= r; dz++)
                for (int dx = -r; dx <= r; dx++) {
                    if (peek(px + dx, pz + dz) != null || !isChunkValid(scratchPos.set(px + dx, pz + dz))) continue;
                    pipeline.hurry(px + dx, pz + dz);
                    return false;
                }
        pipeline.stopHurrying();
        return true;
    }

    // ---- Choosing which columns to load.

    private void followPlayer() {
        if (worldEnded) return;
        if (!spawnSearchChunks.isEmpty()) {
            // Some world types build at the spawn point they found, like the house in Indev worlds.
            for (Chunk chunk : spawnSearchChunks.values())
                if (((ChunkHooks) (Object) chunk).btaopt$edits() != spawnSearchEdits.get(chunk)) pipeline.adopt(chunk);
            spawnSearchChunks.clear();
            spawnSearchEdits.clear();
        }
        var player = Minecraft.getMinecraft().thePlayer;
        int x = player == null ? 0 : (int) player.x >> 4, z = player == null ? 0 : (int) player.z >> 4;
        // What is drawn follows the player in steps, and its outermost columns need neighbours too.
        var grid = MeshScheduler.centreOfGrid();
        boolean useGrid = grid != null && Math.abs(grid.x - x) <= 2 && Math.abs(grid.z - z) <= 2;
        var wanted = new LoadArea(
                player != null,
                x,
                z,
                useGrid ? grid.x : x,
                useGrid ? grid.z : z,
                world.renderDistance() + 1,
                chunkOver != null,
                chunkOver == null ? 0 : chunkOver.x,
                chunkOver == null ? 0 : chunkOver.z);
        if (!wanted.equals(area)) {
            area = wanted;
            needsEviction = true;
        }
        pipeline.follow(area);
    }

    /** Whether a column may be loaded: in the area that BTA has, or around what is drawn. */
    @Override
    public boolean isChunkValid(ChunkPosc key) {
        return super.isChunkValid(key) || area.coversWithGrid(key.x(), key.z());
    }

    @Override
    public void setCurrentChunkOver(ChunkPosc key) {
        // BTA calls this in every tick. Only another position can leave columns behind.
        if (chunkOver == null || chunkOver.x != key.x() || chunkOver.z != key.z()) needsEviction = true;
        super.setCurrentChunkOver(key);
        if (onGameThread() && !world.findingSpawnPoint) followPlayer();
    }

    // ---- Adding columns to the world.

    /** Once per frame, so that new terrain does not wait for the next tick. */
    public void frame() {
        if (!onGameThread() || world.findingSpawnPoint) return;
        ChunkMemoryPool.betweenFrames();
        followPlayer();
        long deadline = System.nanoTime() + WORK_PER_FRAME_NANOS;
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
            // BTA compares entities by their number, and several workers may have taken the same one.
            if (!entities.isEmpty()) for (var entity : entities) entity.id = nextEntityId++;
        }
        chunk.onLoad();
        publishedCount++;
        MeshScheduler.columnArrived(world, chunk.pos.x, chunk.pos.z);
        // Blocks may have changed next to this column after a worker had lit it.
        int sides = pipeline.staleSides(column);
        if (sides != 0) relight(chunk, sides);
        int lavaTop = column.unlitLavaHeight();
        if (lavaTop >= 0 && world.getLightingEngine() instanceof LiveLightingEngine light) {
            int x = chunk.pos.x << 4, z = chunk.pos.z << 4;
            int highestLit = lavaTop + 15;
            light.joinColumns(x, z, -1, 0, highestLit);
            light.joinColumns(x, z, 1, 0, highestLit);
            light.joinColumns(x, z, 0, -1, highestLit);
            light.joinColumns(x, z, 0, 1, highestLit);
        }
        pipeline.scheduleTicks(column);
    }

    /** Updates the light where the column meets others. For the bits see {@link ChunkPipeline#staleSides}. */
    private void relight(Chunk chunk, int sides) {
        int x = chunk.pos.x << 4, z = chunk.pos.z << 4;
        for (LightLayer layer : LightLayer.values()) {
            if (layer == LightLayer.Block && world.getLightingEngine() instanceof LiveLightingEngine light) {
                if ((sides & 0b000_001_000) != 0) light.updateStaleBlockLight(x - 1, z, x, z + 15);
                if ((sides & 0b000_100_000) != 0) light.updateStaleBlockLight(x + 15, z, x + 16, z + 15);
                if ((sides & 0b000_000_010) != 0) light.updateStaleBlockLight(x, z - 1, x + 15, z);
                if ((sides & 0b010_000_000) != 0) light.updateStaleBlockLight(x, z + 15, x + 15, z + 16);
                continue;
            }
            // Looking at the lowest layer again would let in daylight from below the world.
            int y = layer == LightLayer.Sky ? 1 : 0;
            if ((sides & 0b000_001_000) != 0) world.scheduleLightingUpdate(layer, x - 1, y, z, x, 255, z + 15);
            if ((sides & 0b000_100_000) != 0) world.scheduleLightingUpdate(layer, x + 15, y, z, x + 16, 255, z + 15);
            if ((sides & 0b000_000_010) != 0) world.scheduleLightingUpdate(layer, x, y, z - 1, x + 15, 255, z);
            if ((sides & 0b010_000_000) != 0) world.scheduleLightingUpdate(layer, x, y, z + 15, x + 15, 255, z + 16);
        }
    }

    // ---- Taking columns out of the world.

    @Override
    public boolean tick() {
        ++tickCount;
        if (world.findingSpawnPoint) return false;
        removeUnloadedContents();
        TickSlicer.yieldPoint();
        // The next frame adds new columns. This one would otherwise have a tick and do that twice.
        followPlayer();
        if (needsEviction) evict();
        return false;
    }

    private void removeUnloadedContents() {
        if (unloaded.remove()) pipeline.releaseRetired();
    }

    /** Works for about {@link #WORK_PER_FRAME_NANOS}. Frames may be drawn in between. */
    private void evict() {
        needsEviction = false;
        var leaving = new ArrayList<ChunkPos>();
        synchronized (loadedChunks) {
            for (var key : loadedChunks.keySet()) if (!isChunkValid(key)) leaving.add(key);
        }
        long left = WORK_PER_FRAME_NANOS;
        for (var key : leaving) {
            if (left < 0) {
                needsEviction = true;
                return;
            }
            TickSlicer.yieldPoint();
            long start = System.nanoTime();
            // The player may have come back in the meantime.
            if (!isChunkValid(key))
                synchronized (loadedChunks) {
                    evict(key);
                }
            left -= System.nanoTime() - start;
        }
    }

    private void evict(ChunkPos key) {
        Chunk chunk = loadedChunks.get(key);
        if (chunk == null) return;
        save(chunk, true);
        chunk.onUnload();
        loadedChunks.remove(key);
        loadedCount--;
        int slot = slot(key.x, key.z);
        if (nearby[slot] == chunk) {
            nearby[slot] = null;
            nearbyCount--;
        }
        sortedPositions = null;
        loaded5x5.clear();
        loaded2x2.clear();
        if (lastQueriedChunkPos.equals(key)) forgetLast();
        pipeline.retire(key.x, key.z);
        unloaded.add(chunk);
        evictedCount++;
    }

    private void forgetLast() {
        lastQueriedChunkPos = MIN_POS;
        lastQueriedChunk = empty;
    }

    // ---- Saving and closing.

    private void save(Chunk chunk, boolean unloading) {
        if (!chunk.needsSaving(unloading)) return;
        chunk.lastSaveTime = world.getWorldTime();
        pipeline.saveLater(chunk);
    }

    @Override
    public boolean saveChunks(boolean immediately, ProgressListener progress) {
        if (immediately) {
            // BTA only knows the columns in the world. This also saves the unfinished ones around them.
            pipeline.flush(chunkGenerator);
            return super.saveChunks(true, progress);
        }
        int saved = 0;
        synchronized (loadedChunks) {
            for (Chunk chunk : loadedChunks.values()) {
                if (!chunk.needsSaving(false)) continue;
                save(chunk, false);
                if (++saved > 6) return false;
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
        // After this BTA updates the entities once more, which must not load anything again.
        worldEnded = true;
        super.unloadAllChunks();
        Arrays.fill(nearby, null);
        nearbyCount = loadedCount = 0;
        sortedPositions = null;
        loaded5x5.clear();
        loaded2x2.clear();
        forgetLast();
        pipeline.forget();
    }

    @Override
    public void close() {
        worldEnded = true;
        MeshScheduler.stopAll();
        super.close();
        pipeline.close();
        if (TRACE) printStats();
        ChunkMemoryPool.worldClosed();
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
