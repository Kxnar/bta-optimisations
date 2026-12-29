package dev.kxnar.bta.world;

import dev.kxnar.bta.lighting.SharedLightPages;
import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.save.SaveThread;
import dev.kxnar.bta.save.WorldCloser;
import dev.kxnar.bta.startup.Audit;
import dev.kxnar.bta.threads.WorkerPool;
import dev.kxnar.bta.worldgen.ChunkPipeline;
import dev.kxnar.bta.worldgen.Column;
import dev.kxnar.bta.worldgen.WorkerWorld;
import it.unimi.dsi.fastutil.ints.Int2ObjectArrayMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.data.ChunkUnsignedByteArray;

/**
 * Keeps the arrays and {@link Chunk} objects of unloaded columns, and uses them again for the next ones. All methods may be
 * called from any thread, unless they say otherwise.
 *
 * <p>These are most of what a world has on the heap. When Java collects garbage, it copies every new object that is still
 * in use, more than once, and the game stands still for that long. An object that is used again was copied long ago. The
 * first ones are made while the title screen is showing.
 *
 * <p>Before memory may be used again, nobody may be able to reach it any more. The column has to be out of the pipeline,
 * its save has to be written, and every job, frame and tick that began before that has to have ended. See
 * {@link RetiredColumn#isUnreachable}.
 */
public final class ChunkMemoryPool {
    private ChunkMemoryPool() {}

    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.stock");
    /**
     * The audit fills unused arrays with these, and with NaN, which BTA never writes. If they have changed when the array
     * is taken again, then somebody was still using it.
     */
    private static final short UNUSED_SHORT = 0x2aaa;

    private static final byte UNUSED_BYTE = 0x5a;

    private static final int MEGABYTE = 1 << 20;
    private static final int RECYCLED_AT_ONCE = 4;
    private static final int BIOMES_PER_SECTION = 512;
    private static final int DEFAULT_RENDER_DISTANCE = 12;
    private static final int SECTION_CELLS = 4096;

    public static final int CAVE_SLAB_LENGTH = 8192;

    /** Unused objects of one kind. Hold its own lock to use it. */
    private static class FreeList {
        final String name;
        final int bytesPerItem;
        /** On average. */
        final int itemsPerColumn;

        final Supplier<Object> allocate;
        final ArrayList<Object> free = new ArrayList<>();
        int inUse;

        long takenCount, allocatedCount, discardedCount;

        FreeList(String name, int bytesPerItem, int itemsPerColumn, Supplier<Object> allocate) {
            this.name = name;
            this.bytesPerItem = bytesPerItem;
            this.itemsPerColumn = itemsPerColumn;
            this.allocate = allocate;
        }

        /** How many there should be at most, including those in use. */
        int capacity() {
            return columns * itemsPerColumn;
        }
    }

    // Name, bytes on the heap, items per column, how to make one.
    private static final FreeList BLOCKS = new FreeList("blocks", 8208, 9, () -> new short[SECTION_CELLS]);
    /** Light and block data. Sections in full sunlight or in the dark share theirs, so there are fewer than of blocks. */
    private static final FreeList BYTE_PAGES = new FreeList("pages", 4112, 5, () -> new byte[SECTION_CELLS]);
    /** Including their sections, height map, biomes and climate, but without blocks, data and light. */
    private static final FreeList CHUNKS = new FreeList("chunks", 17680, 1, () -> new Chunk(null, 0, 0));
    /** Memory of {@link dev.kxnar.bta.worldgen.CaveCarver}, which does not belong to a column. */
    private static final FreeList CAVES =
            new FreeList("caves", CAVE_SLAB_LENGTH * 8 + 16, 0, () -> new double[CAVE_SLAB_LENGTH]) {
                @Override
                int capacity() {
                    return OFF ? 0 : Math.min(320, Math.max(64, columns / 14));
                }
            };

    private static final FreeList[] FREE_LISTS = {BLOCKS, BYTE_PAGES, CHUNKS, CAVES};

    /** Never plan to fill more than 30 % of the heap. The rest of the game needs some too. */
    private static final int MAX_COLUMNS =
            (int) Math.min(1 << 20, Runtime.getRuntime().maxMemory() * 3 / 10 / bytesPerColumn());

    /** How many columns to keep memory for. */
    private static volatile int columns = columnsFor(DEFAULT_RENDER_DISTANCE);

    private static int bytesPerColumn() {
        int sum = 0;
        for (var list : FREE_LISTS) sum += list.bytesPerItem * list.itemsPerColumn;
        return sum;
    }

    /** All columns with terrain at this render distance, and 3/8 more, because a teleport needs new ones at once. */
    private static int columnsFor(int renderDistance) {
        int side = 2 * (renderDistance + 1 + ChunkPipeline.TERRAIN_RING) + 1;
        return OFF ? 0 : Math.min(MAX_COLUMNS, side * side * 11 / 8);
    }

    // ---- Taking.

    /** Returns null if the list is empty. The caller then has to make one, which the list counts as made. */
    private static Object take(FreeList list) {
        Object found = null;
        synchronized (list) {
            list.inUse++;
            list.takenCount++;
            if (!list.free.isEmpty()) found = list.free.remove(list.free.size() - 1);
            else list.allocatedCount++;
        }
        if (Audit.ON && found != null) checkStillUnused(found);
        return found;
    }

    /** An array for the blocks of a section. Only pass false if you are going to overwrite every cell. */
    public static short[] takeBlocks(boolean clear) {
        var blocks = (short[]) take(BLOCKS);
        if (blocks == null) return new short[SECTION_CELLS];
        if (clear) Arrays.fill(blocks, (short) 0);
        return blocks;
    }

    /** An array for the block data or light of a section. Only pass false if you are going to overwrite every cell. */
    public static byte[] takePage(boolean clear) {
        var page = (byte[]) take(BYTE_PAGES);
        if (page == null) return new byte[SECTION_CELLS];
        if (clear) Arrays.fill(page, (byte) 0);
        return page;
    }

    public static byte[] copyPage(byte[] page) {
        if (page.length != SECTION_CELLS) return page.clone();
        var copy = takePage(false);
        System.arraycopy(page, 0, copy, 0, SECTION_CELLS);
        return copy;
    }

    public static ChunkUnsignedByteArray takeBlockData() {
        return new ChunkUnsignedByteArray(16, 16, 16, takePage(true));
    }

    /** An array of {@link #CAVE_SLAB_LENGTH}, which still contains old numbers. */
    public static double[] takeCaveSlab() {
        if (OFF) return new double[CAVE_SLAB_LENGTH];
        var slab = (double[]) take(CAVES);
        return slab != null ? slab : new double[CAVE_SLAB_LENGTH];
    }

    /** A column that is just like a new one, without blocks. */
    public static Chunk takeChunk(World world, int x, int z) {
        boolean isKnownWorld = world instanceof WorkerWorld || world != null && world.getClass() == WorldClient.class;
        if (OFF || !isKnownWorld) return new Chunk(world, x, z);
        var chunk = (Chunk) take(CHUNKS);
        if (chunk == null) return new Chunk(world, x, z);
        ChunkHooks.of(chunk).btaopt$setWorld(world);
        ChunkHooks.of(chunk).btaopt$reset();
        chunk.pos.set(x, z);
        chunk.isLoaded = false;
        chunk.ticksOnUnload = -1L;
        chunk.averageBlockHeight = 0;
        chunk.isTerrainPopulated = false;
        chunk.isModified = false;
        chunk.sentToClients = false;
        chunk.neverSave = false;
        chunk.hasEntities = false;
        chunk.lastSaveTime = 0L;
        Arrays.fill(chunk.heightMap, (short) 0);
        Arrays.fill(chunk.temperature, 0.0);
        Arrays.fill(chunk.humidity, 0.0);
        Arrays.fill(chunk.variety, 0.0);
        for (int i = 0; i < 16; i++) Arrays.fill(chunk.getSection(i).biome, (byte) 0);
        return chunk;
    }

    /** Copies the blocks, data and light of a new column into arrays from the pool. */
    public static void moveIntoPool(Chunk chunk) {
        if (OFF || chunk.getClass() != Chunk.class) return;
        for (int i = 0; i < 16; i++) {
            var section = chunk.getSection(i);
            if (section.getClass() != ChunkSection.class) continue;
            if (section.blocks != null && section.blocks.length == SECTION_CELLS) {
                var blocks = takeBlocks(false);
                System.arraycopy(section.blocks, 0, blocks, 0, SECTION_CELLS);
                section.blocks = blocks;
            }
            if (hasPoolableData(section))
                section.data = new ChunkUnsignedByteArray(16, 16, 16, copyPage(section.data.data));
            if (hasPoolableLight(section)) section.lightData = copyPage(section.lightData);
        }
    }

    private static boolean hasPoolableData(ChunkSection section) {
        var data = section.data;
        return data != null
                && data.getClass() == ChunkUnsignedByteArray.class
                && data.data != null
                && data.data.length == SECTION_CELLS;
    }

    private static boolean hasPoolableLight(ChunkSection section) {
        byte[] light = section.lightData;
        return light != null && light.length == SECTION_CELLS && !SharedLightPages.isShared(light);
    }

    // ---- Giving back.

    /** Gives a page back at once. Only for one that no other thread has ever seen. */
    public static void giveBackPage(byte[] page) {
        put(BYTE_PAGES, page);
    }

    private static void put(FreeList list, Object item) {
        if (OFF) return;
        if (Audit.ON) markUnused(item);
        synchronized (list) {
            // BTA also makes arrays, so more can be given back than were taken.
            list.inUse = Math.max(0, list.inUse - 1);
            if (list.inUse + list.free.size() < list.capacity()) list.free.add(item);
            else list.discardedCount++;
        }
    }

    /** Whether everything in this object is as BTA makes it, so that it can become another column. */
    private static boolean isReusable(Chunk chunk) {
        for (int i = 0; i < 16; i++) {
            var section = chunk.getSection(i);
            if (section.getClass() != ChunkSection.class
                    || section.biome == null
                    || section.biome.length != BIOMES_PER_SECTION
                    || section.entities.getClass() != ArrayList.class
                    || section.collidableEntities.getClass() != ArrayList.class) return false;
        }
        return chunk.heightMap != null
                && chunk.heightMap.length == 256
                && hasClimateForEachBlock(chunk.temperature)
                && hasClimateForEachBlock(chunk.humidity)
                && hasClimateForEachBlock(chunk.variety)
                && chunk.tileEntityMap.getClass() == HashMap.class
                && chunk.tickList != null
                && chunk.tickList.getClass() == Int2ObjectArrayMap.class;
    }

    private static boolean hasClimateForEachBlock(double[] climate) {
        return climate != null && climate.length == 256;
    }

    private static void recycle(Chunk chunk) {
        if (chunk.getClass() != Chunk.class) return;
        boolean isReusable = isReusable(chunk);
        for (int i = 0; i < 16; i++) {
            var section = chunk.getSection(i);
            if (section.getClass() != ChunkSection.class) continue;
            if (section.blocks != null && section.blocks.length == SECTION_CELLS) put(BLOCKS, section.blocks);
            if (hasPoolableData(section)) put(BYTE_PAGES, section.data.data);
            if (hasPoolableLight(section)) put(BYTE_PAGES, section.lightData);
            section.blocks = null;
            section.data = null;
            section.lightData = null;
            if (!section.entities.isEmpty()) section.entities.clear();
            if (!section.collidableEntities.isEmpty()) section.collidableEntities.clear();
            // Looks like useless bullshit, but EntityGridMixin hooks into this and lets go of its grid.
            section.removeEntity(null);
        }
        if (!chunk.tileEntityMap.isEmpty()) chunk.tileEntityMap.clear();
        if (chunk.tickList != null && !chunk.tickList.isEmpty()) chunk.tickList.clear();
        ChunkHooks.of(chunk).btaopt$setWorld(null);
        if (isReusable) put(CHUNKS, chunk);
    }

    /**
     * Memory that somebody may still be using, and since when nobody new can get hold of it.
     */
    public static final class RetiredColumn {
        public final int x, z;
        private final Chunk chunk;
        private final byte[][] pages;
        private final double[][] slabs;
        private final long retiredAt = System.nanoTime();

        public RetiredColumn(int x, int z, Chunk chunk, byte[][] pages) {
            this(x, z, chunk, pages, null);
        }

        RetiredColumn(double[][] slabs) {
            this(0, 0, null, null, slabs);
        }

        private RetiredColumn(int x, int z, Chunk chunk, byte[][] pages, double[][] slabs) {
            this.x = x;
            this.z = z;
            this.chunk = chunk;
            this.pages = pages;
            this.slabs = slabs;
        }

        /** The same memory, but retired now. For a column that was still being saved until now. */
        public RetiredColumn(RetiredColumn other) {
            this(other.x, other.z, other.chunk, other.pages, other.slabs);
        }

        /** Whether everything that could still be using it has ended. See {@link ChunkMemoryPool#oldestActivity}. */
        public boolean isUnreachable(long oldestActivity) {
            // Not a plain comparison, because nanoTime may overflow.
            return oldestActivity - retiredAt > 0;
        }

        /** Only once, and only if {@link #isUnreachable}. */
        public void recycle() {
            if (chunk != null) ChunkMemoryPool.recycle(chunk);
            if (pages != null) for (byte[] page : pages) if (page != null) put(BYTE_PAGES, page);
            if (slabs != null)
                for (double[] slab : slabs) if (slab != null && slab.length == CAVE_SLAB_LENGTH) put(CAVES, slab);
        }
    }

    public static boolean enabled() {
        return !OFF;
    }

    public static boolean runningLow() {
        return BLOCKS.free.size() < 2048 || CHUNKS.free.size() < 256;
    }

    /** What the last worlds have left behind, oldest first. Hold its lock to use it. */
    private static final ArrayDeque<RetiredColumn> fromClosedWorlds = new ArrayDeque<>();

    /** For the columns of a world that has been closed. */
    public static void retireAll(Collection<Column> columns) {
        if (OFF) return;
        synchronized (fromClosedWorlds) {
            for (var column : columns)
                if (column.chunk != null)
                    fromClosedWorlds.add(new RetiredColumn(column.x, column.z, column.chunk, null));
        }
    }

    public static void retireCaveSlabs(List<double[]> slabs) {
        if (OFF || slabs.isEmpty()) return;
        var copy = slabs.toArray(new double[0][]);
        synchronized (fromClosedWorlds) {
            fromClosedWorlds.add(new RetiredColumn(copy));
        }
    }

    /** Takes back a few columns of closed worlds, if nothing can be using them any more. */
    public static void recycleSome(long oldestActivity) {
        for (int i = 0; i < RECYCLED_AT_ONCE; i++) {
            RetiredColumn first;
            synchronized (fromClosedWorlds) {
                first = fromClosedWorlds.peek();
                if (first == null
                        || !first.isUnreachable(oldestActivity)
                        || SaveThread.mayHaveToWrite(first.x, first.z)
                        || WorldCloser.isBusy()) return;
                fromClosedWorlds.poll();
            }
            first.recycle();
        }
    }

    private static volatile long gameThreadIdleSince = System.nanoTime();

    /** To be called by the game thread between two frames, while it uses no columns except those in the world. */
    public static void betweenFrames() {
        gameThreadIdleSince = TickSlicer.idleSince();
    }

    /** The {@link System#nanoTime} at which the oldest job, frame or tick that is still running began. */
    public static long oldestActivity() {
        long gameThread = gameThreadIdleSince, workers = WorkerPool.oldestJobStart();
        return workers - gameThread < 0 ? workers : gameThread;
    }

    // ---- The title screen.

    private static boolean collectWhenOpening;
    private static final WorkerPool.Source FILLER = (worker, kind) -> kind == WorkerPool.IDLE && fillSome();

    /** A portal opens the destination before closing its predecessor. Don't keep the world itself alive here. */
    static final class Session {}

    private static Session current;

    static synchronized boolean isCurrent(Session session) {
        return current == session;
    }

    /** Whether the player has left the last open world for the title screen. */
    static synchronized boolean worldClosed(Session session) {
        if (current != session) return false;
        current = null;
        return true;
    }

    /** Lets idle workers fill the pool until a world opens. */
    public static synchronized void startFilling() {
        if (!OFF && current == null) WorkerPool.join(FILLER);
    }

    /** Makes up to a megabyte of each kind. Returns false once there is enough of everything. */
    private static synchronized boolean fillSome() {
        if (current != null) return false;
        columns = columnsFor(GameSettings.RENDER_DISTANCE.value);
        boolean more = false;
        for (var list : FREE_LISTS) {
            int target = list.capacity(), count;
            synchronized (list) {
                count = Math.min(target - list.free.size(), MEGABYTE / list.bytesPerItem);
            }
            if (count <= 0) continue;
            more = collectWhenOpening = true;
            var made = new Object[count];
            for (int i = 0; i < count; i++) {
                made[i] = list.allocate.get();
                if (Audit.ON) markUnused(made[i]);
            }
            synchronized (list) {
                Collections.addAll(list.free, made);
            }
        }
        if (!more) WorkerPool.leave(FILLER);
        return more;
    }

    /** To be called behind the loading screen, because it can take a tenth of a second. */
    static synchronized Session worldOpening() {
        WorkerPool.leave(FILLER);
        current = new Session();
        for (var list : FREE_LISTS)
            synchronized (list) {
                list.inUse = 0;
            }
        // Java moves the new objects to where they stay for good now, and not while somebody is playing.
        if (collectWhenOpening) System.gc();
        collectWhenOpening = false;
        return current;
    }

    public static void renderDistanceChanged(int distance) {
        columns = columnsFor(distance);
    }

    // ---- Checks.

    private static void markUnused(Object item) {
        if (item instanceof short[] a) Arrays.fill(a, UNUSED_SHORT);
        else if (item instanceof byte[] a) Arrays.fill(a, UNUSED_BYTE);
        else if (item instanceof double[] a) Arrays.fill(a, Double.NaN);
        else if (item instanceof Chunk chunk) {
            ChunkHooks.of(chunk).btaopt$setWorld(null);
            chunk.pos.set(Integer.MIN_VALUE, Integer.MIN_VALUE);
            Arrays.fill(chunk.heightMap, UNUSED_SHORT);
            Arrays.fill(chunk.temperature, Double.NaN);
            Arrays.fill(chunk.humidity, Double.NaN);
            Arrays.fill(chunk.variety, Double.NaN);
            for (int i = 0; i < 16; i++) Arrays.fill(chunk.getSection(i).biome, UNUSED_BYTE);
        }
    }

    private static void checkStillUnused(Object item) {
        boolean isStillUnused = true;
        if (item instanceof short[] a) {
            for (short v : a) isStillUnused &= v == UNUSED_SHORT;
        } else if (item instanceof byte[] a) {
            for (byte v : a) isStillUnused &= v == UNUSED_BYTE;
        } else if (item instanceof double[] a) {
            for (double v : a) isStillUnused &= Double.isNaN(v);
        } else if (item instanceof Chunk chunk) {
            isStillUnused &= chunk.world == null
                    && chunk.pos.x == Integer.MIN_VALUE
                    && chunk.pos.z == Integer.MIN_VALUE
                    && chunk.tileEntityMap.isEmpty()
                    && chunk.tickList.isEmpty();
            for (short v : chunk.heightMap) isStillUnused &= v == UNUSED_SHORT;
            for (double v : chunk.temperature) isStillUnused &= Double.isNaN(v);
            for (double v : chunk.humidity) isStillUnused &= Double.isNaN(v);
            for (double v : chunk.variety) isStillUnused &= Double.isNaN(v);
            for (int i = 0; i < 16; i++) {
                var section = chunk.getSection(i);
                isStillUnused &= section.blocks == null
                        && section.data == null
                        && section.lightData == null
                        && section.entities.isEmpty()
                        && section.collidableEntities.isEmpty();
                for (byte v : section.biome) isStillUnused &= v == UNUSED_BYTE;
            }
        }
        if (!isStillUnused) throw new AssertionError("A column that has left memory was written to");
    }

    public static String stats() {
        var line = new StringBuilder("STOCK columns=" + columns);
        for (var list : FREE_LISTS)
            synchronized (list) {
                line.append(' ')
                        .append(list.name)
                        .append("=free:")
                        .append(list.free.size())
                        .append(",out:")
                        .append(list.inUse)
                        .append(",taken:")
                        .append(list.takenCount)
                        .append(",made:")
                        .append(list.allocatedCount)
                        .append(",surplus:")
                        .append(list.discardedCount);
            }
        return line.toString();
    }
}
