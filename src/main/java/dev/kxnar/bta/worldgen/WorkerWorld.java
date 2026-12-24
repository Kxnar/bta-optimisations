package dev.kxnar.bta.worldgen;

import dev.kxnar.bta.lighting.UnlitLava;
import dev.kxnar.bta.world.BlockCells;
import dev.kxnar.bta.world.WorldHooks;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import java.util.Arrays;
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
import net.minecraft.core.world.generate.chunk.ChunkGenerator;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;
import net.minecraft.core.world.save.LevelStorage;
import org.joml.Math;

/**
 * The world that BTA's own generators see while they run on a worker. It is a real World with its own noise, biomes,
 * random numbers and list of ticks, but all it has are the nine columns that the worker holds at the moment. Seed,
 * settings and save folder are those of the world that is played. Nothing in here can reach the loaded columns, entities,
 * listeners or light updates of that one.
 */
public final class WorkerWorld extends World {
    final World parent;
    public final ChunkPipeline pipeline;
    final WorkerChunkProvider chunks;
    final ChunkGenerator generator;
    public final OreVeins oreVeins = new OreVeins(this);

    private final WorldHooks hooks = WorldHooks.of(this);

    private WorkerWorld(ChunkPipeline pipeline, World parent) {
        super(parent.dimension, parent.getLevelStorage(), null, parent.getLevelData(), pipeline.dimensionData());
        this.parent = parent;
        this.pipeline = pipeline;
        chunks = (WorkerChunkProvider) getChunkProvider();
        chunks.bind(this);
        generator = getWorldType().createChunkGenerator(this);
    }

    public static WorkerWorld open(ChunkPipeline pipeline) {
        // The constructor uses BTA's registries, which were only ever meant for one thread.
        synchronized (WorkerWorld.class) {
            return new WorkerWorld(pipeline, pipeline.world);
        }
    }

    @Override
    protected ChunkProvider createChunkProvider(LevelStorage storage) {
        return new WorkerChunkProvider();
    }

    @Override
    public int renderDistance() {
        return parent.renderDistance();
    }

    // ---- Making columns.

    /** The column that gets its terrain now. It is not among those that the worker holds. */
    private Chunk columnInProgress;

    /** The same steps as in ChunkProviderThreaded.loadChunk for a column that was never saved. */
    Chunk generate(int x, int z) {
        chunks.decorationEnds();
        Chunk chunk;
        try {
            chunk = generator.generate(x, z);
        } finally {
            columnInProgress = null;
        }
        chunk.fixMissingBlocks();
        return chunk;
    }

    /** From here on the biomes of this column are known, and the generator may ask for them. */
    public void beginTerrain(Chunk chunk) {
        columnInProgress = chunk;
    }

    /** The same as ChunkProviderThreaded.decorate, for the middle one of nine columns. */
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
        standing.clear();
        chunk.isTerrainPopulated = true;
        try {
            generator.decorate(chunk);
        } finally {
            scheduledUpdatesAreImmediate = false;
        }
        chunk.setChunkModified();
        var weather = parent.getCurrentWeather();
        if (weather == null) return;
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

    // ---- Block ticks. While BTA decorates, scheduledUpdatesAreImmediate, and a scheduled tick runs on the spot.

    /**
     * Blocks that could fall and have been found to stand on something, as {@link #key}. BTA has them in a set of
     * objects, and there are a lot of them wherever there is sand or gravel.
     */
    private final LongOpenHashSet standing = new LongOpenHashSet(256);

    private static long key(int x, int y, int z, int id) {
        // Decoration stays within three columns, so the lower bits of x and z are enough.
        return (long) (x & 0xffff) << 38
                | (long) (z & 0xffff) << 22
                | (long) (y & 0xff) << 14
                | id & BlockCells.ID_MASK;
    }

    /**
     * BTA forgets a tick whose surroundings are not loaded. For a worker that means not generated yet, for example
     * under the far side of a lake of lava. So the tick is kept until the columns around it are in the world.
     */
    @Override
    public void scheduleBlockUpdate(TilePosc pos, Block<?> block, long delay) {
        int id = block.id();
        boolean loaded = isLoadedAround(pos.x(), pos.z());
        if (scheduledUpdatesAreImmediate && BlockTraits.FALLS[id]) {
            int x = pos.x(), y = pos.y(), z = pos.z();
            long key = key(x, y, z, id);
            if (loaded && standing.contains(key)) {
                // As in BTA, the second tick of the same block does not run at once.
                keepTick(pos, block, delay);
                return;
            }
            Chunk chunk = y > 0 ? chunks.held(x >> 4, z >> 4) : null;
            if (chunk != null && !canFallTo(chunk, x, y - 1, z)) {
                if (loaded && getBlockType(pos) == block) standing.add(key);
                return;
            }
        }
        if (loaded) super.scheduleBlockUpdate(pos, block, delay);
        else keepTick(pos, block, scheduledUpdatesAreImmediate ? 0 : delay);
    }

    private void keepTick(TilePosc pos, Block<?> block, long delay) {
        var tick = new NextTickListEntry(pos, block);
        if (hooks.btaopt$tickSet().add(tick)) hooks.btaopt$ticks().add(tick.setDelay(delay));
    }

    /**
     * Whether placing this block does nothing because it would fall but cannot. BTA would find that out by
     * scheduling a tick that runs at once.
     */
    boolean staysUp(Chunk chunk, int x, int y, int z, int id) {
        if (!scheduledUpdatesAreImmediate || !BlockTraits.FALLS[id] || y <= 0 || canFallTo(chunk, x, y - 1, z))
            return false;
        if (isLoadedAround(x, z)) standing.add(key(x, y, z, id));
        return true;
    }

    private static boolean canFallTo(Chunk chunk, int x, int y, int z) {
        short[] blocks = chunk.getSection(y >> 4).blocks;
        return blocks == null || BlockTraits.OVERWRITE[blocks[BlockCells.index(x, y, z)] & BlockCells.ID_MASK];
    }

    /** Takes the ticks that were kept. There are four numbers for each: x, y, z, and delay << 14 | id. */
    int[] takeTicks() {
        tileEntityList.clear();
        entities.clear();
        hooks.btaopt$immediatelyUpdated().clear();
        standing.clear();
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

    // BTA shares one static set between all worlds for the next two.

    @Override
    public void notifyBlocksOfNeighborChanges(TilePosc[] positions, Block<?> block) {
        notifyBlocksOfNeighborChanges(Arrays.asList(positions), block);
    }

    @Override
    public <T extends TilePosc> void notifyBlocksOfNeighborChanges(Iterable<T> positions, Block<?> block) {
        if (noNeighborUpdate) return;
        var done = new ObjectOpenHashSet<TilePosc>();
        for (TilePosc pos : positions) NeighborUpdates.diamondD1(done, this, pos, block);
    }

    // ---- Light. A column is lit once when all its neighbours have been decorated. Until then only lava needs to
    // know which light updates there would have been.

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

    /** Mushrooms ask for it before they are placed. */
    @Override
    public int getSavedLightValue(LightLayer layer, TilePosc pos) {
        int value = super.getSavedLightValue(layer, pos);
        return layer == LightLayer.Block && unlitLava.enabled()
                ? Math.max(value, unlitLava.light(pos.x(), pos.y(), pos.z()))
                : value;
    }

    /** The highest block of a block column is a different one now. */
    public void heightChanged(Chunk chunk, int x, int z) {
        if (unlitLava.enabled())
            unlitLava.heightChanged(chunk.pos.x * 16 + x, chunk.pos.z * 16 + z, chunk.heightMap[z << 4 | x]);
    }

    /** Before a block is swapped for another opaque one without BTA's own code. */
    void beforePlainChange(Chunk chunk, int x, int y, int z) {
        if (unlitLava.enabled()) unlitLava.blockChanged(x, y, z, chunk.heightMap[(z & 15) << 4 | x & 15]);
    }

    @Override
    public boolean updatingLighting() {
        return false;
    }

    // ---- Reading blocks, straight from the arrays. Placing trees, grass and ore does little else.

    private static boolean outside(int x, int y, int z) {
        return (y & ~255) != 0 || x < -32000000 || z < -32000000 || x > 32000000 || z > 32000000;
    }

    private int id(int x, int y, int z) {
        if (outside(x, y, z)) return 0;
        short[] blocks = chunks.column(x >> 4, z >> 4).getSection(y >> 4).blocks;
        return BlockCells.id(blocks, BlockCells.index(x, y, z));
    }

    @Override
    public Block<?> getBlock(int x, int y, int z) {
        return Blocks.getBlock(id(x, y, z));
    }

    @Override
    public Block<?> getBlockType(TilePosc pos) {
        return getBlock(pos.x(), pos.y(), pos.z());
    }

    @Override
    public int getBlockId(int x, int y, int z) {
        return getBlock(x, y, z).id();
    }

    @Override
    public Material getBlockMaterial(int x, int y, int z) {
        return getBlock(x, y, z).getMaterial();
    }

    @Override
    public Material getBlockMaterial(TilePosc pos) {
        return getBlockType(pos).getMaterial();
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
    public Biome getBlockBiome(TilePosc pos) {
        return getBlockBiome(pos.x(), pos.y(), pos.z());
    }

    @Override
    public Biome getBlockBiome(int x, int y, int z) {
        Chunk chunk = columnInProgress;
        if (chunk == null || chunk.pos.x != x >> 4 || chunk.pos.z != z >> 4) chunk = chunks.held(x >> 4, z >> 4);
        if (chunk != null && (y & ~255) == 0) {
            int id = chunk.getSection(y >> 4).biome[(y & 8) << 5 | (z & 15) << 4 | x & 15];
            var biome = id < 0 ? null : Registries.BIOMES.getItemByNumericId(id);
            if (biome != null) return biome;
        }
        return super.getBlockBiome(new TilePos(x, y, z));
    }

    // ---- Which columns there are.

    @Override
    public Chunk getChunk(TilePosc pos) {
        return chunks.column(pos.x() >> 4, pos.z() >> 4);
    }

    @Override
    public boolean isBlockLoaded(TilePosc pos) {
        return !outside(pos.x(), pos.y(), pos.z()) && chunks.held(pos.x() >> 4, pos.z() >> 4) != null;
    }

    /** The held columns are a square, so two of its corners say all. */
    @Override
    public boolean areBlocksLoaded(TilePosc a, TilePosc b) {
        return chunks.held(Math.min(a.x(), b.x()) >> 4, Math.min(a.z(), b.z()) >> 4) != null
                && chunks.held(Math.max(a.x(), b.x()) >> 4, Math.max(a.z(), b.z()) >> 4) != null;
    }

    @Override
    public boolean areBlocksLoaded(TilePosc pos, int radius) {
        int distance = Math.abs(radius), x = pos.x(), z = pos.z();
        return chunks.held(x - distance >> 4, z - distance >> 4) != null
                && chunks.held(x + distance >> 4, z + distance >> 4) != null;
    }

    /** As far as BTA wants the surroundings of a scheduled tick to be loaded. */
    private boolean isLoadedAround(int x, int z) {
        return chunks.held(x - 8 >> 4, z - 8 >> 4) != null && chunks.held(x + 8 >> 4, z + 8 >> 4) != null;
    }

    // ---- What must not get out of here.

    @Override
    public boolean entityJoinedWorld(Entity entity) {
        Chunk chunk = chunks.held(MathHelper.floor(entity.x / 16.0), MathHelper.floor(entity.z / 16.0));
        return chunk != null && chunk.addEntity(entity);
    }

    @Override
    public void updateTileEntityChunkAndSendToPlayer(TilePos pos, TileEntity entity) {
        Chunk chunk = chunks.held(pos.x >> 4, pos.z >> 4);
        if (chunk != null) chunk.setChunkModified();
    }

    @Override
    public void setLightningFlicker(int value) {
        lightningFlicker = value;
    }
}
