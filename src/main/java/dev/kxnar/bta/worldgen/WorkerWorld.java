package dev.kxnar.bta.worldgen;

import dev.kxnar.bta.lighting.UnlitLava;
import dev.kxnar.bta.world.BlockCells;
import it.unimi.dsi.fastutil.ints.Int2IntArrayMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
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
    final WorkerChunkProvider chunks;
    final ChunkGenerator generator;
    private final WorkerWorldHooks hooks = (WorkerWorldHooks) (Object) this;

    private WorkerWorld(ChunkPipeline pipeline, World parent) {
        super(parent.dimension, parent.getLevelStorage(), null, parent.getLevelData(), pipeline.dimensionData());
        this.parent = parent;
        this.pipeline = pipeline;
        chunks = (WorkerChunkProvider) getChunkProvider();
        chunks.bind(this);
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
        chunks.decorationEnds();
        Chunk chunk;
        try {
            chunk = generator.generate(x, z);
        } finally {
            terrainChunk = null;
        }
        chunk.fixMissingBlocks();
        return chunk;
    }

    /** Falling-block cells already checked during immediate decoration, matching World.immediatelyUpdatedPositions without allocations. */
    private final LongOpenHashSet standingBlocks = new LongOpenHashSet(256);

    private static long packStanding(int x, int y, int z, int id) {
        // Decoration stays within three columns, so the lower bits of x and z are enough.
        return (long) (x & 0xffff) << 38
                | (long) (z & 0xffff) << 22
                | (long) (y & 0xff) << 14
                | id & BlockCells.ID_MASK;
    }

    private boolean isLoadedAround(int x, int z) {
        return chunks.held(x - 8 >> 4, z - 8 >> 4) != null && chunks.held(x + 8 >> 4, z + 8 >> 4) != null;
    }

    /** ChunkProviderThreaded.decorate on the held 3x3. */
    void decorate(Chunk chunk, Chunk[] held) {
        unlitLava.decorationBegins(
                chunk.pos.x, chunk.pos.z, held, getWorldType().hasCeiling());
        boolean done = false;
        try {
            decorate(chunk);
            done = true;
        } finally {
            unlitLava.decorationEnds(done);
        }
    }

    private void decorate(Chunk chunk) {
        hooks.btaopt$immediatelyUpdated().clear();
        standingBlocks.clear();
        chunk.isTerrainPopulated = true;
        try {
            generator.decorate(chunk);
        } finally {
            scheduledUpdatesAreImmediate = false;
        }
        chunk.setChunkModified();
        var weather = parent.getCurrentWeather();
        if (weather != null) {
            var parentWeather = parent.getWeatherManager();
            getWeatherManager()
                    .overrideWeather(
                            weather,
                            parentWeather.getNextWeather(),
                            parentWeather.getWeatherDuration(),
                            parentWeather.getWeatherIntensity(),
                            parentWeather.getWeatherPower());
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
            boolean loaded = isLoadedAround(x, z);
            long key = packStanding(x, y, z, id);
            if (loaded && standingBlocks.contains(key)) {
                var entry = new NextTickListEntry(pos, block);
                if (hooks.btaopt$tickSet().add(entry)) hooks.btaopt$ticks().add(entry.setDelay(delay));
                return;
            }
            if (y > 0) {
                Chunk chunk = chunks.held(x >> 4, z >> 4);
                if (chunk != null) {
                    if (!canFallTo(chunk, x, y - 1, z)) {
                        if (loaded && getBlockType(pos) == block) standingBlocks.add(key);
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
        hooks.btaopt$immediatelyUpdated().clear();
        standingBlocks.clear();
        var ticks = hooks.btaopt$ticks();
        if (ticks.isEmpty()) return null;
        int[] packed = new int[ticks.size() * 4];
        int count = 0;
        for (var tick : ticks) {
            packed[count++] = tick.tilePos.x;
            packed[count++] = tick.tilePos.y;
            packed[count++] = tick.tilePos.z;
            int delay = (int) Math.min(0x3ffffL, Math.max(0L, tick.delay));
            packed[count++] = delay << 14 | tick.block.id() & BlockCells.ID_MASK;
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
    private final UnlitLava unlitLava = new UnlitLava();

    @Override
    public void scheduleLightingUpdate(LightLayer layer, TilePos pos) {
        scheduleLightingUpdate(layer, pos, pos);
    }

    @Override
    public void scheduleLightingUpdate(LightLayer layer, TilePos a, TilePos b) {
        if (unlitLava.enabled())
            unlitLava.schedule(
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
    public int getSavedLightValue(LightLayer layer, TilePosc pos) {
        int value = super.getSavedLightValue(layer, pos);
        return layer == LightLayer.Block && unlitLava.enabled()
                ? Math.max(value, unlitLava.light(pos.x(), pos.y(), pos.z()))
                : value;
    }

    public void heightChanged(Chunk chunk, int x, int z) {
        if (unlitLava.enabled())
            unlitLava.heightChanged(chunk.pos.x * 16 + x, chunk.pos.z * 16 + z, chunk.heightMap[z << 4 | x]);
    }

    @Override
    public boolean updatingLighting() {
        return false;
    }

    @Override
    public boolean entityJoinedWorld(Entity entity) {
        Chunk chunk = chunks.held(MathHelper.floor(entity.x / 16.0), MathHelper.floor(entity.z / 16.0));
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

    private static boolean outside(TilePosc pos) {
        return outside(pos.x(), pos.y(), pos.z());
    }

    private int id(int x, int y, int z) {
        if (outside(x, y, z)) return 0;
        short[] blocks = chunks.column(x >> 4, z >> 4).getSection(y >> 4).blocks;
        return BlockCells.id(blocks, BlockCells.index(x, y, z));
    }

    private int id(TilePosc pos) {
        return id(pos.x(), pos.y(), pos.z());
    }

    @Override
    public Block<?> getBlockType(TilePosc pos) {
        return Blocks.getBlock(id(pos));
    }

    @Override
    public Material getBlockMaterial(TilePosc pos) {
        return getBlockType(pos).getMaterial();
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
        var section = chunks.column(x >> 4, z >> 4).getSection(y >> 4);
        return section.blocks == null || section.data == null ? 0 : section.data.get(x & 15, y & 15, z & 15);
    }

    @Override
    public int getHeightValue(int x, int z) {
        Chunk chunk = chunks.held(x >> 4, z >> 4);
        return chunk == null ? 0 : chunk.heightMap[(z & 15) << 4 | x & 15];
    }

    @Override
    public boolean isBlockLoaded(TilePosc pos) {
        return !outside(pos) && chunks.held(pos.x() >> 4, pos.z() >> 4) != null;
    }

    @Override
    public boolean areBlocksLoaded(TilePosc pos, int radius) {
        int distance = radius < 0 ? -radius : radius, x = pos.x(), z = pos.z();
        return chunks.held(x - distance >> 4, z - distance >> 4) != null
                && chunks.held(x + distance >> 4, z + distance >> 4) != null;
    }

    @Override
    public boolean areBlocksLoaded(TilePosc a, TilePosc b) {
        return chunks.held(Math.min(a.x(), b.x()) >> 4, Math.min(a.z(), b.z()) >> 4) != null
                && chunks.held(Math.max(a.x(), b.x()) >> 4, Math.max(a.z(), b.z()) >> 4) != null;
    }

    @Override
    public Chunk getChunk(TilePosc pos) {
        return chunks.column(pos.x() >> 4, pos.z() >> 4);
    }

    /** The biome planes of this column are complete from here on. */
    public void beginTerrain(Chunk chunk) {
        terrainChunk = chunk;
    }

    private Chunk terrainChunk;

    public void generateFeature(LargeFeature feature, int x, int z, ChunkGeneratorResult result) {
        CaveCarver.generate(feature, this, x, z, result);
    }

    @Override
    public Biome getBlockBiome(TilePosc pos) {
        return getBlockBiome(pos.x(), pos.y(), pos.z());
    }

    @Override
    public Biome getBlockBiome(int x, int y, int z) {
        if ((y & ~255) == 0) {
            int chunkX = x >> 4, chunkZ = z >> 4;
            Chunk chunk = terrainChunk;
            if (chunk == null || chunk.pos.x != chunkX || chunk.pos.z != chunkZ) chunk = chunks.held(chunkX, chunkZ);
            if (chunk != null) {
                int id = chunk.getSection(y >> 4).biome[(y & 8) << 5 | (z & 15) << 4 | x & 15];
                var biome = id < 0 ? null : Registries.BIOMES.getItemByNumericId(id);
                if (biome != null) return biome;
            }
        }
        return super.getBlockBiome(new TilePos(x, y, z));
    }

    /** Called by VeinMixin in place of WorldFeatureOre.place. */
    public void placeVein(Random random, TilePosc pos, int ore, int length, Int2IntArrayMap variants) {
        oreVeins.place(random, pos, ore, length, variants);
    }

    private final OreVeins oreVeins = new OreVeins(this);

    /** Before a block is swapped for another opaque one without BTA's own code. */
    void beforePlainChange(Chunk chunk, int x, int y, int z) {
        if (unlitLava.enabled()) unlitLava.blockChanged(x, y, z, chunk.heightMap[(z & 15) << 4 | x & 15]);
    }

    /**
     * Whether placing this block does nothing because it would fall but cannot. BTA would find that out by
     * scheduling an update that runs at once.
     */
    boolean staysUp(Chunk chunk, int x, int y, int z, int id) {
        if (!scheduledUpdatesAreImmediate || !BlockTraits.FALLS[id] || y <= 0 || canFallTo(chunk, x, y - 1, z))
            return false;
        if (isLoadedAround(x, z)) standingBlocks.add(packStanding(x, y, z, id));
        return true;
    }

    private static boolean canFallTo(Chunk chunk, int x, int y, int z) {
        short[] blocks = chunk.getSection(y >> 4).blocks;
        return blocks == null || BlockTraits.OVERWRITE[blocks[BlockCells.index(x, y, z)] & BlockCells.ID_MASK];
    }

    @Override
    public void updateTileEntityChunkAndSendToPlayer(TilePos pos, TileEntity entity) {
        Chunk chunk = chunks.held(pos.x >> 4, pos.z >> 4);
        if (chunk != null) chunk.setChunkModified();
    }
}
