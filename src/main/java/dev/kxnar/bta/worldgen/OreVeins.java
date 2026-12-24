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
 * Places veins of ore, dirt and gravel like BTA's WorldFeatureOre. The random numbers and the order of writes are
 * BTA's. A vein is a row of balls along a line. This writes most blocks straight into the array of their section,
 * because veins are the larger part of all decoration. Each {@link WorkerWorld} has one of these.
 */
public final class OreVeins {
    /** What BTA replaces if a vein does not say what it becomes in which stone. */
    private static final int STONE = Blocks.STONE.id(),
            NETHERRACK = Blocks.COBBLE_NETHERRACK.id(),
            BASALT = Blocks.BASALT.id(),
            LIMESTONE = Blocks.LIMESTONE.id(),
            GRANITE = Blocks.GRANITE.id();

    private final WorkerWorld world;
    /** See {@link ChunkPipeline#oreVariants}. Kept here as well, so that workers do not wait for each other. */
    private final Map<Int2IntArrayMap, short[]> variantTables = new IdentityHashMap<>();
    /** Squared distances from the centre of a ball along z. */
    private double[] squaresZ = new double[32];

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

        // BTA places as many veins above the ground as in it.
        int reach = (int) Math.ceil(length * 0.1875 + 0.5);
        int lowest = (int) Math.min(fromY, toY) - length / 16 - 2,
                highest = (int) Math.max(fromY, toY) + length / 16 + 2;
        if (isAir(x, z, reach, lowest, highest)) {
            for (int i = 0; i <= length; i++) random.nextDouble();
            return;
        }

        short[] table = variants == null ? null : variantTables.computeIfAbsent(variants, world.pipeline::oreVariants);
        for (int i = 0; i <= length; i++) {
            double centreX = fromX + (toX - fromX) * (double) i / (double) length;
            double centreY = fromY + (toY - fromY) * (double) i / (double) length;
            double centreZ = fromZ + (toZ - fromZ) * (double) i / (double) length;
            double spread = random.nextDouble() * (double) length / 16.0;
            double size = (double) (MathHelper.sin((float) i * (float) Math.PI / (float) length) + 1.0f) * spread + 1.0;
            placeBall(centreX, centreY, centreZ, size / 2.0, ore, table);
        }
    }

    /** Whether no section that a vein could reach has any blocks. */
    private boolean isAir(int x, int z, int reach, int lowest, int highest) {
        for (int chunkZ = z - reach >> 4; chunkZ <= z + reach >> 4; chunkZ++)
            for (int chunkX = x - reach >> 4; chunkX <= x + reach >> 4; chunkX++) {
                // Anything further away gets a copy when a vein touches it.
                Chunk chunk = world.chunks.held(chunkX, chunkZ);
                if (chunk == null) return false;
                for (int i = Math.max(0, lowest >> 4); i <= Math.min(15, highest >> 4); i++)
                    if (chunk.getSection(i).blocks != null) return false;
            }
        return true;
    }

    private void placeBall(double centreX, double centreY, double centreZ, double radius, int ore, short[] table) {
        int lowX = MathHelper.floor(centreX - radius), highX = MathHelper.floor(centreX + radius);
        int lowY = MathHelper.floor(centreY - radius), highY = MathHelper.floor(centreY + radius);
        int lowZ = MathHelper.floor(centreZ - radius), highZ = MathHelper.floor(centreZ + radius);
        if (highZ - lowZ >= squaresZ.length) squaresZ = new double[highZ - lowZ + 16];
        double[] squaresZ = this.squaresZ;
        for (int z = lowZ; z <= highZ; z++) {
            double dz = ((double) z + 0.5 - centreZ) / radius;
            squaresZ[z - lowZ] = dz * dz;
        }
        for (int x = lowX; x <= highX; x++) {
            double dx = ((double) x + 0.5 - centreX) / radius;
            if (dx * dx >= 1.0) continue;
            for (int y = lowY; y <= highY; y++) {
                double dy = ((double) y + 0.5 - centreY) / radius, squareXY = dx * dx + dy * dy;
                if (squareXY >= 1.0 || (y & ~255) != 0) continue;
                // One block after the other along z, so most of them are in the same section.
                Chunk chunk = null;
                ChunkSection section = null;
                int chunkZ = 0;
                for (int z = lowZ; z <= highZ; z++) {
                    if (squareXY + squaresZ[z - lowZ] >= 1.0) continue;
                    if (chunk == null || z >> 4 != chunkZ) {
                        chunkZ = z >> 4;
                        chunk = world.chunks.column(x >> 4, chunkZ);
                        section = chunk.getSection(y >> 4);
                    }
                    if (section.blocks != null) replace(chunk, section, x, y, z, ore, table);
                }
            }
        }
    }

    private void replace(Chunk chunk, ChunkSection section, int x, int y, int z, int ore, short[] table) {
        int cell = BlockCells.index(x, y, z), id = section.blocks[cell] & BlockCells.ID_MASK;
        if (id == 0) return;
        if (table != null) {
            ore = table[id];
            if (ore < 0) return;
        } else if (id != STONE && id != NETHERRACK && id != BASALT && id != LIMESTONE && id != GRANITE) return;
        if (!BlockTraits.IS_SWAPPABLE[id] || !BlockTraits.IS_SWAPPABLE[ore] || !world.chunks.isWritable(chunk)) {
            world.setBlockType(new TilePos(x, y, z), Blocks.blocksList[ore]);
            return;
        }
        // The rest is what setBlockType does for such blocks.
        world.beforePlainChange(chunk, x, y, z);
        section.blocks[cell] = (short) ore;
        if (section.data != null) section.data.data[cell] = 0;
        chunk.isModified = true;
        ChunkHooks.of(chunk).btaopt$countEdit();
        if (BlockTraits.REACTS_TO_PLACING[ore] && !world.staysUp(chunk, x, y, z, ore))
            Blocks.blocksList[ore].onPlacedByWorld(world, new TilePos(x, y, z));
    }
}
