package dev.kxnar.bta.world;

import dev.kxnar.bta.lighting.SharedLightPages;
import java.nio.ByteBuffer;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.data.ChunkUnsignedByteArray;

/** Reads a whole section as a server sends it. BTA copies all blocks out and back in, and then row by row. */
public final class SectionPacketCodec {
    private SectionPacketCodec() {}

    /** What follows in the packet, each after a byte that is 1 if it is there at all. */
    private static final int BLOCKS = 8192, DATA = 4096, LIGHT = 4096, BIOMES = 512;

    /** Returns where the section ends, or -1 without having read anything if the packet is too short. */
    public static int read(ChunkSection section, byte[] packet, int start) {
        int end = start;
        for (int length : new int[] {BLOCKS, DATA, LIGHT, BIOMES}) {
            if (end >= packet.length) return -1;
            end += packet[end] == 1 ? 1 + length : 1;
        }
        if (end > packet.length) return -1;

        int from = start;
        if (packet[from++] == 1) {
            if (section.blocks == null) section.blocks = new short[4096];
            ByteBuffer.wrap(packet, from, BLOCKS).asShortBuffer().get(section.blocks);
            from += BLOCKS;
        }
        if (packet[from++] == 1) {
            if (section.data == null || section.data.data == null)
                section.data = new ChunkUnsignedByteArray(16, 16, 16);
            System.arraycopy(packet, from, section.data.data, 0, DATA);
            from += DATA;
        }
        if (packet[from++] == 1) {
            SharedLightPages.unshare(section);
            if (section.lightData == null) section.lightData = new byte[LIGHT];
            System.arraycopy(packet, from, section.lightData, 0, LIGHT);
            from += LIGHT;
        }
        if (packet[from++] == 1) System.arraycopy(packet, from, section.biome, 0, BIOMES);
        return end;
    }
}
