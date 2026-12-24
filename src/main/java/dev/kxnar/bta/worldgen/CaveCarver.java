package dev.kxnar.bta.worldgen;

import dev.kxnar.bta.world.BlockCells;
import dev.kxnar.bta.world.ChunkMemoryPool;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.util.helper.MathHelper;
import net.minecraft.core.world.World;
import net.minecraft.core.world.biome.Biome;
import net.minecraft.core.world.generate.CavesLargeFeature;
import net.minecraft.core.world.generate.LargeFeature;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;

/**
 * Carves the same caves as BTA's CavesLargeFeature, but walks along each tunnel only once.
 *
 * A tunnel may reach columns up to 8 away from the one it starts in. So for each column BTA walks along all tunnels
 * that start in the 17x17 columns around it. The way of a tunnel does not depend on the column at hand. Here the
 * tunnels are kept, see {@link CaveTunnel}, and each column only tests their steps and carves.
 *
 * There is one of these for each world. Workers share it.
 */
public final class CaveCarver {
    /** Mixed into CavesLargeFeature. */
    public interface HeightRange {
        int btaopt$minY();

        int btaopt$maxY();
    }

    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    /** How many columns away a tunnel can start. */
    static final int RADIUS = 8;
    /** Side of the table of start columns. More than any view needs, so columns seldom push each other out. */
    private static final int TABLE_SIDE = 128;

    private static final int LAVA_BELOW = 10;
    private static final CaveTunnel[] NONE = new CaveTunnel[0];

    /** From inclusive, to exclusive. */
    private record Heights(int minY, int maxY) {}

    /** All tunnels that start in a column. */
    private record Start(int x, int z, CaveTunnel[] tunnels) {}

    private final long seed, seedX, seedZ;
    /** The ids of the blocks that the ocean is made of, and the same by id. Null if caves need not avoid it. */
    private final int[] oceanBlocks;

    private final boolean[] isOcean;
    /** For each range of heights, a table by the lower bits of the column. Whatever is missing there is found again. */
    private final Map<Heights, AtomicReferenceArray<Start>> starts = new ConcurrentHashMap<>();

    private final CaveMemory memory = new CaveMemory();
    /**
     * Biomes of the first column of the world by height, z and x. BTA asks for the biome with coordinates within the
     * column at hand, as if that were the first one. That is a mistake, but it decides what covers the caves.
     */
    private final Biome[] biomes = new Biome[256 * 256];

    CaveCarver(World world) {
        seed = world.getRandomSeed();
        var random = new Random(seed);
        seedX = random.nextLong() / 2L * 2L + 1L;
        seedZ = random.nextLong() / 2L * 2L + 1L;
        oceanBlocks = world.getWorldType().getOceanBlockIds();
        if (oceanBlocks.length == 0 || oceanBlocks[0] == 0) isOcean = null;
        else {
            isOcean = new boolean[BlockCells.ID_COUNT];
            for (int id : oceanBlocks) isOcean[id] = true;
        }
    }

    /** Gives the memory for the tunnels back. */
    void release() {
        memory.release();
    }

    /** Does what {@code feature.generate} would do, or calls that if anything about it is unusual. */
    static void generate(LargeFeature feature, WorkerWorld world, int chunkX, int chunkZ, ChunkGeneratorResult result) {
        CaveCarver caves = world.pipeline.caves;
        if (feature.getClass() != CavesLargeFeature.class
                || !(feature instanceof HeightRange range)
                || !(result instanceof BaseTerrain.Destination target)
                || feature.getRadiusChunk() != RADIUS
                || !Arrays.equals(caves.oceanBlocks, world.getWorldType().getOceanBlockIds())) {
            feature.generate(world, chunkX, chunkZ, result);
            return;
        }
        var expected = AUDIT ? originalResult(feature, world, chunkX, chunkZ, target) : null;
        var heights = new Heights(range.btaopt$minY(), range.btaopt$maxY());
        caves.new Column(world, chunkX, chunkZ, target, heights).run();
        if (expected != null && !expected.btaopt$exact(target.btaopt$blocks(), target.btaopt$counts()))
            throw new AssertionError("caves diverged at " + chunkX + "," + chunkZ);
    }

    /** What BTA makes of a copy. */
    private static BaseTerrain.Destination originalResult(
            LargeFeature feature, WorkerWorld world, int chunkX, int chunkZ, BaseTerrain.Destination target) {
        var blocks = new short[16][];
        for (int i = 0; i < 16; i++)
            if (target.btaopt$blocks()[i] != null) blocks[i] = target.btaopt$blocks()[i].clone();
        var copy = new ChunkGeneratorResult();
        ((BaseTerrain.Destination) copy)
                .btaopt$install(blocks, target.btaopt$counts().clone());
        feature.generate(world, chunkX, chunkZ, copy);
        return (BaseTerrain.Destination) copy;
    }

    /** The tunnels that start in a column. Same arithmetic and random numbers as in BTA. */
    private CaveTunnel[] findTunnels(int chunkX, int chunkZ, Heights heights) {
        var random = new SingleThreadRandom((long) chunkX * seedX + (long) chunkZ * seedZ ^ seed);
        int caves = random.nextInt(random.nextInt(random.nextInt(40) + 1) + 1);
        if (random.nextInt(15) != 0) return NONE;
        var tunnels = new ArrayList<CaveTunnel>();
        int height = heights.maxY - heights.minY;
        for (int i = 0; i < caves; i++) {
            double x = chunkX * 16 + random.nextInt(16);
            double y = heights.minY + random.nextInt(random.nextInt(height - 8) + 8);
            double z = chunkZ * 16 + random.nextInt(16);
            int count = 1;
            if (random.nextInt(4) == 0) {
                long roomSeed = random.nextLong();
                tunnels.add(CaveTunnel.room(memory, roomSeed, x, y, z, 1.0f + random.nextFloat() * 6.0f));
                count += random.nextInt(4);
            }
            for (int k = 0; k < count; k++) {
                float yaw = random.nextFloat() * (float) Math.PI * 2.0f;
                float pitch = (random.nextFloat() - 0.5f) * 2.0f / 8.0f;
                float radius = random.nextFloat() * 2.0f + random.nextFloat();
                tunnels.add(CaveTunnel.tunnel(memory, random.nextLong(), x, y, z, radius, yaw, pitch));
            }
        }
        return tunnels.toArray(NONE);
    }

    /** Carves all tunnels that reach one column. */
    private final class Column {
        private static final byte UNKNOWN = 0, DRY = 1, HAS_OCEAN = 2;

        final WorkerWorld world;
        final int chunkX, chunkZ;
        /** The blocks of the column by section, and how many in each are not air. */
        final short[][] blocks;

        final int[] counts;
        final Heights heights;
        final double centreX, centreZ;
        /** For each section, one of the constants above. */
        final byte[] ocean = new byte[16];

        Column(WorkerWorld world, int chunkX, int chunkZ, BaseTerrain.Destination target, Heights heights) {
            this.world = world;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.heights = heights;
            blocks = target.btaopt$blocks();
            counts = target.btaopt$counts();
            centreX = chunkX * 16 + 8;
            centreZ = chunkZ * 16 + 8;
        }

        void run() {
            var table = starts.computeIfAbsent(heights, unused -> new AtomicReferenceArray<>(TABLE_SIDE * TABLE_SIDE));
            for (int x = chunkX - RADIUS; x <= chunkX + RADIUS; x++)
                for (int z = chunkZ - RADIUS; z <= chunkZ + RADIUS; z++) {
                    int slot = (x & TABLE_SIDE - 1) * TABLE_SIDE + (z & TABLE_SIDE - 1);
                    Start start = table.get(slot);
                    // Two workers may both find the same tunnels. That does no harm.
                    if (start == null || start.x != x || start.z != z)
                        table.set(slot, start = new Start(x, z, findTunnels(x, z, heights)));
                    for (CaveTunnel tunnel : start.tunnels) follow(tunnel);
                }
        }

        private void follow(CaveTunnel tunnel) {
            if (centreX < tunnel.lowX || centreX > tunnel.highX || centreZ < tunnel.lowZ || centreZ > tunnel.highZ)
                return;
            double maxRadiusSquared = tunnel.maxRadius * tunnel.maxRadius;
            double[] steps = tunnel.steps;
            byte[] stepsLeft = tunnel.stepsLeft;
            for (int i = 0, at = tunnel.base; i < tunnel.stepCount; i++, at += CaveTunnel.NUMBERS_PER_STEP) {
                double x = steps[at], z = steps[at + 2], width = steps[at + 3];
                double dx = x - centreX, dz = z - centreZ, left = stepsLeft[i] & 255;
                // Too far away to come back in the steps that are left. The branches go no further either.
                if (dx * dx + dz * dz - left * left > maxRadiusSquared) return;
                // Written as in BTA, because another order of these sums could round to another result.
                if (x < centreX - 16.0 - width * 2.0
                        || z < centreZ - 16.0 - width * 2.0
                        || x > centreX + 16.0 + width * 2.0
                        || z > centreZ + 16.0 + width * 2.0) continue;
                if (carve(x, steps[at + 1], z, width, width * tunnel.flatten) && tunnel.room) return;
            }
            if (tunnel.firstBranch != null) {
                follow(tunnel.firstBranch);
                follow(tunnel.secondBranch);
            }
        }

        /** Carves an ellipsoid, unless that would let the ocean in. */
        private boolean carve(double centreX, double centreY, double centreZ, double width, double height) {
            int blockX = chunkX * 16, blockZ = chunkZ * 16;
            int lowX = Math.max(0, MathHelper.floor(centreX - width) - blockX - 1);
            int highX = Math.min(16, MathHelper.floor(centreX + width) - blockX + 1);
            int lowY = Math.max(heights.minY + 1, MathHelper.floor(centreY - height) - 1);
            int highY = Math.min(heights.maxY - 8, MathHelper.floor(centreY + height) + 1);
            int lowZ = Math.max(0, MathHelper.floor(centreZ - width) - blockZ - 1);
            int highZ = Math.min(16, MathHelper.floor(centreZ + width) - blockZ + 1);
            if (isOcean != null && touchesOcean(lowX, highX, lowY, highY, lowZ, highZ)) return false;
            int lava = Blocks.FLUID_LAVA_STILL.id();
            for (int x = lowX; x < highX; x++) {
                double dx = ((double) (x + blockX) + 0.5 - centreX) / width;
                for (int z = lowZ; z < highZ; z++) {
                    double dz = ((double) (z + blockZ) + 0.5 - centreZ) / width;
                    if (dx * dx + dz * dz >= 1.0) continue;
                    boolean surface = false;
                    for (int y = highY - 1; y >= lowY; y--) {
                        double dy = ((double) y + 0.5 - centreY) / height;
                        if (!(dy > -0.7) || !(dx * dx + dy * dy + dz * dz < 1.0)) continue;
                        // BTA cuts one block above the cell it tests.
                        int id = block(x, y + 1, z) & BlockCells.ID_MASK;
                        if (BlockTraits.SURFACE[id]) surface = true;
                        if (!BlockTraits.CARVED[id]) continue;
                        if (y < LAVA_BELOW) set(x, y + 1, z, lava);
                        else {
                            set(x, y + 1, z, 0);
                            if (surface) coverFloor(x, y, z);
                        }
                    }
                }
            }
            return true;
        }

        /** Where a cave has cut through the surface, its floor becomes the surface. */
        private void coverFloor(int x, int y, int z) {
            Biome biome;
            if (y < 0 || y > 255) biome = world.getBlockBiome(x, y, z);
            else {
                int at = y << 8 | z << 4 | x;
                biome = biomes[at];
                if (biome == null) biomes[at] = biome = world.getBlockBiome(x, y, z);
            }
            var surface = biome.getSurfaceProperties();
            if (block(x, y, z) == surface.getFillerBlock().id())
                set(x, y, z, surface.getTopBlock().id());
        }

        /** Whether there is ocean on the faces of this box. BTA only looks at the faces, and so does this. */
        private boolean touchesOcean(int lowX, int highX, int lowY, int highY, int lowZ, int highZ) {
            int lowest = Math.max(lowY - 1, Math.max(heights.minY, 0));
            int highest = Math.min(highY + 1, Math.min(heights.maxY, 256) - 1);
            // If air counts as ocean, looking for sections with ocean in them does not help.
            boolean possible = isOcean[0];
            for (int section = lowest >> 4; !possible && section <= highest >> 4; section++)
                possible = hasOcean(section);
            if (!possible) return false;
            for (int x = lowX; x < highX; x++)
                for (int z = lowZ; z < highZ; z++) {
                    boolean side = x == lowX || x == highX - 1 || z == lowZ || z == highZ - 1;
                    for (int y = highY + 1; y >= lowY - 1; y--) {
                        if (y >= heights.minY && y < heights.maxY && isOcean[block(x, y, z) & BlockCells.ID_MASK])
                            return true;
                        // From the top face straight to the bottom one.
                        if (y != lowY - 1 && !side) y = lowY;
                    }
                }
            return false;
        }

        private boolean hasOcean(int section) {
            if (ocean[section] == UNKNOWN) ocean[section] = findOcean(blocks[section]) ? HAS_OCEAN : DRY;
            return ocean[section] == HAS_OCEAN;
        }

        private boolean findOcean(short[] section) {
            if (section != null) for (short id : section) if (isOcean[id & BlockCells.ID_MASK]) return true;
            return false;
        }

        private int block(int x, int y, int z) {
            if ((y & ~255) != 0) return 0;
            short[] ids = blocks[y >> 4];
            return ids == null ? 0 : ids[(y & 15) << 8 | z << 4 | x];
        }

        private void set(int x, int y, int z, int id) {
            if ((y & ~255) != 0) return;
            int section = y >> 4, cell = (y & 15) << 8 | z << 4 | x;
            short[] ids = blocks[section];
            if (ids == null) {
                if (id == 0) return;
                ids = blocks[section] = ChunkMemoryPool.takeBlocks(true);
            }
            if (id == 0 && ids[cell] != 0) counts[section]--;
            else if (id != 0 && ids[cell] == 0) counts[section]++;
            ids[cell] = (short) id;
            // The lava in low caves is the ocean of some world types.
            if (isOcean != null && isOcean[id & BlockCells.ID_MASK]) ocean[section] = HAS_OCEAN;
        }
    }
}
