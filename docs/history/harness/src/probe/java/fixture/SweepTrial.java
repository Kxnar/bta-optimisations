package fixture;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import net.minecraft.client.Minecraft;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.entity.EntityItem;
import net.minecraft.core.entity.vehicle.EntityBoat;
import net.minecraft.core.entity.vehicle.EntityMinecart;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.data.ChunkUnsignedByteArray;
import org.joml.primitives.AABBd;

final class SweepTrial {
    private record Restore(ChunkSection part, short[] blocks, ChunkUnsignedByteArray data) {
        void restore() {
            part.blocks = blocks;
            part.data = data;
        }
    }

    private static final class Witness extends EntityItem {
        long visits;
        int count;

        Witness(Minecraft minecraft) {
            super(minecraft.currentWorld);
        }

        @Override
        public boolean collidesWithBlock(Block<?> block, int data) {
            visits = visits * 31 + block.id() * 256L + data;
            ++count;
            return (data & 7) != 4 && super.collidesWithBlock(block, data);
        }
    }

    static void run(Minecraft minecraft, boolean timing) throws Exception {
        var w = minecraft.currentWorld;
        List<Restore> saved = new ArrayList<>();
        var rng = new Random(1298723);
        int[] palette = {
            Blocks.STONE.id(),
            Blocks.BASALT.id(),
            Blocks.SLAB_COBBLE_STONE.id(),
            Blocks.FENCE_PLANKS_OAK.id(),
            Blocks.DIRT.id(),
            Blocks.GLASS.id(),
            Blocks.AIR.id()
        };
        var item = new Witness(minecraft);
        var cart = new EntityMinecart(w, -8, 181.5, .8, 0);
        var boat = new EntityBoat(w, -8, 181.5, -.9);
        var home = w.getChunkFromChunkCoords(-1, 0).getSection(11);
        var near = w.getChunkFromChunkCoords(-1, -1).getSection(11);
        home.addEntity(cart);
        near.addEntity(boat);
        try {
            for (int cx = -2; cx <= 1; cx++)
                for (int cz = -2; cz <= 1; cz++) {
                    var part = w.getChunkFromChunkCoords(cx, cz).getSection(11);
                    saved.add(new Restore(part, part.blocks, part.data));
                    part.blocks = new short[4096];
                    part.data = new ChunkUnsignedByteArray(16, 16, 16);
                    for (int i = 0; i < 256; ++i) {
                        int pos = 4 * 256 + i;
                        int id = palette[rng.nextInt(palette.length)];
                        part.blocks[pos] = (short) (id | (rng.nextInt(4) << 14));
                        part.data.data[pos] = (byte) rng.nextInt(id == Blocks.SLAB_COBBLE_STONE.id() ? 2 : 256);
                    }
                }
            var boxes = new AABBd[1024];
            for (int i = 0; i < boxes.length; i++) {
                double x = rng.nextInt(37) - 18, y = 180.5 + rng.nextDouble(), z = rng.nextInt(37) - 18;
                if (i % 7 == 0) x = Math.nextDown(x);
                if (i % 11 == 0) z = Math.nextUp(z);
                boxes[i] = new AABBd(x, y, z, x + .625, y + 1.75, z + .5);
            }
            boxes[0] = new AABBd(-9, 181, -1, -7, 182, 1);
            boxes[1] = new AABBd(-16.5, 255, -.5, -15.25, 258, 1.25);
            boxes[2] = new AABBd(-1, -4, -1, 1, -1, 1);
            boxes[3] = new AABBd(1600, 96, -4, 1601, 98, -3);
            var digest = MessageDigest.getInstance("SHA-256");
            var trace = new Checks();
            for (int pass = 0; pass < (timing ? 4 : 1); pass++) {
                long hash = 1;
                item.visits = 0;
                item.count = 0;
                long start = System.nanoTime();
                for (int i = 0; i < (timing ? 65536 : 4096); i++) {
                    var hits = w.getCubes(item, boxes[i & 1023]);
                    hash = 31 * hash + hits.size();
                    if (!timing) trace.data.writeInt(hits.size());
                    for (int k = 0; k < hits.size(); k++) {
                        var b = hits.get(k);
                        hash = 31 * hash + Double.doubleToRawLongBits(b.maxY());
                        if (!timing) {
                            trace.data.writeDouble(b.minX());
                            trace.data.writeDouble(b.minY());
                            trace.data.writeDouble(b.minZ());
                            trace.data.writeDouble(b.maxX());
                            trace.data.writeDouble(b.maxY());
                            trace.data.writeDouble(b.maxZ());
                        }
                    }
                }
                long elapsed = System.nanoTime() - start;
                if (item.count == 0) throw new AssertionError("block filters missing");
                if (timing) {
                    byte[] key = ByteBuffer.allocate(20)
                            .putLong(hash)
                            .putLong(item.visits)
                            .putInt(item.count)
                            .array();
                    System.out.println("SWEEPS " + pass + " " + elapsed + " "
                            + HexFormat.of().formatHex(digest.digest(key)));
                } else {
                    trace.data.writeLong(item.visits);
                    trace.data.writeInt(item.count);
                    trace.report("sweeps-4096");
                }
            }
        } finally {
            for (var record : saved) record.restore();
            home.removeEntity(cart);
            near.removeEntity(boat);
        }
    }
}
