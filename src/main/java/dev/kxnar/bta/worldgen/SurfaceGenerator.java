package dev.kxnar.bta.worldgen;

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
 * Modular, exact fast path for SurfaceGeneratorOverworld.generateSurface.
 * Skips empty upper sections, caches biome per 8-block Y slice, caches the
 * HAS_SURFACE_MUD tag per chunk, and reads section arrays directly while
 * preserving every RNG draw, short-circuit order, and block result.
 */
public final class SurfaceGenerator {

    private SurfaceGenerator() {}

    private static final ThreadLocal<double[][]> NOISE = ThreadLocal.withInitial(() -> new double[][] {
        new double[256], new double[256], new double[256], new double[256], new double[256], new double[256]
    });

    public static boolean generate(
            World world,
            Noise3D beachNoise,
            Noise3D soilNoise,
            Noise3D mainNoise,
            boolean generateStoneVariants,
            Chunk chunk,
            ChunkGeneratorResult result) {
        if (chunk.getClass() != Chunk.class
                || result.getClass() != ChunkGeneratorResult.class
                || world.getClass() != WorldClient.class && !(world instanceof WorkerWorld)
                || chunk.world != world
                || world.getBiomeProvider().getClass() != BiomeProviderOverworld.class
                || Blocks.AIR.id() != 0) return false;
        WorldType type = world.getWorldType();
        if (type != WorldTypes.OVERWORLD_DEFAULT && type != WorldTypes.OVERWORLD_EXTENDED) return false;
        int oceanY = type.getOceanY();
        int minY = type.getMinY(world);
        int maxY = type.getMaxY(world);
        int[] oceanBlocks = type.getOceanBlockIds();
        if (minY < 0 || maxY >= 256 || maxY < minY || oceanBlocks == null || oceanBlocks.length == 0) return false;
        int oceanBlock = oceanBlocks[0];
        int worldFillBlock = type.getFillerBlockId();
        if (worldFillBlock <= 0) return false;

        ChunkSection[] chunkSections = new ChunkSection[16];
        for (int s = 0; s < 16; s++) {
            ChunkSection sec = chunk.getSection(s);
            if (sec.getClass() != ChunkSection.class) return false;
            chunkSections[s] = sec;
        }

        // Keep writes on the stock accounting path. Never mutate a borrowed base.
        short[][] sectionBlocks = new short[16][];
        for (int s = minY >> 4; s <= maxY >> 4; s++) {
            sectionBlocks[s] = result.getSectionBlocks(s);
            // Unknown biomes require individual live provider callbacks.
            for (byte id : chunkSections[s].biome)
                if (id < 0 || Registries.BIOMES.getItemByNumericId(id) == null) return false;
        }
        int minSec = minY >> 4;
        int topSec = maxY >> 4;
        while (topSec >= minSec && sectionBlocks[topSec] == null) topSec--;

        for (int s = minSec; s <= topSec; s++) if (sectionBlocks[s] == null) return false;
        int chunkX = chunk.pos.x;
        int chunkZ = chunk.pos.z;
        SingleThreadRandom rand = new SingleThreadRandom((long) chunkX * 341873128712L + (long) chunkZ * 132897987541L);
        double beachScale = 0.03125;
        double[][] buf = NOISE.get();
        double[] sandBeachNoise =
                beachNoise.getRegion(buf[0], chunkX * 16, chunkZ * 16, 0.0, 16, 16, 1, beachScale, beachScale, 1.0);
        double[] gravelBeachNoise = beachNoise.getRegion(
                buf[1], chunkX * 16, 109.0134, chunkZ * 16, 16, 1, 16, beachScale, 1.0, beachScale);
        double[] soilThicknessNoise = soilNoise.getRegion(
                buf[2], chunkX * 16, chunkZ * 16, 0.0, 16, 16, 1, beachScale * 2.0, beachScale * 2.0, beachScale * 2.0);
        double[] basaltNoise = null, graniteNoise = null, limestoneNoise = null;
        if (generateStoneVariants) {
            basaltNoise = soilNoise.getRegion(
                    buf[3],
                    chunkX * 16,
                    chunkZ * 16,
                    0.0,
                    16,
                    16,
                    1,
                    beachScale * 4.0,
                    beachScale * 4.0,
                    beachScale * 4.0);
            graniteNoise = mainNoise.getRegion(
                    buf[4],
                    chunkX * 16,
                    chunkZ * 16,
                    0.0,
                    16,
                    16,
                    1,
                    beachScale * 4.0,
                    beachScale * 4.0,
                    beachScale * 4.0);
            limestoneNoise = beachNoise.getRegion(
                    buf[5],
                    chunkX * 16,
                    chunkZ * 16,
                    0.0,
                    16,
                    16,
                    1,
                    beachScale * 4.0,
                    beachScale * 4.0,
                    beachScale * 4.0);
        }

        int basaltId = Blocks.BASALT.id();
        int permafrostId = Blocks.PERMAFROST.id();
        int graniteId = Blocks.GRANITE.id();
        int limestoneId = Blocks.LIMESTONE.id();
        int mudId = Blocks.MUD.id();
        int gravelId = Blocks.GRAVEL.id();
        int sandId = Blocks.SAND.id();
        int sandstoneId = Blocks.SANDSTONE.id();
        int snowId = Blocks.BLOCK_SNOW.id();

        for (int z = 0; z < 16; ++z) {
            for (int x = 0; x < 16; ++x) {
                int idx2 = z + x * 16;
                boolean generateSandBeach = sandBeachNoise[idx2] + rand.nextDouble() * 0.2 > 0.0;
                boolean generateGravelBeach = gravelBeachNoise[idx2] + rand.nextDouble() * 0.2 > 3.0;
                int soilThickness = (int) (soilThicknessNoise[idx2] / 3.0 + 3.0 + rand.nextDouble() * 0.25);
                boolean genBasalt = false, genGranite = false, genLimestone = false;
                int basaltLvl = 0, graniteLvl = 0, limestoneLvl = 0;
                if (generateStoneVariants) {
                    genBasalt = basaltNoise[idx2] + rand.nextDouble() * 0.2 > 0.0;
                    genGranite = graniteNoise[idx2] + rand.nextDouble() * 0.2 > 2.0;
                    genLimestone = limestoneNoise[idx2] + rand.nextDouble() * 0.2 > 3.0;
                    basaltLvl = (int) (basaltNoise[z + x] + rand.nextDouble() * 0.5);
                    graniteLvl = (int) (graniteNoise[z + x] + rand.nextDouble() * 0.5);
                    limestoneLvl = (int) (limestoneNoise[z + x] + rand.nextDouble() * 0.5);
                }
                if (topSec < minSec) continue;

                column(
                        world,
                        chunkSections,
                        sectionBlocks,
                        result,
                        chunkX,
                        chunkZ,
                        x,
                        z,
                        minY,
                        maxY,
                        minSec,
                        topSec,
                        oceanY,
                        oceanBlock,
                        worldFillBlock,
                        generateSandBeach,
                        generateGravelBeach,
                        soilThickness,
                        generateStoneVariants,
                        genBasalt,
                        genGranite,
                        genLimestone,
                        basaltLvl,
                        graniteLvl,
                        limestoneLvl,
                        basaltId,
                        permafrostId,
                        graniteId,
                        limestoneId,
                        mudId,
                        gravelId,
                        sandId,
                        sandstoneId,
                        snowId,
                        rand);
            }
        }
        return true;
    }

    private static Biome resolveBiome(
            World world, ChunkSection[] sections, int chunkX, int chunkZ, int x, int y, int z) {
        byte id = sections[y >> 4].biome[((y & 8) << 5) | (z << 4) | x];
        if (id >= 0) {
            Biome b = Registries.BIOMES.getItemByNumericId(id);
            if (b != null) return b;
        }
        return world.getBiomeProvider().getBiome(chunkX * 16 + x, y >> 3, chunkZ * 16 + z);
    }

    /** Which biomes have mud. Tags are complete before any world opens, and the lookup is slow. */
    private record Mud(Biome biome, boolean here) {}

    private static final Mud[] MUD = new Mud[256];

    private static boolean hasMud(Biome biome, int biomeId) {
        if (biomeId < 0) return biome.hasTag(BiomeTags.HAS_SURFACE_MUD);
        Mud known = MUD[biomeId];
        if (known == null || known.biome != biome)
            MUD[biomeId] = known = new Mud(biome, biome.hasTag(BiomeTags.HAS_SURFACE_MUD));
        return known.here;
    }

    private static void column(
            World world,
            ChunkSection[] chunkSections,
            short[][] sectionBlocks,
            ChunkGeneratorResult result,
            int chunkX,
            int chunkZ,
            int x,
            int z,
            int minY,
            int maxY,
            int minSec,
            int topSec,
            int oceanY,
            int oceanBlock,
            int worldFillBlock,
            boolean generateSandBeach,
            boolean generateGravelBeach,
            int soilThickness,
            boolean generateStoneVariants,
            boolean genBasalt,
            boolean genGranite,
            boolean genLimestone,
            int basaltLvl,
            int graniteLvl,
            int limestoneLvl,
            int basaltId,
            int permafrostId,
            int graniteId,
            int limestoneId,
            int mudId,
            int gravelId,
            int sandId,
            int sandstoneId,
            int snowId,
            SingleThreadRandom rand) {
        int col = (z << 4) | x;
        int startY = Math.min(maxY, (topSec << 4) + 15);
        int currentLayerDepth = -1;
        int topBlock = -1;
        short fillerBlock = -1;
        Biome lastBiome = null;
        int owed = 0;

        // If upper sections were completely empty air, seed state from the air cell at startY + 1.
        if (startY < maxY) {
            lastBiome = resolveBiome(world, chunkSections, chunkX, chunkZ, x, startY + 1, z);
            topBlock = (short) lastBiome.getSurfaceProperties().getTopBlock().id();
            fillerBlock =
                    (short) lastBiome.getSurfaceProperties().getFillerBlock().id();
        }

        for (int sec = topSec; sec >= minSec; --sec) {
            int secHigh = Math.min(startY, (sec << 4) + 15);
            int secLow = Math.max(minY, sec << 4);
            short[] blocks = sectionBlocks[sec];
            byte[] secBiome = chunkSections[sec].biome;
            int cachedBand = -1;
            int biomeId = -1;
            Biome biome = null;

            for (int y = secHigh; y >= secLow; --y) {
                int band = (y >> 3) & 1;
                if (band != cachedBand) {
                    cachedBand = band;
                    byte id = secBiome[(band << 8) | col];
                    biomeId = id;
                    biome = id >= 0 ? Registries.BIOMES.getItemByNumericId(id) : null;
                    if (biome == null) {
                        biomeId = -1;
                        biome = world.getBiomeProvider().getBiome(chunkX * 16 + x, y >> 3, chunkZ * 16 + z);
                    }
                }
                int cell = ((y & 15) << 8) | col;
                int block = blocks[cell];
                if ((biome != lastBiome || topBlock == -1 || fillerBlock == -1) && block == 0) {
                    topBlock =
                            (short) biome.getSurfaceProperties().getTopBlock().id();
                    fillerBlock = (short)
                            biome.getSurfaceProperties().getFillerBlock().id();
                }
                lastBiome = biome;
                if (block == 0) {
                    currentLayerDepth = -1;
                    continue;
                }
                if (block != worldFillBlock) continue;

                if (currentLayerDepth == -1) {
                    if (soilThickness <= 0) {
                        topBlock = 0;
                        fillerBlock = (short) worldFillBlock;
                    } else {
                        boolean mud = hasMud(biome, biomeId);
                        if (y >= minY + oceanY - 4 && y <= minY + oceanY + 1) {
                            topBlock = (short)
                                    biome.getSurfaceProperties().getTopBlock().id();
                            fillerBlock = (short) biome.getSurfaceProperties()
                                    .getFillerBlock()
                                    .id();
                            if (mud) {
                                topBlock = (short) mudId;
                                fillerBlock = (short) mudId;
                            } else if (generateGravelBeach) {
                                topBlock = 0;
                                fillerBlock = (short) gravelId;
                            } else if (generateSandBeach) {
                                topBlock = (short) sandId;
                                fillerBlock = (short) sandId;
                            }
                        } else if (y <= oceanY && mud) {
                            topBlock = (short) mudId;
                            fillerBlock = (short) mudId;
                        }
                    }
                    if (y < minY + oceanY && topBlock == 0) {
                        topBlock = (short) oceanBlock;
                    }
                    currentLayerDepth = soilThickness;
                    int placed = y >= minY + oceanY - 1 ? topBlock : fillerBlock;
                    put(result, blocks, cell, x, y, z, placed);
                    continue;
                }

                if (generateStoneVariants && currentLayerDepth <= 0) {
                    long sure = sure(
                            biome == Biomes.OVERWORLD_GLACIER,
                            biome == Biomes.OVERWORLD_TUNDRA,
                            y,
                            minY,
                            genBasalt,
                            genGranite,
                            genLimestone,
                            basaltLvl,
                            graniteLvl,
                            limestoneLvl,
                            basaltId,
                            permafrostId,
                            graniteId,
                            limestoneId);
                    if (sure != 0) {
                        int low = Math.max((int) (sure >> 32), Math.max(secLow, y & -8));
                        int draws = (int) sure & 15, stone = (int) sure >> 4;
                        int from = y;
                        do {
                            if (stone > 0) blocks[cell] = (short) stone;
                            cell -= 256;
                        } while (--y >= low && blocks[cell] == worldFillBlock);
                        owed += draws * (from - y);
                        ++y;
                        continue;
                    }
                    rand.skip(owed);
                    owed = 0;
                    int stone = pickStone(
                            biome == Biomes.OVERWORLD_GLACIER,
                            biome == Biomes.OVERWORLD_TUNDRA,
                            y,
                            minY,
                            maxY,
                            genBasalt,
                            genGranite,
                            genLimestone,
                            basaltLvl,
                            graniteLvl,
                            limestoneLvl,
                            basaltId,
                            permafrostId,
                            graniteId,
                            limestoneId,
                            rand);
                    put(result, blocks, cell, x, y, z, stone);
                    continue;
                }

                if (currentLayerDepth > 0) {
                    --currentLayerDepth;
                    put(result, blocks, cell, x, y, z, fillerBlock);
                }
                if (currentLayerDepth == 0) {
                    rand.skip(owed);
                    owed = 0;
                    if (biome == Biomes.OVERWORLD_DESERT && fillerBlock == sandId) {
                        currentLayerDepth = rand.nextInt(8) + 2;
                        fillerBlock = (short) sandstoneId;
                    } else if (biome == Biomes.OVERWORLD_GLACIER && fillerBlock == snowId) {
                        currentLayerDepth = rand.nextInt(8) + 14;
                        fillerBlock = (short) permafrostId;
                    }
                }
            }
        }
        rand.skip(owed);
    }

    /** ChunkGeneratorResult.setBlock over a block that is not air. Only air changes its count. */
    private static void put(ChunkGeneratorResult result, short[] blocks, int cell, int x, int y, int z, int id) {
        if (id > 0) blocks[cell] = (short) id;
        else if (id == 0) result.setBlock(x, y, z, 0);
    }

    /** Exact short-circuit and RNG draw order matching SurfaceGeneratorOverworld.generateSurface. */
    public static int pickStone(
            boolean glacier,
            boolean tundra,
            int y,
            int minY,
            int maxY,
            boolean genBasalt,
            boolean genGranite,
            boolean genLimestone,
            int basaltLvl,
            int graniteLvl,
            int limestoneLvl,
            int basaltId,
            int permafrostId,
            int graniteId,
            int limestoneId,
            SingleThreadRandom rand) {
        if (rand.reaches(y, minY + basaltLvl) && rand.within(y, minY + 30 + basaltLvl) && genBasalt) {
            return basaltId;
        }
        if (glacier && rand.reaches(y, minY + 56 + graniteLvl / 4) && y <= maxY) {
            return permafrostId;
        }
        if (tundra && rand.reaches(y, minY + 56 + graniteLvl / 4) && rand.within(y, minY + 92 + graniteLvl / 8)) {
            return permafrostId;
        }
        if (rand.reaches(y, minY + 64 + graniteLvl) && rand.within(y, minY + 128 + graniteLvl) && genGranite) {
            return graniteId;
        }
        if (!rand.reaches(y, minY + 64 + limestoneLvl) || !rand.within(y, minY + 128 + limestoneLvl) || !genLimestone) {
            return -1;
        }
        return limestoneId;
    }

    /**
     * What pickStone returns wherever its random numbers cannot change that, or 0. The lowest y this holds for is
     * in the upper half, then the block, or 0 for none, and the count of numbers drawn in the lowest four bits.
     */
    public static long sure(
            boolean glacier,
            boolean tundra,
            int y,
            int minY,
            boolean genBasalt,
            boolean genGranite,
            boolean genLimestone,
            int basaltLvl,
            int graniteLvl,
            int limestoneLvl,
            int basaltId,
            int permafrostId,
            int graniteId,
            int limestoneId) {
        int low = minY, draws = 1;
        int from = minY + basaltLvl, to = from + 30;
        if (y >= from - 2) {
            if (y < from || y > to - 2 && y <= to) return 0;
            draws++;
            low = from;
            if (y > to) low = to + 1;
            else if (genBasalt) return sure(low, basaltId, draws);
        }
        if (glacier || tundra) {
            from = minY + 56 + graniteLvl / 4;
            to = minY + 92 + graniteLvl / 8;
            draws++;
            if (y >= from - 2) {
                if (y < from) return 0;
                low = Math.max(low, from);
                if (glacier) return sure(low, permafrostId, draws);
                if (y > to - 2 && y <= to) return 0;
                draws++;
                if (y <= to) return sure(low, permafrostId, draws);
                low = Math.max(low, to + 1);
            }
        }
        for (int i = 0; i < 2; i++) {
            from = minY + 64 + (i == 0 ? graniteLvl : limestoneLvl);
            to = from + 64;
            draws++;
            if (y < from - 2) continue;
            if (y < from || y > to - 2 && y <= to) return 0;
            draws++;
            low = Math.max(low, from);
            if (y > to) low = Math.max(low, to + 1);
            else if (i == 0 ? genGranite : genLimestone) return sure(low, i == 0 ? graniteId : limestoneId, draws);
        }
        return sure(low, 0, draws);
    }

    private static long sure(int low, int id, int draws) {
        return (long) low << 32 | id << 4 | draws;
    }
}
