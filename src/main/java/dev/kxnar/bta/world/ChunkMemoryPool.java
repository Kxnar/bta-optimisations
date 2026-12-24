package dev.kxnar.bta.world;

import dev.kxnar.bta.lighting.SharedLightPages;
import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.save.SaveThread;
import dev.kxnar.bta.save.WorldCloser;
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
 * Keeps the arrays and shells of columns that have left memory for those that come next.
 *
 * Blocks, data, light, biomes, climates, Chunk and ChunkSection objects are most of what a world
 * has on the heap. Java copies every new object that is still in use when it collects garbage,
 * twice or more, and the game stands still for that long. A column that is used again has been
 * copied long ago. The first ones are made on the title screen.
 *
 * A column only gives its shell and arrays away once nobody can hold them any more: it is out of
 * the pipeline, its save has been written, and every worker, frame and tick that began before all
 * that has ended. See {@link RetiredColumn#unreachable}.
 */
public final class ChunkMemoryPool {
    private ChunkMemoryPool() {}

    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.stock"),
            AUDIT = Boolean.getBoolean("btaopt.audit");
    /** Not a block, light level or temperature that BTA would write. */
    private static final short AUDIT_SHORT = 0x2aaa;

    private static final byte AUDIT_BYTE = 0x5a;

    /** Entries of a section's block array, and of a page of light or block data. */
    private static final int SECTION_CELLS = 4096;

    public static final int CAVE_SLAB_LENGTH = 8192;

    /** Things of one kind that nobody uses. Guarded by itself. */
    private static class FreeList {
        final String name;
        /** Roughly what one takes on the heap. */
        final int bytesPerItem;
        /** How many a column has on average. */
        final int itemsPerColumn;

        final Supplier<Object> allocate;
        final ArrayList<Object> free = new ArrayList<>();
        /** Those that this world uses. */
        int inUse;

        long takenCount, allocatedCount, discardedCount;

        FreeList(String name, int bytesPerItem, int itemsPerColumn, Supplier<Object> allocate) {
            this.name = name;
            this.bytesPerItem = bytesPerItem;
            this.itemsPerColumn = itemsPerColumn;
            this.allocate = allocate;
        }

        /** How many to keep, counting those in use. */
        int capacity() {
            return columns * itemsPerColumn;
        }
    }

    private static final FreeList BLOCKS = new FreeList("blocks", 8208, 9, () -> new short[SECTION_CELLS]);
    /** Light and block data. Sections in full sunlight or in the dark share theirs, so there are fewer than of blocks. */
    private static final FreeList BYTE_PAGES = new FreeList("pages", 4112, 5, () -> new byte[SECTION_CELLS]);
    /** With their 16 sections, height map, biomes and climate. */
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

    /** How many columns the heap has room for. A part of it, because the rest of the game needs some too. */
    private static final int MAX_COLUMNS =
            (int) Math.min(1 << 20, Runtime.getRuntime().maxMemory() * 3 / 10 / bytesPerColumn());

    /** How many columns to keep memory for. */
    private static volatile int columns = columnsFor(12);

    private static int bytesPerColumn() {
        int sum = 0;
        for (var list : FREE_LISTS) sum += list.bytesPerItem * list.itemsPerColumn;
        return sum;
    }

    /**
     * Columns with terrain at this render distance, and some more for a teleport, when old and new ones exist
     * at once. That still leaves so much of the heap free that Java does not begin to look for garbage early.
     */
    private static int columnsFor(int renderDistance) {
        int side = 2 * (renderDistance + 1 + ChunkPipeline.TERRAIN_RING) + 1;
        return OFF ? 0 : Math.min(MAX_COLUMNS, side * side * 11 / 8);
    }

    // ---- Taking.

    private static Object take(FreeList list) {
        Object found = null;
        synchronized (list) {
            list.inUse++;
            list.takenCount++;
            if (!list.free.isEmpty()) found = list.free.remove(list.free.size() - 1);
            else list.allocatedCount++;
        }
        if (AUDIT && found != null) auditUntouched(found);
        return found;
    }

    /** All zero, unless the caller writes every cell. */
    public static short[] takeBlocks(boolean clear) {
        var blocks = (short[]) take(BLOCKS);
        if (blocks == null) return new short[SECTION_CELLS];
        if (clear) Arrays.fill(blocks, (short) 0);
        return blocks;
    }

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

    /** An old-gen double slab for cached cave walks. Caller overwrites every used slot. */
    public static double[] takeCaveSlab() {
        if (OFF) return new double[CAVE_SLAB_LENGTH];
        var slab = (double[]) take(CAVES);
        return slab != null ? slab : new double[CAVE_SLAB_LENGTH];
    }

    /** A clean Chunk shell from the pool, or a new one if disabled or empty. */
    public static Chunk takeChunk(World world, int x, int z) {
        if (OFF || !(world instanceof WorkerWorld) && (world == null || world.getClass() != WorldClient.class))
            return new Chunk(world, x, z);
        var chunk = (Chunk) take(CHUNKS);
        if (chunk == null) return new Chunk(world, x, z);
        ((ChunkHooks) (Object) chunk).btaopt$world(world);
        ((ChunkHooks) (Object) chunk).btaopt$reset();
        ((RandomTickBands) (Object) chunk).btaopt$resetBands();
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

    /** Moves blocks, data and light of a column read from a file into pooled arrays. */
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
            var data = section.data;
            if (data != null
                    && data.getClass() == ChunkUnsignedByteArray.class
                    && data.data != null
                    && data.data.length == SECTION_CELLS)
                section.data = new ChunkUnsignedByteArray(16, 16, 16, copyPage(data.data));
            if (section.lightData != null
                    && section.lightData.length == SECTION_CELLS
                    && !SharedLightPages.isShared(section.lightData)) section.lightData = copyPage(section.lightData);
        }
    }

    // ---- Giving back.

    /** Only for what nobody else has seen yet. */
    public static void giveBackPage(byte[] page) {
        put(BYTE_PAGES, page);
    }

    private static void put(FreeList list, Object item) {
        if (OFF) return;
        if (AUDIT) markForAudit(item);
        synchronized (list) {
            // There may be more than were taken, because other code also makes some.
            list.inUse = Math.max(0, list.inUse - 1);
            if (list.inUse + list.free.size() < list.capacity()) list.free.add(item);
            else list.discardedCount++;
        }
    }

    /** Strips a retired column of its blocks/data/light and returns its shell for reuse. */
    private static void recycle(Chunk chunk) {
        if (chunk.getClass() != Chunk.class) return;
        boolean reusable = chunk.heightMap != null
                && chunk.heightMap.length == 256
                && chunk.temperature != null
                && chunk.temperature.length == 256
                && chunk.humidity != null
                && chunk.humidity.length == 256
                && chunk.variety != null
                && chunk.variety.length == 256
                && chunk.tileEntityMap.getClass() == HashMap.class
                && chunk.tickList != null
                && chunk.tickList.getClass() == Int2ObjectArrayMap.class;
        for (int i = 0; i < 16; i++) {
            var section = chunk.getSection(i);
            if (section.getClass() != ChunkSection.class) {
                reusable = false;
                continue;
            }
            var blocks = section.blocks;
            var data = section.data;
            var light = section.lightData;
            section.blocks = null;
            section.data = null;
            section.lightData = null;
            if (!section.entities.isEmpty()) section.entities.clear();
            if (!section.collidableEntities.isEmpty()) section.collidableEntities.clear();
            // Triggers EntityGridMixin's @Inject(method="removeEntity") to release any spatial grid.
            section.removeEntity(null);
            if (blocks != null && blocks.length == SECTION_CELLS) put(BLOCKS, blocks);
            if (data != null
                    && data.getClass() == ChunkUnsignedByteArray.class
                    && data.data != null
                    && data.data.length == SECTION_CELLS) put(BYTE_PAGES, data.data);
            if (light != null && light.length == SECTION_CELLS && !SharedLightPages.isShared(light))
                put(BYTE_PAGES, light);
            if (section.biome == null
                    || section.biome.length != 512
                    || section.entities.getClass() != ArrayList.class
                    || section.collidableEntities.getClass() != ArrayList.class) reusable = false;
        }
        if (!chunk.tileEntityMap.isEmpty()) chunk.tileEntityMap.clear();
        if (chunk.tickList != null && !chunk.tickList.isEmpty()) chunk.tickList.clear();
        ((ChunkHooks) (Object) chunk).btaopt$world(null);
        if (reusable) put(CHUNKS, chunk);
    }

    /** What a column gave up and when, in the order of time. */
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
        /** Again, for one that is still being saved. */
        public RetiredColumn(RetiredColumn other) {
            this(other.x, other.z, other.chunk, other.pages, other.slabs);
        }
        /** Whether everybody who may have come across it has finished what they were doing. */
        public boolean unreachable(long oldestActivity) {
            return oldestActivity - retiredAt > 0;
        }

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

    /** Columns of a world that has been left. Another one may use their arrays. */
    private static final ArrayDeque<RetiredColumn> fromClosedWorlds = new ArrayDeque<>();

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
    /** Takes back the arrays of a few of them. */
    public static void recycleSome(long oldestActivity) {
        for (int i = 0; i < 4; i++) {
            RetiredColumn first;
            synchronized (fromClosedWorlds) {
                first = fromClosedWorlds.peek();
                if (first == null
                        || !first.unreachable(oldestActivity)
                        || SaveThread.mayHaveToWrite(first.x, first.z)
                        || WorldCloser.isBusy()) return;
                fromClosedWorlds.poll();
            }
            first.recycle();
        }
    }

    private static volatile long gameThreadIdleSince = System.nanoTime();
    /** The game thread is between two frames, and holds on to nothing but what the world has. */
    public static void betweenFrames() {
        gameThreadIdleSince = TickSlicer.idleSince();
    }

    /** Every worker, frame and tick that is running began after this time. */
    public static long oldestActivity() {
        long gameThread = gameThreadIdleSince, workers = WorkerPool.oldestJobStart();
        return workers - gameThread < 0 ? workers : gameThread;
    }

    // ---- The title screen.

    private static boolean collectWhenOpening;
    private static final WorkerPool.Source FILLER = (worker, kind) -> kind == WorkerPool.IDLE && fillSome();

    private static boolean noWorldOpen = true;

    /** The world has been left. */
    public static synchronized void worldClosed() {
        noWorldOpen = true;
        startFilling();
    }

    /** Begins to {@link #fillSome} if no world is open. */
    public static synchronized void startFilling() {
        if (!OFF && noWorldOpen) WorkerPool.join(FILLER);
    }

    /** Makes some of the arrays and shells that a world is going to need. Returns false once there are enough. */
    private static synchronized boolean fillSome() {
        if (!noWorldOpen) return false;
        columns = columnsFor(GameSettings.RENDER_DISTANCE.value);
        boolean more = false;
        for (var list : FREE_LISTS) {
            int target = list.capacity(), count;
            synchronized (list) {
                count = Math.min(target - list.free.size(), (1 << 20) / list.bytesPerItem);
            }
            if (count <= 0) continue;
            more = collectWhenOpening = true;
            var made = new Object[count];
            for (int i = 0; i < count; i++) {
                made[i] = list.allocate.get();
                if (AUDIT) markForAudit(made[i]);
            }
            synchronized (list) {
                Collections.addAll(list.free, made);
            }
        }
        if (!more) WorkerPool.leave(FILLER);
        return more;
    }

    /** A world is about to open. The arrays of the last one do not come back. */
    public static synchronized void worldOpening() {
        WorkerPool.leave(FILLER);
        noWorldOpen = false;
        for (var list : FREE_LISTS)
            synchronized (list) {
                list.inUse = 0;
            }
        // Have Java move the new ones to where they stay. It takes a tenth of a second,
        // and nobody notices behind the loading screen.
        if (collectWhenOpening) System.gc();
        collectWhenOpening = false;
    }

    /** The player may have changed the render distance. */
    public static void renderDistanceChanged(int distance) {
        columns = columnsFor(distance);
    }

    // ---- Checks.

    private static void markForAudit(Object item) {
        if (item instanceof short[] a) Arrays.fill(a, AUDIT_SHORT);
        else if (item instanceof byte[] a) Arrays.fill(a, AUDIT_BYTE);
        else if (item instanceof double[] a) Arrays.fill(a, Double.NaN);
        else if (item instanceof Chunk chunk) {
            ((ChunkHooks) (Object) chunk).btaopt$world(null);
            chunk.pos.set(Integer.MIN_VALUE, Integer.MIN_VALUE);
            Arrays.fill(chunk.heightMap, AUDIT_SHORT);
            Arrays.fill(chunk.temperature, Double.NaN);
            Arrays.fill(chunk.humidity, Double.NaN);
            Arrays.fill(chunk.variety, Double.NaN);
            for (int i = 0; i < 16; i++) Arrays.fill(chunk.getSection(i).biome, AUDIT_BYTE);
        }
    }

    private static void auditUntouched(Object item) {
        boolean untouched = true;
        if (item instanceof short[] a) {
            for (short v : a) untouched &= v == AUDIT_SHORT;
        } else if (item instanceof byte[] a) {
            for (byte v : a) untouched &= v == AUDIT_BYTE;
        } else if (item instanceof double[] a) {
            for (double v : a) untouched &= v != v;
        } else if (item instanceof Chunk chunk) {
            untouched &= chunk.world == null
                    && chunk.pos.x == Integer.MIN_VALUE
                    && chunk.pos.z == Integer.MIN_VALUE
                    && chunk.tileEntityMap.isEmpty()
                    && chunk.tickList.isEmpty();
            for (short v : chunk.heightMap) untouched &= v == AUDIT_SHORT;
            for (double v : chunk.temperature) untouched &= v != v;
            for (double v : chunk.humidity) untouched &= v != v;
            for (double v : chunk.variety) untouched &= v != v;
            for (int i = 0; i < 16; i++) {
                var section = chunk.getSection(i);
                untouched &= section.blocks == null
                        && section.data == null
                        && section.lightData == null
                        && section.entities.isEmpty()
                        && section.collidableEntities.isEmpty();
                for (byte v : section.biome) untouched &= v == AUDIT_BYTE;
            }
        }
        if (!untouched) throw new AssertionError("A column that has left memory was written to");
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
