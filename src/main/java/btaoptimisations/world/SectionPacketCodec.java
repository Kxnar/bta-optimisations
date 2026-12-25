package btaoptimisations.world;

import btaoptimisations.lighting.SharedLightPages;
import java.nio.ByteBuffer;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.data.ChunkUnsignedByteArray;

/** Reads a whole section as a server sends it, without the extra copies that BTA makes of it. */
public final class SectionPacketCodec {
    private SectionPacketCodec() {}

    /**
     * The parts of a section in the packet, and how many bytes each has. Before each part is a byte that says whether it
     * is there at all.
     */
    private static final int BLOCKS = 8192, DATA = 4096, LIGHT = 4096, BIOMES = 512;

    private static final int IS_THERE = 1;

    /** Returns where the section ends in the packet. If the packet is too short, returns -1 and changes nothing. */
    public static int read(ChunkSection section, byte[] packet, int start) {
        int end = start;
        for (int length : new int[] {BLOCKS, DATA, LIGHT, BIOMES}) {
            if (end >= packet.length) return -1;
            end += packet[end] == IS_THERE ? 1 + length : 1;
        }
        if (end > packet.length) return -1;

        int from = start;
        if (packet[from++] == IS_THERE) {
            if (section.blocks == null) section.blocks = new short[4096];
            ByteBuffer.wrap(packet, from, BLOCKS).asShortBuffer().get(section.blocks);
            from += BLOCKS;
        }
        if (packet[from++] == IS_THERE) {
            if (section.data == null || section.data.data == null)
                section.data = new ChunkUnsignedByteArray(16, 16, 16);
            System.arraycopy(packet, from, section.data.data, 0, DATA);
            from += DATA;
        }
        if (packet[from++] == IS_THERE) {
            SharedLightPages.unshare(section);
            if (section.lightData == null) section.lightData = new byte[LIGHT];
            System.arraycopy(packet, from, section.lightData, 0, LIGHT);
            from += LIGHT;
        }
        if (packet[from++] == IS_THERE) System.arraycopy(packet, from, section.biome, 0, BIOMES);
        return end;
    }
}
