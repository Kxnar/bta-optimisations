package dev.kxnar.bta;

import net.minecraft.core.world.pos.ChunkPos;

public interface Neighbourhood {
    ChunkPos[] btaopt$positions(long searchArea);
    boolean btaopt$loaded(int x, int z, int maxX, int maxZ);
}
