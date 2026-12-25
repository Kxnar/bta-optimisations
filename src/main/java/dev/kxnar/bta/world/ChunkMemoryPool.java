package dev.kxnar.bta.world;

import dev.kxnar.bta.lighting.SharedLightPages;
import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.save.ChunkSaveBatch;
import dev.kxnar.bta.save.WorldCloser;
import dev.kxnar.bta.threads.WorkerPool;
import dev.kxnar.bta.worldgen.ChunkPipeline;
import dev.kxnar.bta.worldgen.WorkerWorld;
import it.unimi.dsi.fastutil.ints.Int2ObjectArrayMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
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
 * that has ended. See {@link #ripe}.
 */
public final class ChunkMemoryPool {
    private ChunkMemoryPool() {}

    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.stock"),
            AUDIT = Boolean.getBoolean("btaopt.audit");
    /** Not a block, light level or temperature that BTA would write. */
    private static final short POISON = 0x2aaa;

    private static final byte VENOM = 0x5a;

    private static final int SHORTS = 0, PAGES = 1, CHUNKS = 2, CAVES = 3;
    private static final int CAVE_SLAB = 8192;
    /** Approximate retained bytes per item (CHUNKS includes 16 ChunkSections, 32 ArrayLists, heightMap, 16 biomes, 3 climates). */
    private static final int[] SIZE = {8208, 4112, 17680, CAVE_SLAB * 8 + 16};
    /** How many a column has. Filled sections average ~8.8; pages average ~4.6 because shared sunlight and dark sections need none. */
    private static final int[] PER_COLUMN = {9, 5, 1, 0};

    private static final class Shelf {
        final int kind;
        final ArrayList<Object> free = new ArrayList<>();
        /** Those that this world uses. */
        int out;

        long taken, made, surplus;

        Shelf(int kind) {
            this.kind = kind;
        }
    }

    private static final Shelf[] shelves = {new Shelf(SHORTS), new Shelf(PAGES), new Shelf(CHUNKS), new Shelf(CAVES)};

    /** How many columns the heap has room for. A part of it, because the rest of the game needs some too. */
    private static final int MOST = (int) Math.min(1 << 20, Runtime.getRuntime().maxMemory() * 3 / 10 / bytes());

    private static int bytes() {
        int sum = 0;
        for (int i = 0; i < 3; i++) sum += SIZE[i] * PER_COLUMN[i];
        return sum;
    }

    private static volatile int columns = wanted(12);

    /** Columns with terrain at this render distance, plus headroom for teleport turnover while staying below G1's 45% IHOP. */
    private static int wanted(int distance) {
        int side = 2 * (distance + 1 + ChunkPipeline.RAW_RING) + 1;
        return OFF ? 0 : Math.min(MOST, side * side * 11 / 8);
    }

    private static int cap(int kind) {
        return kind == CAVES ? (OFF ? 0 : Math.min(320, Math.max(64, columns / 14))) : columns * PER_COLUMN[kind];
    }

    // ---- Taking.

    private static Object take(int kind) {
        var shelf = shelves[kind];
        Object found = null;
        synchronized (shelf) {
            shelf.out++;
            shelf.taken++;
            if (!shelf.free.isEmpty()) found = shelf.free.remove(shelf.free.size() - 1);
            else shelf.made++;
        }
        if (AUDIT && found != null) check(found);
        return found;
    }

    /** All zero, unless the caller writes every cell. */
    public static short[] blocks(boolean clear) {
        var a = (short[]) take(SHORTS);
        if (a == null) return new short[4096];
        if (clear) Arrays.fill(a, (short) 0);
        return a;
    }

    public static byte[] page(boolean clear) {
        var a = (byte[]) take(PAGES);
        if (a == null) return new byte[4096];
        if (clear) Arrays.fill(a, (byte) 0);
        return a;
    }

    public static byte[] copy(byte[] page) {
        if (page.length != 4096) return page.clone();
        var a = page(false);
        System.arraycopy(page, 0, a, 0, 4096);
        return a;
    }

    public static ChunkUnsignedByteArray data() {
        return new ChunkUnsignedByteArray(16, 16, 16, page(true));
    }

    /** An old-gen double slab for cached cave walks. Caller overwrites every used slot. */
    public static double[] caveSlab() {
        if (OFF) return new double[CAVE_SLAB];
        var a = (double[]) take(CAVES);
        return a != null ? a : new double[CAVE_SLAB];
    }

    /** A clean Chunk shell from the pool, or a new one if disabled or empty. */
    public static Chunk chunk(World world, int x, int z) {
        if (OFF || !(world instanceof WorkerWorld) && (world == null || world.getClass() != WorldClient.class))
            return new Chunk(world, x, z);
        var c = (Chunk) take(CHUNKS);
        if (c == null) return new Chunk(world, x, z);
        ((ChunkHooks) (Object) c).btaopt$world(world);
        ((ChunkHooks) (Object) c).btaopt$reset();
        ((RandomTickBands) (Object) c).btaopt$resetBands();
        c.pos.set(x, z);
        c.isLoaded = false;
        c.ticksOnUnload = -1L;
        c.averageBlockHeight = 0;
        c.isTerrainPopulated = false;
        c.isModified = false;
        c.sentToClients = false;
        c.neverSave = false;
        c.hasEntities = false;
        c.lastSaveTime = 0L;
        Arrays.fill(c.heightMap, (short) 0);
        Arrays.fill(c.temperature, 0.0);
        Arrays.fill(c.humidity, 0.0);
        Arrays.fill(c.variety, 0.0);
        for (int i = 0; i < 16; i++) Arrays.fill(c.getSection(i).biome, (byte) 0);
        return c;
    }

    /** Moves blocks, data and light of a column read from a file into pooled arrays. */
    public static void settleLoaded(Chunk chunk) {
        if (OFF || chunk.getClass() != Chunk.class) return;
        for (int i = 0; i < 16; i++) {
            var section = chunk.getSection(i);
            if (section.getClass() != ChunkSection.class) continue;
            if (section.blocks != null && section.blocks.length == 4096) {
                var a = blocks(false);
                System.arraycopy(section.blocks, 0, a, 0, 4096);
                section.blocks = a;
            }
            var data = section.data;
            if (data != null
                    && data.getClass() == ChunkUnsignedByteArray.class
                    && data.data != null
                    && data.data.length == 4096) section.data = new ChunkUnsignedByteArray(16, 16, 16, copy(data.data));
            if (section.lightData != null
                    && section.lightData.length == 4096
                    && !SharedLightPages.shared(section.lightData)) section.lightData = copy(section.lightData);
        }
    }

    // ---- Giving back.

    /** Only for what nobody else has seen yet. */
    public static void give(byte[] page) {
        put(PAGES, page);
    }

    private static void put(int kind, Object item) {
        if (OFF) return;
        if (AUDIT) spoil(item);
        var shelf = shelves[kind];
        synchronized (shelf) {
            // There may be more than were taken, because other code also makes some.
            shelf.out = Math.max(0, shelf.out - 1);
            if (shelf.out + shelf.free.size() < cap(kind)) shelf.free.add(item);
            else shelf.surplus++;
        }
    }

    /** Strips a retired column of its blocks/data/light and returns its shell for reuse. */
    private static void strip(Chunk chunk) {
        if (chunk.getClass() != Chunk.class) return;
        boolean whole = chunk.heightMap != null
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
                whole = false;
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
            // Triggers ItemGridMixin's @Inject(method="removeEntity") to release any spatial grid.
            section.removeEntity(null);
            if (blocks != null && blocks.length == 4096) put(SHORTS, blocks);
            if (data != null
                    && data.getClass() == ChunkUnsignedByteArray.class
                    && data.data != null
                    && data.data.length == 4096) put(PAGES, data.data);
            if (light != null && light.length == 4096 && !SharedLightPages.shared(light)) put(PAGES, light);
            if (section.biome == null
                    || section.biome.length != 512
                    || section.entities.getClass() != ArrayList.class
                    || section.collidableEntities.getClass() != ArrayList.class) whole = false;
        }
        if (!chunk.tileEntityMap.isEmpty()) chunk.tileEntityMap.clear();
        if (chunk.tickList != null && !chunk.tickList.isEmpty()) chunk.tickList.clear();
        ((ChunkHooks) (Object) chunk).btaopt$world(null);
        if (whole) put(CHUNKS, chunk);
    }

    /** What a column gave up and when, in the order of time. */
    public static final class Left {
        public final int x, z;
        private final Chunk chunk;
        private final byte[][] pages;
        private final double[][] slabs;
        private final long since = System.nanoTime();

        public Left(int x, int z, Chunk chunk, byte[][] pages) {
            this(x, z, chunk, pages, null);
        }

        Left(double[][] slabs) {
            this(0, 0, null, null, slabs);
        }

        private Left(int x, int z, Chunk chunk, byte[][] pages, double[][] slabs) {
            this.x = x;
            this.z = z;
            this.chunk = chunk;
            this.pages = pages;
            this.slabs = slabs;
        }
        /** Again, for one that is still being saved. */
        public Left(Left other) {
            this(other.x, other.z, other.chunk, other.pages, other.slabs);
        }
        /** Whether everybody who may have come across it has finished what they were doing. */
        public boolean ripe(long quiet) {
            return quiet - since > 0;
        }

        public void collect() {
            if (chunk != null) strip(chunk);
            if (pages != null) for (byte[] page : pages) if (page != null) put(PAGES, page);
            if (slabs != null)
                for (double[] slab : slabs) if (slab != null && slab.length == CAVE_SLAB) put(CAVES, slab);
        }
    }

    public static boolean on() {
        return !OFF;
    }

    public static boolean low() {
        return shelves[SHORTS].free.size() < 2048 || shelves[CHUNKS].free.size() < 256;
    }

    /** Columns of a world that has been left. Another one may use their arrays. */
    private static final ArrayDeque<Left> strays = new ArrayDeque<>();

    public static void leave(Collection<ChunkPipeline.Cell> cells) {
        if (OFF) return;
        synchronized (strays) {
            for (var cell : cells) if (cell.chunk != null) strays.add(new Left(cell.x, cell.z, cell.chunk, null));
        }
    }

    public static void leaveCaves(List<double[]> slabs) {
        if (OFF || slabs.isEmpty()) return;
        var copy = slabs.toArray(new double[0][]);
        synchronized (strays) {
            strays.add(new Left(copy));
        }
    }
    /** Takes back the arrays of a few of them. */
    public static void reuse(long quiet) {
        for (int i = 0; i < 4; i++) {
            Left first;
            synchronized (strays) {
                first = strays.peek();
                if (first == null
                        || !first.ripe(quiet)
                        || ChunkSaveBatch.mentions(first.x, first.z)
                        || WorldCloser.busy()) return;
                strays.poll();
            }
            first.collect();
        }
    }

    private static volatile long calm = System.nanoTime();
    /** The game thread is between two frames, and holds on to nothing but what the world has. */
    public static void frame() {
        calm = TickSlicer.idleSince();
    }

    /** Every worker, frame and tick that is running began after this time. */
    public static long quiet() {
        long at = calm, workers = WorkerPool.oldest();
        return workers - at < 0 ? workers : at;
    }

    // ---- The title screen.

    private static boolean fresh;
    private static final WorkerPool.Source FILLER = (worker, band) -> band == WorkerPool.IDLE && prepare();

    private static boolean closed = true;

    /** The world has been left. */
    public static synchronized void close() {
        closed = true;
        fill();
    }

    /** Begins to {@link #prepare} if no world is open. */
    public static synchronized void fill() {
        if (!OFF && closed) WorkerPool.join(FILLER);
    }

    /** Makes some of the arrays and shells that a world is going to need. Returns false once there are enough. */
    private static synchronized boolean prepare() {
        if (!closed) return false;
        columns = wanted(GameSettings.RENDER_DISTANCE.value);
        boolean more = false;
        for (var shelf : shelves) {
            int want = cap(shelf.kind), n;
            synchronized (shelf) {
                n = Math.min(want - shelf.free.size(), (1 << 20) / SIZE[shelf.kind]);
            }
            if (n <= 0) continue;
            more = fresh = true;
            var made = new Object[n];
            for (int i = 0; i < n; i++) {
                made[i] = switch (shelf.kind) {
                    case SHORTS -> new short[4096];
                    case PAGES -> new byte[4096];
                    case CHUNKS -> new Chunk(null, 0, 0);
                    default -> new double[CAVE_SLAB];
                };
                if (AUDIT) spoil(made[i]);
            }
            synchronized (shelf) {
                Collections.addAll(shelf.free, made);
            }
        }
        if (!more) WorkerPool.leave(FILLER);
        return more;
    }

    /** A world is about to open. The arrays of the last one do not come back. */
    public static synchronized void open() {
        WorkerPool.leave(FILLER);
        closed = false;
        for (var shelf : shelves)
            synchronized (shelf) {
                shelf.out = 0;
            }
        // Have Java move the new ones to where they stay. It takes a tenth of a second,
        // and nobody notices behind the loading screen.
        if (fresh) System.gc();
        fresh = false;
    }

    /** The player may have changed the render distance. */
    public static void expect(int distance) {
        columns = wanted(distance);
    }

    // ---- Checks.

    private static void spoil(Object item) {
        if (item instanceof short[] a) Arrays.fill(a, POISON);
        else if (item instanceof byte[] a) Arrays.fill(a, VENOM);
        else if (item instanceof double[] a) Arrays.fill(a, Double.NaN);
        else if (item instanceof Chunk c) {
            ((ChunkHooks) (Object) c).btaopt$world(null);
            c.pos.set(Integer.MIN_VALUE, Integer.MIN_VALUE);
            Arrays.fill(c.heightMap, POISON);
            Arrays.fill(c.temperature, Double.NaN);
            Arrays.fill(c.humidity, Double.NaN);
            Arrays.fill(c.variety, Double.NaN);
            for (int i = 0; i < 16; i++) Arrays.fill(c.getSection(i).biome, VENOM);
        }
    }

    private static void check(Object item) {
        boolean good = true;
        if (item instanceof short[] a) {
            for (short v : a) good &= v == POISON;
        } else if (item instanceof byte[] a) {
            for (byte v : a) good &= v == VENOM;
        } else if (item instanceof double[] a) {
            for (double v : a) good &= v != v;
        } else if (item instanceof Chunk c) {
            good &= c.world == null
                    && c.pos.x == Integer.MIN_VALUE
                    && c.pos.z == Integer.MIN_VALUE
                    && c.tileEntityMap.isEmpty()
                    && c.tickList.isEmpty();
            for (short v : c.heightMap) good &= v == POISON;
            for (double v : c.temperature) good &= v != v;
            for (double v : c.humidity) good &= v != v;
            for (double v : c.variety) good &= v != v;
            for (int i = 0; i < 16; i++) {
                var s = c.getSection(i);
                good &= s.blocks == null
                        && s.data == null
                        && s.lightData == null
                        && s.entities.isEmpty()
                        && s.collidableEntities.isEmpty();
                for (byte v : s.biome) good &= v == VENOM;
            }
        }
        if (!good) throw new AssertionError("A column that has left memory was written to");
    }

    public static String stats() {
        var line = new StringBuilder("STOCK columns=" + columns);
        String[] names = {"blocks", "pages", "chunks", "caves"};
        for (var shelf : shelves)
            synchronized (shelf) {
                line.append(' ')
                        .append(names[shelf.kind])
                        .append("=free:")
                        .append(shelf.free.size())
                        .append(",out:")
                        .append(shelf.out)
                        .append(",taken:")
                        .append(shelf.taken)
                        .append(",made:")
                        .append(shelf.made)
                        .append(",surplus:")
                        .append(shelf.surplus);
            }
        return line.toString();
    }
}
