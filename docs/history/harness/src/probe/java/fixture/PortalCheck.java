package fixture;

import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.entity.EntityItem;
import net.minecraft.core.util.helper.DyeColor;
import net.minecraft.core.world.Dimension;
import net.minecraft.core.world.PortalHandler;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.data.ChunkUnsignedByteArray;

final class PortalCheck {
    private record Original(short[] blocks, ChunkUnsignedByteArray data) {}

    private final Map<ChunkSection, Original> saved = new IdentityHashMap<>();
    private final PortalHandler handler = new PortalHandler();
    private final World world;
    private final EntityItem entity;

    private PortalCheck(World world) {
        this.world = world;
        entity = new EntityItem(world);
    }

    private void column(int x, int y, int z, int id, DyeColor color) {
        for (int i = y; i < y + 3; ++i) {
            var section = world.getChunkFromBlockCoords(x, z).getSection(i >> 4);
            if (!saved.containsKey(section)) {
                saved.put(section, new Original(section.blocks, section.data));
                section.blocks = section.blocks == null ? new short[4096] : section.blocks.clone();
                section.data = null;
            }
            section.blocks[((i & 15) << 8) | ((z & 15) << 4) | (x & 15)] = (short) (0xc000 | id);
            section.setData(x & 15, i & 15, z & 15, 8 | color.blockMeta << 4);
        }
    }

    private boolean find(int n) {
        DyeColor color = switch (n) {
            case 1, 2 -> DyeColor.BLUE;
            case 3 -> DyeColor.RED;
            case 4 -> DyeColor.GREEN;
            default -> null;
        };
        entity.moveTo(0.5, n == 2 ? 201.0 : 62.0, 0.5, 41, 27);
        entity.xd = 0.125;
        entity.yd = -0.25;
        entity.zd = 0.5;
        Dimension from = n == 5 ? Dimension.NETHER : Dimension.OVERWORLD;
        Dimension to = n == 5 ? Dimension.OVERWORLD : n == 6 ? Dimension.DRIFT : Dimension.NETHER;
        return handler.attemptToTeleportToClosestPortal(world, entity, color, from, to);
    }

    static void verify(Minecraft minecraft, boolean timed) throws Exception {
        var probe = new PortalCheck(minecraft.currentWorld);
        var data = new Checks();
        try {
            int id = Blocks.PORTAL_NETHER.id();
            probe.column(-3, 79, 0, id, DyeColor.BLUE);
            probe.column(-3, 155, 0, id, DyeColor.BLUE);
            probe.column(3, 79, 0, id, DyeColor.RED);
            probe.column(4, 79, 0, id, DyeColor.RED);
            probe.column(0, 95, -17, Blocks.PORTAL_DRIFT.id(), DyeColor.RED);
            for (int n = 0; n < 7; ++n) {
                boolean found = probe.find(n);
                if (found != (n != 4)) throw new AssertionError("portal case " + n);
                var e = probe.entity;
                if (n == 0 && e.x > 0 || n == 3 && e.x < 0) throw new AssertionError("portal tie or filter");
                data.data.writeBoolean(found);
                for (double value : new double[] {e.x, e.y, e.z, e.xd, e.yd, e.zd, e.xRot, e.yRot})
                    data.data.writeLong(Double.doubleToRawLongBits(value));
            }
            data.report("portals-7");
            if (timed) {
                for (int pass = 0; pass < 4; pass++) {
                    long start = System.nanoTime();
                    int successes = 0;
                    for (int i = 0; i < 28; i++) if (probe.find(i % 7)) successes++;
                    long time = System.nanoTime() - start;
                    if (successes != 24) throw new AssertionError("portal trial");
                    System.out.println("PORTALS " + pass + " " + time);
                }
            }
        } finally {
            probe.saved.forEach((section, original) -> {
                section.blocks = original.blocks();
                section.data = original.data();
            });
        }
    }
}
