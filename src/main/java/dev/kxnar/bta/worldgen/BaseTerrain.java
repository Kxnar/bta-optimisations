package dev.kxnar.bta.worldgen;

import dev.kxnar.bta.startup.Audit;
import dev.kxnar.bta.world.BlockCells;
import dev.kxnar.bta.world.ChunkMemoryPool;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;
import net.minecraft.core.world.generate.chunk.perlin.TerrainGenerator;
import net.minecraft.core.world.generate.chunk.perlin.overworld.TerrainGeneratorOverworld;
import net.minecraft.core.world.type.WorldType;
import net.minecraft.core.world.type.WorldTypes;

/**
 * Makes the ground before there are caves, soil and ores: only stone, the sea and bedrock. Gives the same blocks as BTA's
 * TerrainGeneratorOverworld.
 *
 * <p>The world is divided into cells of 4x8x4 blocks. Noise says how dense the ground is at their corners, and in between
 * the density is interpolated. There is stone wherever it is above 0. This is faster than BTA because
 *
 * <ul>
 *   <li>most cells are completely inside the ground or in the air, and need no interpolation,
 *   <li>BTA draws a random number for every block to see whether it is bedrock. Only the lowest five layers can be, so the
 *       numbers for all others are skipped (see {@link SingleThreadRandom#skip}),
 *   <li>it writes the arrays of the sections directly.
 * </ul>
 */
public final class BaseTerrain {

    private static final int CELL_HEIGHT = 8, BLOCKS_PER_CELL = 4 * CELL_HEIGHT * 4;
    /** If all corners are at least this far above or below 0, no rounding error can make a block between them different. */
    private static final double CLEARLY = 1e-6;
    /** Larger numbers, and NaN, would make rounding errors that are too large for that. */
    private static final double TOO_LARGE = 1e6;

    /**
     * @param minY the lowest layer, where the bedrock is
     * @param height a multiple of 8
     * @param seaLevel the lowest layer that has no water
     */
    record Layout(int chunkX, int chunkZ, int minY, int height, int seaLevel, int water, int stone, int bedrock) {
        /** Null if something about the world is unusual. */
        static Layout of(World world, Chunk chunk) {
            WorldType type = world.getWorldType();
            if (type != WorldTypes.OVERWORLD_DEFAULT && type != WorldTypes.OVERWORLD_EXTENDED) return null;
            int minY = type.getMinY(world), height = type.getMaxY(world) + 1 - minY;
            int[] oceanBlocks = type.getOceanBlockIds();
            if (minY < 0 || minY % CELL_HEIGHT != 0 || height % CELL_HEIGHT != 0 || minY + height > 256) return null;
            if (oceanBlocks.length == 0 || oceanBlocks[0] == 0 || type.getFillerBlockId() == 0) return null;
            return new Layout(
                    chunk.pos.x,
                    chunk.pos.z,
                    minY,
                    height,
                    minY + type.getOceanY(),
                    oceanBlocks[0],
                    type.getFillerBlockId(),
                    Blocks.BEDROCK.id());
        }
    }

    private static final ThreadLocal<int[]> BEDROCK_TOP = ThreadLocal.withInitial(() -> new int[BLOCKS_PER_CELL]);

    /** The result. See {@link GeneratedBlocks}. */
    final short[][] blocks;

    final int[] counts;

    private final Layout layout;
    /** At the corners of the cells, by x, z and height. There are 5 corners along x and z, because there are 4 cells. */
    private final double[] density;

    /** How many there are from the bottom to the top. */
    private final int cellsUp, cornersUp;
    /** For each block of the lowest cell by height, x and z: it is bedrock if its layer is not above this. */
    private final int[] bedrockTop;

    BaseTerrain(Layout layout, double[] density) {
        this(layout, density, new short[16][], new int[16]);
    }

    private BaseTerrain(Layout layout, double[] density, short[][] blocks, int[] counts) {
        this.layout = layout;
        this.density = density;
        this.blocks = blocks;
        this.counts = counts;
        this.bedrockTop = BEDROCK_TOP.get();
        cellsUp = layout.height / CELL_HEIGHT;
        cornersUp = cellsUp + 1;
        if (density.length != 5 * 5 * cornersUp) throw new IllegalArgumentException("density " + density.length);
        var random = new SingleThreadRandom(layout.chunkX * 341873128712L + layout.chunkZ * 132897987541L);
        int skipPerPillar = BLOCKS_PER_CELL * (cellsUp - 1);
        for (int cellX = 0; cellX < 4; cellX++)
            for (int cellZ = 0; cellZ < 4; cellZ++) {
                for (int i = 0; i < BLOCKS_PER_CELL; i++) bedrockTop[i] = random.nextInt(5);
                if (cellX != 3 || cellZ != 3) random.skip(skipPerPillar, 5);
                for (int cellY = 0; cellY < cellsUp; cellY++) makeCell(cellX, cellY, cellZ);
            }
    }

    /** Does the same as {@code generator.generateTerrain}, or calls it if something is unusual. */
    public static ChunkGeneratorResult generate(TerrainGenerator generator, Chunk chunk, double[] density) {
        Layout layout = generator.getClass() == TerrainGeneratorOverworld.class ? Layout.of(chunk.world, chunk) : null;
        if (layout == null) return generator.generateTerrain(chunk, density);
        var result = new ChunkGeneratorResult();
        var generated = GeneratedBlocks.of(result);
        new BaseTerrain(layout, density, generated.btaopt$blocks(), generated.btaopt$counts());
        if (Audit.ON) {
            var original = generator.generateTerrain(chunk, density);
            Audit.check("base terrain", GeneratedBlocks.of(original).btaopt$sameAs(generated));
        }
        return result;
    }

    private void makeCell(int cellX, int cellY, int cellZ) {
        // Indexes of the four lower corners by x and z. The upper corner is always the next one.
        int c00 = (cellX * 5 + cellZ) * cornersUp + cellY, c01 = c00 + cornersUp;
        int c10 = c00 + 5 * cornersUp, c11 = c10 + cornersUp;
        boolean mayHaveBedrock = cellY == 0;
        if (!mayHaveBedrock) {
            if (isGround(c00) && isGround(c01) && isGround(c10) && isGround(c11)) {
                fillCell(cellX, cellY, cellZ, layout.stone, CELL_HEIGHT);
                return;
            }
            if (isOpen(c00) && isOpen(c01) && isOpen(c10) && isOpen(c11)) {
                int bottom = layout.minY + cellY * CELL_HEIGHT;
                fillCell(cellX, cellY, cellZ, layout.water, Math.min(CELL_HEIGHT, layout.seaLevel - bottom));
                return;
            }
        }
        interpolateCell(cellX, cellY, cellZ, c00, c01, c10, c11);
    }

    private boolean isGround(int corner) {
        return isBetween(density[corner], CLEARLY, TOO_LARGE) && isBetween(density[corner + 1], CLEARLY, TOO_LARGE);
    }

    private boolean isOpen(int corner) {
        return isBetween(density[corner], -TOO_LARGE, -CLEARLY) && isBetween(density[corner + 1], -TOO_LARGE, -CLEARLY);
    }

    private static boolean isBetween(double value, double least, double most) {
        return value > least && value < most;
    }

    /** Fills the lowest layers of a cell. */
    private void fillCell(int cellX, int cellY, int cellZ, int id, int layers) {
        if (layers <= 0) return;
        int bottom = layout.minY + cellY * CELL_HEIGHT;
        short[] section = section(bottom >> 4);
        for (int y = bottom; y < bottom + layers; y++)
            for (int z = cellZ * 4; z < cellZ * 4 + 4; z++) {
                int cell = BlockCells.index(cellX * 4, y, z);
                section[cell] = section[cell + 1] = section[cell + 2] = section[cell + 3] = (short) id;
            }
        counts[bottom >> 4] += layers * 16;
    }

    /** Do not simplify the arithmetic. It has to round exactly as in BTA. */
    private void interpolateCell(int cellX, int cellY, int cellZ, int c00, int c01, int c10, int c11) {
        // The density on the four vertical edges, at the height of the current layer.
        double edge00 = density[c00], edge01 = density[c01], edge10 = density[c10], edge11 = density[c11];
        double rise00 = (density[c00 + 1] - edge00) * 0.125, rise01 = (density[c01 + 1] - edge01) * 0.125;
        double rise10 = (density[c10 + 1] - edge10) * 0.125, rise11 = (density[c11 + 1] - edge11) * 0.125;
        int baseX = cellX * 4, baseZ = cellZ * 4, bottomY = layout.minY + cellY * CELL_HEIGHT;
        int sectionIdx = bottomY >> 4;
        short[] section = blocks[sectionIdx];
        int added = 0;
        int stone = layout.stone, water = layout.water, bedrock = layout.bedrock, seaLevel = layout.seaLevel;
        boolean hasBedrock = cellY == 0;
        for (int layer = 0; layer < CELL_HEIGHT; layer++) {
            int y = bottomY + layer;
            int yOffset = (y & 15) << 8;
            int openBlock = y < seaLevel ? water : 0;
            double from = edge00, to = edge01;
            double fromStep = (edge10 - edge00) * 0.25, toStep = (edge11 - edge01) * 0.25;
            if (hasBedrock) {
                for (int x = 0; x < 4; x++) {
                    double value = from, step = (to - from) * 0.25;
                    int cell = yOffset | baseZ << 4 | (baseX + x);
                    int bedrockIdx = layer * 16 + x * 4;
                    for (int z = 0; z < 4; z++, cell += 16) {
                        int id = value > 0 ? stone : openBlock;
                        if (layer <= bedrockTop[bedrockIdx + z]) id = bedrock;
                        if (id != 0) {
                            if (section == null) section = section(sectionIdx);
                            section[cell] = (short) id;
                            added++;
                        }
                        value += step;
                    }
                    from += fromStep;
                    to += toStep;
                }
            } else {
                for (int x = 0; x < 4; x++) {
                    double value = from, step = (to - from) * 0.25;
                    int cell = yOffset | baseZ << 4 | (baseX + x);
                    for (int z = 0; z < 4; z++, cell += 16) {
                        int id = value > 0 ? stone : openBlock;
                        if (id != 0) {
                            if (section == null) section = section(sectionIdx);
                            section[cell] = (short) id;
                            added++;
                        }
                        value += step;
                    }
                    from += fromStep;
                    to += toStep;
                }
            }
            edge00 += rise00;
            edge01 += rise01;
            edge10 += rise10;
            edge11 += rise11;
        }
        counts[sectionIdx] += added;
    }

    private short[] section(int index) {
        if (blocks[index] == null) blocks[index] = ChunkMemoryPool.takeBlocks(true);
        return blocks[index];
    }
}
