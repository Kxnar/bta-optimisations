package fixture;

import java.util.ArrayList;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.entity.EntityItem;
import net.minecraft.core.entity.monster.MobCreeper;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.data.ChunkUnsignedByteArray;
import net.minecraft.core.world.pathfinder.Node;
import net.minecraft.core.world.pos.TilePos;

/** Blocked, stepped and tied routes across both sides of negative section boundaries. */
final class PathTrial {
    private record Saved(ChunkSection part, short[] blocks, ChunkUnsignedByteArray metadata) {}

    static void run(Minecraft minecraft, boolean timed) throws Exception {
        var world = minecraft.currentWorld;
        var saved = new ArrayList<Saved>();
        var creeper = new MobCreeper(world);
        var drop = new EntityItem(world);
        try {
            for (int cx = -1; cx <= 0; cx++)
                for (int cz = -1; cz <= 0; cz++) {
                    ChunkSection part = world.getChunkFromChunkCoords(cx, cz).getSection(10);
                    saved.add(new Saved(part, part.blocks, part.data));
                    part.blocks = new short[4096];
                    part.data = new ChunkUnsignedByteArray(16, 16, 16);
                    Arrays.fill(part.blocks, 0, 256, (short) Blocks.STONE.id());
                    for (int x = 0; x < 16; x++)
                        for (int z = 0; z < 16; z++) {
                            int px = cx * 16 + x, pz = cz * 16 + z;
                            int floor = (z << 4) | x;
                            boolean edge = px == -16 || px == 15 || pz == -16 || pz == 15;
                            if (edge || px == 0 && Math.abs(pz) > 1) {
                                for (int dy = 1; dy <= 4; dy++)
                                    part.blocks[dy * 256 + floor] = (short) Blocks.BASALT.id();
                            } else if (px == 0 && pz == 0) {
                                part.blocks[256 + floor] = (short) Blocks.DOOR_PLANKS_OAK_BOTTOM.id();
                                part.blocks[512 + floor] = (short) Blocks.DOOR_PLANKS_OAK_TOP.id();
                            } else if (pz == 5 && px < -3)
                                part.blocks[256 + floor] = (short) Blocks.FLUID_WATER_STILL.id();
                            else if (pz == 6 && px > 5) part.blocks[256 + floor] = (short) Blocks.FLUID_LAVA_STILL.id();
                            else if (px == 4 && pz < 0)
                                part.blocks[256 + floor] = (short) Blocks.TRAPDOOR_PLANKS_OAK.id();
                            else if (px == -4 && pz < 1)
                                part.blocks[256 + floor] = (short) Blocks.SLAB_COBBLE_STONE.id();
                        }
                }
            var door = world.getChunkFromChunkCoords(0, 0).getSection(10);
            var target = new TilePos();
            for (int pass = 0; pass < (timed ? 4 : 1); pass++) {
                var trace = new Checks();
                int paths = 0, steps = 0;
                long start = System.nanoTime();
                for (int i = 0; i < (timed ? 1024 : 128); i++) {
                    Entity entity = (i & 1) == 0 ? creeper : drop;
                    int sign = (i & 2) == 0 ? 1 : -1;
                    entity.moveTo(0.5 - 10 * sign, 161, 0.5 + ((i * 7) % 23) - 11, 0, 0);
                    door.data.set(0, 1, 0, (i >> 2) & 15);
                    door.data.set(0, 2, 0, (i >> 2) & 15);
                    target.set(10 * sign, 161, ((i * 11) % 25) - 12);
                    var path = world.getEntityPathToTilePos(entity, target, (i & 7) == 0 ? 6f : 31f);
                    trace.data.writeInt(path == null ? -1 : path.length);
                    if (path == null) continue;
                    paths++;
                    steps += path.length;
                    for (Node node : (Node[]) Scenario.field(path, "nodes")) {
                        trace.data.writeInt(node.x);
                        trace.data.writeInt(node.y);
                        trace.data.writeInt(node.z);
                    }
                }
                long elapsed = System.nanoTime() - start;
                if (paths < 60 || steps < 500) throw new AssertionError("insufficient paths " + paths + "/" + steps);
                if (timed) System.out.println("PATHS " + pass + " " + elapsed + " " + trace.finish());
                else trace.report("paths-128");
            }
        } finally {
            for (var slot : saved) {
                slot.part.blocks = slot.blocks;
                slot.part.data = slot.metadata;
            }
        }
    }
}
