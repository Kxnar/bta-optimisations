package dev.kxnar.bta.worldgen;

import dev.kxnar.bta.startup.Audit;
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
 * <p>A tunnel can reach columns up to 8 away from the one it starts in. So BTA walks along all tunnels that start in the
 * 17x17 columns around each new column, 289 times the same tunnels in the end. Here the steps of each tunnel are kept (see
 * {@link CaveTunnel}), and a new column only has to carve where they come near it.
 *
 * <p>There is one of these for each world, which all workers share.
 */
public final class CaveCarver {
    /** Mixed into CavesLargeFeature. */
    public interface HeightRange {
        int btaopt$minY();

        int btaopt$maxY();
    }

    /** How many columns away a tunnel can start. */
    static final int RADIUS = 8;
    /** A power of two, and wider than most views, so that two columns seldom want the same place. */
    private static final int TABLE_SIDE = 128;

    /** Caves below this height are filled with lava. */
    private static final int LAVA_BELOW = 10;

    private static final CaveTunnel[] NONE = new CaveTunnel[0];

    /** @param maxY the first height that is not included */
    private record Heights(int minY, int maxY) {}

    /** All tunnels that start in a column. */
    private record StartColumn(int x, int z, CaveTunnel[] tunnels) {}

    private final long seed, seedX, seedZ;
    /** Ids of the blocks that the ocean is made of. */
    private final int[] oceanBlocks;
    /** By block id. Null if caves do not have to avoid the ocean. */
    private final boolean[] isOcean;
    /** For each range of heights, a table by the lowest bits of the position. If something is missing, it is made again. */
    private final Map<Heights, AtomicReferenceArray<StartColumn>> starts = new ConcurrentHashMap<>();

    private final CaveMemory memory = new CaveMemory();
    /**
     * The biomes of column 0, 0 of the world, by height, z and x.
     *
     * <p>All caves of the world get their floor from these. BTA looks for the biome at the position within the column
     * instead of the position in the world, so it always ends up in column 0, 0. It looks like a bug, and fixing it would
     * change every cave with an open roof, so leave it the hell alone.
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

    /** Gives the memory back. No worker may be using this any more. */
    void release() {
        memory.release();
    }

    /** Does what {@code feature.generate} would do, or calls that if anything about it is unusual. */
    public static void generate(
            LargeFeature feature, WorkerWorld world, int chunkX, int chunkZ, ChunkGeneratorResult result) {
        CaveCarver caves = world.pipeline.caves;
        if (feature.getClass() != CavesLargeFeature.class
                || !(feature instanceof HeightRange range)
                || feature.getRadiusChunk() != RADIUS
                || !Arrays.equals(caves.oceanBlocks, world.getWorldType().getOceanBlockIds())) {
            feature.generate(world, chunkX, chunkZ, result);
            return;
        }
        ChunkGeneratorResult expected = Audit.ON ? GeneratedBlocks.copy(result) : null;
        int minY = range.btaopt$minY(), maxY = range.btaopt$maxY();
        var table = caves.starts.computeIfAbsent(
                new Heights(minY, maxY), unused -> new AtomicReferenceArray<>(TABLE_SIDE * TABLE_SIDE));
        caves.new Column(world, chunkX, chunkZ, GeneratedBlocks.of(result), minY, maxY, table).run();
        if (Audit.ON) {
            feature.generate(world, chunkX, chunkZ, expected);
            Audit.check("caves", GeneratedBlocks.of(expected).btaopt$sameAs(GeneratedBlocks.of(result)));
        }
    }

    /** The tunnels that start in a column. Every random number has to be drawn exactly as in BTA. */
    private CaveTunnel[] findTunnels(int chunkX, int chunkZ, int minY, int maxY) {
        var random = new SingleThreadRandom((long) chunkX * seedX + (long) chunkZ * seedZ ^ seed);
        int caves = random.nextInt(random.nextInt(random.nextInt(40) + 1) + 1);
        if (random.nextInt(15) != 0) return NONE;
        var tunnels = new ArrayList<CaveTunnel>();
        int height = maxY - minY;
        for (int i = 0; i < caves; i++) {
            double x = chunkX * 16 + random.nextInt(16);
            double y = minY + random.nextInt(random.nextInt(height - 8) + 8);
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

    /** The column that is being carved. */
    private final class Column {
        /** Values of {@link #ocean}. */
        private static final byte UNKNOWN = 0, DRY = 1, HAS_OCEAN = 2;

        final WorkerWorld world;
        final int chunkX, chunkZ;
        /** See {@link GeneratedBlocks}. */
        final short[][] blocks;

        final int[] counts;
        final int minY, maxY;
        final AtomicReferenceArray<StartColumn> table;
        final double centreX, centreZ;
        /** By section. */
        final byte[] ocean = new byte[16];
        /** Precomputed dz^2 per local z (0..15) for the current ellipsoid. */
        final double[] dzSquares = new double[16];

        Column(
                WorkerWorld world,
                int chunkX,
                int chunkZ,
                GeneratedBlocks target,
                int minY,
                int maxY,
                AtomicReferenceArray<StartColumn> table) {
            this.world = world;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.minY = minY;
            this.maxY = maxY;
            this.table = table;
            blocks = target.btaopt$blocks();
            counts = target.btaopt$counts();
            centreX = chunkX * 16 + 8;
            centreZ = chunkZ * 16 + 8;
        }

        void run() {
            var table = this.table;
            int minX = chunkX - RADIUS, maxX = chunkX + RADIUS;
            int minZ = chunkZ - RADIUS, maxZ = chunkZ + RADIUS;
            for (int x = minX; x <= maxX; x++) {
                int xRow = (x & TABLE_SIDE - 1) * TABLE_SIDE;
                for (int z = minZ; z <= maxZ; z++) {
                    int slot = xRow + (z & TABLE_SIDE - 1);
                    StartColumn start = table.get(slot);
                    // Two workers may both do this for the same column. They get the same result, so that is fine.
                    if (start == null || start.x != x || start.z != z)
                        table.set(slot, start = new StartColumn(x, z, findTunnels(x, z, minY, maxY)));
                    CaveTunnel[] tunnels = start.tunnels;
                    for (int t = 0; t < tunnels.length; t++) follow(tunnels[t]);
                }
            }
        }

        private void follow(CaveTunnel tunnel) {
            if (centreX < tunnel.lowX || centreX > tunnel.highX || centreZ < tunnel.lowZ || centreZ > tunnel.highZ)
                return;
            double maxRadiusSquared = tunnel.maxRadius * tunnel.maxRadius;
            double[] steps = tunnel.steps;
            byte[] stepsLeft = tunnel.stepsLeft;
            int leftBase = tunnel.leftBase;
            for (int i = 0, step = tunnel.base; i < tunnel.stepCount; i++, step += CaveTunnel.NUMBERS_PER_STEP) {
                double x = steps[step], z = steps[step + 2], width = steps[step + 3];
                double dx = x - centreX, dz = z - centreZ, left = stepsLeft[leftBase + i] & 255;
                // Each step is one block long. If this tunnel cannot come back, neither can its branches.
                if (dx * dx + dz * dz - left * left > maxRadiusSquared) return;
                // Do not simplify: these sums have to round exactly as in BTA.
                if (x < centreX - 16.0 - width * 2.0
                        || z < centreZ - 16.0 - width * 2.0
                        || x > centreX + 16.0 + width * 2.0
                        || z > centreZ + 16.0 + width * 2.0) continue;
                if (carve(x, steps[step + 1], z, width, width * tunnel.flatten) && tunnel.isRoom) return;
            }
            if (tunnel.firstBranch != null) {
                follow(tunnel.firstBranch);
                follow(tunnel.secondBranch);
            }
        }

        /** Carves an ellipsoid. Returns false and does nothing if that would let the ocean in. */
        private boolean carve(double centreX, double centreY, double centreZ, double width, double height) {
            int blockX = chunkX * 16, blockZ = chunkZ * 16;
            int lowX = Math.max(0, MathHelper.floor(centreX - width) - blockX - 1);
            int highX = Math.min(16, MathHelper.floor(centreX + width) - blockX + 1);
            int lowY = Math.max(minY + 1, MathHelper.floor(centreY - height) - 1);
            int highY = Math.min(maxY - 8, MathHelper.floor(centreY + height) + 1);
            int lowZ = Math.max(0, MathHelper.floor(centreZ - width) - blockZ - 1);
            int highZ = Math.min(16, MathHelper.floor(centreZ + width) - blockZ + 1);
            if (lowX >= highX || lowZ >= highZ) return true;
            if (isOcean != null && touchesOcean(lowX, highX, lowY, highY, lowZ, highZ)) return false;
            if (lowY >= highY) return true;
            int lava = Blocks.FLUID_LAVA_STILL.id();
            double[] dzSq = this.dzSquares;
            for (int z = lowZ; z < highZ; z++) {
                double dz = ((double) (z + blockZ) + 0.5 - centreZ) / width;
                dzSq[z] = dz * dz;
            }
            boolean[] isSurface = BlockTraits.IS_SURFACE, isCarved = BlockTraits.IS_CARVED;
            for (int x = lowX; x < highX; x++) {
                double dx = ((double) (x + blockX) + 0.5 - centreX) / width;
                double dx2 = dx * dx;
                if (dx2 >= 1.0) continue;
                for (int z = lowZ; z < highZ; z++) {
                    double dz2 = dzSq[z];
                    if (dx2 + dz2 >= 1.0) continue;
                    boolean surface = false;
                    int xz = z << 4 | x;
                    int cachedSection = -1;
                    short[] secBlocks = null;
                    for (int y = highY - 1; y >= lowY; y--) {
                        double dy = ((double) y + 0.5 - centreY) / height;
                        // Keep exact (dx2 + dy*dy) + dz2 rounding order as in BTA.
                        if (!(dy > -0.7) || !((dx2 + dy * dy) + dz2 < 1.0)) continue;
                        // Not a mistake here: BTA tests one block and carves the one above it.
                        int targetY = y + 1;
                        int id;
                        if ((targetY & ~255) != 0) {
                            id = 0;
                        } else {
                            int sec = targetY >> 4;
                            if (sec != cachedSection) {
                                cachedSection = sec;
                                secBlocks = blocks[sec];
                            }
                            id = secBlocks == null ? 0 : secBlocks[(targetY & 15) << 8 | xz] & BlockCells.ID_MASK;
                        }
                        if (isSurface[id]) surface = true;
                        if (!isCarved[id]) continue;
                        if (y < LAVA_BELOW) {
                            setInSection(targetY, xz, lava);
                            if (cachedSection == targetY >> 4) secBlocks = blocks[cachedSection];
                        } else {
                            if (secBlocks != null && (targetY & ~255) == 0) {
                                int cell = (targetY & 15) << 8 | xz;
                                if (secBlocks[cell] != 0) {
                                    secBlocks[cell] = 0;
                                    counts[cachedSection]--;
                                }
                            }
                            if (surface) coverFloor(x, y, z);
                        }
                    }
                }
            }
            return true;
        }

        private void setInSection(int y, int xz, int id) {
            if ((y & ~255) != 0) return;
            int section = y >> 4, cell = (y & 15) << 8 | xz;
            short[] ids = blocks[section];
            if (ids == null) {
                if (id == 0) return;
                ids = blocks[section] = ChunkMemoryPool.takeBlocks(true);
            }
            if (id == 0 && ids[cell] != 0) counts[section]--;
            else if (id != 0 && ids[cell] == 0) counts[section]++;
            ids[cell] = (short) id;
            if (isOcean != null && isOcean[id & BlockCells.ID_MASK]) ocean[section] = HAS_OCEAN;
        }

        /** Where a cave has cut through the grass, puts grass on the floor of the cave. */
        private void coverFloor(int x, int y, int z) {
            Biome biome;
            if (y < 0 || y > 255) biome = world.getBlockBiome(x, y, z);
            else {
                int cell = y << 8 | z << 4 | x;
                biome = biomes[cell];
                if (biome == null) biomes[cell] = biome = world.getBlockBiome(x, y, z);
            }
            var surface = biome.getSurfaceProperties();
            if (block(x, y, z) == surface.getFillerBlock().id())
                set(x, y, z, surface.getTopBlock().id());
        }

        /** Whether there is ocean on one of the six faces of this box. BTA does not look inside it. */
        private boolean touchesOcean(int lowX, int highX, int lowY, int highY, int lowZ, int highZ) {
            int lowest = Math.max(lowY - 1, Math.max(minY, 0));
            int highest = Math.min(highY + 1, Math.min(maxY, 256) - 1);
            boolean mayTouch = isOcean[0]; // air, which hasOcean cannot find in a section without an array
            for (int section = lowest >> 4; !mayTouch && section <= highest >> 4; section++)
                mayTouch = hasOcean(section);
            if (!mayTouch) return false;
            boolean[] oceanIds = isOcean;
            for (int x = lowX; x < highX; x++)
                for (int z = lowZ; z < highZ; z++) {
                    boolean isOnSideFace = x == lowX || x == highX - 1 || z == lowZ || z == highZ - 1;
                    for (int y = highY + 1; y >= lowY - 1; y--) {
                        if (y >= minY && y < maxY && oceanIds[block(x, y, z) & BlockCells.ID_MASK]) return true;
                        // Skips the inside: from the top face straight to the bottom one.
                        if (y != lowY - 1 && !isOnSideFace) y = lowY;
                    }
                }
            return false;
        }

        private boolean hasOcean(int section) {
            if (ocean[section] == UNKNOWN) ocean[section] = findOcean(blocks[section]) ? HAS_OCEAN : DRY;
            return ocean[section] == HAS_OCEAN;
        }

        private boolean findOcean(short[] section) {
            boolean[] oceanIds = isOcean;
            if (section != null) for (short id : section) if (oceanIds[id & BlockCells.ID_MASK]) return true;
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
            // In some world types the ocean is lava, and carving low caves adds more of it.
            if (isOcean != null && isOcean[id & BlockCells.ID_MASK]) ocean[section] = HAS_OCEAN;
        }
    }
}
