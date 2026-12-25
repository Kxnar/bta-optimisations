package bench;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;

/** Writes the blocks and light of all loaded columns to a file, to compare the worlds of two clients. */
final class WorldDump {
    private WorldDump() {}

    private static final class FastGzip extends GZIPOutputStream {
        FastGzip(OutputStream to) throws IOException {
            super(to, 1 << 16);
            def.setLevel(Deflater.BEST_SPEED);
        }
    }

    static void write(String file) throws Exception {
        var columns = List.copyOf(WorldInView.columns().values());
        try (var out =
                new DataOutputStream(new BufferedOutputStream(new FastGzip(new FileOutputStream(file)), 1 << 16))) {
            for (var column : columns) write(column, out);
        }
        System.out.println("BENCH dumped columns=" + columns.size());
    }

    private static void write(Chunk column, DataOutputStream out) throws IOException {
        out.writeInt(column.pos.x);
        out.writeInt(column.pos.z);
        out.writeByte(column.isTerrainPopulated ? 1 : 0);
        for (int i = 0; i < 256; i++) out.writeShort(column.heightMap[i]);
        out.writeInt(column.tileEntityMap.size());
        for (int i = 0; i < 16; i++) write(column.getSection(i), out);
    }

    /** The high and the low bytes of the blocks, their data and their light, and then whether there is any light. */
    private static void write(ChunkSection section, DataOutputStream out) throws IOException {
        byte[] page = new byte[4 * 4096];
        if (section.blocks != null)
            for (int i = 0; i < 4096; i++) {
                page[i] = (byte) (section.blocks[i] >> 8 & 63);
                page[4096 + i] = (byte) section.blocks[i];
            }
        if (section.data != null && section.data.data != null)
            System.arraycopy(section.data.data, 0, page, 2 * 4096, 4096);
        if (section.lightData != null) System.arraycopy(section.lightData, 0, page, 3 * 4096, 4096);
        out.write(page);
        out.write(section.lightData == null ? 0 : 1);
    }
}
