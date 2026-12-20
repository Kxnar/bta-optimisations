package dev.kxnar.bta.mixin;

import net.minecraft.client.world.WorldClient;
import net.minecraft.client.world.chunk.provider.ChunkProviderThreadedClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

/** These exact call sites only query the pinned threaded provider. It copies any retained key. */
@Mixin(value=World.class,remap=false)
abstract class WorldKeysMixin {
    @Unique private final Thread opt$reader=Thread.currentThread();
    @Unique private final ChunkPos[] opt$keys=new ChunkPos[1024];

    @Redirect(method={"getChunk(Lnet/minecraft/core/world/pos/TilePosc;)Lnet/minecraft/core/world/chunk/Chunk;",
            "isBlockLoaded(Lnet/minecraft/core/world/pos/TilePosc;)Z"},
            at=@At(value="NEW",target="(Lnet/minecraft/core/world/pos/TilePosc;)Lnet/minecraft/core/world/pos/ChunkPos;"),
            require=2,allow=2)
    private ChunkPos opt$tile(TilePosc pos) { return opt$lookup(pos.x()>>4,pos.z()>>4); }

    @Redirect(method={"getChunkFromChunkCoords","isChunkLoaded(II)Z"},
            at=@At(value="NEW",target="(II)Lnet/minecraft/core/world/pos/ChunkPos;"),require=2,allow=2)
    private ChunkPos opt$column(int x,int z) { return opt$lookup(x,z); }

    @Unique private ChunkPos opt$lookup(int x,int z) {
        World self=(World)(Object)this;
        if (Thread.currentThread()!=opt$reader || self.getClass()!=WorldClient.class
                || !(self.getChunkProvider() instanceof ChunkProviderThreadedClient provider)
                || provider.getClass()!=ChunkProviderThreadedClient.class) return new ChunkPos(x,z);
        int slot=(x&31)|((z&31)<<5);
        var key=opt$keys[slot];
        if (key==null || key.x!=x || key.z!=z) opt$keys[slot]=key=new ChunkPos(x,z);
        return key;
    }
}
