package dev.kxnar.bta.worldgen;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.data.registry.Registries;
import net.minecraft.core.world.World;
import net.minecraft.core.world.biome.Biome;
import net.minecraft.core.world.biome.BiomeTags;
import net.minecraft.core.world.biome.Biomes;
import net.minecraft.core.world.biome.provider.BiomeProviderOverworld;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;
import net.minecraft.core.world.noise.Noise3D;
import net.minecraft.core.world.type.WorldType;
import net.minecraft.core.world.type.WorldTypes;

/**
 * Covers bare stone with grass, sand and the like, and puts basalt, granite and limestone into it. Gives the same blocks as
 * BTA's SurfaceGeneratorOverworld.generateSurface.
 *
 * <p>It is faster because it skips sections of air, caches biome properties in flat tables indexed by numeric id, avoids
 * per-column allocations and reads the block arrays directly.
 *
 * <p>BTA draws random numbers for almost every block, and each number depends on how many were drawn before it. So this
 * class has to draw or skip exactly as many, even where they do not matter.
 */
public final class SurfaceGenerator {
    /** Per-thread reusable scratch buffers and generator state, avoiding allocations per chunk. */
    private static final ThreadLocal<SurfaceGenerator> SCRATCH = ThreadLocal.withInitial(SurfaceGenerator::new);

    /** In place of a block id, if none has been chosen yet. */
    private static final int UNKNOWN = -1;
    /** In place of how much soil is left. */
    private static final int IN_AIR = -1;

    /** Snapshot of biome properties indexed by numeric biome id (0..127), shared by the workers of one world. */
    private static final class BiomeCache {
        final WeakReference<World> owner;
        final int registrySize;
        /** Length 256 so negative bytes (indexed via {@code id & 0xff}) automatically map to false. */
        final boolean[] valid = new boolean[256];
        /** If positive, every id in {@code [0, denseLimit)} is valid and no higher id is. */
        final int denseLimit;

        final short[] topBlock = new short[128];
        final short[] soilBlock = new short[128];
        final boolean[] hasMud = new boolean[128];
        final int glacierId, tundraId, desertId;

        BiomeCache(World world, int size) {
            owner = new WeakReference<>(world);
            this.registrySize = size;
            int dense = 0;
            boolean isDense = true;
            for (int id = 0; id < 128; id++) {
                Biome biome = Registries.BIOMES.getItemByNumericId(id);
                if (biome == null) {
                    isDense = false;
                    continue;
                }
                var props = biome.getSurfaceProperties();
                if (props == null || props.getTopBlock() == null || props.getFillerBlock() == null) {
                    isDense = false;
                    continue;
                }
                valid[id] = true;
                topBlock[id] = (short) props.getTopBlock().id();
                soilBlock[id] = (short) props.getFillerBlock().id();
                hasMud[id] = biome.hasTag(BiomeTags.HAS_SURFACE_MUD);
                if (isDense) dense = id + 1;
            }
            // Only use the single-comparison dense fast path when no higher id beyond dense is valid.
            boolean anyAbove = false;
            for (int id = dense; id < 128; id++) {
                if (valid[id]) {
                    anyAbove = true;
                    break;
                }
            }
            denseLimit = anyAbove ? -1 : dense;
            glacierId = Registries.BIOMES.getNumericIdOfItem(Biomes.OVERWORLD_GLACIER);
            tundraId = Registries.BIOMES.getNumericIdOfItem(Biomes.OVERWORLD_TUNDRA);
            desertId = Registries.BIOMES.getNumericIdOfItem(Biomes.OVERWORLD_DESERT);
        }

        boolean allValid(byte[] biomeIds) {
            int limit = denseLimit;
            if (limit > 0) {
                for (int i = 0; i < biomeIds.length; i++) if ((biomeIds[i] & 0xff) >= limit) return false;
                return true;
            }
            boolean[] v = valid;
            for (int i = 0; i < biomeIds.length; i++) if (!v[biomeIds[i] & 0xff]) return false;
            return true;
        }
    }

    private static volatile BiomeCache cachedBiomes;

    private static BiomeCache biomeCache(World world) {
        World owner = world instanceof WorkerWorld worker ? worker.parent : world;
        int size = Registries.BIOMES.size();
        BiomeCache cache = cachedBiomes;
        if (cache == null || cache.registrySize != size || cache.owner.get() != owner)
            cachedBiomes = cache = new BiomeCache(owner, size);
        return cache;
    }

    private final double[][] buffers = new double[6][256];
    private final byte[][] sectionBiomes = new byte[16][];
    private final short[][] sectionBlocks = new short[16][];
    private final SingleThreadRandom random = new SingleThreadRandom(0);

    private int blockX, blockZ;
    private int[] sectionCounts;
    private ChunkGeneratorResult result;
    private BiomeCache biomes;

    private int minY, maxY, lowestSection, highestSection;
    /** Counted from {@link #minY}. */
    private int oceanY;

    private int oceanBlock, groundBlock;
    private int basaltId, permafrostId, graniteId, limestoneId;
    private int mud, gravel, sand, sandstone, snow;
    private boolean blockIdsLoaded;

    // Current column's stone layer parameters (avoids allocating a StoneLayers record per column).
    private boolean hasVariants, hasBasalt, hasGranite, hasLimestone;
    private int basaltShift, graniteShift, limestoneShift;

    private SurfaceGenerator() {}

    private void loadBlockIds() {
        basaltId = Blocks.BASALT.id();
        permafrostId = Blocks.PERMAFROST.id();
        graniteId = Blocks.GRANITE.id();
        limestoneId = Blocks.LIMESTONE.id();
        mud = Blocks.MUD.id();
        gravel = Blocks.GRAVEL.id();
        sand = Blocks.SAND.id();
        sandstone = Blocks.SANDSTONE.id();
        snow = Blocks.BLOCK_SNOW.id();
        blockIdsLoaded = true;
    }

    /** Returns false and changes nothing if something is unusual. Then BTA has to do it. */
    public static boolean generate(
            World world,
            Noise3D beachNoise,
            Noise3D soilNoise,
            Noise3D mainNoise,
            boolean generateStoneVariants,
            Chunk chunk,
            ChunkGeneratorResult result) {
        if (!isUsual(world, chunk, result)) return false;
        BiomeCache cache = biomeCache(world);
        var type = world.getWorldType();
        int minY = type.getMinY(world), maxY = type.getMaxY(world);
        int lowest = minY >> 4, highest = maxY >> 4;

        SurfaceGenerator gen = SCRATCH.get();
        byte[][] sectionBiomes = gen.sectionBiomes;
        short[][] sectionBlocks = gen.sectionBlocks;
        try {
            for (int i = 0; i < 16; i++) {
                ChunkSection section = chunk.getSection(i);
                if (section.getClass() != ChunkSection.class) return false;
                sectionBiomes[i] = section.biome;
            }
            for (int i = lowest; i <= highest; i++) {
                sectionBlocks[i] = result.getSectionBlocks(i);
                if (!cache.allValid(sectionBiomes[i])) return false;
            }
            while (highest >= lowest && sectionBlocks[highest] == null) highest--;
            for (int i = lowest; i <= highest; i++) if (sectionBlocks[i] == null) return false;

            if (!gen.blockIdsLoaded) gen.loadBlockIds();
            gen.biomes = cache;
            gen.result = result;
            gen.sectionCounts = result instanceof GeneratedBlocks g ? g.btaopt$counts() : null;
            gen.blockX = chunk.pos.x * 16;
            gen.blockZ = chunk.pos.z * 16;
            gen.minY = minY;
            gen.maxY = maxY;
            gen.lowestSection = lowest;
            gen.highestSection = highest;
            gen.oceanY = type.getOceanY();
            gen.oceanBlock = type.getOceanBlockIds()[0];
            gen.groundBlock = type.getFillerBlockId();
            gen.random.setSeed(chunk.pos.x * 341873128712L + chunk.pos.z * 132897987541L);

            gen.run(beachNoise, soilNoise, mainNoise, generateStoneVariants);
        } finally {
            gen.result = null;
            gen.sectionCounts = null;
            Arrays.fill(sectionBiomes, null);
            Arrays.fill(sectionBlocks, null);
        }
        return true;
    }

    private static boolean isUsual(World world, Chunk chunk, ChunkGeneratorResult result) {
        if (chunk.getClass() != Chunk.class
                || result.getClass() != ChunkGeneratorResult.class
                || world.getClass() != WorldClient.class && !(world instanceof WorkerWorld)
                || chunk.world != world
                || world.getBiomeProvider().getClass() != BiomeProviderOverworld.class
                || Blocks.AIR.id() != 0) return false;
        WorldType type = world.getWorldType();
        if (type != WorldTypes.OVERWORLD_DEFAULT && type != WorldTypes.OVERWORLD_EXTENDED) return false;
        int minY = type.getMinY(world), maxY = type.getMaxY(world);
        int[] oceanBlocks = type.getOceanBlockIds();
        return minY >= 0
                && maxY < 256
                && maxY >= minY
                && oceanBlocks != null
                && oceanBlocks.length != 0
                && type.getFillerBlockId() > 0;
    }

    private void run(Noise3D beachNoise, Noise3D soilNoise, Noise3D mainNoise, boolean variants) {
        double[] sandBeach = noise(beachNoise, buffers[0], 1 / 32.0, 1);
        // The other way around than all the rest: BTA wants a horizontal slice here, at its own magic height.
        double[] gravelBeach =
                beachNoise.getRegion(buffers[1], blockX, 109.0134, blockZ, 16, 1, 16, 1 / 32.0, 1, 1 / 32.0);
        double[] soil = noise(soilNoise, buffers[2], 1 / 16.0, 1 / 16.0);
        double[] basalt = variants ? noise(soilNoise, buffers[3], 1 / 8.0, 1 / 8.0) : null;
        double[] granite = variants ? noise(mainNoise, buffers[4], 1 / 8.0, 1 / 8.0) : null;
        double[] limestone = variants ? noise(beachNoise, buffers[5], 1 / 8.0, 1 / 8.0) : null;
        hasVariants = variants;
        SingleThreadRandom rng = this.random;

        for (int z = 0; z < 16; z++)
            for (int x = 0; x < 16; x++) {
                // Each nextDouble draws the next random number, so the order of these lines matters.
                int i = z + x * 16;
                boolean hasSandBeach = sandBeach[i] + rng.nextDouble() * 0.2 > 0;
                boolean hasGravelBeach = gravelBeach[i] + rng.nextDouble() * 0.2 > 3;
                int soilDepth = (int) (soil[i] / 3 + 3 + rng.nextDouble() * 0.25);
                if (variants) {
                    hasBasalt = basalt[i] + rng.nextDouble() * 0.2 > 0;
                    hasGranite = granite[i] + rng.nextDouble() * 0.2 > 2;
                    hasLimestone = limestone[i] + rng.nextDouble() * 0.2 > 3;
                    // z + x is not a typo for i. BTA really reads the noise of some other block column here.
                    int zx = z + x;
                    basaltShift = (int) (basalt[zx] + rng.nextDouble() * 0.5);
                    graniteShift = (int) (granite[zx] + rng.nextDouble() * 0.5);
                    limestoneShift = (int) (limestone[zx] + rng.nextDouble() * 0.5);
                }
                if (highestSection >= lowestSection)
                    coverColumn(x, z, hasSandBeach, hasGravelBeach, soilDepth, z == 15 && x == 15);
            }
    }

    private double[] noise(Noise3D noise, double[] buffer, double scale, double scaleOfThird) {
        return noise.getRegion(buffer, blockX, blockZ, 0, 16, 16, 1, scale, scale, scaleOfThird);
    }

    /**
     * Goes down one block column, from the sky to the bottom of the world.
     *
     * @param soilDepth how many blocks below the surface are soil
     * @param isLastColumn true for the final column of the chunk, where trailing RNG skips are never observed
     */
    private void coverColumn(
            int x, int z, boolean hasSandBeach, boolean hasGravelBeach, int soilDepth, boolean isLastColumn) {
        int column = z << 4 | x;
        int startY = Math.min(maxY, (highestSection << 4) + 15);
        // How many more blocks of soil to place. 0 in the stone below, or IN_AIR.
        int soilLeft = IN_AIR;
        int topBlock = UNKNOWN, soilBlock = UNKNOWN;
        int lastBiome = UNKNOWN;
        // How many random numbers BTA has drawn that we have not. We only catch up when we need the next one.
        int undrawn = 0;

        BiomeCache cache = this.biomes;
        short[] topBlocks = cache.topBlock, soilBlocks = cache.soilBlock;
        boolean[] mudBiomes = cache.hasMud;
        int glacierId = cache.glacierId, tundraId = cache.tundraId, desertId = cache.desertId;
        int seaLevel = minY + oceanY;

        if (startY < maxY) {
            // As if we had gone through the air above, which BTA does.
            int aboveY = startY + 1;
            lastBiome = sectionBiomes[aboveY >> 4][(aboveY & 8) << 5 | column];
            topBlock = topBlocks[lastBiome];
            soilBlock = soilBlocks[lastBiome];
        }

        for (int section = highestSection; section >= lowestSection; section--) {
            int highest = Math.min(startY, (section << 4) + 15), lowest = Math.max(minY, section << 4);
            short[] blocks = sectionBlocks[section];
            byte[] biomesInSection = sectionBiomes[section];
            int lowBiome = biomesInSection[column], highBiome = biomesInSection[256 | column];
            boolean sameBiomeInSection = lowBiome == highBiome;
            int biome = sameBiomeInSection ? lowBiome : UNKNOWN;

            for (int y = highest; y >= lowest; y--) {
                if (!sameBiomeInSection && (biome == UNKNOWN || (y & 7) == 7))
                    biome = (y & 8) == 0 ? lowBiome : highBiome;
                int cell = (y & 15) << 8 | column;
                int block = blocks[cell];
                if (block == 0 && (biome != lastBiome || topBlock == UNKNOWN || soilBlock == UNKNOWN)) {
                    topBlock = topBlocks[biome];
                    soilBlock = soilBlocks[biome];
                }
                lastBiome = biome;
                if (block == 0) {
                    soilLeft = IN_AIR;
                    continue;
                }
                if (block != groundBlock) continue;

                boolean isSurface = soilLeft == IN_AIR;
                if (isSurface) {
                    boolean nearSea = y >= seaLevel - 4 && y <= seaLevel + 1;
                    if (soilDepth <= 0) {
                        topBlock = 0;
                        soilBlock = groundBlock;
                    } else if ((nearSea || y <= oceanY) && mudBiomes[biome]) {
                        topBlock = soilBlock = mud;
                    } else if (nearSea && hasGravelBeach) {
                        topBlock = 0;
                        soilBlock = gravel;
                    } else if (nearSea && hasSandBeach) {
                        topBlock = soilBlock = sand;
                    } else if (nearSea) {
                        topBlock = topBlocks[biome];
                        soilBlock = soilBlocks[biome];
                    }
                    if (y < seaLevel && topBlock == 0) topBlock = oceanBlock;
                    soilLeft = soilDepth;
                    put(section, blocks, cell, x, y, z, y >= seaLevel - 1 ? topBlock : soilBlock);
                    continue;
                }

                if (hasVariants && soilLeft <= 0) {
                    boolean glacier = biome == glacierId, tundra = biome == tundraId;
                    long prediction = StoneLayers.predict(
                            basaltId,
                            permafrostId,
                            graniteId,
                            limestoneId,
                            minY,
                            hasBasalt,
                            hasGranite,
                            hasLimestone,
                            basaltShift,
                            graniteShift,
                            limestoneShift,
                            glacier,
                            tundra,
                            y);
                    if (prediction == StoneLayers.DEPENDS_ON_RANDOM_NUMBERS) {
                        if (undrawn != 0) {
                            random.skip(undrawn, 3);
                            undrawn = 0;
                        }
                        put(
                                section,
                                blocks,
                                cell,
                                x,
                                y,
                                z,
                                StoneLayers.pick(
                                        basaltId,
                                        permafrostId,
                                        graniteId,
                                        limestoneId,
                                        minY,
                                        maxY,
                                        hasBasalt,
                                        hasGranite,
                                        hasLimestone,
                                        basaltShift,
                                        graniteShift,
                                        limestoneShift,
                                        glacier,
                                        tundra,
                                        y,
                                        random));
                        continue;
                    }
                    // The same stone for all ground from here to the end of the layer, the section or the biome.
                    int stone = StoneLayers.stone(prediction), from = y;
                    int endOfBiome = sameBiomeInSection ? lowest : y & -8;
                    int to = Math.max(StoneLayers.lowest(prediction), Math.max(lowest, endOfBiome));
                    if (stone > 0) {
                        short stoneShort = (short) stone;
                        do {
                            blocks[cell] = stoneShort;
                            cell -= 256; // one block down
                        } while (--y >= to && blocks[cell] == groundBlock);
                    } else {
                        do {
                            cell -= 256;
                        } while (--y >= to && blocks[cell] == groundBlock);
                    }
                    undrawn += StoneLayers.draws(prediction) * (from - y);
                    // We are one block too far down now, and the loop is about to decrement y again.
                    y++;
                    continue;
                }

                if (soilLeft > 0) {
                    soilLeft--;
                    put(section, blocks, cell, x, y, z, soilBlock);
                }
                if (soilLeft == 0) {
                    if (undrawn != 0) {
                        random.skip(undrawn, 3);
                        undrawn = 0;
                    }
                    if (biome == desertId && soilBlock == sand) {
                        soilLeft = random.nextInt(8) + 2;
                        soilBlock = sandstone;
                    } else if (biome == glacierId && soilBlock == snow) {
                        soilLeft = random.nextInt(8) + 14;
                        soilBlock = permafrostId;
                    }
                }
            }
        }
        if (!isLastColumn) random.skip(undrawn, 3);
    }

    /**
     * Does the same as ChunkGeneratorResult.setBlock for a cell that is not air. Such a cell is already counted, so
     * clearing it to air only needs to decrement the section count directly.
     */
    private void put(int section, short[] blocks, int cell, int x, int y, int z, int id) {
        if (id > 0) blocks[cell] = (short) id;
        else if (id == 0) {
            if (sectionCounts != null) {
                blocks[cell] = 0;
                sectionCounts[section]--;
            } else {
                result.setBlock(x, y, z, 0);
            }
        }
    }
}
