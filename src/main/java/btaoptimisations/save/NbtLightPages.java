package btaoptimisations.save;

import com.mojang.nbt.tags.CompoundTag;
import java.io.DataOutput;
import java.io.IOException;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoaderLegacy;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.chunk.writer.ChunkWriter;

/**
 * Saves the light of chunks without new arrays. In memory BTA has sky light and block light in one array, but in the save
 * they are separate, and so it allocates 32 arrays for each chunk. Here each thread uses the same ones again.
 *
 * <p>That is only safe if nobody uses the tag of a chunk after it is written. So {@link #store} and {@link #write} are only
 * for the loader of region files.
 */
public final class NbtLightPages {
    private static final int CELLS = 4096, HALF_BYTES = CELLS / 2;
    private static final ThreadLocal<NbtLightPages> pages = ThreadLocal.withInitial(NbtLightPages::new);

    private final byte[][] sky = new byte[16][], block = new byte[16][];
    /** The chunk that is being turned into a tag. */
    private Chunk chunk;

    private int nextSection;
    /** The tag that contains our arrays, until it is written. */
    private CompoundTag tagWithPages;

    /** Like {@link ChunkLoaderLegacy#storeChunkInCompound}, for a tag that goes to {@link #write} next. */
    public static void store(Chunk chunk, World world, CompoundTag tag) {
        NbtLightPages own = pages.get();
        if (own.chunk != null
                || own.tagWithPages != null
                || chunk.getClass() != Chunk.class
                || world.getClass() != WorldClient.class) {
            ChunkLoaderLegacy.storeChunkInCompound(chunk, world, tag);
            return;
        }
        own.chunk = chunk;
        own.nextSection = 0;
        try {
            ChunkLoaderLegacy.storeChunkInCompound(chunk, world, tag);
            own.tagWithPages = tag;
        } finally {
            own.chunk = null;
        }
    }

    public static void write(CompoundTag root, DataOutput output) throws IOException {
        NbtLightPages own = pages.get();
        boolean ours = own.tagWithPages != null && root.getCompound("Level") == own.tagWithPages;
        try {
            NbtArrayCodec.write(root, output);
        } finally {
            if (ours) own.tagWithPages = null;
        }
    }

    /** Stores the light and biomes of a section. Returns false if BTA has to do it. */
    public static boolean storeSection(ChunkSection section, ChunkWriter writer) {
        NbtLightPages own = pages.get();
        if (own.chunk == null || own.nextSection >= 16 || section != own.chunk.getSection(own.nextSection))
            return false;
        int y = own.nextSection++;
        if (section.getClass() != ChunkSection.class
                || section.yPosition != y
                || writer.getClass() != ChunkWriter.class
                || section.lightData == null
                || section.lightData.length != CELLS) return false;
        if (own.sky[y] == null) {
            own.sky[y] = new byte[HALF_BYTES];
            own.block[y] = new byte[HALF_BYTES];
        }
        separate(section.lightData, own.sky[y], own.block[y]);
        writer.putSkyLight(y, own.sky[y]);
        writer.putBlockLight(y, own.block[y]);
        writer.putBiomeMap(y, section.biome);
        return true;
    }

    /**
     * Splits an array with both kinds of light into two.
     *
     * <p>Light goes from 0 to 15, which is four bits or one hexadecimal digit. In memory there is a byte for each cell, with
     * the sky in its upper digit and the blocks in its lower one. In the save, a byte has the light of two cells, with the
     * first one in the lower digit. So 0xf3 and 0xe0 become 0xef for the sky and 0x03 for the blocks.
     */
    static void separate(byte[] light, byte[] sky, byte[] block) {
        for (int i = 0; i < HALF_BYTES; i++) {
            int first = light[2 * i] & 255, second = light[2 * i + 1] & 255;
            sky[i] = (byte) (first >>> 4 | second & 0xf0);
            block[i] = (byte) (first & 0x0f | second << 4);
        }
    }
}
