package dev.kxnar.bta.save;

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
 * Saves the light of a chunk. BTA keeps the light of the sky and that of blocks together, but saves them
 * apart, and allocates 32 arrays per chunk to do so. Here a thread uses the same ones for every chunk.
 *
 * <p>That is only possible because nobody sees the tag of the chunk after it is written. {@link #store} and
 * {@link #write} are therefore only for the loader of region files. Everybody else who has a chunk turned
 * into a tag gets new arrays.
 */
public final class NbtLightPages {
    private static final int CELLS = 4096, HALF_BYTES = CELLS / 2;
    private static final ThreadLocal<NbtLightPages> pages = ThreadLocal.withInitial(NbtLightPages::new);

    private final byte[][] sky = new byte[16][], block = new byte[16][];
    /** The chunk that is being turned into a tag. */
    private Chunk chunk;

    private int nextSection;
    /** The tag that has our arrays, until it is written. */
    private CompoundTag user;

    /** Like {@link ChunkLoaderLegacy#storeChunkInCompound}, for a tag that goes to {@link #write} next. */
    public static void store(Chunk chunk, World world, CompoundTag tag) {
        NbtLightPages own = pages.get();
        if (own.chunk != null
                || own.user != null
                || chunk.getClass() != Chunk.class
                || world.getClass() != WorldClient.class) {
            ChunkLoaderLegacy.storeChunkInCompound(chunk, world, tag);
            return;
        }
        own.chunk = chunk;
        own.nextSection = 0;
        try {
            ChunkLoaderLegacy.storeChunkInCompound(chunk, world, tag);
            own.user = tag;
        } finally {
            own.chunk = null;
        }
    }

    public static void write(CompoundTag root, DataOutput output) throws IOException {
        NbtLightPages own = pages.get();
        boolean ours = own.user != null && root.getCompound("Level") == own.user;
        try {
            NbtArrayCodec.write(root, output);
        } finally {
            if (ours) own.user = null;
        }
    }

    /**
     * Stores the light and the biomes of a section, where BTA is about to do that. Returns false if BTA
     * should go on.
     */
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

    /** From one byte per cell, with the sky in the upper half, to half a byte per cell in two arrays. */
    static void separate(byte[] light, byte[] sky, byte[] block) {
        for (int i = 0; i < HALF_BYTES; i++) {
            int first = light[2 * i] & 255, second = light[2 * i + 1] & 255;
            sky[i] = (byte) (first >>> 4 | second & 0xf0);
            block[i] = (byte) (first & 0x0f | second << 4);
        }
    }
}
