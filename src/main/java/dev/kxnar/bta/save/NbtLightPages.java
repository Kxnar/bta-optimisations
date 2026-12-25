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

/** Temporary planes for region NBT only. Public storeChunkInCompound callers
 * must retain independent arrays after the call. */
public final class NbtLightPages {
    private static final ThreadLocal<NbtLightPages> LOCAL = ThreadLocal.withInitial(NbtLightPages::new);
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private final byte[][] sky = new byte[16][], block = new byte[16][];
    private Chunk source;
    private CompoundTag lease;
    private int next, checks;

    public static void store(Chunk chunk, World world, CompoundTag tag) {
        NbtLightPages state = LOCAL.get();
        if (state.source != null
                || state.lease != null
                || chunk.getClass() != Chunk.class
                || world.getClass() != WorldClient.class) {
            ChunkLoaderLegacy.storeChunkInCompound(chunk, world, tag);
            return;
        }
        state.source = chunk;
        state.next = 0;
        try {
            ChunkLoaderLegacy.storeChunkInCompound(chunk, world, tag);
            state.lease = tag;
        } finally {
            state.source = null;
        }
    }

    public static void write(CompoundTag root, DataOutput output) throws IOException {
        NbtLightPages state = LOCAL.get();
        boolean owned = state.lease != null && root.getCompound("Level") == state.lease;
        try {
            NbtScratch.write(root, output);
        } finally {
            if (owned) state.lease = null;
        }
    }

    public static void separate(byte[] light, byte[] sky, byte[] block) {
        for (int i = 0; i < 2048; i++) {
            int first = light[2 * i] & 255, second = light[2 * i + 1] & 255;
            sky[i] = (byte) ((first >>> 4) | (second & 240));
            block[i] = (byte) ((first & 15) | (second << 4));
        }
    }

    public static boolean section(ChunkSection part, ChunkWriter writer) {
        NbtLightPages state = LOCAL.get();
        if (state.source == null || state.next >= 16 || part != state.source.getSection(state.next)) return false;
        int slot = state.next++;
        if (part.getClass() != ChunkSection.class
                || part.yPosition != slot
                || writer.getClass() != ChunkWriter.class
                || part.lightData == null
                || part.lightData.length != 4096) return false;
        if (state.sky[slot] == null) {
            state.sky[slot] = new byte[2048];
            state.block[slot] = new byte[2048];
        }
        separate(part.lightData, state.sky[slot], state.block[slot]);
        writer.putSkyLight(slot, state.sky[slot]);
        writer.putBlockLight(slot, state.block[slot]);
        writer.putBiomeMap(slot, part.biome);
        if (AUDIT && ++state.checks == 64) System.out.println("AUDIT borrowed light planes=64");
        return true;
    }
}
