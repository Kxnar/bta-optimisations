package dev.kxnar.bta.world;

import dev.kxnar.bta.lighting.SharedLightPages;
import java.nio.ByteBuffer;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.data.ChunkUnsignedByteArray;

/** Whole 16-cube packets only. On a miss the caller runs the untouched row codec. */
public final class SectionPacketCodec {
    private SectionPacketCodec() {}

    private static boolean standard(ChunkSection section, byte[] packet, int offset) {
        return section.getClass() == ChunkSection.class
                && packet != null
                && offset >= 0
                && offset <= packet.length - 4
                && (section.blocks == null || section.blocks.length == 4096)
                && (section.data == null
                        || section.data.getClass() == ChunkUnsignedByteArray.class
                                && (section.data.data == null
                                        || section.data.data.length == 4096 && section.data.data != packet))
                && (section.lightData == null || section.lightData.length == 4096 && section.lightData != packet)
                && section.biome != null
                && section.biome.length == 512
                && section.biome != packet;
    }

    public static int read(ChunkSection section, byte[] packet, int start) {
        if (!standard(section, packet, start)) return -1;
        // Check all boundaries first. The ordinary reader can partially mutate
        // a destination on malformed input and must receive the original state.
        int end = start;
        for (int i = 0; i < 4; i++) {
            if (end >= packet.length) return -1;
            if (packet[end++] == 1) {
                int length = i == 0 ? 8192 : i == 3 ? 512 : 4096;
                if (packet.length - end < length) return -1;
                end += length;
            }
        }
        int p = start;
        if (packet[p++] == 1) {
            if (section.blocks == null) section.blocks = new short[4096];
            ByteBuffer.wrap(packet, p, 8192).asShortBuffer().get(section.blocks);
            p += 8192;
        }
        if (packet[p++] == 1) {
            if (section.data == null || section.data.data == null)
                section.data = new ChunkUnsignedByteArray(16, 16, 16);
            System.arraycopy(packet, p, section.data.data, 0, 4096);
            p += 4096;
        }
        if (packet[p++] == 1) {
            SharedLightPages.unshare(section);
            if (section.lightData == null) section.lightData = new byte[4096];
            System.arraycopy(packet, p, section.lightData, 0, 4096);
            p += 4096;
        }
        if (packet[p++] == 1) System.arraycopy(packet, p, section.biome, 0, 512);
        return end;
    }

    public static int write(ChunkSection section, byte[] packet, int start) {
        if (!standard(section, packet, start)) return -1;
        boolean metadata = section.data != null && section.data.isValid();
        int length = 516
                + (section.blocks == null ? 0 : 8192)
                + (metadata ? 4096 : 0)
                + (section.lightData == null ? 0 : 4096);
        if (packet.length - start < length) return -1;
        int p = start;
        packet[p++] = (byte) (section.blocks == null ? 0 : 1);
        if (section.blocks != null) {
            ByteBuffer.wrap(packet, p, 8192).asShortBuffer().put(section.blocks);
            p += 8192;
        }
        packet[p++] = (byte) (metadata ? 1 : 0);
        if (metadata) {
            System.arraycopy(section.data.data, 0, packet, p, 4096);
            p += 4096;
        }
        packet[p++] = (byte) (section.lightData == null ? 0 : 1);
        if (section.lightData != null) {
            System.arraycopy(section.lightData, 0, packet, p, 4096);
            p += 4096;
        }
        packet[p++] = 1;
        System.arraycopy(section.biome, 0, packet, p, 512);
        return p + 512;
    }
}
