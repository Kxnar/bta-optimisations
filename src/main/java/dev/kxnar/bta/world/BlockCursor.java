package dev.kxnar.bta.world;

import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.ChunkTilePos;
import net.minecraft.core.world.pos.ChunkTilePosc;

/** Single-cell cursor for already requested chunks. No copied or stale world state. */
public final class BlockCursor {
    private BlockCursor() {}

    public static int block(Chunk chunk, ChunkTilePosc pos) {
        if (chunk.getClass() != Chunk.class || pos.getClass() != ChunkTilePos.class) return chunk.getBlockId(pos);
        ChunkTilePos p = (ChunkTilePos) pos;
        int x = p.x, y = p.y, z = p.z;
        if (((x | z | (y >>> 4)) & ~15) != 0) return 0;
        ChunkSection section = chunk.getSection(y >> 4);
        if (section.getClass() != ChunkSection.class) return chunk.getBlockId(pos);
        short[] ids = section.blocks;
        return ids == null ? 0 : ids[((y & 15) << 8) | (z << 4) | x] & 0x3fff;
    }

    /** Caller has already verified 0 <= y < 256, 0 <= lx, lz < 16 and chunk.getClass() == Chunk.class. */
    public static int blockLocal(Chunk chunk, int lx, int y, int lz) {
        ChunkSection section = chunk.getSection(y >> 4);
        if (section.getClass() != ChunkSection.class) return slowBlock(chunk, lx, y, lz);
        short[] ids = section.blocks;
        return ids == null ? 0 : ids[((y & 15) << 8) | (lz << 4) | lx] & 0x3fff;
    }

    /** Caller has already verified 0 <= y < 256, 0 <= lx, lz < 16 and chunk.getClass() == Chunk.class. */
    public static int dataLocal(Chunk chunk, int lx, int y, int lz) {
        ChunkSection section = chunk.getSection(y >> 4);
        if (section.getClass() != ChunkSection.class) return slowData(chunk, lx, y, lz);
        if (section.blocks == null || section.data == null) return 0;
        return section.data.get(lx, y & 15, lz);
    }

    private static int slowBlock(Chunk chunk, int lx, int y, int lz) {
        return chunk.getBlockId(new ChunkTilePos(lx, y, lz));
    }

    private static int slowData(Chunk chunk, int lx, int y, int lz) {
        return chunk.getBlockData(new ChunkTilePos(lx, y, lz));
    }
}
