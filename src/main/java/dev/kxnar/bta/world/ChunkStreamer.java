package dev.kxnar.bta.world;

import com.mojang.nbt.tags.CompoundTag;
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
import dev.kxnar.bta.worldgen.WorkerWorldHooks;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.world.chunk.provider.ChunkProviderThreadedClient;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.entity.player.Player;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.ProgressListener;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoader;
import net.minecraft.core.world.generate.chunk.ChunkGenerator;
import net.minecraft.core.world.pos.ChunkPos;
import net.minecraft.core.world.pos.ChunkPosc;

/**
 * Local provider. Loading, terrain, decoration and light all happen in a
 * {@link ChunkPipeline}. This class links finished columns into BTA's own map and
 * unlinks the ones the player has left. The superclass supplies the callback
 * and lookup ABI that the game and its patches expect.
 */
public final class ChunkStreamer extends ChunkProviderThreadedClient implements LoadedChunkLookup {
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    /** True during render-only queries that must never block waiting for ungenerated chunks. */
    public static boolean noDemand;

    private static final long WORK_PER_FRAME_NANOS = Long.getLong("btaopt.publishMicros", 2000) * 1000;
    private final Thread gameThread = Thread.currentThread();
    private final ChunkPipeline pipeline;
    private final ChunkPos scratchPos = new ChunkPos();
    /** Undecorated terrain that BTA inspects while it looks for a spawn point. */
    private final Map<ChunkPos, Chunk> spawnSearchChunks = new HashMap<>();
    /** Edit counts of the sketches when they were made. */
    private final Map<Chunk, Integer> spawnSearchEdits = new IdentityHashMap<>();

    private long publishedCount, evictedCount;
    /** What the pipeline has been asked for. */
    private LoadArea area = LoadArea.NOTHING;
    /** Columns may be loaded that are not wanted any more. */
    private boolean needsEviction;

    // Direct-mapped, and wider than any square BTA loads. After a teleport an old
    // column can share a slot with a new one, and then the newer one keeps it.
    private final Chunk[] nearby = new Chunk[128 * 128];
    /** Exact count of non-null slots in {@link #nearby} and entries in loadedChunks. When equal, misses skip the map. */
    private int nearbyCount, loadedCount;

    private ChunkPos[] sortedPositions;
    private final LongOpenHashSet loaded2x2 = new LongOpenHashSet(), loaded5x5 = new LongOpenHashSet();

    public ChunkStreamer(World world, ChunkLoader storage, ChunkGenerator generator) {
        super(world, storage, generator);
        WarmUpWorld.end();
        ClassPreloader.end();
        ChunkMemoryPool.worldOpening();
        pipeline = new ChunkPipeline(world, storage, SharedLightPages.sunlit());
        WorkerLimit.useAllWorkers();
    }

    public boolean onGameThread() {
        return gameThread == TickSlicer.logicalThread();
    }

    public ChunkPipeline pipeline() {
        return pipeline;
    }
    /** Grows whenever a column becomes resident. */
    public long publishedCount() {
        return publishedCount;
    }

    // ---- Lookup.

    private static int slot(int x, int z) {
        return x & 127 | (z & 127) << 7;
    }

    private Chunk find(int x, int z) {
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

    /** Fast lookup on the owning thread that also updates BTA's last-query cursor, or null if absent. */
    public Chunk findIfOwned(int x, int z) {
        return onGameThread() ? find(x, z) : null;
    }
    /** Same as {@link #findIfOwned} when the caller has already verified {@link #onGameThread()}. */
    public Chunk findOwned(int x, int z) {
        return find(x, z);
    }

    private Chunk findFromOtherThread(ChunkPosc key) {
        synchronized (loadedChunks) {
            return loadedChunks.get(key);
        }
    }

    /** The resident column or null. Never loads anything and never moves BTA's query cursor. */
    public Chunk peek(int x, int z) {
        Chunk chunk = nearby[slot(x, z)];
        return chunk != null && chunk.pos.x == x && chunk.pos.z == z ? chunk : null;
    }

    @Override
    public Chunk btaopt$hit(ChunkPos key) {
        return onGameThread() ? find(key.x, key.z) : null;
    }

    @Override
    public Chunk btaopt$current(int x, int z) {
        return onGameThread() && lastQueriedChunkPos.equals(x, z) ? lastQueriedChunk : null;
    }

    @Override
    public boolean btaopt$probe(int x, int z) {
        return onGameThread() ? find(x, z) != null : world.isChunkLoaded(x, z);
    }

    public Chunk lightColumn(int x, int z) {
        if (!onGameThread()) throw new IllegalStateException("lighting on foreign thread");
        return find(x, z);
    }

    @Override
    public boolean isChunkLoaded(ChunkPosc key) {
        if (!onGameThread()) return findFromOtherThread(key) != null;
        return find(key.x(), key.z()) != null || world.findingSpawnPoint && spawnSearchChunks.containsKey(key);
    }

    @Override
    public Chunk provideChunk(ChunkPosc key, boolean priority) {
        if (!onGameThread()) {
            Chunk chunk = findFromOtherThread(key);
            return chunk != null ? chunk : empty;
        }
        int x = key.x(), z = key.z();
        Chunk chunk = find(x, z);
        if (chunk != null) return chunk;
        if (world.findingSpawnPoint) return chunkForSpawnSearch(key);
        // BTA still detaches block entities from their columns after it has saved the world.
        if (!priority || worldEnded || noDemand || !isChunkValid(key)) return empty;
        // Something needs this column now. BTA would build it right here.
        followPlayer();
        dropUnloadedContents();
        insert(pipeline.waitFor(x, z));
        chunk = find(x, z);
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

    /** Whether a level preparation read of this column can only return air. */
    public boolean certainlyEmpty(int x, int z) {
        return onGameThread() && !world.findingSpawnPoint && find(x, z) == null && !isChunkValid(scratchPos.set(x, z));
    }

    @Override
    public ChunkPos[] btaopt$positions(long area) {
        if (!onGameThread() || area <= 4L * loadedChunks.size()) return null;
        if (sortedPositions == null) {
            ChunkPos[] keys = loadedChunks.keySet().toArray(new ChunkPos[0]);
            Arrays.sort(keys, Comparator.comparingInt((ChunkPos pos) -> pos.x).thenComparingInt(pos -> pos.z));
            sortedPositions = keys;
        }
        return sortedPositions;
    }

    // A positive answer holds until the next eviction. Never remember a miss.
    @Override
    public boolean btaopt$loaded(int x, int z, int maxX, int maxZ) {
        LongOpenHashSet complete = !onGameThread()
                ? null
                : maxX - x == 4 && maxZ - z == 4 ? loaded5x5 : maxX - x == 1 && maxZ - z == 1 ? loaded2x2 : null;
        if (complete == null) return world.areBlocksLoaded(x << 4, 0, z << 4, maxX << 4, 255, maxZ << 4);
        long key = (long) x << 32 | z & 0xffffffffL;
        if (complete.contains(key)) return true;
        for (int cx = x; cx <= maxX; cx++) for (int cz = z; cz <= maxZ; cz++) if (find(cx, cz) == null) return false;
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

    // ---- Streaming.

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
        // The renderer grid trails the player. Its edge needs neighbours too.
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

    /** BTA's own area, and the one around the renderer grid. */
    @Override
    public boolean isChunkValid(ChunkPosc key) {
        return super.isChunkValid(key) || area.coversWithGrid(key.x(), key.z());
    }

    @Override
    public void setCurrentChunkOver(ChunkPosc key) {
        // BTA calls this in every tick, but only another position leaves columns behind.
        if (chunkOver == null || chunkOver.x != key.x() || chunkOver.z != key.z()) needsEviction = true;
        super.setCurrentChunkOver(key);
        if (onGameThread() && !world.findingSpawnPoint) followPlayer();
    }

    private void insert(Column column) {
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
            // Several workers may have taken the same number from BTA's counter, and BTA compares entities by it.
            if (!entities.isEmpty()) for (var entity : entities) entity.id = nextEntityId++;
        }
        chunk.onLoad();
        publishedCount++;
        MeshScheduler.columnArrived(world, chunk.pos.x, chunk.pos.z);
        // A block changed on the far side of a seam while this column was being lit.
        int sides = pipeline.staleSides(column);
        if (sides != 0) relight(chunk, sides);
        int lavaTop = column.unlitLavaHeight();
        if (lavaTop >= 0 && world.getLightingEngine() instanceof LiveLightingEngine light) {
            int x = chunk.pos.x << 4, z = chunk.pos.z << 4;
            // Light gets no further than this from the lava.
            light.joinColumns(x, z, -1, 0, lavaTop + 15);
            light.joinColumns(x, z, 1, 0, lavaTop + 15);
            light.joinColumns(x, z, 0, -1, lavaTop + 15);
            light.joinColumns(x, z, 0, 1, lavaTop + 15);
        }
        pipeline.scheduleTicks(column);
    }

    private int nextEntityId = 1 << 30;

    /**
     * BTA drops the contents of unloaded columns from its lists in the next entity
     * tick. Make sure of it, because a paused game has none and because these
     * columns stay in memory and may come back with the same objects.
     */
    private void dropUnloadedContents() {
        boolean ticking = ((WorkerWorldHooks) world).btaopt$tickingBlockEntities();
        if (vacanciesInList && !ticking) {
            world.tileEntityList.removeIf(tile -> tile == VACANT);
            vacanciesInList = false;
        }
        if (unlinked.isEmpty()) return;
        var departing = ((WorkerWorldHooks) world).btaopt$unloadedEntities();
        // Each look through these lists is a long one, so there is one for all columns.
        var blockEntities = new HashSet<TileEntity>();
        var gone = new HashSet<Entity>();
        for (Chunk chunk : unlinked) {
            blockEntities.addAll(chunk.tileEntityMap.values());
            for (int i = 0; i < 16; i++) {
                var entities = chunk.getSection(i).entities;
                if (entities.isEmpty()) continue;
                // BTA never takes the player off its list. They have only moved elsewhere.
                entities.removeIf(entity -> entity instanceof Player);
                gone.addAll(entities);
            }
        }
        if (!blockEntities.isEmpty()) {
            // A block entity needed a column in the middle of its tick. The others have to stay where they are.
            if (ticking) {
                vacanciesInList = true;
                world.tileEntityList.replaceAll(tile -> blockEntities.contains(tile) ? VACANT : tile);
            } else world.tileEntityList.removeAll(blockEntities);
        }
        if (!gone.isEmpty()) {
            world.entities.removeAll(gone);
            departing.removeAll(gone);
        }
        unlinked.clear();
        pipeline.releaseRetired();
    }

    private boolean vacanciesInList;
    /** Stands in for a block entity that is gone. It lies outside of the world, so BTA passes over it. */
    private static final TileEntity VACANT = new TileEntity() {
        {
            tilePos.y = -1;
        }

        @Override
        public void readAdditionalData(CompoundTag tag) {}

        @Override
        public void writeAdditionalData(CompoundTag tag) {}
    };
    /** Columns that left since the last call. */
    private final ArrayList<Chunk> unlinked = new ArrayList<>();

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

    private void publish(long budget) {
        long deadline = System.nanoTime() + budget;
        do {
            var column = pipeline.takeFinished();
            if (column == null) break;
            insert(column);
        } while (System.nanoTime() < deadline);
        pipeline.placeDistantWrites(deadline);
    }

    /** Once per rendered frame, so new terrain does not wait for the next tick. */
    public void frame() {
        if (!onGameThread() || world.findingSpawnPoint) return;
        ChunkMemoryPool.betweenFrames();
        followPlayer();
        publish(WORK_PER_FRAME_NANOS);
    }

    @Override
    public boolean tick() {
        ++tickCount;
        if (world.findingSpawnPoint) return false;
        dropUnloadedContents();
        TickSlicer.yieldPoint();
        // The frame that follows publishes new columns, so that a frame with a tick does not do it twice.
        followPlayer();
        if (needsEviction) evict();
        return false;
    }

    /** Takes about as long as {@link #WORK_PER_FRAME_NANOS} at most, but frames may be drawn in between. */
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
            // Between two frames others may have come, and the focus may have moved.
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
        if (lastQueriedChunkPos.equals(key)) {
            lastQueriedChunkPos = MIN_POS;
            lastQueriedChunk = empty;
        }
        pipeline.retire(key.x, key.z);
        unlinked.add(chunk);
        evictedCount++;
    }

    private void save(Chunk chunk, boolean unloading) {
        if (!chunk.needsSaving(unloading)) return;
        chunk.lastSaveTime = world.getWorldTime();
        pipeline.saveLater(chunk);
    }

    @Override
    public boolean saveChunks(boolean immediately, ProgressListener progress) {
        if (immediately) {
            // BTA only knows the finished columns. Include the ones around them.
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
        // BTA goes on to update the entities of the empty world, which would load it again.
        worldEnded = true;
        super.unloadAllChunks();
        Arrays.fill(nearby, null);
        nearbyCount = loadedCount = 0;
        sortedPositions = null;
        loaded5x5.clear();
        loaded2x2.clear();
        lastQueriedChunkPos = MIN_POS;
        lastQueriedChunk = empty;
        pipeline.forget();
    }

    private boolean worldEnded;

    @Override
    public void close() {
        worldEnded = true;
        MeshScheduler.stopAll();
        super.close();
        pipeline.close();
        if (world.getLightingEngine() instanceof LiveLightingEngine light) System.out.println(light.stats());
        System.out.println(WorkerLimit.stats());
        System.out.println(TickSlicer.stats());
        System.out.println(ChunkMemoryPool.stats());
        System.out.println(ClassPreloader.stats());
        ChunkMemoryPool.worldClosed();
        System.out.println(
                "STREAM_PROVIDER ticks=" + tickCount + " published=" + publishedCount + " evictions=" + evictedCount);
    }
}
