package dev.kxnar.bta;

import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.World;
import net.minecraft.core.world.biome.provider.BiomeProviderOverworld;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;
import net.minecraft.core.world.generate.chunk.perlin.*;
import net.minecraft.core.world.generate.chunk.perlin.overworld.*;
import net.minecraft.core.world.type.*;

/** A single borrowed lane for unpublished terrain. The caller fills biomes in the meantime. */
public final class BaseTerrain {
    public interface Source {
        TerrainGenerator btaopt$generator();
        Pages btaopt$pages();
    }
    public interface Overlay { void btaopt$share(); }
    public interface Isolated {}
    public interface Slot {
        BaseTerrain btaopt$pending();
        void btaopt$pending(BaseTerrain job);
    }
    public interface Destination {
        void btaopt$install(short[][] blocks, int[] counts);
        boolean btaopt$exact(short[][] blocks, int[] counts);
    }
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private static final AtomicInteger CHECKS = new AtomicInteger();
    private static final AtomicInteger HITS = new AtomicInteger();
    private static final ThreadLocal<WorldType> FROZEN = new ThreadLocal<>();
    private static final ThreadPoolExecutor WORKER = new ThreadPoolExecutor(0,1,5,TimeUnit.SECONDS,
            new SynchronousQueue<>(), job -> {
                Thread t = new Thread(null,job,"BTA base terrain",0L,false);
                t.setDaemon(true);
                return t;
            });

    public static WorldType type(World world) {
        WorldType type = FROZEN.get();
        return type == null ? world.getWorldType() : type;
    }

    record Layout(WorldType type, int x, int z, int bottom, int height, int ocean, int water, int rock, int floor) {
        static Layout read(World world, Chunk chunk) { return read(world,chunk.pos.x,chunk.pos.z); }

        static Layout read(World world, int x,int z) {
            WorldType type = world.getWorldType();
            if ((type != WorldTypes.OVERWORLD_DEFAULT && type != WorldTypes.OVERWORLD_EXTENDED)
                    || type.getOceanBlockIds().length == 0) return null;
            int low = type.getMinY(world), height = type.getMaxY(world) + 1 - low;
            int water = type.getOceanBlockIds()[0], rock = type.getFillerBlockId(), floor = Blocks.BEDROCK.id();
            if (low < 0 || height <= 0 || (height & 7) != 0 || height > 256-low || Blocks.AIR.id() != 0
                    || !solid(water) || !solid(rock) || !solid(floor)) return null;
            return new Layout(type,x,z,low,height,low + type.getOceanY(),water,rock,floor);
        }
        private static boolean solid(int id) {
            return id > 0 && id <= 16383 && Blocks.getBlock(id).id() == id && Blocks.getBlock(id) != Blocks.AIR;
        }
    }

    // This generator belongs exclusively to one terrain job. Match bta-core's
    // JavaRandom.next_int_bounded(5), including the signed rejection threshold.
    static final class FloorRandom {
        private static final long MULT = 0x5deece66dL, MASK = (1L << 48) - 1;
        private long state;
        FloorRandom(long seed) { state = (seed ^ MULT) & MASK; }
        int next() {
            for (;;) {
                state = (state * MULT + 11) & MASK;
                int bits = (int)(state >>> 17);
                int value = bits % 5;
                if (bits - value + 4 >= 0) return value;
            }
        }
    }

    /** Mirrors the Rust column interpolation order with independent, seeded Java random draws. */
    static final class Layers {
        final short[][] blocks = new short[16][];
        final int[] counts = new int[16];
        final double[] density;

        Layers(double[] density) { this.density=density; }

        Layers(Layout layout, double[] density) { this(layout,density,null,null); }

        Layers(Layout layout,double[] density,long[] values,int[] rolls) {
            this(density);
            int stride = layout.height / 8 + 1;
            if (density.length != stride * 25) throw new IllegalArgumentException("density size");
            FloorRandom rng = new FloorRandom(layout.x * 341873128712L + layout.z * 132897987541L);
            double[] corner = new double[4], step = new double[4];
            for (int bx=0; bx<4; bx++) for (int bz=0; bz<4; bz++) {
                for (int by=0; by<stride-1; by++) {
                    for (int i=0; i<4; ++i) {
                        int k = ((bx+i/2)*5 + bz+i%2)*stride + by;
                        corner[i] = density[k];
                        step[i] = (density[k+1]-density[k])*0.125;
                    }
                    for (int ly=0; ly<8; ++ly) {
                        int y = layout.bottom+8*by+ly;
                        int section = y >> 4;
                        double a = corner[0], b = corner[1];
                        double dx = (corner[2]-a)*0.25, dz = (corner[3]-b)*0.25;
                        for (int lx=0; lx<4; ++lx) {
                            double value = a, delta = (b-a)*0.25;
                            int cell = ((y & 15)<<8) + (bz<<6) + bx*4 + lx;
                            for (int lz=0; lz<4; ++lz, cell+=16, value+=delta) {
                                int roll=rng.next();
                                if (values!=null) {
                                    values[section*4096+cell]=Double.doubleToRawLongBits(value);
                                    rolls[section*4096+cell]=roll;
                                }
                                int id = y <= layout.bottom+roll ? layout.floor
                                        : value > 0 ? layout.rock : y < layout.ocean ? layout.water : 0;
                                if (id == 0) continue;
                                if (blocks[section] == null) blocks[section] = new short[4096];
                                blocks[section][cell] = (short)id;
                                counts[section]++;
                            }
                            a += dx;
                            b += dz;
                        }
                        for (int i=0; i<4; ++i) corner[i] += step[i];
                    }
                }
            }
        }
    }

    /**
     * One small ring per generator. Entries own the inputs to the density
     * operation and its unpublished result, never a loaded chunk, light array
     * or decoration. Only the ring operation holds the monitor. The two
     * callers can wait on the same computation outside the lock.
     */
    public static final class Pages {
        private record Page(Layout layout,DensityGenerator generator,double[] heat,double[] humidity,
                            CompletableFuture<Layers> layers) {
            boolean matches(Layout key,DensityGenerator source,Chunk chunk) {
                return generator==source && layout.equals(key) && !layers.isCompletedExceptionally()
                        && Arrays.equals(heat,chunk.temperature) && Arrays.equals(humidity,chunk.humidity);
            }
        }

        private final Page[] pages=new Page[8];
        private int next;

        private static boolean valid(double[] values) {
            if (values==null || values.length!=256) return false;
            for (double value:values) if (!Double.isFinite(value)) return false;
            return true;
        }

        private synchronized CompletableFuture<Layers> request(Layout layout,DensityGenerator generator,Chunk chunk) {
            for (Page page:pages) {
                if (page!=null && page.matches(layout,generator,chunk)) {
                    if (AUDIT && HITS.incrementAndGet()==32) System.out.println("AUDIT shared terrain hits=32");
                    return page.layers;
                }
            }
            // The executor accepts only a single active job with no queue.
            // A rejection leaves both the ring and the original job intact.
            var future=submit(layout,generator,chunk);
            for (int i=0;i<pages.length;i++) {
                int slot=(next+i)%pages.length;
                Page old=pages[slot];
                if (old!=null && !old.layers.isDone()) continue;
                pages[slot]=new Page(layout,generator,chunk.temperature.clone(),chunk.humidity.clone(),future);
                next=(slot+1)%pages.length;
                break;
            }
            return future;
        }
    }

    private final Layout layout;
    private final DensityGenerator generator;
    private final CompletableFuture<Layers> future;
    private final boolean shared;
    private Layers ready;

    private BaseTerrain(Layout layout, DensityGenerator generator, Chunk chunk, Pages pages) {
        this.layout = layout;
        this.generator = generator;
        shared=pages!=null && Pages.valid(chunk.temperature) && Pages.valid(chunk.humidity);
        future=shared ? pages.request(layout,generator,chunk) : submit(layout,generator,chunk);
    }

    private static CompletableFuture<Layers> submit(Layout layout,DensityGenerator generator,Chunk chunk) {
        // The pinned density method reads only position, temperature and humidity.
        // All three are complete. The caller writes separate section biome arrays.
        return CompletableFuture.supplyAsync(()->compute(layout,generator,chunk),WORKER);
    }

    static Layers compute(Layout layout,DensityGenerator generator,Chunk chunk) {
        FROZEN.set(layout.type);
        try {
            var density=generator.generateDensityMap(chunk);
            return GpuTerrain.ENABLED ? GpuTerrain.compute(layout,density) : new Layers(layout,density);
        } finally { FROZEN.remove(); }
    }

    private BaseTerrain(Layout layout,DensityGenerator generator,Layers ready) {
        this.layout=layout;
        this.generator=generator;
        this.ready=ready;
        shared=false;
        future=null;
    }

    public static void start(Object source, World world, Chunk chunk) {
        if (source.getClass() != ChunkGeneratorOverworld.class || !(source instanceof Source binding)
                || world.getClass() != WorldClient.class || chunk.getClass() != Chunk.class
                || !(chunk instanceof Slot slot) || slot.btaopt$pending() != null
                || world.getBiomeProvider().getClass() != BiomeProviderOverworld.class) return;
        TerrainGenerator terrain = binding.btaopt$generator();
        if (terrain.getClass() != TerrainGeneratorOverworld.class) return;
        DensityGenerator density = terrain.getDensityGenerator();
        if (density.getClass() != DensityGeneratorOverworld.class || !(density instanceof Isolated)) return;
        Layout layout = Layout.read(world,chunk);
        if (layout == null) return;
        if (binding.btaopt$pages()==null && world.getChunkProvider() instanceof StreamProvider provider) {
            var ready=provider.take(source,layout,chunk);
            if (ready!=null) {
                slot.btaopt$pending(new BaseTerrain(layout,density,ready));
                return;
            }
        }
        try { slot.btaopt$pending(new BaseTerrain(layout,density,chunk,binding.btaopt$pages())); }
        catch (RejectedExecutionException busy) { /* Nothing queued. Java runs both stages. */ }
    }

    public double[] density(DensityGenerator actual, Chunk chunk) {
        try { if (future!=null) ready = future.join(); }
        catch (CompletionException failed) {
            if (failed.getCause() instanceof Error error) throw error;
            if (AUDIT) throw failed;
        }
        if (actual != generator || ready == null || !layout.equals(Layout.read(chunk.world,chunk))) {
            ready = null;
            return actual.generateDensityMap(chunk);
        }
        if (AUDIT && !Arrays.equals(ready.density,actual.generateDensityMap(chunk)))
            throw new AssertionError("concurrent density diverged");
        return ready.density;
    }

    public ChunkGeneratorResult finish(TerrainGenerator terrain, Chunk chunk, double[] density) {
        if (ready == null || density != ready.density) return terrain.generateTerrain(chunk,density);
        var result = new ChunkGeneratorResult();
        if (!(result instanceof Destination output)) return terrain.generateTerrain(chunk,density);
        if (AUDIT) {
            var original = terrain.generateTerrain(chunk,density);
            if (!((Destination)original).btaopt$exact(ready.blocks,ready.counts))
                throw new AssertionError("base terrain diverged at " + chunk.pos.x + "," + chunk.pos.z);
            int n = CHECKS.incrementAndGet();
            if (n == 1 || n%32 == 0) System.out.println("AUDIT base terrain matches=" + n);
        }
        if (shared && !(result instanceof Overlay)) return terrain.generateTerrain(chunk,density);
        output.btaopt$install(ready.blocks, ready.counts);
        if (shared) ((Overlay)result).btaopt$share();
        return result;
    }
}
