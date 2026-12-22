package dev.kxnar.bta;

import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;
import net.minecraft.core.world.generate.chunk.perlin.TerrainGenerator;
import net.minecraft.core.world.generate.chunk.perlin.overworld.TerrainGeneratorOverworld;
import net.minecraft.core.world.type.*;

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

    record Layout(WorldType type, int x, int z, int bottom, int height, int ocean, int water, int rock, int floor) {
        static Layout read(World world, Chunk chunk) { return read(world,chunk.pos.x,chunk.pos.z); }

        static Layout read(World world, int x,int z) {
            WorldType type = world.getWorldType();
            if ((type != WorldTypes.OVERWORLD_DEFAULT && type != WorldTypes.OVERWORLD_EXTENDED)
                    || type.getOceanBlockIds().length == 0) return null;
            int low = type.getMinY(world), height = type.getMaxY(world) + 1 - low;
            int water = type.getOceanBlockIds()[0], rock = type.getFillerBlockId(), floor = Blocks.BEDROCK.id();
            if (low < 0 || height <= 0 || (height & 7) != 0 || height > 256-low || Blocks.AIR.id() != 0
                    || !solid(water) || !solid(rock) || !solid(floor)) return null;
            return new Layout(type,x,z,low,height,low + type.getOceanY(),water,rock,floor);
        }
        private static boolean solid(int id) {
            return id > 0 && id <= 16383 && Blocks.getBlock(id).id() == id && Blocks.getBlock(id) != Blocks.AIR;
        }
    }

    // This generator belongs exclusively to one terrain job. Match bta-core's
    // JavaRandom.next_int_bounded(5), including the signed rejection threshold.
    static final class FloorRandom {
        private static final long MULT = 0x5deece66dL, MASK = (1L << 48) - 1;
        private long state;
        FloorRandom(long seed) { state = (seed ^ MULT) & MASK; }
        int next() {
            for (;;) {
                state = (state * MULT + 11) & MASK;
                int bits = (int)(state >>> 17);
                int value = bits % 5;
                if (bits - value + 4 >= 0) return value;
            }
        }
    }

    /** Mirrors the Rust column interpolation order with independent, seeded Java random draws. */
    static final class Layers {
        final short[][] blocks = new short[16][];
        final int[] counts = new int[16];
        final double[] density;

        Layers(double[] density) { this.density=density; }

        Layers(Layout layout, double[] density) { this(layout,density,null,null); }

        Layers(Layout layout,double[] density,long[] values,int[] rolls) {
            this(density);
            int stride = layout.height / 8 + 1;
            if (density.length != stride * 25) throw new IllegalArgumentException("density size");
            FloorRandom rng = new FloorRandom(layout.x * 341873128712L + layout.z * 132897987541L);
            double[] corner = new double[4], step = new double[4];
            for (int bx=0; bx<4; bx++) for (int bz=0; bz<4; bz++) {
                for (int by=0; by<stride-1; by++) {
                    for (int i=0; i<4; ++i) {
                        int k = ((bx+i/2)*5 + bz+i%2)*stride + by;
                        corner[i] = density[k];
                        step[i] = (density[k+1]-density[k])*0.125;
                    }
                    for (int ly=0; ly<8; ++ly) {
                        int y = layout.bottom+8*by+ly;
                        int section = y >> 4;
                        double a = corner[0], b = corner[1];
                        double dx = (corner[2]-a)*0.25, dz = (corner[3]-b)*0.25;
                        for (int lx=0; lx<4; ++lx) {
                            double value = a, delta = (b-a)*0.25;
                            int cell = ((y & 15)<<8) + (bz<<6) + bx*4 + lx;
                            for (int lz=0; lz<4; ++lz, cell+=16, value+=delta) {
                                int roll=rng.next();
                                if (values!=null) {
                                    values[section*4096+cell]=Double.doubleToRawLongBits(value);
                                    rolls[section*4096+cell]=roll;
                                }
                                int id = y <= layout.bottom+roll ? layout.floor
                                        : value > 0 ? layout.rock : y < layout.ocean ? layout.water : 0;
                                if (id == 0) continue;
                                if (blocks[section] == null) blocks[section] = new short[4096];
                                blocks[section][cell] = (short)id;
                                counts[section]++;
                            }
                            a += dx;
                            b += dz;
                        }
                        for (int i=0; i<4; ++i) corner[i] += step[i];
                    }
                }
            }
        }
    }

    public static ChunkGeneratorResult generate(TerrainGenerator generator, Chunk chunk, double[] density) {
        if (generator.getClass() != TerrainGeneratorOverworld.class) return generator.generateTerrain(chunk,density);
        Layout layout = Layout.read(chunk.world,chunk);
        var result = new ChunkGeneratorResult();
        if (layout == null || !(result instanceof Destination output)) return generator.generateTerrain(chunk,density);
        var layers = new Layers(layout,density);
        if (AUDIT && !((Destination)generator.generateTerrain(chunk,density)).btaopt$exact(layers.blocks,layers.counts))
            throw new AssertionError("base terrain diverged at " + chunk.pos.x + "," + chunk.pos.z);
        output.btaopt$install(layers.blocks,layers.counts);
        return result;
    }
}
