package fixture;

import net.minecraft.client.Minecraft;
import net.minecraft.client.world.WorldEmpty;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.DisplayChunk;
import net.minecraft.core.world.pos.TilePos;

/** Compare primitive reads and the viewer's real display block with the unpatched process. */
final class WorldReadCheck {
    private static final int[] EDGES = {
        Integer.MIN_VALUE,
        -32000001,
        -32000000,
        -31999999,
        -17,
        -16,
        -1,
        0,
        1,
        15,
        16,
        17,
        255,
        256,
        31999999,
        32000000,
        32000001,
        Integer.MAX_VALUE
    };

    private static void sample(Checks checks, World world) throws Exception {
        for (int x : EDGES)
            for (int y : EDGES)
                for (int z : EDGES) {
                    var pos = new TilePos(x, y, z);
                    var block = world.getBlockType(pos);
                    int id = world.getBlockId(x, y, z);
                    int meta = world.getBlockMetadata(x, y, z);
                    if (id != block.id()
                            || block != world.getBlock(x, y, z)
                            || meta != world.getBlockData(pos)
                            || world.getBlockMaterial(x, y, z) != block.getMaterial())
                        throw new AssertionError("primitive world read at " + x + "," + y + "," + z);
                    checks.data.writeInt(id);
                    checks.data.writeInt(meta);
                }
    }

    static void run(Minecraft minecraft) throws Exception {
        var checks = new Checks();
        var empty = WorldEmpty.INSTANCE;
        var spawn = empty.getSpawnPoint();
        checks.data.writeInt(spawn.x);
        checks.data.writeInt(spawn.y);
        checks.data.writeInt(spawn.z);
        boolean finding = empty.findingSpawnPoint;
        int old = DisplayChunk.displayBlockId,
                x = DisplayChunk.displayBlockPosX,
                y = DisplayChunk.displayBlockPosY,
                z = DisplayChunk.displayBlockPosZ;
        try {
            DisplayChunk.displayBlockId = Blocks.BASALT.id();
            DisplayChunk.displayBlockPosX = DisplayChunk.displayBlockPosY = DisplayChunk.displayBlockPosZ = 1;
            empty.findingSpawnPoint = true;
            if (empty.getBlockId(1, 1, 1) != Blocks.BASALT.id() || empty.getBlockId(17, 1, 1) != 0)
                throw new AssertionError("viewer chunk selection");
            sample(checks, empty);
        } finally {
            empty.findingSpawnPoint = finding;
            DisplayChunk.displayBlockId = old;
            DisplayChunk.displayBlockPosX = x;
            DisplayChunk.displayBlockPosY = y;
            DisplayChunk.displayBlockPosZ = z;
        }
        sample(checks, minecraft.currentWorld);
        checks.report("worldreads-" + (2 * EDGES.length * EDGES.length * EDGES.length));
    }
}
