package dev.kxnar.bta.worldgen;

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
import org.joml.Math;

/**
 * The ground before there are caves, soil and ores: stone, the sea and bedrock. Gives the same blocks as BTA's
 * TerrainGeneratorOverworld.
 *
 * <p>Noise says how dense the ground is at the corners of cells of 4x8x4 blocks. In between it is interpolated,
 * and there is stone wherever it is above 0. This is faster than BTA because
 *
 * <ul>
 *   <li>most cells are inside the ground or in the air as a whole, and are filled without interpolating,
 *   <li>BTA draws a random number for every block to see whether it is bedrock, although only the lowest five
 *       layers can be. The others only have to be skipped,
 *   <li>it writes the arrays of the sections directly.
 * </ul>
 */
public final class BaseTerrain {
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");

    private static final int CELL_HEIGHT = 8, BLOCKS_PER_CELL = 4 * CELL_HEIGHT * 4;
    /** Interpolating between corners that are at least this far from 0 cannot get to the other side by rounding. */
    private static final double CLEARLY = 1e-6;

    /**
     * What the terrain is made of.
     *
     * @param minY the lowest layer, which bedrock starts from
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

    /** The result, as in {@link GeneratedBlocks}. */
    final short[][] blocks = new short[16][];

    final int[] counts = new int[16];

    private final Layout layout;
    /** At the corners of the cells: 5 by x, 5 by z, and by height as many as fit. */
    private final double[] density;

    private final int cellsUp, cornersUp;
    /** For each block of the lowest cell by height, x and z: the last layer that would still be bedrock there. */
    private final int[] bedrockTop = new int[BLOCKS_PER_CELL];

    BaseTerrain(Layout layout, double[] density) {
        this.layout = layout;
        this.density = density;
        cellsUp = layout.height / CELL_HEIGHT;
        cornersUp = cellsUp + 1;
        if (density.length != 5 * 5 * cornersUp) throw new IllegalArgumentException("density " + density.length);
        var random = new SingleThreadRandom(layout.chunkX * 341873128712L + layout.chunkZ * 132897987541L);
        for (int cellX = 0; cellX < 4; cellX++)
            for (int cellZ = 0; cellZ < 4; cellZ++) {
                for (int i = 0; i < BLOCKS_PER_CELL; i++) bedrockTop[i] = random.nextInt(5);
                random.skip(BLOCKS_PER_CELL * (cellsUp - 1), 5);
                for (int cellY = 0; cellY < cellsUp; cellY++) makeCell(cellX, cellY, cellZ);
            }
    }

    /** In place of {@code generator.generateTerrain}. */
    public static ChunkGeneratorResult generate(TerrainGenerator generator, Chunk chunk, double[] density) {
        Layout layout = generator.getClass() == TerrainGeneratorOverworld.class ? Layout.of(chunk.world, chunk) : null;
        if (layout == null) return generator.generateTerrain(chunk, density);
        var terrain = new BaseTerrain(layout, density);
        var result = new ChunkGeneratorResult();
        GeneratedBlocks.of(result).btaopt$set(terrain.blocks, terrain.counts);
        if (AUDIT) {
            var original = generator.generateTerrain(chunk, density);
            if (!GeneratedBlocks.of(original).btaopt$sameAs(GeneratedBlocks.of(result)))
                throw new AssertionError("different terrain at " + chunk.pos.x + "," + chunk.pos.z);
        }
        return result;
    }

    private void makeCell(int cellX, int cellY, int cellZ) {
        // The lower corners. Each has the upper one next to it.
        int c00 = (cellX * 5 + cellZ) * cornersUp + cellY, c01 = c00 + cornersUp;
        int c10 = c00 + 5 * cornersUp, c11 = c10 + cornersUp;
        if (cellY > 0) {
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
        return isBetween(density[corner], CLEARLY, 1e6) && isBetween(density[corner + 1], CLEARLY, 1e6);
    }

    private boolean isOpen(int corner) {
        return isBetween(density[corner], -1e6, -CLEARLY) && isBetween(density[corner + 1], -1e6, -CLEARLY);
    }

    private static boolean isBetween(double value, double least, double most) {
        return value > least && value < most;
    }

    /** One block for the lowest layers of a cell. */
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

    /** Rounding matters, so every sum has to be made as in BTA. */
    private void interpolateCell(int cellX, int cellY, int cellZ, int c00, int c01, int c10, int c11) {
        // The density on the four vertical edges, at the height of the current layer.
        double edge00 = density[c00], edge01 = density[c01], edge10 = density[c10], edge11 = density[c11];
        double rise00 = (density[c00 + 1] - edge00) * 0.125, rise01 = (density[c01 + 1] - edge01) * 0.125;
        double rise10 = (density[c10 + 1] - edge10) * 0.125, rise11 = (density[c11 + 1] - edge11) * 0.125;
        for (int layer = 0; layer < CELL_HEIGHT; layer++) {
            int y = layout.minY + cellY * CELL_HEIGHT + layer;
            int openBlock = y < layout.seaLevel ? layout.water : 0;
            double from = edge00, to = edge01;
            double fromStep = (edge10 - edge00) * 0.25, toStep = (edge11 - edge01) * 0.25;
            for (int x = 0; x < 4; x++) {
                double value = from, step = (to - from) * 0.25;
                for (int z = 0; z < 4; z++) {
                    int id = value > 0 ? layout.stone : openBlock;
                    if (cellY == 0 && layer <= bedrockTop[layer * 16 + x * 4 + z]) id = layout.bedrock;
                    if (id != 0) {
                        section(y >> 4)[BlockCells.index(cellX * 4 + x, y, cellZ * 4 + z)] = (short) id;
                        counts[y >> 4]++;
                    }
                    value += step;
                }
                from += fromStep;
                to += toStep;
            }
            edge00 += rise00;
            edge01 += rise01;
            edge10 += rise10;
            edge11 += rise11;
        }
    }

    private short[] section(int index) {
        if (blocks[index] == null) blocks[index] = ChunkMemoryPool.takeBlocks(true);
        return blocks[index];
    }
}
