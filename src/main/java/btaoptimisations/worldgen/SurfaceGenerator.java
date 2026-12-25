package btaoptimisations.worldgen;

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
 * Covers bare stone with grass, sand and the like, and puts basalt, granite and limestone into it. Gives the same blocks as
 * BTA's SurfaceGeneratorOverworld.generateSurface.
 *
 * <p>It is faster because it skips sections of air, looks up each biome only once and reads the block arrays directly.
 *
 * <p>BTA draws random numbers for almost every block, and each number depends on how many were drawn before it. So this
 * class has to draw or skip exactly as many, even where they do not matter.
 */
public final class SurfaceGenerator {
    /** For the six kinds of noise, with a number for each block column. */
    private static final ThreadLocal<double[][]> BUFFERS = ThreadLocal.withInitial(() -> new double[6][256]);

    /** In place of a block id, if none has been chosen yet. */
    private static final int UNKNOWN = -1;
    /** In place of how much soil is left. */
    private static final int IN_AIR = -1;

    private final World world;
    private final int blockX, blockZ;
    private final ChunkSection[] sections;
    private final short[][] sectionBlocks;
    private final ChunkGeneratorResult result;
    private final SingleThreadRandom random;

    private final int minY, maxY, lowestSection, highestSection;
    /** Counted from {@link #minY}. */
    private final int oceanY;

    private final int oceanBlock, groundBlock;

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
        // The other way around than all the rest: BTA wants a horizontal slice here, at its own magic height.
        double[] gravelBeach =
                beachNoise.getRegion(buffers[1], blockX, 109.0134, blockZ, 16, 1, 16, 1 / 32.0, 1, 1 / 32.0);
        double[] soil = noise(soilNoise, buffers[2], 1 / 16.0, 1 / 16.0);
        double[] basalt = variants ? noise(soilNoise, buffers[3], 1 / 8.0, 1 / 8.0) : null;
        double[] granite = variants ? noise(mainNoise, buffers[4], 1 / 8.0, 1 / 8.0) : null;
        double[] limestone = variants ? noise(beachNoise, buffers[5], 1 / 8.0, 1 / 8.0) : null;

        for (int z = 0; z < 16; z++)
            for (int x = 0; x < 16; x++) {
                // Each nextDouble draws the next random number, so the order of these lines matters.
                int i = z + x * 16;
                boolean hasSandBeach = sandBeach[i] + random.nextDouble() * 0.2 > 0;
                boolean hasGravelBeach = gravelBeach[i] + random.nextDouble() * 0.2 > 3;
                int soilDepth = (int) (soil[i] / 3 + 3 + random.nextDouble() * 0.25);
                StoneLayers layers = null;
                if (variants) {
                    boolean hasBasalt = basalt[i] + random.nextDouble() * 0.2 > 0;
                    boolean hasGranite = granite[i] + random.nextDouble() * 0.2 > 2;
                    boolean hasLimestone = limestone[i] + random.nextDouble() * 0.2 > 3;
                    // z + x is not a typo for i. BTA really reads the noise of some other block column here.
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

    private double[] noise(Noise3D noise, double[] buffer, double scale, double scaleOfThird) {
        return noise.getRegion(buffer, blockX, blockZ, 0, 16, 16, 1, scale, scale, scaleOfThird);
    }

    /**
     * Goes down one block column, from the sky to the bottom of the world.
     *
     * @param soilDepth how many blocks below the surface are soil
     * @param layers the stones below that, or null to leave the ground as it is
     */
    private void coverColumn(
            int x, int z, boolean hasSandBeach, boolean hasGravelBeach, int soilDepth, StoneLayers layers) {
        int column = z << 4 | x;
        int startY = Math.min(maxY, (highestSection << 4) + 15);
        // How many more blocks of soil to place. 0 in the stone below, or IN_AIR.
        int soilLeft = IN_AIR;
        int topBlock = UNKNOWN, soilBlock = UNKNOWN;
        Biome lastBiome = null;
        // How many random numbers BTA has drawn that we have not. We only catch up when we need the next one.
        int undrawn = 0;

        if (startY < maxY) {
            // As if we had gone through the air above, which BTA does.
            lastBiome = biomeAt(x, startY + 1, z);
            topBlock = topBlock(lastBiome);
            soilBlock = soilBlock(lastBiome);
        }

        for (int section = highestSection; section >= lowestSection; section--) {
            int highest = Math.min(startY, (section << 4) + 15), lowest = Math.max(minY, section << 4);
            short[] blocks = sectionBlocks[section];
            Biome biome = null;

            for (int y = highest; y >= lowest; y--) {
                boolean isTopOfBiomeCell = (y & 7) == 7; // biomes are stored for 8 blocks of height
                if (biome == null || isTopOfBiomeCell) biome = biomeAt(x, y, z);
                int cell = (y & 15) << 8 | column;
                int block = blocks[cell];
                if (block == 0 && (biome != lastBiome || topBlock == UNKNOWN || soilBlock == UNKNOWN)) {
                    topBlock = topBlock(biome);
                    soilBlock = soilBlock(biome);
                }
                lastBiome = biome;
                if (block == 0) {
                    soilLeft = IN_AIR;
                    continue;
                }
                if (block != groundBlock) continue;

                boolean isSurface = soilLeft == IN_AIR;
                if (isSurface) {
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
                    if (prediction == StoneLayers.DEPENDS_ON_RANDOM_NUMBERS) {
                        random.skip(undrawn, 3);
                        undrawn = 0;
                        put(blocks, cell, x, y, z, layers.pick(glacier, tundra, y, random));
                        continue;
                    }
                    // The same stone for all ground from here to the end of the layer, the section or the biome.
                    int stone = StoneLayers.stone(prediction), from = y;
                    int endOfBiome = y & -8; // clears the lowest three bits, which rounds down to a multiple of 8
                    int to = Math.max(StoneLayers.lowest(prediction), Math.max(lowest, endOfBiome));
                    do {
                        if (stone > 0) blocks[cell] = (short) stone;
                        cell -= 256; // one block down
                    } while (--y >= to && blocks[cell] == groundBlock);
                    undrawn += StoneLayers.draws(prediction) * (from - y);
                    // Yes, we are fucking with the variable of the for loop. We are one block too far down now, and
                    // the loop is about to go down another one.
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

    /** Kept because BTA's lookup is slow. The tags of a biome do not change once a world is open. */
    private static final ConcurrentHashMap<Biome, Boolean> HAS_MUD = new ConcurrentHashMap<>();

    private static boolean hasMud(Biome biome) {
        return HAS_MUD.computeIfAbsent(biome, unused -> biome.hasTag(BiomeTags.HAS_SURFACE_MUD));
    }

    /**
     * Does the same as ChunkGeneratorResult.setBlock for a cell that is not air. Such a cell is already counted, so only
     * air has to go through BTA, which updates the count.
     */
    private void put(short[] blocks, int cell, int x, int y, int z, int id) {
        if (id > 0) blocks[cell] = (short) id;
        else if (id == 0) result.setBlock(x, y, z, 0);
    }
}
