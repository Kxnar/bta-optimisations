package fixture;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Random;
import net.minecraft.client.Minecraft;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.data.ChunkUnsignedByteArray;

/** Drive the real client section packet codec, independently of transport. */
final class PacketTrial {
    private static ChunkSection make(Chunk chunk, int mask, int seed) {
        var s = new ChunkSection(chunk, 7);
        var rng = new Random(seed);
        if ((mask & 1) != 0) {
            s.blocks = new short[4096];
            for (int j = 0; j < 4096; j++) s.blocks[j] = (short) rng.nextInt();
        }
        if ((mask & 2) != 0) {
            s.data = new ChunkUnsignedByteArray(16, 16, 16);
            rng.nextBytes(s.data.data);
        }
        if ((mask & 4) != 0) rng.nextBytes(s.lightData = new byte[4096]);
        rng.nextBytes(s.biome);
        return s;
    }

    static void run(Minecraft mc, boolean timed) throws Exception {
        Chunk chunk = mc.currentWorld.getChunkFromChunkCoords(0, 0);
        byte[] packet = new byte[16920];
        if (!timed) {
            var trace = new Checks();
            for (int i = 0; i < 256; i++) {
                var from = make(chunk, i & 7, i);
                var into = make(chunk, (i >> 3) & 7, i + 991);
                int x = i < 128 ? 0 : i & 7;
                int y = i < 128 ? 0 : i >> 3 & 7;
                int z = i < 128 ? 0 : i >> 5 & 3;
                int offset = i % 19;
                Arrays.fill(packet, (byte) -7);
                int end = from.getChunkSectionData(packet, x, y, z, 16, 16, 16, offset);
                trace.data.writeInt(end);
                trace.data.write(packet);
                if (into.setChunkSectionData(packet, x, y, z, 16, 16, 16, offset) != end)
                    throw new AssertionError("partial packet length");
                end = into.getChunkSectionData(packet, 0, 0, 0, 16, 16, 16, offset);
                trace.data.writeInt(end);
                trace.data.write(packet);
            }
            trace.report("packets-256");
            return;
        }
        var bank = new ChunkSection[16];
        for (int i = 0; i < 16; i++) bank[i] = make(chunk, 7, i);
        var dest = make(chunk, 7, 121);
        var bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        for (int pass = 0; pass < 4; pass++) {
            var md = MessageDigest.getInstance("SHA-256");
            long allocated = bean.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            for (int i = 0; i < 8192; i++) {
                int offset = i & 15;
                int end = bank[offset].getChunkSectionData(packet, 0, 0, 0, 16, 16, 16, offset);
                if (dest.setChunkSectionData(packet, 0, 0, 0, 16, 16, 16, offset) != end)
                    throw new AssertionError("section length");
                md.update((byte) dest.blocks[i & 4095]);
                md.update(dest.lightData[i & 4095]);
                md.update(dest.data.data[i & 4095]);
                md.update(dest.biome[i & 511]);
            }
            long elapsed = System.nanoTime() - start;
            long bytes = bean.getCurrentThreadAllocatedBytes() - allocated;
            System.out.println("PACKETS " + pass + " " + elapsed + " "
                    + HexFormat.of().formatHex(md.digest()) + " allocated=" + bytes);
        }
    }
}
