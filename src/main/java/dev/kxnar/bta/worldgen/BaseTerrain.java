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

/** TerrainGeneratorOverworld.generateTerrain written straight into section arrays. */
public final class BaseTerrain {
    public interface Destination {
        void btaopt$install(short[][] blocks, int[] counts);

        short[][] btaopt$blocks();

        int[] btaopt$counts();

        boolean btaopt$exact(short[][] blocks, int[] counts);
    }

    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");

    private BaseTerrain() {}

    public record Layout(
            WorldType type, int x, int z, int bottom, int height, int ocean, int water, int rock, int floor) {
        static Layout read(World world, Chunk chunk) {
            return read(world, chunk.pos.x, chunk.pos.z);
        }

        static Layout read(World world, int x, int z) {
            WorldType type = world.getWorldType();
            if ((type != WorldTypes.OVERWORLD_DEFAULT && type != WorldTypes.OVERWORLD_EXTENDED)
                    || type.getOceanBlockIds().length == 0) return null;
            int low = type.getMinY(world), height = type.getMaxY(world) + 1 - low;
            int water = type.getOceanBlockIds()[0], rock = type.getFillerBlockId(), floor = Blocks.BEDROCK.id();
            if (low < 0
                    || height <= 0
                    || (height & 7) != 0
                    || height > 256 - low
                    || Blocks.AIR.id() != 0
                    || !solid(water)
                    || !solid(rock)
                    || !solid(floor)) return null;
            return new Layout(type, x, z, low, height, low + type.getOceanY(), water, rock, floor);
        }

        private static boolean solid(int id) {
            return id > 0
                    && id <= BlockCells.ID_MASK
                    && Blocks.getBlock(id).id() == id
                    && Blocks.getBlock(id) != Blocks.AIR;
        }
    }

    // This generator belongs exclusively to one terrain job. Match bta-core's
    // JavaRandom.next_int_bounded(5), including the signed rejection threshold.
    public static final class FloorRandom {
        private static final long MULT = 0x5deece66dL, MASK = (1L << 48) - 1;
        private long state;

        public FloorRandom(long seed) {
            state = (seed ^ MULT) & MASK;
        }

        public int next() {
            for (; ; ) {
                state = (state * MULT + 11) & MASK;
                int bits = (int) (state >>> 17);
                int value = bits % 5;
                if (bits - value + 4 >= 0) return value;
            }
        }
        /** What next() draws again, which is about one draw in 700 million. */
        private static final int REJECT = 0x7ffffffd;

        private static final long MULT2 = MULT * MULT,
                ADD2 = 11 * (MULT + 1),
                MULT4 = MULT2 * MULT2,
                ADD4 = ADD2 * (MULT2 + 1);

        /** Like {@code count} calls of next(). Four independent streams, since each draw waits for the one before. */
        public void skip(int count) {
            long before = state,
                    a = before * MULT + 11,
                    b = before * MULT2 + ADD2,
                    c = b * MULT + 11,
                    d = before * MULT4 + ADD4;
            boolean plain = (count & 3) == 0;
            if (plain) {
                for (int i = 0; i < count; i += 4) {
                    before = d;
                    if (((int) (a >>> 17) & 0x7fffffff) >= REJECT
                            || ((int) (b >>> 17) & 0x7fffffff) >= REJECT
                            || ((int) (c >>> 17) & 0x7fffffff) >= REJECT
                            || ((int) (d >>> 17) & 0x7fffffff) >= REJECT) {
                        plain = false;
                        break;
                    }
                    a = a * MULT4 + ADD4;
                    b = b * MULT4 + ADD4;
                    c = c * MULT4 + ADD4;
                    d = d * MULT4 + ADD4;
                }
            }
            if (!plain) for (int i = 0; i < count; ++i) next();
            else if (count > 0) state = before & MASK;
        }
    }

    /** Mirrors the Rust column interpolation order with independent, seeded Java random draws. */
    public static final class Layers {
        public final short[][] blocks = new short[16][];
        public final int[] counts = new int[16];
        final double[] density;

        Layers(double[] density) {
            this.density = density;
        }

        /** Interpolation between corners this far from zero cannot round across it. */
        private static final double CLEAR = 1e-6;

        public Layers(Layout layout, double[] density) {
            this(density);
            int stride = layout.height / 8 + 1;
            if (density.length != stride * 25) throw new IllegalArgumentException("density size");
            FloorRandom rng = new FloorRandom(layout.x * 341873128712L + layout.z * 132897987541L);
            double[] corner = new double[4], step = new double[4];
            int[] rolls = new int[128];
            for (int bx = 0; bx < 4; bx++)
                for (int bz = 0; bz < 4; bz++) {
                    // The floor reaches four blocks up, so only the lowest cell looks at its draws.
                    for (int i = 0; i < 128; ++i) rolls[i] = rng.next();
                    rng.skip(128 * (stride - 2));
                    int column = (bz << 6) + bx * 4;
                    for (int by = 0; by < stride - 1; by++) {
                        int first = (bx * 5 + bz) * stride + by,
                                second = first + stride,
                                third = first + 5 * stride,
                                fourth = third + stride;
                        int bottom = layout.bottom + 8 * by;
                        if (by > 0 && (bottom & 7) == 0) {
                            boolean rock = density[first] > 0;
                            double least = rock ? CLEAR : -1e6, most = rock ? 1e6 : -CLEAR;
                            if (between(density, first, least, most)
                                    && between(density, second, least, most)
                                    && between(density, third, least, most)
                                    && between(density, fourth, least, most)) {
                                fill(
                                        bottom,
                                        column,
                                        rock ? layout.rock : layout.water,
                                        rock ? 8 : Math.min(8, layout.ocean - bottom));
                                continue;
                            }
                        }
                        for (int i = 0; i < 4; ++i) {
                            int k = i == 0 ? first : i == 1 ? second : i == 2 ? third : fourth;
                            double low = density[k], high = density[k + 1];
                            corner[i] = low;
                            step[i] = (high - low) * 0.125;
                        }
                        for (int ly = 0; ly < 8; ++ly) {
                            int y = bottom + ly;
                            int section = y >> 4;
                            double a = corner[0], b = corner[1];
                            double dx = (corner[2] - a) * 0.25, dz = (corner[3] - b) * 0.25;
                            for (int lx = 0; lx < 4; ++lx) {
                                double value = a, delta = (b - a) * 0.25;
                                int cell = ((y & 15) << 8) + column + lx;
                                for (int lz = 0; lz < 4; ++lz, cell += 16, value += delta) {
                                    int id = by == 0 && ly <= rolls[ly * 16 + lx * 4 + lz]
                                            ? layout.floor
                                            : value > 0 ? layout.rock : y < layout.ocean ? layout.water : 0;
                                    if (id == 0) continue;
                                    if (blocks[section] == null) blocks[section] = ChunkMemoryPool.takeBlocks(true);
                                    blocks[section][cell] = (short) id;
                                    counts[section]++;
                                }
                                a += dx;
                                b += dz;
                            }
                            for (int i = 0; i < 4; ++i) corner[i] += step[i];
                        }
                    }
                }
        }

        /** Whether this corner and the one above it are. */
        private static boolean between(double[] density, int k, double least, double most) {
            double low = density[k], high = density[k + 1];
            return low > least && low < most && high > least && high < most;
        }

        /** The same block in the lowest layers of one 4x8x4 cell. */
        private void fill(int bottom, int column, int id, int layers) {
            if (layers <= 0) return;
            int section = bottom >> 4;
            short[] to = blocks[section];
            if (to == null) to = blocks[section] = ChunkMemoryPool.takeBlocks(true);
            short value = (short) id;
            for (int ly = 0; ly < layers; ++ly)
                for (int lz = 0; lz < 4; ++lz) {
                    int cell = ((bottom + ly & 15) << 8) + column + (lz << 4);
                    to[cell] = to[cell + 1] = to[cell + 2] = to[cell + 3] = value;
                }
            counts[section] += layers * 16;
        }
    }

    public static ChunkGeneratorResult generate(TerrainGenerator generator, Chunk chunk, double[] density) {
        if (generator.getClass() != TerrainGeneratorOverworld.class) return generator.generateTerrain(chunk, density);
        Layout layout = Layout.read(chunk.world, chunk);
        var result = new ChunkGeneratorResult();
        if (layout == null || !(result instanceof Destination output)) return generator.generateTerrain(chunk, density);
        var layers = new Layers(layout, density);
        if (AUDIT
                && !((Destination) generator.generateTerrain(chunk, density))
                        .btaopt$exact(layers.blocks, layers.counts))
            throw new AssertionError("base terrain diverged at " + chunk.pos.x + "," + chunk.pos.z);
        output.btaopt$install(layers.blocks, layers.counts);
        return result;
    }
}
