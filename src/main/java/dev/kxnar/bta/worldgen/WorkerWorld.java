package dev.kxnar.bta.worldgen;

import dev.kxnar.bta.lighting.UnlitLava;
import dev.kxnar.bta.world.ChunkHooks;
import it.unimi.dsi.fastutil.ints.Int2IntArrayMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Random;
import net.minecraft.core.NextTickListEntry;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.block.material.Material;
import net.minecraft.core.data.registry.Registries;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.util.helper.MathHelper;
import net.minecraft.core.util.helper.NeighborUpdates;
import net.minecraft.core.world.World;
import net.minecraft.core.world.biome.Biome;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import net.minecraft.core.world.generate.LargeFeature;
import net.minecraft.core.world.generate.chunk.ChunkGenerator;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;
import net.minecraft.core.world.save.LevelStorage;

/**
 * The world that BTA's own generators see while they run on a worker. It is a
 * real World with its own noise, biome provider, random stream and tick list,
 * looking at the nine columns the worker currently holds. Seed, settings and
 * save location are those of the parent. Nothing in here can reach the parent's
 * loaded chunks, entities, listeners or light queue.
 */
public final class WorkerWorld extends World {
    final World parent;
    public final ChunkPipeline pipeline;
    final WorkerChunkProvider site;
    final ChunkGenerator generator;
    private final WorkerWorldHooks hooks = (WorkerWorldHooks) (Object) this;

    private WorkerWorld(ChunkPipeline pipeline, World parent) {
        super(parent.dimension, parent.getLevelStorage(), null, parent.getLevelData(), pipeline.dimensionData());
        this.parent = parent;
        this.pipeline = pipeline;
        site = (WorkerChunkProvider) getChunkProvider();
        site.bind(this);
        generator = getWorldType().createChunkGenerator(this);
    }

    /** World construction touches BTA registries that were only ever used from one thread. */
    public static WorkerWorld open(ChunkPipeline pipeline) {
        synchronized (WorkerWorld.class) {
            return new WorkerWorld(pipeline, pipeline.world);
        }
    }

    /** The same steps as ChunkProviderThreaded.loadChunk for a column that was never saved. */
    Chunk generate(int x, int z) {
        site.leave();
        Chunk chunk;
        try {
            chunk = generator.generate(x, z);
        } finally {
            shaping = null;
        }
        chunk.fixMissingBlocks();
        return chunk;
    }

    /** Falling-block cells already checked during immediate decoration, matching World.immediatelyUpdatedPositions without allocations. */
    private final LongOpenHashSet immediateFall = new LongOpenHashSet(256);

    private static long packFall(int x, int y, int z, int id) {
        // Decoration stays within three columns, so the lower bits of x and z are enough.
        return (long) (x & 0xffff) << 38 | (long) (z & 0xffff) << 22 | (long) (y & 0xff) << 14 | id & 0x3fff;
    }

    private boolean loaded8(int x, int z) {
        return site.held(x - 8 >> 4, z - 8 >> 4) != null && site.held(x + 8 >> 4, z + 8 >> 4) != null;
    }

    /** ChunkProviderThreaded.decorate on the held 3x3. */
    void decorate(Chunk chunk, Chunk[] held) {
        embers.enter(chunk.pos.x, chunk.pos.z, held, getWorldType().hasCeiling());
        boolean done = false;
        try {
            decorate(chunk);
            done = true;
        } finally {
            embers.leave(done);
        }
    }

    private void decorate(Chunk chunk) {
        hooks.btaopt$immediate().clear();
        immediateFall.clear();
        chunk.isTerrainPopulated = true;
        try {
            generator.decorate(chunk);
        } finally {
            scheduledUpdatesAreImmediate = false;
        }
        chunk.setChunkModified();
        var weather = parent.getCurrentWeather();
        if (weather != null) {
            var sky = parent.getWeatherManager();
            getWeatherManager()
                    .overrideWeather(
                            weather,
                            sky.getNextWeather(),
                            sky.getWeatherDuration(),
                            sky.getWeatherIntensity(),
                            sky.getWeatherPower());
            weather.doChunkLoadEffect(this, chunk);
        }
    }

    /**
     * BTA forgets an update whose surroundings are not loaded. Out here that means
     * not generated yet, for example under the far side of a lava lake, so the
     * update waits until the columns around it are live.
     */
    @Override
    public void scheduleBlockUpdate(TilePosc pos, Block<?> block, long delay) {
        int id = block.id();
        if (scheduledUpdatesAreImmediate && BlockTraits.FALLS[id]) {
            int x = pos.x(), y = pos.y(), z = pos.z();
            boolean loaded = loaded8(x, z);
            long k = packFall(x, y, z, id);
            if (loaded && immediateFall.contains(k)) {
                var entry = new NextTickListEntry(pos, block);
                if (hooks.btaopt$tickSet().add(entry)) hooks.btaopt$ticks().add(entry.setDelay(delay));
                return;
            }
            if (y > 0) {
                Chunk chunk = site.held(x >> 4, z >> 4);
                if (chunk != null) {
                    short[] ids = chunk.getSection(y - 1 >> 4).blocks;
                    if (ids != null
                            && !BlockTraits.OVERWRITE[ids[(y - 1 & 15) << 8 | (z & 15) << 4 | x & 15] & 0x3fff]) {
                        if (loaded && getBlockType(pos) == block) immediateFall.add(k);
                        return;
                    }
                }
            }
            if (loaded) {
                super.scheduleBlockUpdate(pos, block, delay);
                return;
            }
        } else if (areBlocksLoaded(pos, 8)) {
            super.scheduleBlockUpdate(pos, block, delay);
            return;
        }
        var entry = new NextTickListEntry(pos, block);
        if (hooks.btaopt$tickSet().add(entry))
            hooks.btaopt$ticks().add(entry.setDelay(scheduledUpdatesAreImmediate ? 0 : delay));
    }

    /** Hand over ticks that BTA scheduled instead of running on the spot, packed as [x, y, z, delay<<14 | id]. */
    int[] drainTicks() {
        tileEntityList.clear();
        entities.clear();
        hooks.btaopt$immediate().clear();
        immediateFall.clear();
        var ticks = hooks.btaopt$ticks();
        if (ticks.isEmpty()) return null;
        int[] packed = new int[ticks.size() * 4];
        int n = 0;
        for (var tick : ticks) {
            packed[n++] = tick.tilePos.x;
            packed[n++] = tick.tilePos.y;
            packed[n++] = tick.tilePos.z;
            int d = (int) Math.min(0x3ffffL, Math.max(0L, tick.delay));
            packed[n++] = d << 14 | tick.block.id() & 0x3fff;
        }
        ticks.clear();
        hooks.btaopt$tickSet().clear();
        return packed;
    }

    @Override
    protected ChunkProvider createChunkProvider(LevelStorage storage) {
        return new WorkerChunkProvider();
    }

    @Override
    public void setLightningFlicker(int value) {
        lightningFlicker = value;
    }

    @Override
    public int renderDistance() {
        return parent.renderDistance();
    }

    // The whole column is lit once, after every neighbour has been decorated. Only
    // lava needs to know which updates there would have been.
    private final UnlitLava embers = new UnlitLava();

    @Override
    public void scheduleLightingUpdate(LightLayer layer, TilePos pos) {
        scheduleLightingUpdate(layer, pos, pos);
    }

    @Override
    public void scheduleLightingUpdate(LightLayer layer, TilePos a, TilePos b) {
        if (embers.on())
            embers.add(
                    layer == LightLayer.Sky,
                    Math.min(a.x, b.x),
                    Math.min(a.y, b.y),
                    Math.min(a.z, b.z),
                    Math.max(a.x, b.x),
                    Math.max(a.y, b.y),
                    Math.max(a.z, b.z));
    }
    // Mushrooms ask for it.
    @Override
    public int getSavedLightValue(LightLayer layer, TilePosc p) {
        int value = super.getSavedLightValue(layer, p);
        return layer == LightLayer.Block && embers.on() ? Math.max(value, embers.light(p.x(), p.y(), p.z())) : value;
    }

    public void gaps(Chunk chunk, int x, int z) {
        if (embers.on()) embers.gaps(chunk.pos.x * 16 + x, chunk.pos.z * 16 + z, chunk.heightMap[z << 4 | x]);
    }

    @Override
    public boolean updatingLighting() {
        return false;
    }

    @Override
    public boolean entityJoinedWorld(Entity entity) {
        Chunk chunk = site.held(MathHelper.floor(entity.x / 16.0), MathHelper.floor(entity.z / 16.0));
        return chunk != null && chunk.addEntity(entity);
    }

    // BTA shares one static set between all worlds here.
    @Override
    public void notifyBlocksOfNeighborChanges(TilePosc[] positions, Block<?> block) {
        if (noNeighborUpdate) return;
        var done = new ObjectOpenHashSet<TilePosc>();
        for (TilePosc pos : positions) NeighborUpdates.diamondD1(done, this, pos, block);
    }

    @Override
    public <T extends TilePosc> void notifyBlocksOfNeighborChanges(Iterable<T> positions, Block<?> block) {
        if (noNeighborUpdate) return;
        var done = new ObjectOpenHashSet<TilePosc>();
        for (TilePosc pos : positions) NeighborUpdates.diamondD1(done, this, pos, block);
    }

    // Straight array access for the calls that dominate feature placement.
    private static boolean outside(int x, int y, int z) {
        return (y & ~255) != 0 || x < -32000000 || z < -32000000 || x > 32000000 || z > 32000000;
    }

    private static boolean outside(TilePosc p) {
        return outside(p.x(), p.y(), p.z());
    }

    private int id(int x, int y, int z) {
        if (outside(x, y, z)) return 0;
        short[] blocks = site.column(x >> 4, z >> 4).getSection(y >> 4).blocks;
        return blocks == null ? 0 : blocks[(y & 15) << 8 | (z & 15) << 4 | x & 15] & 0x3fff;
    }

    private int id(TilePosc p) {
        return id(p.x(), p.y(), p.z());
    }

    @Override
    public Block<?> getBlockType(TilePosc p) {
        return Blocks.getBlock(id(p));
    }

    @Override
    public Material getBlockMaterial(TilePosc p) {
        return getBlockType(p).getMaterial();
    }

    @Override
    public int getBlockId(int x, int y, int z) {
        return Blocks.getBlock(id(x, y, z)).id();
    }

    @Override
    public Block<?> getBlock(int x, int y, int z) {
        return Blocks.getBlock(id(x, y, z));
    }

    @Override
    public Material getBlockMaterial(int x, int y, int z) {
        return Blocks.getBlock(id(x, y, z)).getMaterial();
    }

    @Override
    public int getBlockMetadata(int x, int y, int z) {
        if (outside(x, y, z)) return 0;
        var sec = site.column(x >> 4, z >> 4).getSection(y >> 4);
        return sec.blocks == null || sec.data == null ? 0 : sec.data.get(x & 15, y & 15, z & 15);
    }

    @Override
    public int getHeightValue(int x, int z) {
        Chunk chunk = site.held(x >> 4, z >> 4);
        return chunk == null ? 0 : chunk.heightMap[(z & 15) << 4 | x & 15];
    }

    @Override
    public boolean isBlockLoaded(TilePosc p) {
        return !outside(p) && site.held(p.x() >> 4, p.z() >> 4) != null;
    }

    @Override
    public boolean areBlocksLoaded(TilePosc p, int radius) {
        int r = radius < 0 ? -radius : radius, x = p.x(), z = p.z();
        return site.held(x - r >> 4, z - r >> 4) != null && site.held(x + r >> 4, z + r >> 4) != null;
    }

    @Override
    public boolean areBlocksLoaded(TilePosc a, TilePosc b) {
        return site.held(Math.min(a.x(), b.x()) >> 4, Math.min(a.z(), b.z()) >> 4) != null
                && site.held(Math.max(a.x(), b.x()) >> 4, Math.max(a.z(), b.z()) >> 4) != null;
    }

    @Override
    public Chunk getChunk(TilePosc p) {
        return site.column(p.x() >> 4, p.z() >> 4);
    }

    /** The biome planes of this column are complete from here on. */
    public void shape(Chunk chunk) {
        shaping = chunk;
    }

    private Chunk shaping;

    public void carve(LargeFeature feature, int x, int z, ChunkGeneratorResult result) {
        CaveCarver.generate(feature, this, x, z, result);
    }

    @Override
    public Biome getBlockBiome(TilePosc p) {
        return getBlockBiome(p.x(), p.y(), p.z());
    }

    @Override
    public Biome getBlockBiome(int x, int y, int z) {
        if ((y & ~255) == 0) {
            int cx = x >> 4, cz = z >> 4;
            Chunk chunk = shaping;
            if (chunk == null || chunk.pos.x != cx || chunk.pos.z != cz) chunk = site.held(cx, cz);
            if (chunk != null) {
                int id = chunk.getSection(y >> 4).biome[(y & 8) << 5 | (z & 15) << 4 | x & 15];
                var biome = id < 0 ? null : Registries.BIOMES.getItemByNumericId(id);
                if (biome != null) return biome;
            }
        }
        return super.getBlockBiome(new TilePos(x, y, z));
    }

    /** WorldFeatureOre.place. The random draws and the order of writes are BTA's. */
    public void vein(Random random, TilePosc at, int ore, int length, Int2IntArrayMap map) {
        float angle = random.nextFloat() * (float) Math.PI;
        int x = at.x(), y = at.y(), z = at.z();
        double ax = (float) (x + 8) + MathHelper.sin(angle) * (float) length / 8.0f,
                bx = (float) (x + 8) - MathHelper.sin(angle) * (float) length / 8.0f;
        double az = (float) (z + 8) + MathHelper.cos(angle) * (float) length / 8.0f,
                bz = (float) (z + 8) - MathHelper.cos(angle) * (float) length / 8.0f;
        double ay = y + random.nextInt(3) + 2, by = y - random.nextInt(3) + 2;
        // BTA places as many above the ground as in it.
        if (hollow(
                x + 8,
                z + 8,
                (int) Math.ceil(length * 0.1875 + 0.5),
                (int) Math.min(ay, by) - length / 16 - 2,
                (int) Math.max(ay, by) + length / 16 + 2)) {
            for (int l = 0; l <= length; l++) random.nextDouble();
            return;
        }
        short[] variants = map == null ? null : veins.computeIfAbsent(map, pipeline::variants);
        for (int l = 0; l <= length; l++) {
            double cx = ax + (bx - ax) * (double) l / (double) length,
                    cy = ay + (by - ay) * (double) l / (double) length,
                    cz = az + (bz - az) * (double) l / (double) length;
            double spread = random.nextDouble() * (double) length / 16.0;
            double size = (double) (MathHelper.sin((float) l * (float) Math.PI / (float) length) + 1.0f) * spread + 1.0,
                    half = size / 2.0;
            int x0 = MathHelper.floor(cx - half), y0 = MathHelper.floor(cy - half), z0 = MathHelper.floor(cz - half);
            int x1 = MathHelper.floor(cx + half), y1 = MathHelper.floor(cy + half), z1 = MathHelper.floor(cz + half);
            if (z1 - z0 >= squares.length) squares = new double[z1 - z0 + 16];
            double[] across = squares;
            for (int k = z0; k <= z1; k++) {
                double w = ((double) k + 0.5 - cz) / half;
                across[k - z0] = w * w;
            }
            for (int i = x0; i <= x1; i++) {
                double u = ((double) i + 0.5 - cx) / half;
                if (u * u >= 1.0) continue;
                for (int j = y0; j <= y1; j++) {
                    double v = ((double) j + 0.5 - cy) / half, flat = u * u + v * v;
                    if (flat >= 1.0 || (j & ~255) != 0) continue;
                    // One column after the other along z, so most cells share theirs.
                    ChunkSection section = null;
                    Chunk chunk = null;
                    int last = 0;
                    for (int k = z0; k <= z1; k++) {
                        if (flat + across[k - z0] >= 1.0) continue;
                        if (chunk == null || k >> 4 != last) {
                            last = k >> 4;
                            chunk = site.column(i >> 4, last);
                            section = chunk.getSection(j >> 4);
                        }
                        if (section.blocks != null) replace(chunk, section, i, j, k, ore, variants);
                    }
                }
            }
        }
    }

    /** Whether no section that a vein could reach has any blocks. */
    private boolean hollow(int x, int z, int reach, int low, int high) {
        for (int cz = z - reach >> 4; cz <= z + reach >> 4; cz++)
            for (int cx = x - reach >> 4; cx <= x + reach >> 4; cx++) {
                // Anything further away gets a copy when a vein touches it.
                Chunk chunk = site.held(cx, cz);
                if (chunk == null) return false;
                for (int s = Math.max(0, low >> 4); s <= Math.min(15, high >> 4); s++)
                    if (chunk.getSection(s).blocks != null) return false;
            }
        return true;
    }

    private double[] squares = new double[32];
    private final Map<Int2IntArrayMap, short[]> veins = new IdentityHashMap<>();

    private static final int STONE = Blocks.STONE.id(),
            NETHER = Blocks.COBBLE_NETHERRACK.id(),
            BASALT = Blocks.BASALT.id(),
            LIMESTONE = Blocks.LIMESTONE.id(),
            GRANITE = Blocks.GRANITE.id();

    private void replace(Chunk chunk, ChunkSection section, int x, int y, int z, int ore, short[] variants) {
        int cell = (y & 15) << 8 | (z & 15) << 4 | x & 15, id = section.blocks[cell] & 0x3fff;
        if (id == 0) return;
        if (variants != null) {
            ore = variants[id];
            if (ore < 0) return;
        } else if (id != STONE && id != NETHER && id != BASALT && id != LIMESTONE && id != GRANITE) return;
        if (!BlockTraits.PLAIN[id] || !BlockTraits.PLAIN[ore] || !site.exclusive(chunk)) {
            setBlockType(new TilePos(x, y, z), Blocks.blocksList[ore]);
            return;
        }
        if (embers.on()) embers.change(x, y, z, chunk.heightMap[(z & 15) << 4 | x & 15]);
        section.blocks[cell] = (short) ore;
        if (section.data != null) section.data.data[cell] = 0;
        chunk.isModified = true;
        ((ChunkHooks) (Object) chunk).btaopt$edited();
        if (BlockTraits.PLACED[ore]) {
            if (scheduledUpdatesAreImmediate
                    && BlockTraits.FALLS[ore]
                    && y > 0
                    && !canFallBelow(chunk, section, x, y, z)) {
                if (loaded8(x, z)) immediateFall.add(packFall(x, y, z, ore));
                return;
            }
            Blocks.blocksList[ore].onPlacedByWorld(this, new TilePos(x, y, z));
        }
    }

    private static boolean canFallBelow(Chunk chunk, ChunkSection section, int x, int y, int z) {
        int by = y - 1;
        short[] ids = ((by >> 4) == (y >> 4) ? section : chunk.getSection(by >> 4)).blocks;
        return ids == null || BlockTraits.OVERWRITE[ids[(by & 15) << 8 | (z & 15) << 4 | x & 15] & 0x3fff];
    }

    @Override
    public void updateTileEntityChunkAndSendToPlayer(TilePos pos, TileEntity entity) {
        Chunk chunk = site.held(pos.x >> 4, pos.z >> 4);
        if (chunk != null) chunk.setChunkModified();
    }
}
