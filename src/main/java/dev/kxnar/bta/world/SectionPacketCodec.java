package dev.kxnar.bta.world;

import dev.kxnar.bta.lighting.SharedLightPages;
import java.nio.ByteBuffer;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.data.ChunkUnsignedByteArray;

/** Whole 16-cube packets only. On a miss the caller runs the untouched row codec. */
public final class SectionPacketCodec {
    private SectionPacketCodec() {}

    private static boolean standard(ChunkSection s, byte[] packet, int offset) {
        return s.getClass() == ChunkSection.class
                && packet != null
                && offset >= 0
                && offset <= packet.length - 4
                && (s.blocks == null || s.blocks.length == 4096)
                && (s.data == null
                        || s.data.getClass() == ChunkUnsignedByteArray.class
                                && (s.data.data == null || s.data.data.length == 4096 && s.data.data != packet))
                && (s.lightData == null || s.lightData.length == 4096 && s.lightData != packet)
                && s.biome != null
                && s.biome.length == 512
                && s.biome != packet;
    }

    public static int read(ChunkSection s, byte[] packet, int start) {
        if (!standard(s, packet, start)) return -1;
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
            if (s.blocks == null) s.blocks = new short[4096];
            ByteBuffer.wrap(packet, p, 8192).asShortBuffer().get(s.blocks);
            p += 8192;
        }
        if (packet[p++] == 1) {
            if (s.data == null || s.data.data == null) s.data = new ChunkUnsignedByteArray(16, 16, 16);
            System.arraycopy(packet, p, s.data.data, 0, 4096);
            p += 4096;
        }
        if (packet[p++] == 1) {
            SharedLightPages.write(s);
            if (s.lightData == null) s.lightData = new byte[4096];
            System.arraycopy(packet, p, s.lightData, 0, 4096);
            p += 4096;
        }
        if (packet[p++] == 1) System.arraycopy(packet, p, s.biome, 0, 512);
        return end;
    }

    public static int write(ChunkSection s, byte[] packet, int start) {
        if (!standard(s, packet, start)) return -1;
        boolean metadata = s.data != null && s.data.isValid();
        int length = 516 + (s.blocks == null ? 0 : 8192) + (metadata ? 4096 : 0) + (s.lightData == null ? 0 : 4096);
        if (packet.length - start < length) return -1;
        int p = start;
        packet[p++] = (byte) (s.blocks == null ? 0 : 1);
        if (s.blocks != null) {
            ByteBuffer.wrap(packet, p, 8192).asShortBuffer().put(s.blocks);
            p += 8192;
        }
        packet[p++] = (byte) (metadata ? 1 : 0);
        if (metadata) {
            System.arraycopy(s.data.data, 0, packet, p, 4096);
            p += 4096;
        }
        packet[p++] = (byte) (s.lightData == null ? 0 : 1);
        if (s.lightData != null) {
            System.arraycopy(s.lightData, 0, packet, p, 4096);
            p += 4096;
        }
        packet[p++] = 1;
        System.arraycopy(s.biome, 0, packet, p, 512);
        return p + 512;
    }
}
