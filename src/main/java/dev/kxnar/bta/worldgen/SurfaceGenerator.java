package dev.kxnar.bta.worldgen;

import java.util.concurrent.ConcurrentHashMap;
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
 * Covers bare stone with grass, sand, gravel and the like, and puts the other stones into it. Gives the same
 * blocks as BTA's SurfaceGeneratorOverworld.generateSurface.
 *
 * It is faster because it skips sections of air, looks up the biome once for each 8 blocks of height and reads the
 * block arrays directly. BTA draws random numbers for almost every block. All of them have to be drawn here as
 * well, or skipped, because the blocks further down depend on them.
 */
public final class SurfaceGenerator {
    /** For noise: one array for each of the six kinds, one entry for each block column. */
    private static final ThreadLocal<double[][]> BUFFERS = ThreadLocal.withInitial(() -> new double[6][256]);

    /** No surface block has been chosen yet. */
    private static final int UNKNOWN = -1;

    private final World world;
    private final int blockX, blockZ;
    private final ChunkSection[] sections;
    private final short[][] sectionBlocks;
    private final ChunkGeneratorResult result;
    private final SingleThreadRandom random;

    private final int minY, maxY, lowestSection, highestSection;
    /** Height of the sea above {@link #minY}, and the blocks that the sea and the ground are made of. */
    private final int oceanY, oceanBlock, groundBlock;

    private final StoneLayers.Ids stones =
            new StoneLayers.Ids(Blocks.BASALT.id(), Blocks.PERMAFROST.id(), Blocks.GRANITE.id(), Blocks.LIMESTONE.id());
    private final int mud = Blocks.MUD.id(), gravel = Blocks.GRAVEL.id(), sand = Blocks.SAND.id();
    private final int sandstone = Blocks.SANDSTONE.id(), snow = Blocks.BLOCK_SNOW.id();

    private SurfaceGenerator(
            World world,
            Chunk chunk,
            ChunkSection[] sections,
            short[][] sectionBlocks,
            int highestSection,
            ChunkGeneratorResult result) {
        WorldType type = world.getWorldType();
        this.world = world;
        this.sections = sections;
        this.sectionBlocks = sectionBlocks;
        this.highestSection = highestSection;
        this.result = result;
        blockX = chunk.pos.x * 16;
        blockZ = chunk.pos.z * 16;
        minY = type.getMinY(world);
        maxY = type.getMaxY(world);
        lowestSection = minY >> 4;
        oceanY = type.getOceanY();
        oceanBlock = type.getOceanBlockIds()[0];
        groundBlock = type.getFillerBlockId();
        random = new SingleThreadRandom(chunk.pos.x * 341873128712L + chunk.pos.z * 132897987541L);
    }

    /** Returns false, without having changed anything, if BTA has to do it because something is unusual. */
    public static boolean generate(
            World world,
            Noise3D beachNoise,
            Noise3D soilNoise,
            Noise3D mainNoise,
            boolean generateStoneVariants,
            Chunk chunk,
            ChunkGeneratorResult result) {
        if (!isUsual(world, chunk, result)) return false;
        var type = world.getWorldType();
        int lowest = type.getMinY(world) >> 4, highest = type.getMaxY(world) >> 4;

        var sections = new ChunkSection[16];
        for (int i = 0; i < 16; i++) {
            sections[i] = chunk.getSection(i);
            if (sections[i].getClass() != ChunkSection.class) return false;
        }
        var sectionBlocks = new short[16][];
        for (int i = lowest; i <= highest; i++) {
            sectionBlocks[i] = result.getSectionBlocks(i);
            // BTA asks its provider again for each block with an unknown biome.
            for (byte id : sections[i].biome)
                if (id < 0 || Registries.BIOMES.getItemByNumericId(id) == null) return false;
        }
        while (highest >= lowest && sectionBlocks[highest] == null) highest--;
        for (int i = lowest; i <= highest; i++) if (sectionBlocks[i] == null) return false;

        new SurfaceGenerator(world, chunk, sections, sectionBlocks, highest, result)
                .run(beachNoise, soilNoise, mainNoise, generateStoneVariants);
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
        double[][] buffers = BUFFERS.get();
        double[] sandBeach = noise(beachNoise, buffers[0], 1 / 32.0, 1);
        double[] gravelBeach =
                beachNoise.getRegion(buffers[1], blockX, 109.0134, blockZ, 16, 1, 16, 1 / 32.0, 1, 1 / 32.0);
        double[] soil = noise(soilNoise, buffers[2], 1 / 16.0, 1 / 16.0);
        double[] basalt = variants ? noise(soilNoise, buffers[3], 1 / 8.0, 1 / 8.0) : null;
        double[] granite = variants ? noise(mainNoise, buffers[4], 1 / 8.0, 1 / 8.0) : null;
        double[] limestone = variants ? noise(beachNoise, buffers[5], 1 / 8.0, 1 / 8.0) : null;

        for (int z = 0; z < 16; z++)
            for (int x = 0; x < 16; x++) {
                // The random numbers are drawn in BTA's order, so the order of these lines matters.
                int i = z + x * 16;
                boolean hasSandBeach = sandBeach[i] + random.nextDouble() * 0.2 > 0;
                boolean hasGravelBeach = gravelBeach[i] + random.nextDouble() * 0.2 > 3;
                int soilDepth = (int) (soil[i] / 3 + 3 + random.nextDouble() * 0.25);
                StoneLayers layers = null;
                if (variants) {
                    boolean hasBasalt = basalt[i] + random.nextDouble() * 0.2 > 0;
                    boolean hasGranite = granite[i] + random.nextDouble() * 0.2 > 2;
                    boolean hasLimestone = limestone[i] + random.nextDouble() * 0.2 > 3;
                    // BTA adds z and x here, too.
                    layers = new StoneLayers(
                            stones,
                            minY,
                            maxY,
                            hasBasalt,
                            hasGranite,
                            hasLimestone,
                            (int) (basalt[z + x] + random.nextDouble() * 0.5),
                            (int) (granite[z + x] + random.nextDouble() * 0.5),
                            (int) (limestone[z + x] + random.nextDouble() * 0.5));
                }
                if (highestSection >= lowestSection) coverColumn(x, z, hasSandBeach, hasGravelBeach, soilDepth, layers);
            }
    }

    /** Noise for each block column of the chunk. */
    private double[] noise(Noise3D noise, double[] buffer, double scale, double scaleOfThird) {
        return noise.getRegion(buffer, blockX, blockZ, 0, 16, 16, 1, scale, scale, scaleOfThird);
    }

    /**
     * Goes down one block column.
     *
     * @param soilDepth how many blocks below the surface are soil
     * @param layers the stones below that, or null to leave the ground as it is
     */
    private void coverColumn(
            int x, int z, boolean hasSandBeach, boolean hasGravelBeach, int soilDepth, StoneLayers layers) {
        int column = z << 4 | x;
        int startY = Math.min(maxY, (highestSection << 4) + 15);
        // How much soil is still to come. -1 in the air, 0 in the stone.
        int soilLeft = -1;
        // The blocks on the surface and below it.
        int topBlock = UNKNOWN, soilBlock = UNKNOWN;
        Biome lastBiome = null;
        // Random numbers that BTA has drawn by now, but this has not. Nothing has asked for one since.
        int undrawn = 0;

        if (startY < maxY) {
            // BTA has already been through the air above.
            lastBiome = biomeAt(x, startY + 1, z);
            topBlock = topBlock(lastBiome);
            soilBlock = soilBlock(lastBiome);
        }

        for (int section = highestSection; section >= lowestSection; section--) {
            int highest = Math.min(startY, (section << 4) + 15), lowest = Math.max(minY, section << 4);
            short[] blocks = sectionBlocks[section];
            Biome biome = null;

            for (int y = highest; y >= lowest; y--) {
                if (biome == null || (y & 7) == 7) biome = biomeAt(x, y, z);
                int cell = (y & 15) << 8 | column;
                int block = blocks[cell];
                if (block == 0 && (biome != lastBiome || topBlock == UNKNOWN || soilBlock == UNKNOWN)) {
                    topBlock = topBlock(biome);
                    soilBlock = soilBlock(biome);
                }
                lastBiome = biome;
                if (block == 0) {
                    soilLeft = -1;
                    continue;
                }
                if (block != groundBlock) continue;

                if (soilLeft == -1) {
                    // The surface.
                    boolean nearSea = y >= minY + oceanY - 4 && y <= minY + oceanY + 1;
                    if (soilDepth <= 0) {
                        topBlock = 0;
                        soilBlock = groundBlock;
                    } else if ((nearSea || y <= oceanY) && hasMud(biome)) {
                        topBlock = soilBlock = mud;
                    } else if (nearSea && hasGravelBeach) {
                        topBlock = 0;
                        soilBlock = gravel;
                    } else if (nearSea && hasSandBeach) {
                        topBlock = soilBlock = sand;
                    } else if (nearSea) {
                        topBlock = topBlock(biome);
                        soilBlock = soilBlock(biome);
                    }
                    if (y < minY + oceanY && topBlock == 0) topBlock = oceanBlock;
                    soilLeft = soilDepth;
                    put(blocks, cell, x, y, z, y >= minY + oceanY - 1 ? topBlock : soilBlock);
                    continue;
                }

                if (layers != null && soilLeft <= 0) {
                    boolean glacier = biome == Biomes.OVERWORLD_GLACIER, tundra = biome == Biomes.OVERWORLD_TUNDRA;
                    long prediction = layers.predict(glacier, tundra, y);
                    if (prediction == 0) {
                        random.skip(undrawn, 3);
                        undrawn = 0;
                        put(blocks, cell, x, y, z, layers.pick(glacier, tundra, y, random));
                        continue;
                    }
                    // The same stone for all ground from here to the end of the layer or of the biome.
                    int stone = StoneLayers.stone(prediction), from = y;
                    int to = Math.max(StoneLayers.lowest(prediction), Math.max(lowest, y & -8));
                    do {
                        if (stone > 0) blocks[cell] = (short) stone;
                        cell -= 256;
                    } while (--y >= to && blocks[cell] == groundBlock);
                    undrawn += StoneLayers.draws(prediction) * (from - y);
                    // The loop is about to subtract one as well.
                    y++;
                    continue;
                }

                if (soilLeft > 0) {
                    soilLeft--;
                    put(blocks, cell, x, y, z, soilBlock);
                }
                if (soilLeft == 0) {
                    random.skip(undrawn, 3);
                    undrawn = 0;
                    if (biome == Biomes.OVERWORLD_DESERT && soilBlock == sand) {
                        soilLeft = random.nextInt(8) + 2;
                        soilBlock = sandstone;
                    } else if (biome == Biomes.OVERWORLD_GLACIER && soilBlock == snow) {
                        soilLeft = random.nextInt(8) + 14;
                        soilBlock = stones.permafrost();
                    }
                }
            }
        }
        random.skip(undrawn, 3);
    }

    /** Chunks keep a biome for each 8 blocks of height. */
    private Biome biomeAt(int x, int y, int z) {
        byte id = sections[y >> 4].biome[(y & 8) << 5 | z << 4 | x];
        Biome biome = id >= 0 ? Registries.BIOMES.getItemByNumericId(id) : null;
        return biome != null ? biome : world.getBiomeProvider().getBiome(blockX + x, y >> 3, blockZ + z);
    }

    private static int topBlock(Biome biome) {
        return (short) biome.getSurfaceProperties().getTopBlock().id();
    }

    private static int soilBlock(Biome biome) {
        return (short) biome.getSurfaceProperties().getFillerBlock().id();
    }

    /** Biomes with mud. Tags are complete before any world opens, and the lookup is slow. */
    private static final ConcurrentHashMap<Biome, Boolean> HAS_MUD = new ConcurrentHashMap<>();

    private static boolean hasMud(Biome biome) {
        return HAS_MUD.computeIfAbsent(biome, unused -> biome.hasTag(BiomeTags.HAS_SURFACE_MUD));
    }

    /** What ChunkGeneratorResult.setBlock does to a block that is not air. Only new air changes its counts. */
    private void put(short[] blocks, int cell, int x, int y, int z, int id) {
        if (id > 0) blocks[cell] = (short) id;
        else if (id == 0) result.setBlock(x, y, z, 0);
    }
}
