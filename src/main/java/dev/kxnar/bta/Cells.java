package dev.kxnar.bta;

import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.pos.*;

/** Single-cell cursor for already requested chunks. No copied or stale world state. */
public final class Cells {
    private Cells() {}

    public static int block(Chunk chunk, ChunkTilePosc pos) {
        if (chunk.getClass() != Chunk.class || pos.getClass() != ChunkTilePos.class)
            return chunk.getBlockId(pos);
        if (!pos.inBounds()) return 0;
        ChunkSection section = chunk.getSection(pos.y() >> 4);
        if (section.getClass() != ChunkSection.class) return chunk.getBlockId(pos);
        short[] ids = section.blocks;
        if (ids == null) return 0;
        return ids[((pos.y() & 15) << 8) | (pos.z() << 4) | pos.x()] & 0x3fff;
    }
}
