package fixture;

import net.minecraft.client.Minecraft;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.Dimension;
import net.minecraft.core.world.pos.ChunkTilePos;
import net.minecraft.core.world.pos.TilePos;

/** Real client dimension lifecycle. Retain a marker away from portal construction. */
final class TransitionCheck {
    static void run(Minecraft minecraft) throws Exception {
        var marker = new TilePos(24, 205, 24);
        if (!minecraft.currentWorld.setBlockTypeNotify(marker, Blocks.BASALT))
            throw new AssertionError("missing marker");
        for (var destination : new Dimension[] {Dimension.NETHER, Dimension.OVERWORLD}) {
            var old = minecraft.currentWorld;
            var worker = (Thread) Scenario.field(old.getChunkProvider(), "genThread");
            minecraft.usePortal(destination.id, null);
            if (old == minecraft.currentWorld
                    || minecraft.currentWorld.dimension != destination
                    || minecraft.thePlayer.world != minecraft.currentWorld)
                throw new AssertionError("bad dimension switch");
            worker.join(3000);
            if (worker.isAlive()) throw new AssertionError("old worker survived transition");
        }
        // Portal search can displace the return point beyond the marker's resident radius.
        var world = minecraft.currentWorld;
        var loader = world.getLevelStorage().getChunkLoader(world.dimension);
        var saved = loader.loadChunk(world, marker.x >> 4, marker.z >> 4);
        System.out.println("DIMENSION return=" + minecraft.thePlayer.x + "," + minecraft.thePlayer.z + " resident="
                + world.isChunkLoaded(marker.x >> 4, marker.z >> 4));
        if (saved == null || saved.getBlockId(new ChunkTilePos(marker)) != Blocks.BASALT.id())
            throw new AssertionError("lost dimension marker in storage");
        if (world.isChunkLoaded(marker.x >> 4, marker.z >> 4) && world.getBlockType(marker) != Blocks.BASALT)
            throw new AssertionError("lost resident marker");
        System.out.println("FIXTURE dimension round trip marker intact");
    }
}
