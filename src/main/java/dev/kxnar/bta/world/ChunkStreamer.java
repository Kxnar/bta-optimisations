package dev.kxnar.bta.world;

import com.mojang.nbt.tags.CompoundTag;
import dev.kxnar.bta.lighting.LiveLightingEngine;
import dev.kxnar.bta.lighting.SharedLightPages;
import dev.kxnar.bta.mesh.MeshScheduler;
import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.startup.ClassPreloader;
import dev.kxnar.bta.startup.WarmUpWorld;
import dev.kxnar.bta.threads.WorkerPool;
import dev.kxnar.bta.worldgen.ChunkPipeline;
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
 * {@link DrawPipelines}. This class links finished columns into BTA's own map and
 * unlinks the ones the player has left. The superclass supplies the callback
 * and lookup ABI that the game and its patches expect.
 */
public final class ChunkStreamer extends ChunkProviderThreadedClient implements LoadedChunkLookup {
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    /** True during render-only queries that must never block waiting for ungenerated chunks. */
    public static boolean noDemand;

    private static final long FRAME_NS = Long.getLong("btaopt.publishMicros", 2000) * 1000;
    private final Thread owner = Thread.currentThread();
    private final ChunkPipeline pipeline;
    private final ChunkPos probe = new ChunkPos();
    /** Undecorated terrain that BTA inspects while it looks for a spawn point. */
    private final Map<ChunkPos, Chunk> sketches = new HashMap<>();
    /** Edit counts of the sketches when they were made. */
    private final Map<Chunk, Integer> drawn = new IdentityHashMap<>();

    private long published, evictions;
    private int px, pz, gx, gz, radius = -1;
    private boolean player, crowded;

    // Direct-mapped, and wider than any square BTA loads. After a teleport an old
    // column can share a slot with a new one, and then the newer one keeps it.
    private final Chunk[] nearby = new Chunk[128 * 128];
    /** Exact count of non-null slots in {@link #nearby} and entries in loadedChunks. When equal, misses skip the map. */
    private int nearbyCount, loadedCount;

    private ChunkPos[] positions;
    private final LongOpenHashSet deadlineSquares = new LongOpenHashSet(), surrounded = new LongOpenHashSet();

    public ChunkStreamer(World world, ChunkLoader storage, ChunkGenerator generator) {
        super(world, storage, generator);
        WarmUpWorld.end();
        ClassPreloader.end();
        ChunkMemoryPool.open();
        pipeline = new ChunkPipeline(world, storage, SharedLightPages.sunlight());
        WorkerPool.rally();
    }

    public boolean owns() {
        return owner == TickSlicer.self();
    }

    public ChunkPipeline pipeline() {
        return pipeline;
    }
    /** Grows whenever a column becomes resident. */
    public long published() {
        return published;
    }

    // ---- Lookup.

    private static int slot(int x, int z) {
        return x & 127 | (z & 127) << 7;
    }

    private Chunk find(int x, int z) {
        if (lastQueriedChunkPos.equals(x, z)) return lastQueriedChunk;
        Chunk c = nearby[slot(x, z)];
        if (c == null || c.pos.x != x || c.pos.z != z) {
            if (nearbyCount == loadedCount) {
                if (AUDIT && loadedChunks.get(probe.set(x, z)) != null)
                    throw new AssertionError("missing nearby chunk");
                return null;
            }
            synchronized (loadedChunks) {
                c = loadedChunks.get(probe.set(x, z));
            }
            if (c == null) return null;
        } else if (AUDIT && loadedChunks.get(c.pos) != c) throw new AssertionError("stale chunk slot");
        lastQueriedChunkPos = c.pos;
        lastQueriedChunk = c;
        return c;
    }

    /** Fast lookup on the owning thread that also updates BTA's last-query cursor, or null if absent. */
    public Chunk loadless(int x, int z) {
        return owns() ? find(x, z) : null;
    }
    /** Same as {@link #loadless} when the caller has already verified {@link #owns()}. */
    public Chunk findOwned(int x, int z) {
        return find(x, z);
    }

    private Chunk foreign(ChunkPosc key) {
        synchronized (loadedChunks) {
            return loadedChunks.get(key);
        }
    }

    /** The resident column or null. Never loads anything and never moves BTA's query cursor. */
    public Chunk resident(int x, int z) {
        Chunk c = nearby[slot(x, z)];
        return c != null && c.pos.x == x && c.pos.z == z ? c : null;
    }

    @Override
    public Chunk btaopt$hit(ChunkPos key) {
        return owns() ? find(key.x, key.z) : null;
    }

    @Override
    public Chunk btaopt$current(int x, int z) {
        return owns() && lastQueriedChunkPos.equals(x, z) ? lastQueriedChunk : null;
    }

    @Override
    public boolean btaopt$probe(int x, int z) {
        return owns() ? find(x, z) != null : world.isChunkLoaded(x, z);
    }

    public Chunk lightColumn(int x, int z) {
        if (!owns()) throw new IllegalStateException("lighting on foreign thread");
        return find(x, z);
    }

    @Override
    public boolean isChunkLoaded(ChunkPosc key) {
        if (!owns()) return foreign(key) != null;
        return find(key.x(), key.z()) != null || world.findingSpawnPoint && sketches.containsKey(key);
    }

    @Override
    public Chunk provideChunk(ChunkPosc key, boolean priority) {
        if (!owns()) {
            Chunk c = foreign(key);
            return c != null ? c : empty;
        }
        int x = key.x(), z = key.z();
        Chunk c = find(x, z);
        if (c != null) return c;
        if (world.findingSpawnPoint) return sketch(key);
        // BTA still detaches block entities from their columns after it has saved the world.
        if (!priority || over || noDemand || !isChunkValid(key)) return empty;
        // Something needs this column now. BTA would build it right here.
        focus();
        letGo();
        insert(pipeline.demand(x, z));
        c = find(x, z);
        return c == null ? empty : c;
    }

    @Override
    public boolean chunkExists(ChunkPosc key) {
        return isChunkLoaded(key) || chunkLoader.chunkExists(world, key.x(), key.z());
    }

    private Chunk sketch(ChunkPosc key) {
        Chunk c = sketches.get(key);
        if (c != null) return c;
        c = chunkGenerator.generate(key.x(), key.z());
        c.fixMissingBlocks();
        c.isModified = false;
        drawn.put(c, ((ChunkHooks) (Object) c).btaopt$edits());
        sketches.put(new ChunkPos(key), c);
        return c;
    }

    /** Whether a level preparation read of this column can only return air. */
    public boolean emptyProbe(int x, int z) {
        return owns() && !world.findingSpawnPoint && find(x, z) == null && !isChunkValid(probe.set(x, z));
    }

    @Override
    public ChunkPos[] btaopt$positions(long area) {
        if (!owns() || area <= 4L * loadedChunks.size()) return null;
        if (positions == null) {
            ChunkPos[] keys = loadedChunks.keySet().toArray(new ChunkPos[0]);
            Arrays.sort(keys, Comparator.comparingInt((ChunkPos p) -> p.x).thenComparingInt(p -> p.z));
            positions = keys;
        }
        return positions;
    }

    // A positive answer holds until the next eviction. Never remember a miss.
    @Override
    public boolean btaopt$loaded(int x, int z, int maxX, int maxZ) {
        LongOpenHashSet complete = !owns()
                ? null
                : maxX - x == 4 && maxZ - z == 4 ? surrounded : maxX - x == 1 && maxZ - z == 1 ? deadlineSquares : null;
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
    public boolean settled(double x, double z) {
        int px = (int) Math.floor(x / 16), pz = (int) Math.floor(z / 16);
        for (int r = 0; r <= 1; r++)
            for (int dz = -r; dz <= r; dz++)
                for (int dx = -r; dx <= r; dx++) {
                    if (resident(px + dx, pz + dz) != null || !isChunkValid(probe.set(px + dx, pz + dz))) continue;
                    pipeline.ask(px + dx, pz + dz);
                    return false;
                }
        pipeline.calm();
        return true;
    }

    // ---- Streaming.

    private void focus() {
        if (over) return;
        if (!sketches.isEmpty()) {
            // Some world types build at the spawn point they found, like the house in Indev worlds.
            for (Chunk c : sketches.values())
                if (((ChunkHooks) (Object) c).btaopt$edits() != drawn.get(c)) pipeline.adopt(c);
            sketches.clear();
            drawn.clear();
        }
        var p = Minecraft.getMinecraft().thePlayer;
        int x = p == null ? 0 : (int) p.x >> 4, z = p == null ? 0 : (int) p.z >> 4, r = world.renderDistance() + 1;
        // The renderer grid trails the player. Its edge needs neighbours too.
        var grid = MeshScheduler.middle();
        int mx = x, mz = z;
        if (grid != null && Math.abs(grid.x - x) <= 2 && Math.abs(grid.z - z) <= 2) {
            mx = grid.x;
            mz = grid.z;
        }
        if (x != px || z != pz || r != radius || mx != gx || mz != gz || player != (p != null)) {
            px = x;
            pz = z;
            gx = mx;
            gz = mz;
            radius = r;
            player = p != null;
            crowded = true;
        }
        pipeline.focus(
                player,
                x,
                z,
                mx,
                mz,
                r,
                chunkOver != null,
                chunkOver == null ? 0 : chunkOver.x,
                chunkOver == null ? 0 : chunkOver.z);
    }

    /** BTA's own area, and the one around the renderer grid. */
    @Override
    public boolean isChunkValid(ChunkPosc key) {
        return super.isChunkValid(key) || player && Math.max(Math.abs(key.x() - gx), Math.abs(key.z() - gz)) <= radius;
    }

    @Override
    public void setCurrentChunkOver(ChunkPosc key) {
        // BTA calls this in every tick, but only another position leaves columns behind.
        if (chunkOver == null || chunkOver.x != key.x() || chunkOver.z != key.z()) crowded = true;
        super.setCurrentChunkOver(key);
        if (owns() && !world.findingSpawnPoint) focus();
    }

    private void insert(ChunkPipeline.Cell cell) {
        Chunk chunk = cell.chunk();
        synchronized (loadedChunks) {
            if (loadedChunks.putIfAbsent(chunk.pos, chunk) != null) return;
        }
        loadedCount++;
        int s = slot(chunk.pos.x, chunk.pos.z);
        if (nearby[s] == null) nearbyCount++;
        nearby[s] = chunk;
        positions = null;
        chunk.lastSaveTime = world.getWorldTime();
        for (int i = 0; i < 16; i++) {
            var entities = chunk.getSection(i).entities;
            // Several workers may have taken the same number from BTA's counter, and BTA compares entities by it.
            if (!entities.isEmpty()) for (var entity : entities) entity.id = nextEntity++;
        }
        chunk.onLoad();
        published++;
        MeshScheduler.arrived(world, chunk.pos.x, chunk.pos.z);
        // A block changed on the far side of a seam while this column was being lit.
        int sides = pipeline.staleSides(cell);
        if (sides != 0) relight(chunk, sides);
        int dark = ChunkPipeline.dark(cell);
        if (dark >= 0 && world.getLightingEngine() instanceof LiveLightingEngine light) {
            int x = chunk.pos.x << 4, z = chunk.pos.z << 4;
            // Light gets no further than this from the lava.
            light.meet(x, z, -1, 0, dark + 15);
            light.meet(x, z, 1, 0, dark + 15);
            light.meet(x, z, 0, -1, dark + 15);
            light.meet(x, z, 0, 1, dark + 15);
        }
        pipeline.scheduleTicks(cell);
    }

    private int nextEntity = 1 << 30;

    /**
     * BTA drops the contents of unloaded columns from its lists in the next entity
     * tick. Make sure of it, because a paused game has none and because these
     * columns stay in memory and may come back with the same objects.
     */
    private void letGo() {
        boolean ticking = ((WorkerWorldHooks) world).btaopt$ticking();
        if (vacant && !ticking) {
            world.tileEntityList.removeIf(tile -> tile == VACANT);
            vacant = false;
        }
        if (unlinked.isEmpty()) return;
        var departing = ((WorkerWorldHooks) world).btaopt$departing();
        // Each look through these lists is a long one, so there is one for all columns.
        var tiles = new HashSet<TileEntity>();
        var gone = new HashSet<Entity>();
        for (Chunk c : unlinked) {
            tiles.addAll(c.tileEntityMap.values());
            for (int i = 0; i < 16; i++) {
                var entities = c.getSection(i).entities;
                if (entities.isEmpty()) continue;
                // BTA never takes the player off its list. They have only moved elsewhere.
                entities.removeIf(entity -> entity instanceof Player);
                gone.addAll(entities);
            }
        }
        if (!tiles.isEmpty()) {
            // A block entity needed a column in the middle of its tick. The others have to stay where they are.
            if (ticking) {
                vacant = true;
                world.tileEntityList.replaceAll(tile -> tiles.contains(tile) ? VACANT : tile);
            } else world.tileEntityList.removeAll(tiles);
        }
        if (!gone.isEmpty()) {
            world.entities.removeAll(gone);
            departing.removeAll(gone);
        }
        unlinked.clear();
        pipeline.release();
    }

    private boolean vacant;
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

    private void relight(Chunk c, int sides) {
        int x = c.pos.x << 4, z = c.pos.z << 4;
        for (LightLayer layer : LightLayer.values()) {
            if (layer == LightLayer.Block && world.getLightingEngine() instanceof LiveLightingEngine light) {
                if ((sides & 0b000_001_000) != 0) light.refresh(x - 1, z, x, z + 15);
                if ((sides & 0b000_100_000) != 0) light.refresh(x + 15, z, x + 16, z + 15);
                if ((sides & 0b000_000_010) != 0) light.refresh(x, z - 1, x + 15, z);
                if ((sides & 0b010_000_000) != 0) light.refresh(x, z + 15, x + 15, z + 16);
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
            var cell = pipeline.next();
            if (cell == null) break;
            insert(cell);
        } while (System.nanoTime() < deadline);
        pipeline.settleSpills(deadline);
    }

    /** Once per rendered frame, so new terrain does not wait for the next tick. */
    public void frame() {
        if (!owns() || world.findingSpawnPoint) return;
        ChunkMemoryPool.frame();
        focus();
        publish(FRAME_NS);
    }

    @Override
    public boolean tick() {
        ++tickCount;
        if (world.findingSpawnPoint) return false;
        letGo();
        TickSlicer.pause();
        // The frame that follows publishes new columns, so that a frame with a tick does not do it twice.
        focus();
        if (crowded) evict();
        return false;
    }

    /** Takes about as long as {@link #FRAME_NS} at most, but frames may be drawn in between. */
    private void evict() {
        crowded = false;
        var leaving = new ArrayList<ChunkPos>();
        synchronized (loadedChunks) {
            for (var key : loadedChunks.keySet()) if (!isChunkValid(key)) leaving.add(key);
        }
        long left = FRAME_NS;
        for (var key : leaving) {
            if (left < 0) {
                crowded = true;
                return;
            }
            TickSlicer.pause();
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
        Chunk c = loadedChunks.get(key);
        if (c == null) return;
        save(c, true);
        c.onUnload();
        loadedChunks.remove(key);
        loadedCount--;
        int slot = slot(key.x, key.z);
        if (nearby[slot] == c) {
            nearby[slot] = null;
            nearbyCount--;
        }
        positions = null;
        surrounded.clear();
        deadlineSquares.clear();
        if (lastQueriedChunkPos.equals(key)) {
            lastQueriedChunkPos = MIN_POS;
            lastQueriedChunk = empty;
        }
        pipeline.retire(key.x, key.z);
        unlinked.add(c);
        evictions++;
    }

    private void save(Chunk c, boolean unloading) {
        if (!c.needsSaving(unloading)) return;
        c.lastSaveTime = world.getWorldTime();
        pipeline.store(c);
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
            for (Chunk c : loadedChunks.values()) {
                if (!c.needsSaving(false)) continue;
                save(c, false);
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
        over = true;
        super.unloadAllChunks();
        Arrays.fill(nearby, null);
        nearbyCount = loadedCount = 0;
        positions = null;
        surrounded.clear();
        deadlineSquares.clear();
        lastQueriedChunkPos = MIN_POS;
        lastQueriedChunk = empty;
        pipeline.forget();
    }

    private boolean over;

    @Override
    public void close() {
        over = true;
        MeshScheduler.halt();
        super.close();
        pipeline.close();
        if (world.getLightingEngine() instanceof LiveLightingEngine light) System.out.println(light.stats());
        System.out.println(WorkerPool.stats());
        System.out.println(TickSlicer.stats());
        System.out.println(ChunkMemoryPool.stats());
        System.out.println(ClassPreloader.stats());
        ChunkMemoryPool.close();
        System.out.println(
                "STREAM_PROVIDER ticks=" + tickCount + " published=" + published + " evictions=" + evictions);
    }
}
