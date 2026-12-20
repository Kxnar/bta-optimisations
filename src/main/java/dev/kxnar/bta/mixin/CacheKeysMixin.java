package dev.kxnar.bta.mixin;

import net.minecraft.client.world.WorldClient;
import net.minecraft.client.world.chunk.provider.ChunkProviderThreadedClient;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.ChunkCache;
import net.minecraft.core.world.pos.ChunkPos;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=ChunkCache.class,remap=false)
abstract class CacheKeysMixin {
    @Shadow @Final private World world;
    @Unique private ChunkPos opt$cursor;
    @Unique private Thread opt$owner;

    // The stock provider copies both queue keys and the last lookup. No coordinate
    // escapes these two loops. A nested rebuild constructs a separate ChunkCache.
    @Redirect(method={"<init>","allLoaded"},at=@At(value="NEW",target=
            "(II)Lnet/minecraft/core/world/pos/ChunkPos;"),require=2,allow=2)
    private ChunkPos opt$query(int x,int z) {
        if (opt$cursor==null) {
            if (world.getClass()!=WorldClient.class || world.getChunkProvider().getClass()!=ChunkProviderThreadedClient.class)
                return new ChunkPos(x,z);
            opt$owner=Thread.currentThread();
            opt$cursor=new ChunkPos();
        }
        return Thread.currentThread()==opt$owner ? opt$cursor.set(x,z) : new ChunkPos(x,z);
    }
}
