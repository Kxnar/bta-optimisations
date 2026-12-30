package dev.kxnar.bta.worldgen;

import dev.kxnar.bta.world.BlockCells;
import dev.kxnar.bta.world.ChunkHooks;
import it.unimi.dsi.fastutil.ints.Int2IntArrayMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Random;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.util.helper.MathHelper;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.pos.TilePosc;

/**
 * Places veins of ore, dirt and gravel exactly like BTA's WorldFeatureOre. A vein is a row of balls along a line.
 *
 * <p>Veins take up most of the time for decoration, so this writes blocks straight into the array of their section where
 * that is allowed. Each {@link WorkerWorld} has one of these.
 */
public final class OreVeins {
    /** A vein without variants replaces these. */
    private static final int STONE = Blocks.STONE.id(),
            NETHERRACK = Blocks.COBBLE_NETHERRACK.id(),
            BASALT = Blocks.BASALT.id(),
            LIMESTONE = Blocks.LIMESTONE.id(),
            GRANITE = Blocks.GRANITE.id();

    private static final boolean[] DEFAULT_REPLACEABLE = new boolean[BlockCells.ID_COUNT];

    static {
        DEFAULT_REPLACEABLE[STONE] = true;
        DEFAULT_REPLACEABLE[NETHERRACK] = true;
        DEFAULT_REPLACEABLE[BASALT] = true;
        DEFAULT_REPLACEABLE[LIMESTONE] = true;
        DEFAULT_REPLACEABLE[GRANITE] = true;
    }

    private final WorkerWorld world;
    /** See {@link ChunkPipeline#oreVariants}. Kept here as well, so that workers do not wait for each other. */
    private final Map<Int2IntArrayMap, short[]> variantTables = new IdentityHashMap<>();
    /** Scratch of {@link #placeBall}: the squared distance from the centre along y and z. */
    private double[] squaresY = new double[32], squaresZ = new double[32];

    OreVeins(WorkerWorld world) {
        this.world = world;
    }

    /**
     * @param length how many balls there are, less one
     * @param variants what the ore becomes in each stone, or null if it is the same in all
     */
    public void place(Random random, TilePosc pos, int ore, int length, Int2IntArrayMap variants) {
        float angle = random.nextFloat() * (float) Math.PI;
        int x = pos.x() + 8, y = pos.y(), z = pos.z() + 8;
        double fromX = (float) x + MathHelper.sin(angle) * (float) length / 8.0f;
        double toX = (float) x - MathHelper.sin(angle) * (float) length / 8.0f;
        double fromZ = (float) z + MathHelper.cos(angle) * (float) length / 8.0f;
        double toZ = (float) z - MathHelper.cos(angle) * (float) length / 8.0f;
        double fromY = y + random.nextInt(3) + 2, toY = y - random.nextInt(3) + 2;

        // Many veins are up in the air, where they do nothing but use up random numbers.
        int reach = (int) Math.ceil(length * 0.1875 + 0.5);
        int lowest = (int) Math.min(fromY, toY) - length / 16 - 2,
                highest = (int) Math.max(fromY, toY) + length / 16 + 2;
        if (isAir(x, z, reach, lowest, highest)) {
            for (int i = 0; i <= length; i++) random.nextDouble();
            return;
        }

        short[] table = null;
        if (variants != null) {
            table = variantTables.get(variants);
            if (table == null) {
                table = world.pipeline.oreVariants(variants);
                variantTables.put(variants, table);
            }
        }
        double dxStep = toX - fromX, dyStep = toY - fromY, dzStep = toZ - fromZ;
        boolean unlitEnabled = world.unlitLavaEnabled();
        for (int i = 0; i <= length; i++) {
            double centreX = fromX + dxStep * (double) i / (double) length;
            double centreY = fromY + dyStep * (double) i / (double) length;
            double centreZ = fromZ + dzStep * (double) i / (double) length;
            double spread = random.nextDouble() * (double) length / 16.0;
            double size = (double) (MathHelper.sin((float) i * (float) Math.PI / (float) length) + 1.0f) * spread + 1.0;
            placeBall(centreX, centreY, centreZ, size / 2.0, ore, table, unlitEnabled);
        }
    }

    /** Whether no section that a vein could reach has any blocks. */
    private boolean isAir(int x, int z, int reach, int lowest, int highest) {
        int minSec = Math.max(0, lowest >> 4), maxSec = Math.min(15, highest >> 4);
        if (minSec > maxSec) return true;
        // Fast check on the centre column's lowest section: almost all underground veins hit stone immediately.
        Chunk centre = world.chunks.held(x >> 4, z >> 4);
        if (centre == null || centre.getSection(minSec).blocks != null) return false;
        int minChunkX = x - reach >> 4, maxChunkX = x + reach >> 4;
        int minChunkZ = z - reach >> 4, maxChunkZ = z + reach >> 4;
        for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++)
            for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
                Chunk chunk = world.chunks.held(chunkX, chunkZ);
                if (chunk == null) return false; // unknown
                for (int i = minSec; i <= maxSec; i++) if (chunk.getSection(i).blocks != null) return false;
            }
        return true;
    }

    private void placeBall(
            double centreX,
            double centreY,
            double centreZ,
            double radius,
            int ore,
            short[] variants,
            boolean unlitEnabled) {
        int lowX = MathHelper.floor(centreX - radius), highX = MathHelper.floor(centreX + radius);
        int lowY = Math.max(0, MathHelper.floor(centreY - radius));
        int highY = Math.min(255, MathHelper.floor(centreY + radius));
        if (lowY > highY) return;
        int lowZ = MathHelper.floor(centreZ - radius), highZ = MathHelper.floor(centreZ + radius);
        int lenY = highY - lowY + 1, lenZ = highZ - lowZ + 1;
        if (lenY > squaresY.length) squaresY = new double[lenY + 16];
        if (lenZ > squaresZ.length) squaresZ = new double[lenZ + 16];
        double[] sqY = this.squaresY, sqZ = this.squaresZ;
        for (int y = lowY; y <= highY; y++) {
            double dy = ((double) y + 0.5 - centreY) / radius;
            sqY[y - lowY] = dy * dy;
        }
        for (int z = lowZ; z <= highZ; z++) {
            double dz = ((double) z + 0.5 - centreZ) / radius;
            sqZ[z - lowZ] = dz * dz;
        }

        // Reuse chunk and section references across x/y/z because most balls lie inside a single section.
        Chunk chunk = null;
        ChunkSection section = null;
        int cachedCX = Integer.MIN_VALUE, cachedCZ = Integer.MIN_VALUE, cachedSY = Integer.MIN_VALUE;
        for (int x = lowX; x <= highX; x++) {
            double dx = ((double) x + 0.5 - centreX) / radius;
            double dx2 = dx * dx;
            if (dx2 >= 1.0) continue;
            int cx = x >> 4;
            for (int y = lowY; y <= highY; y++) {
                double squareXY = dx2 + sqY[y - lowY];
                if (squareXY >= 1.0) continue;
                int sy = y >> 4;
                for (int z = lowZ; z <= highZ; z++) {
                    if (squareXY + sqZ[z - lowZ] >= 1.0) continue;
                    int cz = z >> 4;
                    if (chunk == null || cx != cachedCX || cz != cachedCZ) {
                        cachedCX = cx;
                        cachedCZ = cz;
                        cachedSY = sy;
                        chunk = world.chunks.column(cx, cz);
                        section = chunk.getSection(sy);
                    } else if (sy != cachedSY) {
                        cachedSY = sy;
                        section = chunk.getSection(sy);
                    }
                    if (section.blocks != null) replace(chunk, section, x, y, z, ore, variants, unlitEnabled);
                }
            }
        }
    }

    private void replace(
            Chunk chunk, ChunkSection section, int x, int y, int z, int ore, short[] variants, boolean unlitEnabled) {
        int cell = BlockCells.index(x, y, z), id = section.blocks[cell] & BlockCells.ID_MASK;
        if (id == 0) return;
        if (variants != null) {
            ore = variants[id];
            if (ore < 0) return;
        } else if (!DEFAULT_REPLACEABLE[id]) return;
        if (!BlockTraits.IS_SWAPPABLE[id] || !BlockTraits.IS_SWAPPABLE[ore] || !world.chunks.isWritable(chunk)) {
            world.setBlockType(new TilePos(x, y, z), Blocks.blocksList[ore]);
            return;
        }
        // What setBlockType would do for a swappable block.
        if (unlitEnabled) world.beforePlainChange(chunk, x, y, z);
        section.blocks[cell] = (short) ore;
        if (section.data != null) section.data.data[cell] = 0;
        chunk.isModified = true;
        ChunkHooks.of(chunk).btaopt$countEdit();
        if (BlockTraits.REACTS_TO_PLACING[ore] && !world.staysUp(chunk, x, y, z, ore))
            Blocks.blocksList[ore].onPlacedByWorld(world, new TilePos(x, y, z));
    }
}
