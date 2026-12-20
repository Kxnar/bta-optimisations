package dev.kxnar.bta.mixin;

import dev.kxnar.bta.mesh.MeshBatch;
import java.util.Map;
import net.minecraft.client.world.chunk.provider.ChunkProviderThreadedClient;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.provider.ChunkProviderThreaded;
import net.minecraft.core.world.pos.ChunkPos;
import org.spongepowered.asm.mixin.*;

@Mixin(value=ChunkProviderThreaded.class,remap=false)
abstract class ResidentChunksMixin implements MeshBatch.Residents {
    @Shadow @Final protected Map<ChunkPos,Chunk> loadedChunks;

    // Speculation may not make requests, advance lastQueriedChunk or touch prepared chunks.
    public Chunk btaopt$peek(ChunkPos key) {
        if (getClass()!=(Object)ChunkProviderThreadedClient.class
                || loadedChunks.getClass()!=it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap.class) return null;
        synchronized (loadedChunks) { return loadedChunks.get(key); }
    }
}
